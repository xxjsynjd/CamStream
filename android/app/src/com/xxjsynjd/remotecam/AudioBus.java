package com.xxjsynjd.remotecam;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

/**
 * 音频总线：两路音源（麦克风 / 播放器）各自的「输出」「监听」「增益」「静音」「同步偏移」，
 * 外加照 OBS VolumeMeter 那套弹道算出来的电平。
 *
 * 输出：这一路要不要送去 OBS（/api/mic 与 /api/audio 两条流）。
 * 监听：这一路要不要在手机扬声器上出声（AudioTrack 实时混音）。
 *
 * 电平用的常量与算法全部照 OBS frontend/components/VolumeMeter.cpp：
 *   范围 -60…0 dBFS，-20 dB 转黄，-9 dB 转红，≥0 dB 整条爆表红 1 秒；
 *   峰值 attack 立即、decay 11.76 dB/s（20 dB / 1.7 s）、保持 20 s；
 *   有效电平（RMS）300 ms 积分到 99%；输入峰值指示保持 1 s。
 */
public final class AudioBus {

    public static final int MIC = 0;
    public static final int PLAYER = 1;
    /** 通道数：0 麦克风，1 主播放器，2 起是同一个场景里再添加的播放器实例 */
    public static final int SRC_COUNT = 8;

    public static final int RATE = 48000;
    public static final int CH = 2;

    /* ---- OBS 常量，一个数都不改 ---- */
    public static final float MIN_DB = -60f;
    public static final float WARN_DB = -20f;
    public static final float ERR_DB = -9f;
    public static final float CLIP_DB = 0f;
    static final float PEAK_DECAY_DB_PER_SEC = 11.76f;
    static final long PEAK_HOLD_MS = 20000L;
    static final long INPUT_PEAK_HOLD_MS = 1000L;
    static final long CLIP_FLASH_MS = 1000L;
    static final float MAG_INTEGRATE_SEC = 0.30f;

    public static final float GAIN_MIN_DB = -60f;
    public static final float GAIN_MAX_DB = 6f;

    private static final String PREF = "camstream.audio";

    private static AudioBus inst;

    public static synchronized AudioBus get() {
        if (inst == null) inst = new AudioBus();
        return inst;
    }

    /** 主界面起来时挂一下 Context（读/存偏好），没挂也能跑，只是不落盘 */
    public static void init(Context ctx) {
        get().attach(ctx);
    }

    /* ---------------- 状态 ---------------- */

    private final boolean[] outOn = new boolean[SRC_COUNT];
    private final boolean[] monOn = new boolean[SRC_COUNT];
    private final boolean[] muted = new boolean[SRC_COUNT];
    private final float[] gainDb = new float[SRC_COUNT];
    /* 混音器轨道状态：隐藏（不占位置）/ 锁定音量（推子和面板都不许改） */
    private final boolean[] hid = new boolean[SRC_COUNT];
    private final boolean[] lock = new boolean[SRC_COUNT];
    private final int[] syncMs = new int[SRC_COUNT];
    /** 每路的显示名：麦克风 / 播放器 / 播放器 2 …（OBS 混音器就是这么标） */
    private final String[] names = new String[SRC_COUNT];

    private SharedPreferences prefs;
    private Context appCtx;

    /* 弹道：每个声源两个声道，共 SRC_COUNT*2 条 */
    private final float[] curPeakDb = new float[SRC_COUNT * 2];
    private final float[] curMagDb = new float[SRC_COUNT * 2];
    private final float[] dispPeakDb = new float[SRC_COUNT * 2];
    private final float[] dispHoldDb = new float[SRC_COUNT * 2];
    private final float[] dispMagDb = new float[SRC_COUNT * 2];
    private final float[] dispInputHoldDb = new float[SRC_COUNT * 2];
    private final long[] holdAt = new long[SRC_COUNT * 2];
    private final long[] inputHoldAt = new long[SRC_COUNT * 2];
    private final long[] calcAt = new long[SRC_COUNT * 2];
    private final long[] clipAt = new long[SRC_COUNT];

    private final Object lk = new Object();

    private AudioBus() {
        for (int i = 0; i < curPeakDb.length; i++) {
            curPeakDb[i] = dispPeakDb[i] = dispHoldDb[i] = MIN_DB;
            curMagDb[i] = dispMagDb[i] = dispInputHoldDb[i] = MIN_DB;
        }
        for (int i = 0; i < SRC_COUNT; i++) {
            clipAt[i] = -100000L;
            outOn[i] = true;
        }
    }

    private void attach(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        if (prefs != null) return;
        try {
            prefs = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
            for (int s = 0; s < SRC_COUNT; s++) {
                outOn[s] = prefs.getBoolean("out" + s, true);
                muted[s] = prefs.getBoolean("mute" + s, false);
                gainDb[s] = prefs.getFloat("gain" + s, 0f);
                hid[s] = prefs.getBoolean("hide" + s, false);
                lock[s] = prefs.getBoolean("lock" + s, false);
                syncMs[s] = prefs.getInt("sync" + s, 0);
                meterVertical = prefs.getBoolean("meterVertical", true);
                /* 轨道级监听开关跟 OBS 一样持久化：OBS 退出时会把这个源
                   「监听 / 监听并输出 / 关闭」写进场景集合，下次打开还是那个样子。
                   以前这里硬写成 false，「上次忘了关就啸叫」的顾虑换来的结果是
                   用户每次都得重新点一遍每一条轨的监听 —— 现在照存照读。
                   设备选「已禁用」时 setMonitor 那条路径本来就不起混音，不会漏音。 */
                monOn[s] = prefs.getBoolean("mon" + s, false);
                if (monOn[s]) monRestore = true;
            }
            if (monRestore) {
                /* 恢复出来的监听要在这一轮 attach 之后自己起来：
                   AudioTrack 与混音线程都在 startMonitor 里，这里直接补一次 */
                startMonitor();
                DiagLog.log("监听：按上次保存的轨道状态恢复（"
                        + monitorCount() + " 路开着）");
            }
        } catch (Throwable t) {
            DiagLog.log("音频总线：读偏好失败 " + t);
        }
    }

    /** 恢复出来的监听（attach 里读回来的） */
    private boolean monRestore;

    /** 有几路开着监听（日志与恢复用） */
    public int monitorCount() {
        int n = 0;
        for (int i = 0; i < SRC_COUNT; i++) if (monOn[i]) n++;
        return n;
    }

    /** 这一路有没有被用户显式点过监听开关（新加出来的实例靠它决定「默认开」还是「照上次」） */
    public boolean hasSavedMonitor(int src) {
        return prefs != null && prefs.getBoolean("monSet" + src, false);
    }

    private void save(int src) {
        if (prefs == null) return;
        try {
            prefs.edit()
                    .putBoolean("out" + src, outOn[src])
                    .putBoolean("mon" + src, monOn[src])
                    .putBoolean("mute" + src, muted[src])
                    .putFloat("gain" + src, gainDb[src])
                    .putBoolean("hide" + src, hid[src])
                    .putBoolean("lock" + src, lock[src])
                    .putInt("sync" + src, syncMs[src])
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把每条轨的全部开关一次性落盘（OBS 退出时也会整份存一遍）。
     * 单条改动走 save(src) 的 apply 异步写，这里在界面销毁前做一次同步兜底，
     * 免得进程被系统直接收掉时最后几次点击没写进去。
     */
    public void saveAll() {
        if (prefs == null) return;
        try {
            SharedPreferences.Editor e = prefs.edit();
            for (int s = 0; s < SRC_COUNT; s++) {
                e.putBoolean("out" + s, outOn[s]);
                e.putBoolean("mon" + s, monOn[s]);
                e.putBoolean("mute" + s, muted[s]);
                e.putFloat("gain" + s, gainDb[s]);
                e.putBoolean("hide" + s, hid[s]);
                e.putBoolean("lock" + s, lock[s]);
                e.putInt("sync" + s, syncMs[s]);
            }
            e.putBoolean("meterVertical", meterVertical);
            e.commit();
            DiagLog.log("音频总线：轨道开关已整体保存（监听 " + monitorCount() + " 路开着）");
        } catch (Throwable t) {
            DiagLog.log("音频总线：整体保存失败 " + t);
        }
    }

    /* ---------------- 对外：开关 ---------------- */

    /** 电平表横竖：跟 OBS 的 VolumeMeter::vertical 一个意思，记住用户的选择 */
    private boolean meterVertical = true;

    public boolean meterVertical() { return meterVertical; }

    public void setMeterVertical(boolean v) {
        meterVertical = v;
        if (prefs == null) return;
        try { prefs.edit().putBoolean("meterVertical", v).apply(); } catch (Throwable ignored) { }
    }

    /** 输出模式：这一路送去 OBS */
    public boolean isOutput(int src) { return outOn[src]; }

    public void setOutput(int src, boolean on) {
        outOn[src] = on;
        if (!on) outRing[src].clear();       /* 别让再打开时先倒出几秒旧音 */
        save(src);
        DiagLog.log("音频总线：" + nameOf(src) + " 输出模式 " + (on ? "开" : "关"));
    }

    /** 监听模式：这一路在手机扬声器出声 */
    public boolean isMonitor(int src) { return monOn[src]; }

    public void setMonitor(int src, boolean on) {
        monOn[src] = on;
        save(src);
        /* 另外记一笔「这一路的监听是用户亲手定的」：saveAll 会把 8 条轨全写一遍，
           光看有没有 mon 这个键分不出「用户选过」和「整体保存时顺手写的」 */
        if (prefs != null) {
            try { prefs.edit().putBoolean("monSet" + src, true).apply(); } catch (Throwable ignored) { }
        }
        if (on) {
            monRing[src].clear();   /* 别把刚开之前攒的旧音频倒出来 */
            /* 设备选了「已禁用」时只记开关、不起混音，免得白占一根 AudioTrack */
            if (!monDisabled()) startMonitor();
        } else if (!anyMonitorOn()) {
            stopMonitor();
        }
        DiagLog.log("音频总线：" + nameOf(src) + " 监听模式 " + (on ? "开" : "关"));
    }

    public boolean isMuted(int src) { return muted[src]; }

    public void setMuted(int src, boolean on) {
        muted[src] = on;
        save(src);
    }

    public float gainDb(int src) { return gainDb[src]; }

    /** 轨道在混音器里是否被隐藏（OBS 混音器右键 Hide 的同一件事） */
    public boolean isHidden(int src) { return hid[src]; }

    public void setHidden(int src, boolean on) {
        hid[src] = on;
        save(src);
    }

    /** 音量锁定：锁上以后推子/面板拖都改不动，但电平表照常跑 */
    public boolean isLocked(int src) { return lock[src]; }

    public void setLocked(int src, boolean on) {
        lock[src] = on;
        save(src);
    }

    public void setGainDb(int src, float db) {
        if (lock[src]) return;          /* 锁了就不给改，UI 只是跟着这条真相走 */
        if (db < GAIN_MIN_DB) db = GAIN_MIN_DB;
        if (db > GAIN_MAX_DB) db = GAIN_MAX_DB;
        gainDb[src] = db;
        save(src);
    }

    public int syncMs(int src) { return syncMs[src]; }

    public void setSyncMs(int src, int ms) {
        if (ms < 0) ms = 0;
        if (ms > 2000) ms = 2000;
        syncMs[src] = ms;
        save(src);
    }

    public static String nameOf(int src) {
        AudioBus b = inst;
        if (b != null) {
            String n = b.names[src];
            if (n != null && n.length() > 0) return n;
        }
        return src == MIC ? "麦克风" : (src == PLAYER ? "播放器" : "播放器 " + (src));
    }

    /** 给某一路起名（混音器、属性页、日志都用它） */
    public void setSrcName(int src, String name) {
        if (src < 0 || src >= SRC_COUNT) return;
        names[src] = name == null ? "" : name;
    }

    public String srcName(int src) { return nameOf(src); }

    /** 有没有任何一路开着监听（用来决定混音线程要不要跑） */
    public boolean anyMonitorOn() {
        for (int i = 0; i < SRC_COUNT; i++) if (monOn[i]) return true;
        return false;
    }

    /* ---------------- 采样入口：Mic / Pcm 的解码线程调 ---------------- */

    /**
     * 一路 48 kHz 双声道 16 bit 交错样本进来：算电平（按 OBS 的 post-fader 口径，
     * 也就是把增益和静音都算进去），顺便灌进监听环形缓冲。
     */
    public void tap(int src, short[] buf, int len) {
        lastTapAt[src] = System.currentTimeMillis();
        srcSilent[src] = false;
        if (buf == null || len < CH) return;
        int frames = len / CH;

        /* 热路径只算峰值和均方，增益留到 dB 域再叠：
           解码线程里一次浮点乘、一次 Math.round 都不做，音画卡顿就是那么来的 */
        int peakL = 0, peakR = 0;
        double sumL = 0, sumR = 0;
        for (int f = 0, i = 0; f < frames; f++) {
            int l = buf[i++];
            int r = buf[i++];
            sumL += (double) l * l;
            sumR += (double) r * r;
            int al = l < 0 ? -l : l;
            int ar = r < 0 ? -r : r;
            if (al > peakL) peakL = al;
            if (ar > peakR) peakR = ar;
        }

        float gdb = muted[src] ? -998f : gainDb[src];
        long now = System.currentTimeMillis();
        int base = src * 2;
        boolean clip;
        synchronized (lk) {
            boolean c1 = updateChannel(base, peakL, sumL / frames, gdb, now);
            boolean c2 = updateChannel(base + 1, peakR, sumR / frames, gdb, now);
            clip = c1 || c2;
            if (clip) clipAt[src] = now;
        }

        /* 推流：输出开着才进这一路，OBS 那条流最后是把所有开着输出的路加在一起 */
        if (outOn[src] && !muted[src]) {
            float lg = (float) Math.pow(10.0, gainDb[src] / 20.0);
            if (Math.abs(lg - 1f) < 0.001f) {
                outRing[src].write(buf, len);
            } else {
                short[] o = outScratch[src];
                if (o == null || o.length < len) {
                    o = new short[Math.max(len, RATE / 5 * CH * 2)];
                    outScratch[src] = o;
                }
                for (int i = 0; i < len; i++) {
                    int v = Math.round(buf[i] * lg);
                    if (v > 32767) v = 32767;
                    else if (v < -32768) v = -32768;
                    o[i] = (short) v;
                }
                outRing[src].write(o, len);
            }
        }

        /* 监听：只有真开了监听、没静音才复制到环形缓冲（不做无谓的活） */
        if (monOn[src] && !muted[src]) {
            float lin = (float) Math.pow(10.0, gainDb[src] / 20.0);
            if (Math.abs(lin - 1f) < 0.001f) {
                monRing[src].write(buf, len);           /* 增益就是 0 dB：连复制都省了 */
            } else {
                short[] mon = monScratch[src];
                if (mon == null || mon.length < len) {
                    mon = new short[Math.max(len, RATE / 5 * CH * 2)];
                    monScratch[src] = mon;
                }
                for (int i = 0; i < len; i++) {
                    int v = Math.round(buf[i] * lin);
                    if (v > 32767) v = 32767;
                    else if (v < -32768) v = -32768;
                    mon[i] = (short) v;
                }
                monRing[src].write(mon, len);
            }
        }
    }

    /** 每路一个监听临时缓冲，麦克风和播放器是两条线程，绝不能共用 */
    private final short[][] monScratch = new short[SRC_COUNT][];

    /** 返回这一声道是否爆表（post-fader 峰值到 0 dBFS 及以上） */
    private boolean updateChannel(int idx, int peakAbs, double meanSquare, float gdb, long now) {
        float p = peakAbs <= 0 ? -120f
                               : (float) (20.0 * Math.log10(peakAbs / 32768.0)) + gdb;
        if (p < MIN_DB) p = MIN_DB;
        if (p > 6f) p = 6f;
        float m = meanSquare <= 1e-9 ? MIN_DB
                                     : (float) (10.0 * Math.log10(meanSquare / (32768.0 * 32768.0))) + gdb;
        if (m < MIN_DB) m = MIN_DB;
        curPeakDb[idx] = p;
        curMagDb[idx] = m;

        /* 峰值指示线（输入峰值）：attack 立即，保持 1 秒 */
        if (p >= dispInputHoldDb[idx] || dispInputHoldDb[idx] < MIN_DB) {
            dispInputHoldDb[idx] = p;
            inputHoldAt[idx] = now;
        } else if (now - inputHoldAt[idx] > INPUT_PEAK_HOLD_MS) {
            dispInputHoldDb[idx] = p;
            inputHoldAt[idx] = now;
        }
        return p >= CLIP_DB;
    }

    /* ---------------- 弹道推进：UI 每帧调一次（等同 OBS 的 calculateBallistics） ---------------- */

    /**
     * 取一路音源的显示值，写进 out：
     * out[0]=左峰值 out[1]=右峰值 out[2]=左峰值保持 out[3]=右峰值保持
     * out[4]=左有效电平 out[5]=右有效电平；返回是否正在爆表（整条红）
     */
    public boolean snapshot(int src, float[] out) {
        long now = System.currentTimeMillis();
        int base = src * 2;
        synchronized (lk) {
            /* 400 ms 没有新样本就当没信号：麦克风关掉或被别的应用占住后，
               表不能卡在最后那一个峰值上一直满格（OBS 里源失联也是归零） */
            if (now - lastTapAt[src] > 400) {
                curPeakDb[base] = MIN_DB;
                curPeakDb[base + 1] = MIN_DB;
                curMagDb[base] = MIN_DB;
                curMagDb[base + 1] = MIN_DB;
            }
            for (int c = 0; c < 2; c++) {
                int idx = base + c;
                long last = calcAt[idx];
                float dt = last == 0 ? 0f : (now - last) / 1000f;
                if (dt > 1f) dt = 1f;
                calcAt[idx] = now;

                /* 峰值：attack 立即，decay 11.76 dB/s，夹在 [当前峰值, 0] 之间 */
                if (curPeakDb[idx] >= dispPeakDb[idx] || Float.isNaN(dispPeakDb[idx])) {
                    dispPeakDb[idx] = curPeakDb[idx];
                } else {
                    float decay = PEAK_DECAY_DB_PER_SEC * dt;
                    float floor = Math.min(curPeakDb[idx], 0f);
                    dispPeakDb[idx] = Math.max(dispPeakDb[idx] - decay, floor);
                }

                /* 峰值保持 20 秒，之后落回当前峰值 */
                if (curPeakDb[idx] >= dispHoldDb[idx] || dispHoldDb[idx] < MIN_DB) {
                    dispHoldDb[idx] = curPeakDb[idx];
                    holdAt[idx] = now;
                } else if (now - holdAt[idx] > PEAK_HOLD_MS) {
                    dispHoldDb[idx] = curPeakDb[idx];
                    holdAt[idx] = now;
                }

                /* 有效电平：300 ms 积分到 99%，下限 -60 dB */
                if (Float.isNaN(dispMagDb[idx]) || dispMagDb[idx] < MIN_DB) {
                    dispMagDb[idx] = Math.max(curMagDb[idx], MIN_DB);
                } else {
                    float attack = (curMagDb[idx] - dispMagDb[idx])
                            * (dt / MAG_INTEGRATE_SEC) * 0.99f;
                    float v = dispMagDb[idx] + attack;
                    dispMagDb[idx] = Math.max(Math.min(v, 0f), MIN_DB);
                }

                out[c] = clampDb(dispPeakDb[idx]);
                out[2 + c] = clampDb(dispHoldDb[idx]);
                out[4 + c] = clampDb(dispMagDb[idx]);
            }
            boolean clip = now - clipAt[src] < CLIP_FLASH_MS;
            return clip;
        }
    }

    /** 诊断日志用：当前输入峰值 dB（左右取大） */
    public float peakDbOf(int src) {
        synchronized (lk) {
            return Math.max(curPeakDb[src * 2], curPeakDb[src * 2 + 1]);
        }
    }

    private static float clampDb(float v) {
        if (v < MIN_DB) return MIN_DB;
        if (v > 0f) return 0f;
        return v;
    }

    /** 峰值指示线用的档位颜色判断（照 OBS getPeakColor） */
    public static int peakColor(float db, int nominal, int warning, int error, int clip) {
        if (db < MIN_DB) return nominal;
        if (db < WARN_DB) return nominal;
        if (db < ERR_DB) return warning;
        if (db < CLIP_DB) return error;
        return clip;
    }

    /* ---------------- 出流加工 ---------------- */

    /**
     * 送往 OBS 之前就地加工：没开输出 / 静音 → 返回 false（调用方该发静音），
     * 否则按增益缩放并削顶。返回值 true 表示这段可以照原样（已加过增益）发。
     */
    public boolean shapeOut(int src, short[] buf, int len) {
        if (!outOn[src] || muted[src]) return false;
        float g = (float) Math.pow(10.0, gainDb[src] / 20.0);
        if (Math.abs(g - 1f) < 0.001f) return true;
        for (int i = 0; i < len; i++) {
            int v = Math.round(buf[i] * g);
            if (v > 32767) v = 32767;
            else if (v < -32768) v = -32768;
            buf[i] = (short) v;
        }
        return true;
    }

    /* ---------------- 监听：AudioTrack 混音 ---------------- */

    private final Mon[] monRing = new Mon[SRC_COUNT];

    /**
     * 推流混音用的环：每路一份，跟监听那份分开。
     * 同一路样本不能有两个消费者抢同一个环，所以监听与推流各存一遍。
     */
    private final Mon[] outRing = new Mon[SRC_COUNT];
    private final short[][] outScratch = new short[SRC_COUNT][];
    private final short[] mixTmp = new short[RATE / 5 * CH * 2];

    {
        for (int i = 0; i < SRC_COUNT; i++) {
            monRing[i] = new Mon();
            outRing[i] = new Mon();
        }
    }
    private AudioTrack track;
    private Thread mixThread;
    private volatile boolean mixRun;

    private synchronized void startMonitor() {
        if (track != null) return;
        /* 监听设备选的是「已禁用」：不出声，也就不占 AudioTrack 和混音线程。
           各轨的监听开关照样留着，换回具体设备时 reloadMonitor 一下就能出声，
           别把「设备没选」当成「把每路的监听都关掉」 */
        if (monDisabled()) return;
        try {
            int min = AudioTrack.getMinBufferSize(RATE,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) min = RATE / 5 * CH * 2;
            /* 缓冲小了会顿，大了就「慢半拍」：取 2 倍最小缓冲、且不小于 100 ms */
            int bufBytes = Math.max(min * 2, RATE * CH * 2 / 10 + 1);
            track = new AudioTrack(AudioManager.STREAM_MUSIC, RATE,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes, AudioTrack.MODE_STREAM);
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                DiagLog.log("监听：AudioTrack 初始化失败");
                try { track.release(); } catch (Throwable ignored) { }
                track = null;
                return;
            }
            /* 监听设备（OBS 的 Monitoring Device）：选具体设备就下发，default 交给系统 */
            String monNote = "";
            try {
                String token = appCtx == null ? AudioDevs.DEFAULT : new Config(appCtx).monDev();
                android.media.AudioDeviceInfo dev = AudioDevs.resolve(
                        AudioDevs.outputs(appCtx), token);
                if (dev != null) {
                    boolean ok = AudioDevs.prefer(track, dev);
                    monNote = " · " + AudioDevs.label(dev) + (ok ? "" : "（指定失败，走默认）");
                }
            } catch (Throwable t) {
                DiagLog.log("监听：指定输出设备失败 " + t);
            }
            track.play();
            /* 混音线程只认它启动时拿到的这一根 AudioTrack：切监听设备会先 stop 再 start，
               若线程每轮都去读字段，旧线程可能在新 track 建好之后把它捡走，
               变成两条线程往同一根 track 里写——听感就是「同一个轨道上又起了一路」 */
            final AudioTrack myTrack = track;
            mixRun = true;
            mixThread = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        /* 混音线程得按音频线程的待遇排，不然一被屏幕刷新挤就掉块 */
                        android.os.Process.setThreadPriority(
                                android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
                    } catch (Throwable ignored) { }
                    mixLoop(myTrack);
                }
            }, "cam-monitor");
            mixThread.setDaemon(true);
            mixThread.start();
            DiagLog.log("监听：已开启（" + RATE + "Hz 双声道，AudioTrack 缓冲 " + bufBytes
                    + " 字节，20 ms 一块，起步垫 50 ms）" + monNote);
        } catch (Throwable t) {
            DiagLog.log("监听：开启失败 " + t);
            track = null;
        }
    }

    /** 设置页切换监听设备后调：有源在监听就重建 AudioTrack，让新设备马上生效 */
    public synchronized void reloadMonitor() {
        try {
            /* 选「已禁用」：只把混音停掉，不动各轨的监听开关 */
            if (monDisabled()) {
                stopMonitor();
                DiagLog.log("监听：设备已禁用，混音停止（各轨监听开关保留）");
                return;
            }
            if (!anyMonitorOn()) return;
            stopMonitor();
            startMonitor();
        } catch (Throwable t) {
            DiagLog.log("监听：重启失败 " + t);
        }
    }

    /** 监听设备是不是选了「已禁用」（Config 里 mondev 为空串） */
    public boolean monDisabled() {
        try {
            return appCtx != null && AudioDevs.OFF.equals(new Config(appCtx).monDev());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 暂停/跳转时调：清掉环里和 AudioTrack 里还没播出去的，立刻安静 */
    public void flushMonitor() {
        for (int i = 0; i < SRC_COUNT; i++) {
            monRing[i].clear();
            lastSrc[i] = null;
        }
        AudioTrack t = track;
        if (t != null) {
            try {
                t.pause();
                t.flush();
                t.play();
            } catch (Throwable ignored) { }
        }
    }

    /**
     * 只清这一路（多实例同时出声时用）：别的一路正在放，
     * 一路暂停就把整个 AudioTrack flush 掉，会听见另一路「咔」一下。
     */
    public void flushMonitor(int src) {
        monRing[src].clear();
        outRing[src].clear();
        lastSrc[src] = null;
    }

    /**
     * 推流混音：把所有开着输出的路的样本加起来，写进 dst（frames 帧）。
     * 返回写入的样本数（0 = 这一轮没有任何一路有数据）。
     */
    public synchronized int readOutMix(short[] dst, int frames) {
        int need = frames * CH;
        if (dst.length < need) need = dst.length;
        java.util.Arrays.fill(dst, 0, need, (short) 0);
        int total = 0;
        for (int s = 0; s < SRC_COUNT; s++) {
            if (!outOn[s] || muted[s]) continue;
            int got = outRing[s].readUpTo(mixTmp, (need / CH), 0);
            if (got <= 0) continue;
            total += got;
            int n = Math.min(got, need);
            for (int i = 0; i < n; i++) {
                int v = dst[i] + mixTmp[i];
                if (v > 32767) v = 32767;
                else if (v < -32768) v = -32768;
                dst[i] = (short) v;
            }
        }
        return total <= 0 ? 0 : need;
    }

    /** 最近半秒内有没有哪一路（开着输出的）还在喂样本 */
    public boolean anyOutputFeed() {
        long now = System.currentTimeMillis();
        for (int s = 0; s < SRC_COUNT; s++) {
            if (outOn[s] && !muted[s] && now - lastTapAt[s] < 500) return true;
        }
        return false;
    }

    private synchronized void stopMonitor() {
        mixRun = false;
        AudioTrack t = track;
        track = null;
        Thread th = mixThread;
        mixThread = null;
        if (t != null) {
            try { t.stop(); } catch (Throwable ignored) { }
            try { t.release(); } catch (Throwable ignored) { }
        }
        if (th != null && th != Thread.currentThread()) {
            /* 等它真退出：200 ms 常常不够（线程可能正卡在 write 里），
               等不到就退出去建新 track，旧线程会把新 track 捡走再写一遍 */
            try { th.join(400); } catch (Throwable ignored) { }
        }
        DiagLog.log("监听：已关闭");
    }

    private volatile long monUnderrun;

    /* 每路各自记：暂停/播完后不能拿「上一块」一直循环，那听起来就是一个采样点嗡嗡响 */
    private final boolean[] srcSilent = new boolean[SRC_COUNT];
    private final long[] lastTapAt = new long[SRC_COUNT];
    private final short[][] lastSrc = new short[SRC_COUNT][];
    /** 每路连续补了几块（>2 就停手，避免同一采样点循环成嗡鸣） */
    private final int[] fillCnt = new int[SRC_COUNT];

    /** 某一路暂时没有数据（暂停/播完/断流）：立刻算静音，别再重放上一块 */
    public void setSrcSilent(int src, boolean silent) {
        srcSilent[src] = silent;
        if (silent) lastSrc[src] = null;
    }

    private void mixLoop(final AudioTrack myTrack) {
        final int frames = 960;                    /* 20 ms 一块，与生产端颗粒对齐 */
        short[] mix = new short[frames * CH];
        short[] tmp = new short[frames * CH];
        long lastLog = System.currentTimeMillis();
        final int[] got4 = new int[SRC_COUNT];
        while (mixRun) {
            AudioTrack t = myTrack;
            if (t == null) break;
            java.util.Arrays.fill(mix, (short) 0);
            java.util.Arrays.fill(got4, 0);
            for (int s = 0; s < SRC_COUNT; s++) {
                if (!monOn[s] || muted[s]) continue;
                /* 同步偏移之外再压 50 ms 起步缓冲：太大就「慢半拍」（点了播放要等半天才出声、
                   暂停了还拖着尾音），太小又容易一顿一顿，50 ms 是折中。 */
                int delay = (syncMs[s] + 50) * RATE / 1000;
                int got = monRing[s].read(tmp, frames, delay);
                if (got <= 0) {
                    monUnderrun++;
                    continue;
                }
                got4[s] = got;
                if (lastSrc[s] == null) lastSrc[s] = new short[mix.length];
                System.arraycopy(tmp, 0, lastSrc[s], 0, mix.length);
                float g = (float) Math.pow(10.0, gainDb[s] / 20.0);
                if (Math.abs(g - 1f) < 0.001f) {
                    for (int i = 0; i < got; i++) {
                        int v = mix[i] + tmp[i];
                        if (v > 32767) v = 32767;
                        else if (v < -32768) v = -32768;
                        mix[i] = (short) v;
                    }
                } else {
                    for (int i = 0; i < got; i++) {
                        int v = mix[i] + Math.round(tmp[i] * g);
                        if (v > 32767) v = 32767;
                        else if (v < -32768) v = -32768;
                        mix[i] = (short) v;
                    }
                }
            }
            long now = System.currentTimeMillis();
            final long now4 = now;
            if (now - lastLog > 5000) {
                lastLog = now;
                if (monUnderrun > 0) {
                    DiagLog.log("监听：缓冲欠载 " + monUnderrun
                            + " 次（声音断块就是它；持续涨就说明生产端跟不上）");
                }
            }
            /* 欠载时：只有「这一路 60 ms 内确实还在喂数据」才拿它自己上一块补，
               而且最多连补 2 块（40 ms）。再往下补就是同一个 20 ms 采样点在循环，
               听感是持续的电子嗡鸣——比断一下难听得多。暂停/播完/seek 一律直接静音。 */
            for (int s = 0; s < SRC_COUNT; s++) {
                if (!monOn[s] || muted[s]) continue;
                if (got4[s] > 0) { fillCnt[s] = 0; continue; }
                if (srcSilent[s] || now4 - lastTapAt[s] > 60 || fillCnt[s] >= 2) {
                    fillCnt[s] = 0;
                    continue;
                }
                short[] prev = lastSrc[s];
                if (prev == null) { fillCnt[s] = 0; continue; }
                fillCnt[s]++;
                for (int i = 0; i < mix.length; i++) {
                    int v = mix[i] + prev[i];
                    if (v > 32767) v = 32767;
                    else if (v < -32768) v = -32768;
                    mix[i] = (short) v;
                }
            }
            try {
                t.write(mix, 0, mix.length);       /* 阻塞写，自带实时节拍 */
            } catch (Throwable e) {
                break;
            }
        }
    }

    /** 一路音源的监听环形缓冲（3 秒，够 2 秒同步偏移用），带延迟读取 */
    private static final class Mon {
        private final short[] buf = new short[RATE * 3 * CH];
        private long w;                        /* 已写入的总样本数 */
        private long r = -1;                   /* 读取游标（绝对位置），-1 = 还没起读 */
        private long delay;                    /* 起读时要跳过的延迟样本数 */
        private boolean fresh;                 /* 刚清过：游标摆到最新之后，先安静等新数据 */

        synchronized void write(short[] a, int len) {
            for (int i = 0; i < len; i++) buf[(int) ((w + i) % buf.length)] = a[i];
            w += len;
            if (r >= 0 && w - r > buf.length) r = w - buf.length;   /* 落后太多就丢旧的 */
            notifyAll();
        }

        /**
         * 读一块。游标模型：起读时把游标定在 w - delay - need，之后就一路往前推；
         * 欠载时把游标贴回最新（不原地干等），避免越积越晚、听着像一顿一顿。
         */
        synchronized int read(short[] dst, int frames, int delaySamples) {
            int need = frames * CH;
            delay = delaySamples;
            if (fresh) {
                /* 清空之后：游标摆到「最新 + 延迟」的位置，等新数据攒够再读。
                   以前只把游标置 -1，结果又从头读缓冲区里的旧样本，暂停/拖动时
                   那几十毫秒的旧声音就是这么漏出来的。 */
                r = w + delay;
                fresh = false;
            }
            if (r < 0) r = Math.max(0, w - delay - need);
            if (r > w) return 0;                       /* 还在等新数据，先静音 */
            if (w - need < r) {
                /* 没攒够：游标贴回最新可读位置，下次接着读最新的 */
                r = Math.max(r, w - need);
                if (r < 0) r = 0;
                return 0;
            }
            for (int i = 0; i < need; i++) dst[i] = buf[(int) ((r + i) % buf.length)];
            r += need;
            return need;
        }

        /**
         * 尽量读：能凑多少给多少，不像 read() 那样必须一次凑满整块。
         * 推流那头是 50ms 一块（2400 帧），而手机解码是 10~20ms 一小段写进来，
         * 用 read() 永远凑不满一块，于是每块都被判欠载、整块填静音 ——
         * 表现就是推流速率正常了、电平却不动，录下来是 -91dB 的死静音。
         */
        synchronized int readUpTo(short[] dst, int frames, int delaySamples) {
            int need = frames * CH;
            delay = delaySamples;
            if (fresh) {
                r = w + delay;
                fresh = false;
            }
            if (r < 0) r = Math.max(0, w - delay - need);
            if (r > w) return 0;
            int avail = (int) Math.min(need, w - r);
            if (avail <= 0) {
                r = Math.max(r, w - need);
                if (r < 0) r = 0;
                return 0;
            }
            for (int i = 0; i < avail; i++) dst[i] = buf[(int) ((r + i) % buf.length)];
            r += avail;
            return avail;
        }

        /**
         * 清空：不逐字节抹缓冲区（那要点时间也没必要），只把游标标记成「重新起读」。
         * 下一次 read 会把游标摆到最新之后，于是清掉的旧数据永远不会再被播出来。
         */
        synchronized void clear() { fresh = true; }
    }
}
