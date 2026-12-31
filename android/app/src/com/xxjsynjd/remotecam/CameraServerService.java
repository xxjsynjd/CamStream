package com.xxjsynjd.remotecam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.view.View;
import android.widget.RemoteViews;
import android.util.Log;


/** 常驻服务：摄像头采集 + HTTP 服务端，关掉界面也继续跑 */
public class CameraServerService extends Service implements HttpServer.Host {

    /* ---- 内存相关：自动恢复要留，但不能变成重启风暴 ---- */
    private static final String SP_RES = "camstream.resilience";
    private static final String K_LAST = "lastStartAt";
    private static final String K_BURST = "burst";
    private static final long RECENT_MS = 60000L;    /* 60s 内又起 = 同一次连续重建 */
    private static final long STABLE_MS = 300000L;   /* 稳住 5 分钟就清零 */
    private static final int BURST_LIMIT = 3;        /* 连续第 3 次起就不直接拉业务 */
    private android.os.Handler memH;
    private boolean standby;
    private boolean standbyFgFailed;
    private boolean lastPlayingNotif;

    private static final String TAG = "CamStream";
    private static final String CHANNEL = "camstream";
    private static final int NOTI_ID = 1001;

    /** 多久没新帧就判定卡死并重开采集 */
    private static final long STALL_MS = 6000;

    public static volatile boolean running = false;
    /** 摄像头最新原始帧：只给场景编辑器当底图用，不进 /video */
    public volatile byte[] lastCamFrame;

    private CameraCore camera;
    private CameraCore camera2;          /* 双采集：第二路（前+后同开） */
    private volatile byte[] latest2;
    private volatile long seq2;
    private volatile String dualState = "off";
    private int dualRetry;
    private volatile long dualStartAt;
    private volatile long lastDualAt;
    private OverlayKeepAlive overlay;
    private Player player;
    private HttpServer http;
    private Config cfg;
    private Users users;
    private PowerManager.WakeLock wakeLock;
    private Thread watchdog;
    private volatile boolean watchRun;

    private volatile byte[] latest;
    private volatile long seq;
    private volatile long startedAt;
    private volatile long lastRestartAt;
    private volatile int consecutiveErrors;
    private volatile boolean stopping;

    /* 冻结 / 变焦 / 录像 */
    private volatile boolean frozen;
    private volatile byte[] frozenFrame;
    private android.media.MediaRecorder recorder;
    private volatile boolean recording;
    private volatile String recordPath;
    private volatile long recordStart;

    /** 当前在跑的服务实例：APP 界面里的账号管理要用同一份账号库 */
    private static volatile CameraServerService INST;
    public static CameraServerService inst() { return INST; }


    @Override
    public void onCreate() {
        super.onCreate();
        INST = this;
        cfg = new Config(this);
        overlay = new OverlayKeepAlive();
        if (overlay != null) overlay.start(this);
        if (new Config(this).micOn()) {
            Mic.get().start(this);
        }
        camera = new CameraCore(this);
        camera2 = new CameraCore(this);
        users = new Users(this);
        http = new HttpServer(this);
        DiagLog.init(this);
        CamManifest.init(this);
        Acl.init(this);
        Rules.init(this);
        player = Player.get(this);
        java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newSingleThreadExecutor();
        ex.execute(new Runnable() {
            @Override public void run() {
                try { player.scan(); } catch (Throwable t) { DiagLog.log("媒体库扫描失败：" + t); }
            }
        });
        ex.shutdown();
        DiagLog.log("服务创建");
        /* 探一次：APP 能不能借 Termux 的外部执行通道列目录。
           没授权就别发了——后台起的服务不该去惊动 Termux 的权限体系，
           发出去也只会被静默拒绝，日志还分不清是没授权还是通道坏了 */
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (!TermuxFs.permitted(getApplicationContext())) {
                        DiagLog.log("TermuxFs 探测跳过：RUN_COMMAND 未授权（在前台点一次初始化即可授予）");
                        return;
                    }
                    String probe = TermuxFs.list(getApplicationContext(),
                            "/data/data/com.termux/files/usr/bin", 5000);
                    int n = probe == null ? -1 : probe.split("\n").length;
                    DiagLog.log("TermuxFs 探测：外部执行 " + (n < 0 ? "不可用" : "可用，条目 " + n));
                } catch (Throwable t) {
                    DiagLog.log("TermuxFs 探测异常：" + t);
                }
            }
        }).start();
    }

    // ---------------- 生命周期 ----------------

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        gen++;
        String act = intent == null ? null : intent.getAction();
        if ("stop".equals(act)) {
            DiagLog.log("收到停止指令");
            stopEverything();
            stopSelf();
            return START_NOT_STICKY;
        }
        if ("mute".equals(act)) {
            /* 通知里的单轨静音开关：不改解码，只掐这一路的声音 */
            int src = intent == null ? AudioBus.PLAYER : intent.getIntExtra("src", AudioBus.PLAYER);
            AudioBus bus = AudioBus.get();
            boolean now = !bus.isMuted(src);
            bus.setMuted(src, now);
            DiagLog.log("通知静音切换：" + AudioBus.nameOf(src) + " muted=" + now);
            updateNotif();
            return START_STICKY;
        }
        // 无头拉起（camctl startservice / am start-foreground-service）走这里：
        // 没有相机权限就先占位通知再退出，避免在无人看着的时候反复报错
        /* 没设配置口令就不许对外服务。START_STICKY 会让系统在进程被杀后重建这个
           服务（intent 为 null，走下面 startEverything），只靠 MainActivity 拦不住，
           所以自恢复这条路上也要挡；camctl startservice 同样过不去 */
        try {
            if (!new Config(this).hasPass()) {
                DiagLog.log("无配置口令，拒绝启动服务");
                stopSelf();
                return START_NOT_STICKY;
            }
        } catch (Throwable t) {
            DiagLog.log("口令检查异常，拒绝启动：" + t);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!hasCameraPermission(this)) {
            DiagLog.log("无相机权限，无头启动中止；请在 APP 里授权");
            createChannel();
            boolean fgOk = startForegroundSafe(NOTI_ID, buildNotification("缺少相机权限，请在 APP 里授权"));
            if (fgOk) {
                if (Build.VERSION.SDK_INT >= 24) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } else {
                    stopForeground(true);
                }
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        /* 系统重建（intent 为 null）才计入熔断；用户手动启停、camctl startservice 都带 intent，不受限 */
        boolean sysRestart = (intent == null);
        if ("resume".equals(act)) {
            markStable(true);
            DiagLog.log("[mem] 用户点了恢复，清零重建计数");
            sysRestart = false;
        }
        if (sysRestart && guardBurst()) {
            /* 待机也占不住前台通知就别再来回起了，否则只是把 ANR 循环换了个样子 */
            return standbyFgFailed ? START_NOT_STICKY : START_STICKY;
        }
        if (!running) startEverything();
        return START_STICKY;
    }

    /**
     * 连续重建太密就先不拉业务。
     *
     * 这一条并不取消「被杀就自动回来」——一两次重建照样立刻全功能恢复；
     * 只有 60s 内力重建到第 3 次，说明不是偶发回收而是内存真不够，
     * 这时候继续拉相机会把整机拖进 OOM 循环，所以转成待机：
     * 占住前台通知，等内存回落或用户点一下再自己起来。
     */
    private boolean guardBurst() {
        try {
            android.content.SharedPreferences sp = getSharedPreferences(SP_RES, 0);
            long now = System.currentTimeMillis();
            long last = sp.getLong(K_LAST, 0L);
            int burst = sp.getInt(K_BURST, 0);
            burst = (now - last < RECENT_MS) ? burst + 1 : 1;
            sp.edit().putLong(K_LAST, now).putInt(K_BURST, burst).apply();
            DiagLog.log("[mem] 系统重建 burst=" + burst);
            if (burst < BURST_LIMIT) return false;
            enterStandby(burst);
            return true;
        } catch (Throwable t) {
            DiagLog.log("[mem] 熔断判断异常，按正常启动走：" + t);
            return false;
        }
    }

    /** 待机：不碰相机、不解码，只留一条可点恢复的前台通知，低频等内存回落 */
    private void enterStandby(int burst) {
        if (standby) return;
        standby = true;
        DiagLog.log("[mem] 连续重建 " + burst + " 次，转入待机（不启用相机）");
        createChannel();
        Intent ri = new Intent(this, CameraServerService.class);
        ri.setAction("resume");
        PendingIntent pi = PendingIntent.getService(this, 9101, ri,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                        : PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = buildNotification("内存不足，服务已暂停；内存回落会自动恢复，点一下可立即重试");
        if (n != null) {
            try { n.contentIntent = pi; } catch (Throwable ignored) {}
        }
        if (!startForegroundSafe(NOTI_ID, n)) {
            DiagLog.log("[mem] 待机前台通知占不住，本次不再重建");
            standbyFgFailed = true;
            standby = false;
            stopSelf();
            return;
        }

        if (memH == null) memH = new android.os.Handler();
        memH.postDelayed(new Runnable() {
            @Override public void run() {
                if (!standby) return;
                boolean low = isLowMemory();
                if (!low) {
                    DiagLog.log("[mem] 内存已回落，自动恢复服务");
                    standby = false;
                    markStable(true);
                    if (!running) startEverything();
                } else {
                    memH.postDelayed(this, 60000L);
                }
            }
        }, 60000L);
    }

    private boolean isLowMemory() {
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return true;
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.lowMemory;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 稳住一段时间就把重建计数清掉（clear=false 只清计数不动时间戳） */
    private void markStable(boolean clear) {
        try {
            android.content.SharedPreferences sp = getSharedPreferences(SP_RES, 0);
            if (clear) sp.edit().putInt(K_BURST, 0).apply();
        } catch (Throwable ignored) {}
    }



    /** 把实际端口写到公共目录，camctl 就不用每台设备手打 -P */

    /** Android 12+ 从后台启动前台服务会被拒；捕获后给明确指引，别让服务直接崩 */
    private boolean startForegroundSafe(int id, android.app.Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                /* 首选 camera 类型（语义正确）；targetSDK 34 下后台启动要求相机权限为「始终」，
                   拿不到就回退 dataSync，否则一条后台启动都起不来 */
                /* camera 是主类型；开了麦克风就并上 microphone，否则 Android 14+
                   会把后台录音当成越权、只给静音数据 */
                int types = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
                if (new Config(this).micOn())
                    types |= android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                startForeground(id, n, types);
                return true;
            } catch (Throwable tc) {
                DiagLog.log("camera 类型 FGS 被拒，回退 dataSync：" + tc);
                try {
                    startForeground(id, n,
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                    DiagLog.log("已按 dataSync 类型建立前台服务");
                    return true;
                } catch (Throwable td) {
                    DiagLog.log("dataSync 也失败：" + td);
                }
            }
        }
        try {
            startForeground(id, n);
            return true;
        } catch (Throwable t) {
            DiagLog.log("前台服务被系统拒绝：" + t);
            DiagLog.log("→ 需要在系统里给「显示在其他应用上层」和「电池优化豁免」，或先手动打开 APP 一次再拉起");
            try {
                android.app.NotificationManager nm =
                        (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(1002, buildNotification(t.getMessage() != null && t.getMessage().contains("permissions")
                        ? "缺相机权限或前台服务类型受限 → 打开 APP 授予相机权限后再启动"
                        : "后台启动被系统拦截 → 点这条通知打开 APP（或给「显示在其他应用上层」权限）"));
            } catch (Throwable ignored) {}
            return false;
        }
    }

    private void writePortHint(int port) {
        try {
            java.io.File f = new java.io.File(CamManifest.DIR, "port.txt");
            java.io.File dir = f.getParentFile();
            if (dir != null) dir.mkdirs();
            java.io.FileOutputStream o = new java.io.FileOutputStream(f);
            o.write((port + "\n").getBytes("UTF-8"));
            o.close();
        } catch (Exception e) {
            DiagLog.log("写端口提示失败：" + e);
        }
    }

    private void startEverything() {
        createChannel();
        PrivCfg.migrate();
        CamManifest.ensureLocal();
        if (!startForegroundSafe(NOTI_ID, buildNotification("正在启动…"))) {
            DiagLog.log("前台服务被拒，放弃本次启动");
            stopSelf();
            return;
        }

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CamStream:camera");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        }

        stopping = false;
        consecutiveErrors = 0;
        startedAt = System.currentTimeMillis();
        http.start(cfg.port());
        DiagLog.log("HTTP 服务启动 port=" + cfg.port() + " ip=" + HttpServer.localIp());
        writePortHint(cfg.port());

        camera.setErrorListener(new CameraCore.ErrorListener() {
            @Override
            public void onCameraError(final String reason) {
                consecutiveErrors++;
                long delay = Math.min(15000, 1000L * (1L << Math.min(4, consecutiveErrors - 1)));
                DiagLog.log("采集层报错：" + reason + "，第 " + consecutiveErrors
                        + " 次，等 " + delay + "ms 后重开");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try { Thread.sleep(delay); } catch (Exception ignored) {}
                        if (running && !stopping) restartCamera("错误恢复");
                    }
                }).start();
            }
        });

        startCamera();

        running = true;
        standby = false;
        /* 稳住 5 分钟就把「连续重建」计数清掉：能跑这么久说明不是内存不够 */
        if (memH == null) memH = new android.os.Handler();
        memH.postDelayed(new Runnable() {
            @Override public void run() { markStable(true); }
        }, STABLE_MS);
        startWatchdog();
        boolean fgUp = startForegroundSafe(NOTI_ID, buildNotification(
                "已启动 · https://" + HttpServer.localIp() + ":" + cfg.port()));
        if (fgUp) {
            try {
                android.app.NotificationManager nm =
                        (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(1002);
            } catch (Throwable ignored) {}
        }
    }

    /** 换成 dvd/app 源：真相机两路必须停干净，不然它们的帧还会往 /video 里灌 */
    private void stopCamerasQuiet() {
        try { camera.stop(); } catch (Throwable ignored) {}
        try { camera2.stop(); } catch (Throwable ignored) {}
        latest2 = null;
        consecutiveErrors = 0;
        if (dualState == null || !"off".equals(dualState)) dualState = "off";
    }

    private VideoSource dvd;
    private PlayerVideo appVideo;
    private volatile long lastAppAt;
    private volatile String appName = "";
    private volatile long lastDvdAt;
    private volatile String dvdName = "";

    /** 场景合成（source=scene）：把场景里几路画面叠成一张推 /video */
    private SceneMixer mixer;
    /** 单信号模式默认推哪一路（源面板第一路，没媒体源就用摄像头） */
    private volatile String soloDefault = "cam";
    /* 插件里点了「视频源 · Media player 3」这类条目时先记在这，
       等场景合成器（重新）启动后由它认领，避免被"场景第一个媒体源"覆盖掉 */
    private volatile String pendingSolo = null;
    private volatile long lastSceneAt;
    /** 单信号取不到帧时的日志限流（5 秒一条，别把日志刷爆） */
    private volatile long lastSoloMissAt;

    private void startCamera() {
        if ("dvd".equals(cfg.source())) { stopSceneMixer(); stopCamerasQuiet(); startDvd(); return; }
        if ("app".equals(cfg.source())) { stopSceneMixer(); stopCamerasQuiet(); startAppSource(); return; }
        if (dvd != null) { dvd.stop(); dvd = null; }
        stopAppSource();
        boolean sceneMode = "scene".equals(cfg.source());
        if (sceneMode) {
            startSceneMixer();
            if (mixer == null || !mixer.wantsCamera()) {
                /* 场景没勾摄像头背景：相机不用开，省电省温度 */
                stopCamerasQuiet();
                return;
            }
        } else {
            stopSceneMixer();
        }
        Player pl = player();
        if (pl != null) pl.setExternalPcm(null);
        int[] want = Config.presetSize(cfg.preset());
        if (cfg.dual()) {           /* 并发会话上限：两路都别超过 720p，否则第二路会被顶掉 */
            if (want[0] > 1280 || want[1] > 720) { want = new int[]{1280, 720};
                DiagLog.log("双采集开启：主路封顶 720p（并发会话上限）"); }
        }
        int[] size = CameraCore.pickSize(this, cfg.cameraId(), want[0], want[1], cfg.mode());
        DiagLog.log("启动采集 cam=" + cfg.cameraId() + " 请求 " + want[0] + "x" + want[1]
                + " → 实际 " + size[0] + "x" + size[1]
                + " 质量 " + cfg.quality() + " 模式 " + cfg.mode()
                + " 帧率上限 " + cfg.maxFps() + " 方向 " + cfg.rotation());
        camera.start(cfg.cameraId(), size[0], size[1], cfg.quality(),
                cfg.mode(), cfg.maxFps(), cfg.rotation(),
                new CameraCore.Listener() {
                    @Override
                    public void onFrame(byte[] jpeg) {
                        lastCamFrame = jpeg;                                        /* 编辑器底图要用 */
                        if (mixer != null) { mixer.setCameraFrame(jpeg); return; }  /* 场景里当背景层用 */
                        latest = jpeg;
                        seq++;
                        if (consecutiveErrors != 0) {
                            consecutiveErrors = 0;
                            DiagLog.log("已恢复正常出帧");
                        }
                    }
                });
        if (cfg.dual()) startCamera2Later(2000);
    }

    /** 延迟开第二路：等主路会话稳定再说 */
    private void startCamera2Later(final long ms) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override public void run() {
                if (running && cfg.dual()) startCamera2();
            }
        }, ms);
    }

    /** 双采集的第二路：默认挑「不是主路的那颗」，走 /video2 */
    private void startCamera2() {
        if (!cfg.dual() || "dvd".equals(cfg.source()) || "app".equals(cfg.source())) {
            stopCamera2Quiet();
            dualState = "off";
            return;
        }
        int id = cfg.camera2Id();
        if (id < 0) {
            /* 自动：主路 0 就用 1，反之用 0 */
            id = (cfg.cameraId() == 0) ? 1 : 0;
        }
        if (id == cfg.cameraId()) {
            DiagLog.log("双采集：第二路和主路选了同一颗相机（" + id + "），跳过");
            dualState = "same-camera";
            return;
        }
        if (!CameraDevices.exists(this, id)) {
            /* 相机服务刚重启那几秒 getCameraIdList 会短暂缺项，等一下再试，别一次就放弃 */
            if (dualRetry < 6) {
                dualRetry++;
                dualState = "waiting-camera";
                DiagLog.log("双采集：暂时看不到相机 id=" + id + "，1 秒后重试（" + dualRetry + "/6）");
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override public void run() { if (running && cfg.dual()) startCamera2(); }
                }, 1000);
            } else {
                dualRetry = 0;
                DiagLog.log("双采集：设备上没有相机 id=" + id + "，放弃");
                dualState = "no-such-camera";
            }
            return;
        }
        dualRetry = 0;
        int[] want = Config.presetSize(cfg.preset());
        if (want[0] > 1280 || want[1] > 720) want = new int[]{1280, 720};  /* 同上 */ 
        int[] size = CameraCore.pickSize(this, id, want[0], want[1], cfg.mode());
        DiagLog.log("启动第二路采集 cam=" + id + " 实际 " + size[0] + "x" + size[1]
                + " 质量 " + cfg.quality() + " 模式 " + cfg.mode()
                + " 方向 " + cfg.rotation2());
        dualState = "starting";
        dualStartAt = System.currentTimeMillis();
        camera2.setErrorListener(new CameraCore.ErrorListener() {
            @Override
            public void onCameraError(String reason) {
                DiagLog.log("第二路相机异常：" + reason
                        + (reason != null && (reason.contains("MAX_CAMERAS")
                        || reason.contains("IN_USE") || reason.contains("disconnected"))
                        ? "（本机可能不支持前后同开）" : ""));
                dualState = "error";
            }
        });
        try {
            camera2.start(id, size[0], size[1], cfg.quality(), cfg.mode(),
                    cfg.maxFps(), cfg.rotation2(),
                    new CameraCore.Listener() {
                        @Override
                        public void onFrame(byte[] jpeg) {
                            latest2 = jpeg;
                            seq2++;
                            lastDualAt = System.currentTimeMillis();
                            if (!"on".equals(dualState)) dualState = "on";
                        }
                    });
        } catch (Throwable t) {
            DiagLog.log("第二路启动失败：" + t);
            dualState = "error";
        }
    }

    private void stopCamera2Quiet() {
        latest2 = null;
        try { camera2.stop(); } catch (Exception ignored) { }
    }

    /**
     * APP 播放输出：解「APP 播放器当前那一首」的画面，播放/暂停/换曲/拖动全跟随 APP。
     * 帧同样进 latest/seq，/video、/snapshot 都不用改；声音由播放器自己出声并推 /api/audio。
     */
    private void startAppSource() {
        if (dvd != null) { dvd.stop(); dvd = null; }
        stopAppSource();
        Player pl0 = player();
        if (pl0 != null) pl0.setExternalPcm(null);   /* 声音走播放器自己的轨 */
        appVideo = new PlayerVideo(new PlayerVideo.Listener() {
            @Override public void onFrame(byte[] jpeg) {
                latest = jpeg;
                seq++;
                lastAppAt = System.currentTimeMillis();
            }
            @Override public void onFile(String name) { appName = name; }
            @Override public void onError(String why) { DiagLog.log("APP 播放输出：" + why); }
        });
        int rot = 0;      /* 视频文件本身方向是对的，别按键位再转 */
        DiagLog.log("启动 APP 播放输出：跟随播放器当前文件，质量 " + cfg.quality()
                + " 帧率上限 " + cfg.maxFps());
        appVideo.start(cfg.quality(), cfg.maxFps(), rot);
        lastAppAt = System.currentTimeMillis();
    }

    private void stopAppSource() {
        PlayerVideo v = appVideo;
        appVideo = null;
        appName = "";
        if (v != null) {
            try { v.stop(); } catch (Exception ignored) { }
        }
    }

    /** 场景合成：按当前场景里存的坐标，把几路画面叠成一张推进 latest */
    private void startSceneMixer() {
        stopSceneMixer();
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String scene = ps.curSceneName(col);
        int w = 1280, h = 720;
        try {
            int[] sz = Config.presetSize(cfg.preset());
            if (sz != null && sz[0] > 0 && sz[1] > 0) { w = sz[0]; h = sz[1]; }
        } catch (Throwable ignored) { }
        if (w > 1280 || h > 720) { w = 1280; h = 720; }
        final SceneMixer m = new SceneMixer(this, col, scene, w, h, cfg.quality(), cfg.maxFps(),
                new SceneMixer.Listener() {
                    @Override public void onFrame(byte[] jpeg) {
                        latest = jpeg;
                        seq++;
                        lastSceneAt = System.currentTimeMillis();
                    }
                    @Override public void onError(String why) { DiagLog.log("场景合成：" + why); }
                });
        mixer = m;
        String first = "cam";
        for (String one : ps.sourcesOf(col, scene)) {
            if (PlaylistStore.isMedia(one)) { first = one; break; }
        }
        soloDefault = first;
        if (pendingSolo != null && !pendingSolo.isEmpty()) {
            /* 用户在插件下拉里点名要看某一路，就以他选的为准 */
            soloDefault = pendingSolo;
            pendingSolo = null;
            DiagLog.log("场景合成启动，按用户选择只看：" + soloDefault);
        }
        m.start();
        DiagLog.log("场景合成启动：" + col + " / " + scene + " " + w + "x" + h);
    }

    private void stopSceneMixer() {
        SceneMixer m = mixer;
        mixer = null;
        lastSceneAt = 0;
        if (m != null) {
            try { m.stop(); } catch (Throwable t) { DiagLog.log("停止场景合成失败：" + t); }
        }
    }

    /** 视频文件来源：和摄像头互斥，帧同样进 latest/seq，/video 不用改 */
    private void startDvd() {
        stopAppSource();
        if (dvd == null) {
            dvd = new VideoSource(new VideoSource.Listener() {
                @Override public void onFrame(byte[] jpeg) {
                    latest = jpeg;
                    seq++;
                    lastDvdAt = System.currentTimeMillis();
                }
                @Override public void onFile(String name, int index, int total) {
                    dvdName = name;
                    DiagLog.log("DVD 当前文件 (" + (index + 1) + "/" + total + ")：" + name);
                }
                @Override public void onError(String why) { DiagLog.log("DVD：" + why); }
            }, new VideoSource.AudioSink() {
                @Override public void onAudio(Pcm pcm) {
                    Player pl = player();
                    if (pl != null) pl.setExternalPcm(pcm);
                }
            });
        }
        int rot = 0;
        try { rot = Integer.parseInt(cfg.rotation()); } catch (Exception ignored) { }
        DiagLog.log("启动 DVD 视频来源 目录 " + cfg.dvdDir() + " 质量 " + cfg.quality()
                + " 帧率上限 " + cfg.maxFps() + " 旋转 " + rot);
        dvd.start(cfg.dvdDir(), cfg.quality(), cfg.maxFps(), rot);
    }

    private synchronized void restartCamera(String why) {
        if (!running) return;
        long now = System.currentTimeMillis();
        if (now - lastRestartAt < 1500) return;   // 防抖
        lastRestartAt = now;
        DiagLog.log("重启采集： " + why);
        latest = null;
        // 不再先 camera.stop()：由 CameraCore.start 内部判断
        // 能热更就保持相机占用，必须重建才 close 并等 onClosed
        camera.requestRebuild();   // 看门狗/错误恢复必须真重建会话
        try { camera2.stop(); } catch (Exception ignored) { }
        latest2 = null;
        dualState = cfg.dual() ? "restarting" : "off";
        stopAppSource();
        startCamera();
    }

    private void startWatchdog() {
        watchRun = true;
        watchdog = new Thread(new Runnable() {
            @Override
            public void run() {
                while (watchRun) {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                        break;
                    }
                    if (!running || stopping) continue;
                    try {
                        Player pn = Player.peek();
                        boolean np = pn != null && pn.isPlayingNow();
                        if (np != lastPlayingNotif) {
                            lastPlayingNotif = np;
                            updateNotif();
                        }
                    } catch (Throwable ignored) {}
                    boolean nonCam = "dvd".equals(cfg.source()) || "app".equals(cfg.source())
                            || "scene".equals(cfg.source());
                    if (!nonCam && camera.isUserStopped()) continue;
                    long last;
                    if ("scene".equals(cfg.source())) {
                        /* 合成器只要在跑就有帧（黑底也算），没起步就先别判 */
                        if (lastSceneAt == 0) continue;
                        last = lastSceneAt;
                    } else if ("dvd".equals(cfg.source())) last = lastDvdAt;
                    else if ("app".equals(cfg.source())) {
                        /* 播放器没在播（暂停/空曲库）时 /video 本来就不该有新帧 */
                        Player pl = Player.peek();
                        if (pl == null || !pl.isPlayingNow()) continue;
                        PlayerVideo pv = appVideo;
                        /* 在播但文件没视频轨时不会有新帧，靠心跳别误判成卡死 */
                        last = Math.max(lastAppAt, pv == null ? 0 : pv.aliveAt());
                    } else last = camera.getLastFrameAt();
                    long idle = System.currentTimeMillis() - Math.max(last, startedAt);
                    if ("dvd".equals(cfg.source()) && lastDvdAt == 0) continue;
                    /* 第二路单独看门：双采集开着但 10 秒没有第二路新帧，只重开第二路 */
                    if (cfg.dual() && !"dvd".equals(cfg.source()) && !"app".equals(cfg.source())) {
                        long last2 = Math.max(lastDualAt, dualStartAt);
                        long idle2 = System.currentTimeMillis() - last2;
                        if (last2 > 0 && idle2 > 10000) {
                            DiagLog.log("第二路看门狗：" + (idle2 / 1000) + " 秒无帧，重开第二路");
                            try { camera2.stop(); } catch (Exception ignored) { }
                            latest2 = null;
                            dualState = "restarting";
                            startCamera2Later(1500);
                        }
                    }
                    if (idle > STALL_MS && consecutiveErrors == 0) {
                        DiagLog.log("看门狗：已 " + (idle / 1000) + " 秒无新帧，重开采集");
                        restartCamera("无帧超时");
                    }
                }
            }
        }, "watchdog");
        watchdog.start();
    }

    /** 给 HTTP /api/stop 用：回到主线程再收摊，避免在 IO 线程里动采集状态 */
    private volatile int gen = 0;

    public boolean requestStop() {
        if (!running) {
            stopSelf();
            return false;
        }
        final int g = gen;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                // 排队期间又被拉起过，这次停止请求就作废，否则会把刚起的服务再打死
                if (g != gen) return;
                stopEverything();
                stopSelf();
            }
        });
        return true;
    }

    private void stopEverything() {
        if (stopping) return;
        stopping = true;
        running = false;
        watchRun = false;
        try { camera.stop(); } catch (Exception ignored) {}
        try { camera2.stop(); } catch (Exception ignored) {}
        stopAppSource();
        stopSceneMixer();
        if (dvd != null) { try { dvd.stop(); } catch (Exception ignored) { } dvd = null; }
        latest2 = null;
        try { http.stop(); } catch (Exception ignored) {}
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) {}
        }
        latest = null;
        DiagLog.log("服务停止");
        stopForeground(true);
    }

    /**
     * 服务彻底停下时，把本应用发过的通知一次性收干净。
     *
     * stopForeground(true) 只撤掉前台那一条（NOTI_ID），权限失败提示(1002)、
     * 锁屏验证(1003)、授权请求(acl 频道)、Termux 操作确认(Notify 的 0x5101/0x5102/0x5103)
     * 都不会跟着走，会在通知栏留一片「残影」。所以停服务后统一 cancelAll。
     *
     * 只放在 onDestroy 里：reload 走的是 stopEverything→startEverything，服务不销毁，
     * 不会误清正在用的通知。
     */
    private void clearAllNotifications() {
        try {
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancelAll();
                DiagLog.log("服务停止：已清除全部通知");
            }
        } catch (Throwable t) {
            DiagLog.log("清除通知失败：" + t);
        }
    }

    /**
     * 从最近任务里划掉 APP = 用户眼里「关了」。
     *
     * 以前服务返回 START_STICKY，被划掉后系统会把它拉回来接着推流，通知也就一直在，
     * 看起来像「关不干净」。这里直接停彻底：断采集 → 撤保活层 → 清通知 → stopSelf，
     * 系统不会再拉起，通知栏也不会留残影。
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        DiagLog.log("任务被移出后台：停止服务并清除通知");
        if (overlay != null) overlay.stop();
        stopEverything();
        clearAllNotifications();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (memH != null) memH.removeCallbacksAndMessages(null);
        /* 保活层只允许在服务运行期存在，服务一停立刻撤掉，不留任何浮窗 */
        if (overlay != null) overlay.stop();
        stopEverything();
        clearAllNotifications();
        try { camera.shutdown(); } catch (Exception ignored) {}
        try { camera2.shutdown(); } catch (Exception ignored) {}
        try { FrameStore.cleanup(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------- HttpServer.Host ----------------

    @Override
    public byte[] latestFrame2() { return latest2; }

    @Override
    public long frameSeq2() { return seq2; }

    @Override
    public byte[] latestFrame() {
        if ("scene".equals(cfg.source()) && "single".equals(cfg.multiMode())) {
            byte[] one = sceneSourceFrame(soloDefault);
            if (one != null) return one;
            /* 这一路这会儿没帧：回落整场景/上一帧，画面看着像「切了没反应」。
               日志里说清楚是哪一路缺帧，别让人猜。5 秒一条，别刷屏。 */
            long now = System.currentTimeMillis();
            if (now - lastSoloMissAt > 5000) {
                lastSoloMissAt = now;
                DiagLog.log("单信号（" + soloDefault + "）暂时没有画面，先回落整场景输出");
            }
        }
        if (frozen) {
            byte[] f = frozenFrame;
            if (f != null) return f;
        }
        return latest;
    }

    @Override
    public long frameSeq() { return seq; }

    @Override
    public void noteSend(boolean second, int bytes, long ms) {
        CameraCore c = second ? camera2 : camera;
        if (c != null) c.noteSend(bytes, ms);
    }

    /** 当前实际在用画质（动态码率开着时跟着网络变），给设置页显示 */
    public int qualityNow(boolean second) {
        CameraCore c = second ? camera2 : camera;
        return c == null ? -1 : c.qualityNow();
    }

    @Override
    public Context context() { return this; }

    /** 账号库（HttpServer 与 APP 界面共用同一份） */
    public Users users() {
        if (users == null) users = new Users(this);
        return users;
    }

    /** 登录后把该账号的摄像头配置推到设备上（只在真的有差异时才重启采集） */
    public void applyUserProfile(String name) {
        try {
            org.json.JSONObject p = users().profile(name);
            if (p == null || p.length() == 0) {
                DiagLog.log("账号 " + name + " 还没有自己的摄像头配置，沿用当前");
                return;
            }
            DiagLog.log("应用账号 " + name + " 的摄像头配置：" + p.toString());
            String dual = p.has("dual") ? (p.optBoolean("dual", false) ? "1" : "0") : null;
            applyConfig(optStr(p, "cam"), optStr(p, "preset"), optStr(p, "quality"),
                    null, optStr(p, "mode"), optStr(p, "fps"), optStr(p, "rot"),
                    optStr(p, "source"), optStr(p, "dvddir"),
                    dual, optStr(p, "cam2"), optStr(p, "rot2"));
        } catch (Throwable t) {
            DiagLog.log("应用账号配置失败：" + t);
        }
    }

    /** 把设备当前生效的摄像头参数写回该账号的配置 */
    public void captureUserProfile(String name) {
        if (name == null) return;
        try {
            org.json.JSONObject p = new org.json.JSONObject();
            p.put("cam", cfg.cameraId());
            p.put("preset", cfg.preset());
            p.put("quality", cfg.quality());
            p.put("mode", cfg.mode());
            p.put("rot", cfg.rotation());
            p.put("fps", cfg.maxFps());
            p.put("source", cfg.source());
            p.put("dvddir", cfg.dvdDir());
            p.put("dual", cfg.dual());
            p.put("cam2", cfg.camera2Id());
            p.put("rot2", cfg.rotation2());
            users().saveProfile(name, p);
        } catch (Throwable t) {
            DiagLog.log("保存账号配置失败：" + t);
        }
    }

    private static String optStr(org.json.JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) return null;
        String v = String.valueOf(o.opt(k));
        return v.trim().length() == 0 ? null : v.trim();
    }

    private long fpsMarkAt = 0;
    private int fpsMarkCount = 0;
    private volatile int fpsValue = 0;

    private int computeFps() {
        long now = System.currentTimeMillis();
        int count = camera.getFrameCount();
        if (fpsMarkAt == 0) {
            fpsMarkAt = now;
            fpsMarkCount = count;
            return 0;
        }
        long dt = now - fpsMarkAt;
        if (dt >= 1000) {
            fpsValue = (int) ((count - fpsMarkCount) * 1000 / dt);
            fpsMarkAt = now;
            fpsMarkCount = count;
        }
        return fpsValue;
    }

    /** 网页点「浏览」→ 把系统文件夹选择器调到平板上 */
    public void pickFolder() {
        try {
            Intent it = new Intent(this, PickFolderActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
        } catch (Throwable t) {
            DiagLog.log("打开文件夹选择器失败：" + t);
        }
    }

    @Override
    public Player player() {
        if (player == null) player = Player.get(this);
        return player;
    }

    public String statusJson() {
        long up = (System.currentTimeMillis() - startedAt) / 1000;
        int w = camera.getWidth(), h = camera.getHeight();
        return "{"
                + "\"running\":" + running + ","
                + "\"name\":\"" + cfg.devName().replace("\\", "").replace("\"", "") + "\","
                + "\"pass\":" + cfg.hasPass() + ","
                + "\"remote\":\"" + cfg.remoteMode() + "\","
                + "\"camera\":" + cfg.cameraId() + ","
                + "\"preset\":\"" + cfg.preset() + "\","
                + "\"quality\":" + cfg.quality() + ","
                + "\"width\":" + w + ","
                + "\"height\":" + h + ","
                + "\"fps\":" + computeFps() + ","
                + "\"clients\":" + http.clientCount() + ","
                + "\"frames\":" + camera.getFrameCount() + ","
                + "\"uptime\":" + up + ","
                + "\"port\":" + cfg.port() + ","
                + "\"ip\":\"" + HttpServer.localIp() + "\","
                + "\"jpegBytes\":" + (latest == null ? 0 : latest.length) + ","
                + "\"mode\":\"" + cfg.mode() + "\","
                + "\"maxfps\":" + cfg.maxFps() + ","
                + "\"rotation\":\"" + cfg.rotation() + "\","
                + "\"appliedRotation\":" + camera.getRotation() + ","
                + "\"zoom\":" + camera.getZoom() + ","
                + "\"zoomMax\":" + camera.getMaxZoom() + ","
                + "\"frozen\":" + frozen + ","
                + "\"recording\":" + recording + ","
                + "\"holding\":" + camera.isHolding() + ","
                + "\"dual\":" + cfg.dual() + ","
                + "\"dualState\":\"" + dualState + "\","
                + "\"dualFrames\":" + (camera2 == null ? 0 : camera2.getFrameCount()) + ","
                + "\"dualWidth\":" + (camera2 == null ? 0 : camera2.getWidth()) + ","
                + "\"dualHeight\":" + (camera2 == null ? 0 : camera2.getHeight()) + ","
                + "\"dualBytes\":" + (latest2 == null ? 0 : latest2.length) + ","
                + "\"source\":\"" + cfg.source() + "\","
                + "\"dvddir\":\"" + cfg.dvdDir().replace("\\", "").replace("\"", "") + "\","
                + "\"dvdfile\":\"" + dvdName.replace("\"", "") + "\","
                + "\"presets\":[\"480p\",\"720p\",\"1080p\",\"max\"]"
                + "}";
    }

    @Override
    public String camerasJson() {
        String base = CameraDevices.json(this);
        /* 正在播放的那几路视频源，直接当成"设备"追加到下拉里：
           插件和网页在设备列表里就能看到它们，选哪一路就只看哪一路 */
        try {
            java.util.ArrayList<String> live = new java.util.ArrayList<String>();
            SceneMixer mx = mixer;
            /* 第一档：场景合成器里排着的每一路，不看此刻有没有帧 */
            if (mx != null) {
                for (String one : mx.srcInsts()) {
                    if (one != null && one.length() > 0 && !live.contains(one)) live.add(one);
                }
            }
            /* 第二档：合成器还没跑（当前输出是摄像头/APP/DVD），就从「所有列表、
               所有场景」里找排过的源——原来只读 currentName() 的当前场景，
               列表名或场景一对不上，下拉里就只剩前后摄，用户就切不到视频那一路 */
            if (live.isEmpty()) {
                try {
                    java.util.List<String> all = PlaylistStore.get(this).allMediaInsts();
                    if (all != null) for (String one : all) if (!live.contains(one)) live.add(one);
                } catch (Throwable ignored) { }
            }
            /* 第三档：正在出帧的（含摄像头这一路）补在后面 */
            if (mx != null) {
                for (String one : mx.liveInsts(4000)) if (!live.contains(one)) live.add(one);
            }
            if (live.isEmpty()) {
                if (latest == null) return base;      /* 一路都没有，就别列 */
                live.add("cam");                      /* 单路输出：当前这一路就是"摄像头/当前画面" */
            }
            org.json.JSONArray all = new org.json.JSONArray(base);
            for (String inst : live) {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("id", "src:" + inst);
                o.put("src", inst);
                o.put("facing", "live");
                o.put("label", "视频源 · " + liveLabel(inst, mx != null));
                all.put(o);
            }
            return all.toString();
        } catch (Throwable t) {
            DiagLog.log("视频源列表拼装失败：" + t);
            return base;
        }
    }

    /** 设备下拉里那一路叫什么 */
    private String liveLabel(String inst, boolean sceneMix) {
        if (!"cam".equals(inst)) return PlaylistStore.instLabel(inst, "播放器");
        if (sceneMix) return "摄像头";
        String src = cfg.source();
        if ("dvd".equals(src)) return "DVD 画面";
        if ("app".equals(src)) return "APP 播放画面";
        return "摄像头";
    }

    /* ---------------- 当前曲目（给 OBS 元数据页） ---------------- */

    private volatile SongTag nowTagCache;
    private volatile String nowTagPath = "";

    /** 当前这首的标签；换歌了才重读。HTTP 线程调用，不在主线程 */
    private SongTag nowTag() {
        Player pl = player();
        String path = pl == null ? null : pl.nowPath();
        if (path == null) path = "";
        if (path.length() == 0) {
            nowTagPath = "";
            nowTagCache = null;
            return null;
        }
        if (!path.equals(nowTagPath)) {
            nowTagPath = path;
            SongTag t;
            try {
                t = SongTag.read(new java.io.File(path));
            } catch (Throwable th) {
                t = new SongTag();
            }
            nowTagCache = t;
        }
        return nowTagCache;
    }

    @Override
    public String nowJson() {
        Player pl = player();
        SongTag t = nowTag();
        String name = pl == null ? "" : pl.nowName();
        boolean playing = pl != null && pl.isPlayingNow();
        long pos = 0, dur = 0;
        try {
            if (pl != null) { pos = pl.posMs(); dur = pl.durMs(); }
        } catch (Throwable ignored) { }
        boolean cover = t != null && t.hasCover();
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"playing\":").append(playing)
          .append(",\"file\":\"").append(NpJson.esc(name)).append('"')
          .append(",\"title\":\"").append(NpJson.esc(t == null ? "" : t.title)).append('"')
          .append(",\"artist\":\"").append(NpJson.esc(t == null ? "" : t.artist)).append('"')
          .append(",\"album\":\"").append(NpJson.esc(t == null ? "" : t.album)).append('"')
          .append(",\"hasCover\":").append(cover)
          /* 换歌或换图时版本号变，网页那边的 <img> 才会重新拉，不会一直用旧的 */
          .append(",\"coverVer\":\"").append(NpJson.ver(nowTagPath, t)).append('"')
          .append(",\"pos\":").append(pos)
          .append(",\"dur\":").append(dur)
          .append('}');
        return sb.toString();
    }

    @Override
    public byte[] nowCover() {
        SongTag t = nowTag();
        return (t == null || !t.hasCover()) ? null : t.cover;
    }

    /* 同一帧被好几个客户端拉时只叠一次：按帧对象 + 歌曲版本做键 */
    private byte[] npIn;
    private byte[] npOut;
    private String npKey = "";

    /** 歌曲信息烧进画面：没在放歌、或用户关了开关，就原样返回，不花一丁点 CPU */
    @Override
    public synchronized byte[] npFrame(byte[] frame) {
        if (frame == null || frame.length == 0) return frame;
        Config c = cfg;
        if (c == null || !c.npOnVideo()) return frame;
        Player pl = player();
        if (pl == null || !pl.isPlayingNow()) return frame;
        SongTag t = nowTag();

        String title = t != null ? t.title : null;
        if (title == null || title.trim().length() == 0) title = pl.nowName();
        if (title == null) title = "";

        String sub = "";
        if (t != null) {
            String a = t.artist == null ? "" : t.artist.trim();
            String b = t.album == null ? "" : t.album.trim();
            if (a.length() > 0) sub = b.length() > 0 ? a + " · " + b : a;
            else if (b.length() > 0) sub = b;
        }

        byte[] cov = (t != null && t.hasCover()) ? t.cover : null;
        String ver = NpJson.ver(nowTagPath, t);
        String key = System.identityHashCode(frame) + ":" + frame.length + ":" + ver
                + ":" + title + ":" + sub + ":" + c.npQuality();
        if (npIn == frame && key.equals(npKey) && npOut != null) return npOut;
        byte[] out = NpOverlay.draw(frame, title, sub, cov, ver, c.npQuality());
        npIn = frame;
        npOut = out;
        npKey = key;
        return out;
    }

    /** 单信号：某一路源的原始帧（cam 或媒体实例名）。
     *  这一路还没出帧时给当前合成帧兜底 —— 注意直接读字段，不能回头调 latestFrame()，
     *  否则单信号模式下会自己调自己。 */
    public byte[] sceneSourceFrame(String inst) {
        SceneMixer mx = mixer;
        if (mx != null) {
            byte[] f = mx.sourceFrame(inst);
            if (f != null) return f;
        }
        return latest;
    }

    private void setFreeze(boolean on) {
        if (on) {
            frozenFrame = latest;
            frozen = true;
            DiagLog.log("画面已冻结（保持当前帧）");
        } else {
            frozen = false;
            frozenFrame = null;
            DiagLog.log("画面已解冻");
        }
    }

    private String saveShot() throws Exception {
        byte[] f = latestFrame();
        if (f == null) return "no frame yet";
        String dir = "/sdcard/CamStream/shot";
        new java.io.File(dir).mkdirs();
        String path = dir + "/CamStream-" + stamp() + ".jpg";
        java.io.FileOutputStream o = new java.io.FileOutputStream(path);
        try { o.write(f); } finally { o.close(); }
        DiagLog.log("拍照 " + path + " (" + f.length + " 字节)");
        return path;
    }

    private static String stamp() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US);
        return f.format(new java.util.Date());
    }

    private synchronized String startRecord() {
        if (recording) return recordPath;
        if (latest == null) return "no frame yet";
        int w = camera.getWidth(), h = camera.getHeight();
        int rot = camera.getRotation();
        int vw = (rot % 180 == 0) ? w : h;
        int vh = (rot % 180 == 0) ? h : w;
        vw = vw / 2 * 2;
        vh = vh / 2 * 2;
        String dir = "/sdcard/CamStream/rec";
        new java.io.File(dir).mkdirs();
        final String path = dir + "/CamStream-" + stamp() + ".mp4";
        android.media.MediaRecorder mr = new android.media.MediaRecorder();
        try {
            mr.setVideoSource(android.media.MediaRecorder.VideoSource.SURFACE);
            mr.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4);
            mr.setOutputFile(path);
            mr.setVideoSize(vw, vh);
            mr.setVideoFrameRate(Math.max(5, Math.min(30, cfg.maxFps())));
            mr.setVideoEncodingBitRate(Math.min(20000000, Math.max(2000000, vw * vh * 3)));
            mr.setVideoEncoder(android.media.MediaRecorder.VideoEncoder.H264);
            mr.prepare();
            mr.start();
            recorder = mr;
            recordPath = path;
            recordStart = System.currentTimeMillis();
            recording = true;
            camera.setRecordSurface(mr.getSurface());
            DiagLog.log("开始录像 " + path + " " + vw + "x" + vh);
            return path;
        } catch (Throwable t) {
            try { mr.reset(); mr.release(); } catch (Throwable ignored) {}
            recorder = null;
            recording = false;
            DiagLog.log("录像启动失败：" + t);
            return "error: " + t;
        }
    }

    private synchronized String stopRecord() {
        if (!recording) return "not recording";
        String path = recordPath;
        long ms = System.currentTimeMillis() - recordStart;
        try {
            recorder.stop();
        } catch (Throwable t) {
            DiagLog.log("录像收尾异常：" + t);
            path = path + "|error=" + t;
        }
        try { recorder.reset(); recorder.release(); } catch (Throwable ignored) {}
        recorder = null;
        recording = false;
        camera.setRecordSurface(null);
        DiagLog.log("停止录像 " + path + " 时长 " + (ms / 1000) + "s");
        return path;
    }

    @Override
    public String control(String op, String arg) {
        try {
            if ("freeze".equals(op)) {
                setFreeze(true);
                return "{\"frozen\":true}";
            }
            if ("unfreeze".equals(op)) {
                setFreeze(false);
                return "{\"frozen\":false}";
            }
            if ("zoom".equals(op)) {
                float z = Float.parseFloat(arg);
                camera.setZoom(z);
                return "{\"zoom\":" + camera.getZoom() + ",\"max\":" + camera.getMaxZoom() + "}";
            }
            if ("zoomin".equals(op) || "zoomout".equals(op)) {
                float step = 0.5f;
                try { if (arg != null && arg.trim().length() > 0) step = Math.abs(Float.parseFloat(arg.trim())); } catch (Throwable ignored) {}
                float z = camera.getZoom() + ("zoomin".equals(op) ? step : -step);
                camera.setZoom(z);
                return "{\"zoom\":" + camera.getZoom() + ",\"max\":" + camera.getMaxZoom() + "}";
            }
            if ("shot".equals(op)) return "{\"file\":\"" + saveShot() + "\"}";
            if ("record_start".equals(op)) return "{\"path\":\"" + startRecord() + "\",\"recording\":" + recording + "}";
            if ("record_stop".equals(op)) return "{\"path\":\"" + stopRecord() + "\",\"recording\":" + recording + "}";
            if ("state".equals(op)) {
                return "{\"frozen\":" + frozen + ",\"zoom\":" + camera.getZoom()
                        + ",\"max\":" + camera.getMaxZoom() + ",\"recording\":" + recording
                        + ",\"file\":\"" + (recordPath == null ? "" : recordPath) + "\"}";
            }
            return "{\"error\":\"unknown op\"}";
        } catch (Throwable t) {
            DiagLog.log("控制命令失败 " + op + "：" + t);
            return "{\"error\":\"" + t.toString().replace("\"", "'") + "\"}";
        }
    }

    @Override
    public String logTail(int maxChars) {
        return "日志文件：" + DiagLog.path() + "\n\n" + DiagLog.tail(maxChars);
    }

    @Override
    public String deviceName() {
        return cfg.devName();
    }

    /** 改设备名：空 = 回到默认 */
    @Override
    public String setDeviceName(String n) {
        if (n == null || n.trim().length() == 0) cfg.setDevName("");
        else {
            String v = n.trim();
            if (v.length() > 48) v = v.substring(0, 48);
            cfg.setDevName(v);
        }
        DiagLog.log("设备名称已改为：" + cfg.devName());
        return "{\"ok\":true,\"name\":\"" + cfg.devName().replace("\"", "") + "\"}";
    }

    /** 控制台登录密码：网页进门用，和配置口令是两把钥匙 */
    @Override
    public boolean hasConsolePass() {
        return cfg.hasConsolePass();
    }

    @Override
    public boolean checkConsolePass(String given) {
        return cfg.checkConsolePass(given);
    }

    @Override
    public String setConsolePass(String pass, boolean clear) {
        if (clear || pass == null || pass.length() == 0) {
            cfg.setConsoleHash("");
            DiagLog.log("控制台登录密码已清除");
            return "{\"ok\":true,\"pass\":false}";
        }
        cfg.setConsoleHash(SigCheck.sha256Hex(Config.PREFIX_HASH + pass));
        DiagLog.log("控制台登录密码已设置（长度 " + pass.length() + "）");
        return "{\"ok\":true,\"pass\":true}";
    }

    /** 配置口令：没设时一律通过；设了则比哈希 */
    public boolean checkCamPass(String given) {
        return cfg.checkPass(given);
    }

    /** new 为空或 clear=true 即清除口令 */
    public String setCamPass(String pass, boolean clear) {
        if (clear || pass == null || pass.length() == 0) {
            cfg.setPassHash("");
            DiagLog.log("配置口令已清除");
            return "{\"ok\":true,\"pass\":false}";
        }
        cfg.setPassHash(SigCheck.sha256Hex(Config.PREFIX_HASH + pass));
        DiagLog.log("配置口令已设置（长度 " + pass.length() + "）");
        return "{\"ok\":true,\"pass\":true}";
    }

    /** 保存当前配置到私有目录快照 */
    public String saveConfig() {
        String f = Saved.save(cfg);
        if (f == null) return "{\"ok\":false,\"error\":\"save failed\"}";
        DiagLog.log("配置已保存：" + f);
        return "{\"ok\":true,\"file\":\"" + f + "\"}";
    }

    /** 重启：先按保存的快照恢复，再重建采集与服务 */
    public String reloadService() {
        boolean applied = Saved.load(cfg);
        DiagLog.log("reload：快照" + (applied ? "已应用" : "不存在，按当前配置重启"));
        final CameraServerService self = this;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(600);
                    self.stopEverything();
                    Thread.sleep(400);
                    self.startEverything();
                    DiagLog.log("reload 完成");
                } catch (Throwable t) {
                    DiagLog.log("reload 失败: " + t);
                }
            }
        }, "camstream-reload").start();
        return "{\"ok\":true,\"reloading\":true}";
    }

    public String remoteMode() { return cfg.remoteMode(); }

    public String setRemoteMode(String m) {
        if (!("https".equals(m) || "ssh".equals(m) || "off".equals(m))) m = "off";
        cfg.setRemoteMode(m);
        DiagLog.log("远程配置模式：" + m);
        return "{\"ok\":true,\"mode\":\"" + m + "\"}";
    }

    public String applyConfig(String cam, String preset, String quality, String port,
                              String mode, String fps, String rot) {
        return applyConfig(cam, preset, quality, port, mode, fps, rot, null, null, null, null, null);
    }

    public String applyConfig(String cam, String preset, String quality, String port,
                              String mode, String fps, String rot, String source, String dvddir) {
        return applyConfig(cam, preset, quality, port, mode, fps, rot, source, dvddir, null, null, null);
    }

    public String applyConfig(String cam, String preset, String quality, String port,
                              String mode, String fps, String rot,
                              final String source, final String dvdDir,
                              String dual, String cam2, String rot2) {
        DiagLog.log("改配置 cam=" + cam + " preset=" + preset + " quality=" + quality
                + " port=" + port + " mode=" + mode + " fps=" + fps + " rot=" + rot
                + " source=" + source + " dvddir=" + dvdDir
                + " dual=" + dual + " cam2=" + cam2 + " rot2=" + rot2);
        boolean needRestartCam = false;
        boolean needRestartHttp = false;

        if (dual != null && !dual.isEmpty()) {
            boolean on = "1".equals(dual) || "true".equals(dual) || "on".equals(dual);
            if (on != cfg.dual()) {
                cfg.setDual(on);
                needRestartCam = true;
                DiagLog.log("双采集：" + (on ? "开启" : "关闭"));
            }
        }
        if (cam2 != null && !cam2.isEmpty()) {
            int v2;
            try { v2 = Integer.parseInt(cam2.trim()); } catch (Exception e) { v2 = -2; }
            if (v2 >= -1 && v2 != cfg.camera2Id()) {
                cfg.setCamera2Id(v2);
                needRestartCam = true;
            }
        }
        if (rot2 != null && !rot2.isEmpty() && !rot2.equals(cfg.rotation2())) {
            cfg.setRotation2(rot2);
            needRestartCam = true;
        }
        if (source != null && !source.isEmpty() && !source.equals(cfg.source())) {
            cfg.setSource(source);
            needRestartCam = true;
        }
        if (dvdDir != null && !dvdDir.isEmpty() && !dvdDir.equals(cfg.dvdDir())) {
            cfg.setDvdDir(dvdDir);
            needRestartCam = true;
        }
        if (cam != null && !cam.isEmpty()
                && ("app".equals(cam.trim()) || "dvd".equals(cam.trim())
                    || "scene".equals(cam.trim()))) {
            /* 下拉里选的是「APP 播放输出 / DVD 文件夹 / 场景合成」这类伪设备：当视频源处理 */
            String s2 = cam.trim();
            if (!s2.equals(cfg.source())) {
                cfg.setSource(s2);
                needRestartCam = true;
                DiagLog.log("视频源切到 " + ("app".equals(s2) ? "APP 播放输出"
                        : ("dvd".equals(s2) ? "DVD 文件夹" : "场景合成（多路视频）")));
            }
            if ("scene".equals(s2) && !"scene".equals(cfg.multiMode())) {
                /* 选整场景时要把「单信号」拉开，否则还卡在上一次选的那一路 */
                cfg.setMultiMode("scene");
                DiagLog.log("多视频源输出回到「场景」，输出整场景合成");
            }
        } else if (cam != null && cam.trim().startsWith("src:")) {
            /* 下拉里选的是场景里的某一路信号：这就是"选择播放画面"——把观看切到这一路。
               以前这里只打了行日志、没写 soloDefault，选了等于没选。 */
            String inst = cam.trim().substring(4).trim();
            if (!inst.isEmpty()) {
                soloDefault = inst;
                pendingSolo = inst;
                DiagLog.log("观看切到这一路：" + inst);
                if (!"single".equals(cfg.multiMode())) {
                    cfg.setMultiMode("single");
                    DiagLog.log("多视频源输出自动切到「单信号」，否则整场景合成会盖住这一路");
                }
                if (!"scene".equals(cfg.source()) || mixer == null) {
                    /* 想让某一轨单独出画面，必须先把场景合成器拉起来；
                       pendingSolo 保证重启后仍是你点的那一路，而不是场景第一路。
                       mixer 为 null 时哪怕 source 已经是 scene（起播失败、被系统
                       回收过一次）也要再拉一次，否则这一次选择等于白选。 */
                    cfg.setSource("scene");
                    needRestartCam = true;
                    DiagLog.log("视频源切到场景合成，只为出这一路：" + inst
                            + (mixer == null ? "（合成器没在跑，这次一并拉起）" : ""));
                }
            }
        } else if (cam != null && !cam.isEmpty()) {
            /* 选的是具体相机 id：不管当前是 app / dvd / scene 哪种伪源，都要把输出源拉回摄像头。
               原先这里要求 source 不是 dvd/app 才处理，结果一旦切到「APP 播放输出（DVD）」，
               再在下拉里选后置摄像头会被整段吞掉，界面永久黑屏且日志不留痕。 */
            int v;
            try { v = Integer.parseInt(cam.trim()); } catch (Exception e) { v = -1; }
            if (v < 0) {
                DiagLog.log("cam 参数不合法，忽略：" + cam);
            } else {
                String prev = cfg.source();
                if (!"cam".equals(prev)) {
                    cfg.setSource("cam");
                    needRestartCam = true;
                    DiagLog.log("视频源从 " + prev + " 拉回摄像头（选中 camera " + v + "）");
                }
                if (v != cfg.cameraId()) {
                    cfg.setCameraId(v);
                    needRestartCam = true;
                }
            }
        }
        if (preset != null && !preset.isEmpty() && !preset.equals(cfg.preset())) {
            cfg.setPreset(preset);
            needRestartCam = true;
        }
        if (quality != null && !quality.isEmpty()) {
            int q = Integer.parseInt(quality.trim());
            if (q >= 30 && q <= 100 && q != cfg.quality()) {
                cfg.setQuality(q);
                needRestartCam = true;
            }
        }
        if (mode != null && !mode.isEmpty() && !mode.equals(cfg.mode())) {
            cfg.setMode(mode);
            needRestartCam = true;
        }
        if (fps != null && !fps.isEmpty()) {
            int f = Integer.parseInt(fps.trim());
            if (f >= 1 && f <= 60 && f != cfg.maxFps()) {
                cfg.setMaxFps(f);
                needRestartCam = true;
            }
        }
        if (rot != null && !rot.isEmpty() && !rot.equals(cfg.rotation())) {
            cfg.setRotation(rot);
            needRestartCam = true;
        }
        if (port != null && !port.isEmpty()) {
            int p = Integer.parseInt(port.trim());
            if (p > 0 && p < 65536 && p != cfg.port()) {
                cfg.setPort(p);
                needRestartHttp = true;
            }
        }

        if (needRestartCam) {
            // 交给采集模块：质量/帧率/方向是热更，相机不动；换设备才重建
            startCamera();
        }
        if (needRestartHttp) {
            http.stop();
            http.start(cfg.port());
            DiagLog.log("HTTP 服务改端口 → " + cfg.port());
        }

        return "{\"ok\":true,\"camera\":" + cfg.cameraId()
                + ",\"preset\":\"" + cfg.preset() + "\",\"quality\":" + cfg.quality()
                + ",\"port\":" + cfg.port()
                + ",\"source\":\"" + cfg.source() + "\"" + "}";
    }

    // ---------------- 系统锁屏验证（重置口令） ----------------

    public String guardRequest() {
        GuardState.request();
        try {
            Intent it = new Intent(this, GuardActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(it);
            DiagLog.log("已拉起系统锁屏验证界面");
            new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!GuardState.shownWithin(5000)) {
                        DiagLog.log("系统锁屏界面没有出现（后台启动被限制），改发通知");
                        notifyGuard();
                    }
                }
            }, 2000);
            return "{\"state\":\"pending\",\"launch\":\"activity\"}";
        } catch (Exception e) {
            DiagLog.log("拉起系统锁屏失败（" + e + "），改发通知");
            notifyGuard();
            return "{\"state\":\"pending\",\"launch\":\"notification\"}";
        }
    }

    public String guardState() {
        return GuardState.stateJson();
    }

    public boolean guardConsume(String token) {
        return GuardState.consume(token);
    }

    private void notifyGuard() {
        try {
            createChannel();
            Intent it = new Intent(this, GuardActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0)
                    | PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_ONE_SHOT;
            PendingIntent pi = PendingIntent.getActivity(this, 9001, it, flags);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL);
            else b = new Notification.Builder(this);
            b.setContentTitle("需要系统锁屏验证")
                    .setContentText("点这条通知完成验证，随后即可重置配置口令")
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(1003, b.build());
        } catch (Exception e) {
            DiagLog.log("锁屏验证通知发送失败：" + e);
        }
    }

    // ---------------- 通知 ----------------

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL, "摄像头服务", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    /** 正在放音乐时，把展开态换成多轨面板（每路一行，右边单独静音） */
    private void applyTrackLayout(Notification.Builder b) {
        try {
            Player pl = Player.peek();
            if (pl == null || !pl.isPlayingNow()) return;
            int[] srcs = collectTracks();
            if (srcs.length == 0) return;
            AudioBus bus = AudioBus.get();
            RemoteViews rv = new RemoteViews(getPackageName(), R.layout.notif_tracks);
            rv.setTextViewText(R.id.tracks_head, "多轨播放 · 每路单独静音");
            int[] rowIds = { R.id.row0, R.id.row1, R.id.row2 };
            int[] nameIds = { R.id.name0, R.id.name1, R.id.name2 };
            int[] btnIds = { R.id.btn0, R.id.btn1, R.id.btn2 };
            for (int i = 0; i < rowIds.length; i++) {
                if (i >= srcs.length) {
                    rv.setViewVisibility(rowIds[i], View.GONE);
                    continue;
                }
                final int src = srcs[i];
                rv.setViewVisibility(rowIds[i], View.VISIBLE);
                rv.setTextViewText(nameIds[i], AudioBus.nameOf(src));
                rv.setTextViewText(btnIds[i], bus.isMuted(src) ? "开声" : "静音");
                Intent mi = new Intent(this, CameraServerService.class);
                mi.setAction("mute");
                mi.putExtra("src", src);
                int f = Build.VERSION.SDK_INT >= 23
                        ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                        : PendingIntent.FLAG_UPDATE_CURRENT;
                rv.setOnClickPendingIntent(btnIds[i],
                        PendingIntent.getService(this, 200 + src, mi, f));
            }
            b.setCustomBigContentView(rv);
        } catch (Throwable t) {
            DiagLog.log("多轨通知构建失败（退回普通通知）：" + t);
        }
    }

    /** 该列哪几路：麦克风（开着才列）+ 播放器 + 被起过名字的媒体源，最多 3 行 */
    private int[] collectTracks() {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<Integer>();
        try {
            if (cfg.micOn()) out.add(Integer.valueOf(AudioBus.MIC));
            out.add(Integer.valueOf(AudioBus.PLAYER));
            for (int s = 2; s < AudioBus.SRC_COUNT && out.size() < 3; s++) {
                String n = AudioBus.nameOf(s);
                /* nameOf 对没起名的源给的是「播放器 N」，起过名的才是自己的名字 */
                if (n != null && n.length() > 0 && !n.equals("播放器 " + s)) out.add(Integer.valueOf(s));
            }
        } catch (Throwable ignored) {}
        int[] a = new int[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i).intValue();
        return a;
    }

    /** 重画常驻通知（播放态变化、静音切换后都要走这里） */
    private void updateNotif() {
        if (!running) return;
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            nm.notify(NOTI_ID, buildNotification(
                    "已启动 · https://" + HttpServer.localIp() + ":" + cfg.port()));
        } catch (Throwable t) {
            DiagLog.log("刷新通知失败：" + t);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        int flags = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle("CamStream")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true)
                .setContentIntent(pi);
        if (Build.VERSION.SDK_INT >= 21) {
            b.setPriority(Notification.PRIORITY_LOW);
        }
        applyTrackLayout(b);
        /* 通知里直接停服务：不用回 APP、不用开终端敲 camctl stop */
        Intent stopI = new Intent(this, CameraServerService.class);
        stopI.setAction("stop");
        PendingIntent stopPi = PendingIntent.getService(this, 9102, stopI,
                flags | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action act = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "停止服务", stopPi).build();
        b.addAction(act);
        return b.build();
    }

    public static boolean hasCameraPermission(Context ctx) {
        return ctx.checkSelfPermission(android.Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }
}