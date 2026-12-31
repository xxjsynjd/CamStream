package com.xxjsynjd.remotecam;

import android.content.Context;
import android.content.SharedPreferences;

/** 全部可调参数的持久化 */
public class Config {
    private final SharedPreferences sp;

    public Config(Context ctx) {
        sp = ctx.getSharedPreferences("camstream", Context.MODE_PRIVATE);
    }

    /** 用户说过「我已知道操作步骤，请不要指导我操作」：之后不再弹指导框、不再语音播报 */
    public boolean guideMuted() { return sp.getBoolean("guide_muted", false); }
    public void setGuideMuted(boolean m) { sp.edit().putBoolean("guide_muted", m).apply(); }

    public int port() { return sp.getInt("port", 8080); }
    public void setPort(int p) { sp.edit().putInt("port", p).apply(); }

    /** 0=后摄 1=前摄 */
    public int cameraId() { return sp.getInt("camera", 0); }
    public void setCameraId(int id) { sp.edit().putInt("camera", id).apply(); }

    /** 双采集：同时开一路「第二路」摄像头（前+后同开），走 /video2 */
    public boolean dual() { return sp.getBoolean("dual", false); }
    public void setDual(boolean on) { sp.edit().putBoolean("dual", on).apply(); }

    /** 第二路用哪颗相机；-1 = 自动挑「不是主路的那颗」（主路 0 就用 1） */
    public int camera2Id() { return sp.getInt("camera2", -1); }
    public void setCamera2Id(int id) { sp.edit().putInt("camera2", id).apply(); }

    /** 第二路的画面方向：auto 或 0/90/180/270 */
    public String rotation2() { return sp.getString("rot2", "auto"); }
    public void setRotation2(String r) { sp.edit().putString("rot2", r).apply(); }

    /** 720p / 1080p / 480p / max */
    public String preset() { return sp.getString("preset", "720p"); }
    public void setPreset(String p) { sp.edit().putString("preset", p).apply(); }

    /** JPEG 质量 40~100 */
    public int quality() { return sp.getInt("quality", 80); }
    public void setQuality(int q) { sp.edit().putInt("quality", q).apply(); }

    /** yuv = App 内压 JPEG（稳）；jpeg = HAL 直出（部分机型会崩） */
    public String mode() { return sp.getString("mode", "yuv"); }
    public void setMode(String m) { sp.edit().putString("mode", m).apply(); }

    /** 画面方向：auto = 按传感器朝向自动；或 0/90/180/270 手选（顺时针） */
    public String rotation() { return sp.getString("rotation", "auto"); }
    public void setRotation(String r) { sp.edit().putString("rotation", r).apply(); }

    /** 画面来源：cam = 摄像头（默认）；dvd = 文件夹里的视频文件（当虚拟摄像头用） */
    public String source() {
        String v = sp.getString("source", "cam");
        return (v == null || v.trim().length() == 0) ? "cam" : v.trim();
    }

    public void setSource(String v) { sp.edit().putString("source", v == null ? "cam" : v.trim()).apply(); }

    /** 场景里有多路视频源时，客户端默认看什么：
     *  scene = 场景模式（按场景布局合成一张）；single = 单信号模式（默认只给一路，由客户端在设备下拉里挑） */
    public String multiMode() {
        String v = sp.getString("multimode", "scene");
        return "single".equals(v) ? "single" : "scene";
    }

    public void setMultiMode(String v) {
        sp.edit().putString("multimode", "single".equals(v) ? "single" : "scene").apply();
    }

    /** 歌曲信息直接烧进 /video 画面（不用再在 OBS 里加浏览器源）；关掉就退回零成本直转 */
    public boolean npOnVideo() { return sp.getBoolean("npvideo", true); }
    public void setNpOnVideo(boolean on) { sp.edit().putBoolean("npvideo", on).apply(); }

    /** 叠加用的 JPEG 重编码质量；画质档位高时给高一点 */
    public int npQuality() {
        int q = sp.getInt("quality", 80);
        if (q >= 90) return 92;
        if (q <= 60) return 78;
        return Math.max(72, Math.min(94, q + 4));
    }

    /** DVD 视频来源的文件夹（默认 /sdcard/CamStream/videos） */
    public String dvdDir() {
        String d = sp.getString("dvddir", "");
        return (d == null || d.trim().length() == 0) ? "/sdcard/CamStream/videos" : d.trim();
    }

    public void setDvdDir(String d) {
        sp.edit().putString("dvddir", d == null ? "" : d.trim()).apply();
    }

    /** 帧率上限 */
    public int maxFps() { return sp.getInt("maxfps", 15); }
    public void setMaxFps(int f) { sp.edit().putInt("maxfps", f).apply(); }

    /** 设备标识：显示名（网页抬头、APP 标题、OBS 源名、状态 JSON 的 name） */
    /* 通用页的行为开关（照 OBS 的 General） */
    public boolean autoCheck() { return sp.getBoolean("autocheck", true); }
    public void setAutoCheck(boolean on) { sp.edit().putBoolean("autocheck", on).apply(); }

    public boolean confirmExit() { return sp.getBoolean("cfm_exit", true); }
    public void setConfirmExit(boolean on) { sp.edit().putBoolean("cfm_exit", on).apply(); }

    public boolean confirmStart() { return sp.getBoolean("cfm_start", false); }
    public void setConfirmStart(boolean on) { sp.edit().putBoolean("cfm_start", on).apply(); }

    public boolean confirmStop() { return sp.getBoolean("cfm_stop", false); }
    public void setConfirmStop(boolean on) { sp.edit().putBoolean("cfm_stop", on).apply(); }

    /** 老板键组合键（全局热键，接键盘才生效） */
    public String bossHotkey() { return sp.getString("boss_key", "ctrl+alt+b"); }
    public void setBossHotkey(String k) { sp.edit().putString("boss_key", k).apply(); }

    /** 输出（编码）分辨率档位：src=跟采集一样，其余按档缩 */
    public String outPreset() { return sp.getString("outpreset", "src"); }
    public void setOutPreset(String p) { sp.edit().putString("outpreset", p).apply(); }
    /** 场景画面的尺寸口径：in=按输入尺寸；edge=按图层右边缘/下边缘自动裁到内容范围 */
    public String sizeMode() { return sp.getString("sizemode", "in"); }
    public void setSizeMode(String v) { sp.edit().putString("sizemode", v == null ? "in" : v.trim()).apply(); }

    /** 不限定视频模式：开=画幅钉死在输入尺寸、源可出框不输出；关=画幅跟着源走 */
    public boolean freeMove() { return sp.getBoolean("freemove", false); }
    public void setFreeMove(boolean v) { sp.edit().putBoolean("freemove", v).apply(); }
    /* 缩放滤波器（OBS Video 页 Downscale Filter）：disable/bilinear/bicubic/lanczos/area */
    public String vFilter() { return sp.getString("vfilter", "bilinear"); }
    public void setVFilter(String v) { sp.edit().putString("vfilter", v).apply(); }
    /* 动态码率（OBS Output 页 Dynamic Bitrate）：按实际发送速度自动升降 JPEG 质量 */
    public boolean dynRate() { return sp.getBoolean("dynrate", false); }

    /* 全局音频设备（OBS Audio 页那几行下拉）：空串=禁用，default=系统默认，否则 id|type|名字 */
    public String micDev() { return sp.getString("micdev", "default"); }
    public void setMicDev(String v) { sp.edit().putString("micdev", v).apply(); }
    public boolean audioOn() { return sp.getBoolean("audio_on", true); }
    public void setAudioOn(boolean on) { sp.edit().putBoolean("audio_on", on).apply(); }
    public String monDev() { return sp.getString("mondev", "default"); }
    public void setMonDev(String v) { sp.edit().putString("mondev", v).apply(); }
    public void setDynRate(boolean on) { sp.edit().putBoolean("dynrate", on).apply(); }

    /** 音频输出采样率 */
    public int audioRate() { return sp.getInt("arate", 48000); }
    public void setAudioRate(int r) { sp.edit().putInt("arate", r).apply(); }

    /** 音频输出声道数（1 单声道 / 2 立体声） */
    public int audioCh() { return sp.getInt("ach", 2); }
    public void setAudioCh(int c) { sp.edit().putInt("ach", c).apply(); }

    /** 老板键：连按音量下键 → 立即停播并退后台 */
    public boolean bossOn() { return sp.getBoolean("boss_on", false); }
    public void setBossOn(boolean on) { sp.edit().putBoolean("boss_on", on).apply(); }

    public int bossPress() { return Math.max(2, sp.getInt("boss_press", 3)); }
    public void setBossPress(int n) { sp.edit().putInt("boss_press", Math.max(2, n)).apply(); }

    /** 启动后直接进后台（对应 OBS 的 Minimize to system tray when started） */
    public boolean bgOnStart() { return sp.getBoolean("bg_on_start", false); }
    public void setBgOnStart(boolean on) { sp.edit().putBoolean("bg_on_start", on).apply(); }

    /** 截屏/录屏时隐藏本界面（对应 OBS 的 Hide OBS windows from screen capture） */
    public boolean hideFromCapture() { return sp.getBoolean("hide_capture", false); }
    public void setHideFromCapture(boolean on) { sp.edit().putBoolean("hide_capture", on).apply(); }

    /** 启动时弹一次状态（对应 OBS 的 Open stats dialog on startup） */
    public boolean statsOnStart() { return sp.getBoolean("stats_on_start", false); }
    public void setStatsOnStart(boolean on) { sp.edit().putBoolean("stats_on_start", on).apply(); }

    /** 打开 APP 就自动开始推流 */
    public boolean autoStart() { return sp.getBoolean("autostart", false); }
    public void setAutoStart(boolean on) { sp.edit().putBoolean("autostart", on).apply(); }

    /** 系统登录（开机）后自动启动服务：不打开界面，直接把推流服务拉起来 */
    public boolean bootStart() { return sp.getBoolean("boot_start", false); }
    public void setBootStart(boolean on) { sp.edit().putBoolean("boot_start", on).apply(); }

    /** 按返回键只退到后台，服务照跑（OBS 的 minimize to tray） */
    public boolean bgOnBack() { return sp.getBoolean("bg_on_back", false); }
    public void setBgOnBack(boolean on) { sp.edit().putBoolean("bg_on_back", on).apply(); }

    /** 界面开着时保持屏幕常亮 */
    public boolean keepAwake() { return sp.getBoolean("keep_awake", false); }
    public void setKeepAwake(boolean on) { sp.edit().putBoolean("keep_awake", on).apply(); }

    /** 界面语言索引：-1 跟随系统，0..7 对应 L.CODES */
    public int lang() { return sp.getInt("lang", -1); }
    public void setLang(int i) { sp.edit().putInt("lang", i).apply(); }

    public String devName() {
        String n = sp.getString("devname", "");
        return (n == null || n.trim().length() == 0) ? "Camera Streaming Service" : n.trim();
    }

    public void setDevName(String n) { sp.edit().putString("devname", n == null ? "" : n.trim()).apply(); }

    /** 播放器曲库目录（默认 /sdcard/Music） */
    public String playerDir() {
        String d = sp.getString("playerdir", "");
        return (d == null || d.trim().length() == 0) ? "/sdcard/Music" : d.trim();
    }

    public void setPlayerDir(String d) {
        sp.edit().putString("playerdir", d == null ? "" : d.trim()).apply();
    }

    /* 播放列表每行显示哪些东西：各自独立的开关，可以随便组合 */
    public static final int PL_NAME  = 1;    /* 文件名 */
    public static final int PL_META  = 2;    /* 技术参数：时长 / 码率 / 编码 / 采样率 / 声道 */
    public static final int PL_SONG  = 4;    /* 歌曲信息：歌名 / 歌手 / 专辑 */
    public static final int PL_COVER = 8;    /* 封面缩略图 */
    /** 全开 */
    public static final int PL_ALL = PL_NAME | PL_META | PL_SONG | PL_COVER;

    /**
     * 播放列表每行显示什么（位掩码）。
     * 老版本存的是一个三选一的整数（plshow），这里读不到新键就按老值折算：
     * 0 = 只有文件名；1 = 文件名 + 技术参数；2 = 只有技术参数。
     */
    public int plFlags() {
        int f = sp.getInt("plflags", -1);
        if (f >= 0) return f;
        int old = sp.getInt("plshow", 0);
        if (old == 1) return PL_NAME | PL_META;
        if (old == 2) return PL_META;
        return PL_NAME | PL_SONG;
    }

    public void setPlFlags(int f) { sp.edit().putInt("plflags", f & PL_ALL).apply(); }

    /** 兼容老读法：只保留"文件名 / 技术参数"的旧三档 */
    public int plShow() {
        int f = plFlags();
        boolean n = (f & PL_NAME) != 0, m = (f & PL_META) != 0;
        if (n && m) return 1;
        if (m) return 2;
        return 0;
    }

    public void setPlShow(int v) {
        setPlFlags(v == 1 ? (PL_NAME | PL_META) : (v == 2 ? PL_META : PL_NAME));
    }

    /** 自动切换播放列表集合：开关 + 间隔分钟（0 = 当前集合整轮播完再切） */
    public boolean autoRotate() { return sp.getBoolean("autorotate", false); }
    public void setAutoRotate(boolean on) { sp.edit().putBoolean("autorotate", on).apply(); }
    public int rotateMinutes() { return sp.getInt("rotatemin", 0); }
    public void setRotateMinutes(int m) { sp.edit().putInt("rotatemin", Math.max(0, m)).apply(); }

    /** 是否启用麦克风输入（/api/mic） */
    public boolean micOn() { return sp.getBoolean("micon", false); }
    public void setMicOn(boolean on) { sp.edit().putBoolean("micon", on).apply(); }

    /** 远程配置模式：off=只回环；https=私网浏览器可用；ssh=只认 SSH 隧道 */
    public String remoteMode() { return sp.getString("remote", "off"); }

    public void setRemoteMode(String m) { sp.edit().putString("remote", m).apply(); }

    /** ---------------- 配置口令 ---------------- */
    /** 存的是 sha256("camstream-pass:"+明文)，不落明文；空串=没设口令 */
    public String passHash() { return sp.getString("passhash", ""); }

    public boolean hasPass() {
        String h = passHash();
        return h != null && h.length() > 0;
    }

    public void setPassHash(String h) {
        sp.edit().putString("passhash", h == null ? "" : h).apply();
    }

    /** 与客户端传来的口令哈希（或明文）比对；没设口令时一律放行 */
    public boolean checkPass(String given) {
        if (!hasPass()) return true;
        if (given == null || given.length() == 0) return false;
        String want = passHash();
        String h = given;
        if (!given.startsWith(PREFIX_HASH) && given.length() != 64)
            h = SigCheck.sha256Hex("camstream-pass:" + given);
        return constantEq(want, h);
    }

    /** ---------------- 控制台登录密码（只管网页进门，不改配置时的口令是另一把） ---------------- */
    public String consoleHash() { return sp.getString("consolehash", ""); }

    public boolean hasConsolePass() {
        String h = consoleHash();
        return h != null && h.length() > 0;
    }

    public void setConsoleHash(String h) { sp.edit().putString("consolehash", h == null ? "" : h).apply(); }

    /** 没设控制台密码时：退回用配置口令；两者都没设则一律放行 */
    public boolean checkConsolePass(String given) {
        String want = consoleHash();
        if (want == null || want.length() == 0) return checkPass(given);
        if (given == null || given.length() == 0) return false;
        String h = given;
        if (!given.startsWith(PREFIX_HASH) && given.length() != 64)
            h = SigCheck.sha256Hex(PREFIX_HASH + given);
        return constantEq(want, h);
    }

    public static final String PREFIX_HASH = "camstream-pass:";

    private static boolean constantEq(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int d = 0;
        for (int i = 0; i < a.length(); i++) d |= (a.charAt(i) ^ b.charAt(i));
        return d == 0;
    }

    /** 把档位尺寸适配到不超过 base 的宽高（保持比例），返回 {w,h} */
    public static int[] fitSize(String preset, int baseW, int baseH) {
        if (preset == null || "src".equals(preset) || preset.length() == 0)
            return new int[]{baseW, baseH};
        int[] t = presetSize(preset);
        int tw = t[0], th = t[1];
        if (tw <= 0 || th <= 0) return new int[]{baseW, baseH};
        if (tw <= baseW && th <= baseH) return new int[]{tw, th};
        double k = Math.min((double) baseW / tw, (double) baseH / th);
        int w = (int) (tw * k), h = (int) (th * k);
        return new int[]{Math.max(2, w & ~1), Math.max(2, h & ~1)};
    }

    public static int[] presetSize(String preset) {
        /* 也接受直接的 "宽x高"（例如客户端把 OBS 画布尺寸 2160x1215 发过来）：
           这样「出多大画面」完全由服务端裁好再发，客户端原样显示就是满画布。 */
        if (preset != null) {
            int x = preset.indexOf('x');
            if (x > 0) {
                try {
                    int w = Integer.parseInt(preset.substring(0, x).trim());
                    int h = Integer.parseInt(preset.substring(x + 1).trim());
                    if (w >= 16 && h >= 16 && w <= 4096 && h <= 4096)
                        return new int[]{w & ~1, h & ~1};
                } catch (Throwable ignored) { }
            }
        }
        if ("1080p".equals(preset)) return new int[]{1920, 1080};
        if ("480p".equals(preset)) return new int[]{640, 480};
        if ("max".equals(preset)) return new int[]{4096, 2160};
        return new int[]{1280, 720};
    }
}