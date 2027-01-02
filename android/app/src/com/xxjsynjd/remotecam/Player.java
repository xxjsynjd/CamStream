package com.xxjsynjd.remotecam;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 手机媒体播放器：APP / 网页 / CLI(camctl) 共用同一套控制面。
 *
 * 曲库＝一个目录里的音频/视频文件（目录可自定义，默认 /sdcard/Music，空则退 /sdcard/Download）。
 *
 * 声音不出手机扬声器：解码成 PCM 后只往 /api/audio 送（OBS 插件拉走当音频源）。
 * 没人拉流时按 1x 速度丢弃，进度照走，不会卡住。
 */
public class Player {

    private static volatile Player inst;

    /** 按音频总线登记：场景合成器（SceneMixer）在服务进程里也要拿到 main 之外的那几路实例 */
    private static final java.util.Map<Integer, Player> BY_BUS =
            new java.util.HashMap<Integer, Player>();

    public static synchronized Player get(Context ctx) {
        if (inst == null) {
            /* 主总线可能已经被别的路先建出来了（比如场景先给 player#2 建的同一条总线），
               那样就沿用它，别再建第二个空实例盖上去 */
            Player old = BY_BUS.get(AudioBus.PLAYER);
            if (old != null) { inst = old; return inst; }
            inst = new Player(ctx.getApplicationContext(), AudioBus.PLAYER);
            BY_BUS.put(AudioBus.PLAYER, inst);
        }
        return inst;
    }

    /** 同一个场景里再添加的播放器实例：各自一条解码链路、各自一路音频总线 */
    public static Player create(Context ctx, int busSrc) {
        synchronized (Player.class) {
            /* 这条总线上已经有一个实例了就直接拿回来：界面重建（切完设置页回来、
               系统回收）会把 MainActivity 里那张 id→实例的表清空，再按 id 建一次
               就会「另起一个新对象」，而旧对象还在解码——新对象 pcm 是空的，
               界面上于是「时间 00:00 / 00:00、播放键 ▶，可声音还在响」，
               再点播放就是两条链路同时往同一条总线上写（听感：同一轨道另起一路） */
            Player old = BY_BUS.get(busSrc);
            if (old != null) return old;
            Player p = new Player(ctx.getApplicationContext(), busSrc);
            BY_BUS.put(busSrc, p);
            return p;
        }
    }

    /** 取某条总线上的实例；没有就建一个（服务侧合成场景时用，别让画面等界面先建） */
    public static synchronized Player getOrCreate(Context ctx, int busSrc) {
        Player p = BY_BUS.get(busSrc);
        if (p == null) p = create(ctx, busSrc);
        return p;
    }

    /** 只看不建：界面没建过这一路就返回 null */
    public static synchronized Player byBus(int busSrc) { return BY_BUS.get(busSrc); }

    public static Player peek() { return inst; }

    private static final String[] EXT = {
        ".mp3", ".m4a", ".aac", ".wav", ".ogg", ".oga", ".flac", ".opus",
        ".mp4", ".m4v", ".mkv", ".webm", ".3gp", ".ts"
    };

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<File> tracks = new ArrayList<File>();

    private volatile Pcm pcm;
    /** DVD 视频音轨：由 VideoSource 挂上来，优先于播放列表当 /api/audio 的源 */
    private volatile Pcm extPcm;
    private volatile int idx = -1;
    private volatile int vol = 100;
    private volatile boolean playing;
    private volatile String dir = "";
    /** 用户意图：true = 用户希望它在放。切监听设备、重建 AudioTrack、系统回收
        这类「外部动作」不该把播放状态带走，tick 里靠 guard() 兜一次 */
    private volatile boolean wantPlay;
    /** 解码链路没了之后还能报出来的位置/时长：否则只要 pcm 一被置空，
        进度条就跳回 0、播放键退回 ▶，看着像「切个设备把歌重置了」 */
    private volatile long markPos;
    private volatile long markDur;

    /* 循环模式：OBS 的媒体源只有「循环」一个勾，只有开/关两档，
       放到底要么停要么回头。这里扩成四档，播放条上一个按钮点一下换一档 */
    public static final int MODE_SEQ = 0;    /* 顺序：放到底就停 */
    public static final int MODE_LIST = 1;   /* 列表循环：到底回到第一首 */
    public static final int MODE_ONE = 2;    /* 单曲循环：当前这首反复 */
    public static final int MODE_SHUFF = 3;  /* 随机：放完随便跳一首（不跳回当前） */

    /** 上次随机抽到的曲目：用来避免连点两次还落在同一首上（只做防抖，不当历史用） */
    private int lastPick = -1;

    /* 媒体源的属性（OBS 右键 → 属性）：循环、优先硬解、用第几轨 */
    private volatile boolean loopList = true;
    /** 四档循环模式；mode 是权威，loopList 只是给旧接口和场景属性兼容用的投影 */
    private volatile int mode = MODE_LIST;

    /* A-B 区间循环：听一段、练一段用。-1 表示这一端点还没设 */
    private volatile long abA = -1;
    private volatile long abB = -1;
    /** 上一次跳回 A 的时刻。seek 是异步重建解码器的，位置要过一会儿才落回 A，
        这段空窗里继续轮询就会反复触发 seek —— 会变成一直重头啃同一小段 */
    private volatile long abSeekAt;

    private final Runnable abWatch = new Runnable() {
        @Override public void run() {
            Pcm p = pcm;
            if (p == null || abA < 0 || abB <= abA) return;
            long now = System.currentTimeMillis();
            if (now - abSeekAt > 600 && p.posMs() >= abB) {
                abSeekAt = now;
                p.seek(abA);
            }
            ui.postDelayed(this, 40);
        }
    };
    private volatile boolean preferHw = true;
    private volatile int audioTrack;
    /** OBS 媒体源的「自定义 FFmpeg 选项」：勾了「使用下列 FFmpeg 选项」就交给内置 ffmpeg 真执行 */
    private volatile String ffmpegOpts = "";
    private volatile boolean ffmpegOn;

    /** 队列是否已经由外部（场景）装好：装过之后 ensure() 不再偷偷扫曲库补队 */
    private volatile boolean queueSet;

    /** 这个播放器挂音频总线哪一路（0 麦克风 / 1 主播放器 / 2… 追加实例） */
    private final int busSrc;

    private Player(Context c, int busSrc) {
        ctx = c;
        this.busSrc = busSrc;
        /* 追加出来的播放器实例（player#2…）的列表只由场景决定：没装队列就是空的。
           不置这一位的话，第一次按播放会走 ensure() 的兜底扫库，把整个曲库塞进这个
           「刚建出来应该是空」的源里（几百首），看起来像被硬塞了东西 */
        if (busSrc != AudioBus.PLAYER) queueSet = true;
    }

    public int busSrc() { return busSrc; }

    /* ---------------- 曲库 ---------------- */

    private File resolveDir(String d) {
        File f = new File(d);
        if (f.isDirectory()) return f;
        File alt = new File("/sdcard/Download");
        return alt.isDirectory() ? alt : f;
    }

    public synchronized void scan() {
        File f = resolveDir(new Config(ctx).playerDir());
        dir = f.getAbsolutePath();
        /* 重扫前先记下「光标当前指着的那首」的绝对路径。目录里一有增删，按文件名排出来
           的顺序就整体错位，只留一个数字下标的话，重扫完光标会落到别的歌上，正在放的
           那首也跟着错位（下一首/上一首全乱）。 */
        String keep = (idx >= 0 && idx < tracks.size()) ? tracks.get(idx).getAbsolutePath() : null;
        tracks.clear();
        String[] names = f.list();
        if (names != null) {
            Arrays.sort(names, String.CASE_INSENSITIVE_ORDER);
            for (String n : names) {
                String ln = n.toLowerCase();
                boolean ok = false;
                for (String e : EXT) if (ln.endsWith(e)) { ok = true; break; }
                if (!ok) continue;
                File t = new File(f, n);
                if (t.isFile() && t.length() > 0) tracks.add(t);
            }
        }
        /* 按路径把光标找回来：列表顺序变了，行号就不作数了。只有这首真的从目录里删掉
           （找不到路径）才退回老规矩 —— 原来的位子还在就把位子留着，越界就收回头 */
        int back = -1;
        if (keep != null) {
            for (int i = 0; i < tracks.size(); i++) {
                if (keep.equals(tracks.get(i).getAbsolutePath())) { back = i; break; }
            }
        }
        if (back >= 0) idx = back;
        else if (idx >= tracks.size()) idx = tracks.isEmpty() ? -1 : 0;
        DiagLog.log("媒体库：" + tracks.size() + " 首 / " + dir
                + (back >= 0 ? "，光标跟随到第 " + (back + 1) + " 首" : ""));
        queueSet = true;
    }

    /** 套用当前场景这个媒体源的属性；下一次起播生效（正在放的这首不打断） */
    public void applySourceProps(boolean loop, boolean hw, int track) {
        applySourceProps(loop, hw, track, false);
    }

    public void applySourceProps(boolean loop, boolean hw, int track, boolean ffmpegOn) {
        /* 场景属性里的「循环」只有开/关两种语义，映射到列表循环/顺序两档。
           用户手动切到单曲或随机时不回冲——否则切个场景就把他的手选改回去了 */
        if (mode == MODE_SEQ || mode == MODE_LIST) mode = loop ? MODE_LIST : MODE_SEQ;
        loopList = loop;
        preferHw = hw;
        audioTrack = Math.max(0, track);
        this.ffmpegOn = ffmpegOn;
    }

    public boolean loopList() { return loopList; }

    public int mode() { return mode; }

    public void setMode(int m) {
        if (m < MODE_SEQ || m > MODE_SHUFF) return;
        if (m != mode) lastPick = -1;              /* 换档就把防抖清掉 */
        mode = m;
        loopList = (m != MODE_SEQ);
    }

    /** 点一下换下一档，返回换完之后的那档，给 Toast 播报用 */
    public int cycleMode() {
        setMode((mode + 1) % 4);
        return mode;
    }

    /** 档位对应的文案键（L.t 用），顺序/列表/单曲/随机 */
    public static String modeKey(int m) {
        switch (m) {
            case MODE_SEQ: return "loopSeq";
            case MODE_ONE: return "loopOne";
            case MODE_SHUFF: return "loopShuff";
            default: return "loopList";
        }
    }

    /* ---------------- A-B 区间循环 ---------------- */

    public long abA() { return abA; }

    public long abB() { return abB; }

    /** 传 b<0 表示只定了 A、等用户再点一下定 B */
    public void setAB(long a, long b) {
        abA = Math.max(0, a);
        abB = b;
        abSeekAt = System.currentTimeMillis();
        ui.removeCallbacks(abWatch);
        if (abB > abA) ui.post(abWatch);
        DiagLog.log("A-B：" + (b < 0 ? "A=" + ms2(a) + "（等 B）"
                : ms2(a) + " → " + ms2(b)));
    }

    public void clearAB() {
        abA = -1;
        abB = -1;
        ui.removeCallbacks(abWatch);
    }

    public boolean abOn() { return abA >= 0 && abB > abA; }

    private static String ms2(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    public void setFfmpegOptions(String s) { ffmpegOpts = s == null ? "" : s; }

    public String ffmpegOptions() { return ffmpegOpts; }

    /** 换曲库目录（自定义文件夹）：存进配置 + 重扫 + 停掉当前曲 */
    public void setDir(final String d) {
        new Config(ctx).setPlayerDir(d == null ? "" : d.trim());
        ui.post(new Runnable() {
            @Override public void run() {
                stop();
                synchronized (Player.this) {
                    idx = -1;
                    dir = "";
                }
                scan();
                DiagLog.log("曲库目录改为：" + dir);
            }
        });
    }

    public String dirValue() { return dir; }

    public synchronized int count() { return tracks.size(); }

    /** 当前曲目序号（-1 = 没有） */
    public synchronized int index() { return idx; }

    /** 当前队列快照（导出 M3U8 用） */
    public synchronized java.util.List<File> queue() {
        return new ArrayList<File>(tracks);
    }

    /** 用外部列表替换队列（切场景用）：不动来源目录标签 */
    public void setQueue(final List<File> list, final int start, final boolean autoPlay) {
        setQueue(list, start, autoPlay, null);
    }

    /**
     * 用外部列表替换队列；autoPlay 打开时立刻从 start 开始放。
     * dirLabel 非空才改「来源目录」标签（M3U8 导入用），切场景传 null 保持不变。
     */
    public void setQueue(final List<File> list, final int start, final boolean autoPlay,
                         final String dirLabel) {
        setQueueInternal(list, start, autoPlay, dirLabel, false);
    }

    /**
     * 明确的「重装并起播」：先拆链路再从 start 起，即使列表内容一模一样。
     * 导入 M3U8、网页下发新队列这类「用户就是要它按这份列表从头来一遍」的动作用它。
     */
    public void forceSetQueue(final List<File> list, final int start, final boolean autoPlay,
                              final String dirLabel) {
        setQueueInternal(list, start, autoPlay, dirLabel, true);
    }

    private void setQueueInternal(final List<File> list, final int start, final boolean autoPlay,
                                  final String dirLabel, final boolean force) {
        ui.post(new Runnable() {
            @Override public void run() {
                /* 队列内容一模一样就别动它：加媒体源、切监听设备、界面重建、刷新列表
                   都会把同一批歌再 setQueue 一次。以前这里还要「start 等于当前下标」才肯
                   放过，可场景对账传的 start 是 0 —— 正在放第 5 首时这一条必然不成立，
                   于是无条件 release 再 play(0)，听感就是「一加源 / 一切监听设备，
                   所有列表都从头重放」。现在只认内容：一样就只对齐目录标签，
                   解码链路、当前曲目、光标全部原地不动。 */
                boolean same;
                synchronized (Player.this) {
                    same = !force && list != null && tracks.equals(list);
                }
                if (same) {
                    synchronized (Player.this) {
                        if (dirLabel != null) dir = dirLabel;
                        queueSet = true;
                    }
                    DiagLog.log("队列内容没变（" + count() + " 首），保留正在放的链路与光标");
                    /* 链路被外部动作拆了（系统回收解码器之类）：按上次的位置续上，
                       不要从 0 重来，也不再重装队列 */
                    if (pcm == null && (autoPlay || wantPlay)) playAt(-1, markPos);
                    return;
                }
                release();
                int idx0;
                synchronized (Player.this) {
                    tracks.clear();
                    if (list != null) tracks.addAll(list);
                    idx0 = (start >= 0 && start < tracks.size()) ? start : -1;
                    idx = idx0;
                    if (dirLabel != null) dir = dirLabel;
                    queueSet = true;
                }
                DiagLog.log("载入播放列表：" + tracks.size() + " 首");
                if (autoPlay && !tracks.isEmpty()) play(idx0 < 0 ? 0 : idx0);
            }
        });
    }

    /** 队列尾部追加（加单曲 / 追加文件夹用）：不动正在放的那首 */
    public void appendQueue(final List<File> list, final boolean allowDup) {
        if (list == null || list.isEmpty()) return;
        ui.post(new Runnable() {
            @Override public void run() {
                int add = 0;
                synchronized (Player.this) {
                    for (File f : list) {
                        if (f == null) continue;
                        if (!allowDup && tracks.contains(f)) continue;
                        tracks.add(f);
                        add++;
                    }
                    if (tracks.size() > 0) queueSet = true;
                    if (idx < 0 && tracks.size() > 0) idx = 0;
                }
                DiagLog.log("队列尾部追加：" + add + " 首（共 " + count() + "）");
            }
        });
    }

    /** 删掉若干首（下标按当前队列算）；当前曲被删就停下，指针落在原位置的下一首 */
    public void removeTracks(final java.util.List<Integer> idxs) {
        if (idxs == null || idxs.isEmpty()) return;
        ui.post(new Runnable() {
            @Override public void run() { removeTracksNow(idxs); }
        });
    }

    /** 同步版：调用方保证在 UI 线程（界面要马上把新队列写回库时用这个） */
    public boolean removeTracksNow(java.util.List<Integer> idxs) {
        if (idxs == null || idxs.isEmpty()) return false;
        int removed;
        boolean curGone;
        synchronized (Player.this) {
            int[] r = QueueOps.remove(tracks, idxs, idx);
            removed = r[0];
            curGone = r[1] != 0;
            idx = r[2];
            if (tracks.isEmpty()) queueSet = false;
        }
        if (curGone) release();
        DiagLog.log("删除曲目：" + removed + " 首，剩 " + count()
                + (curGone ? "（删掉了正在放的那首，已停）" : ""));
        return curGone;
    }

    /** 挪一首：只改顺序，不打断正在播的那首（当前曲下标跟着算） */
    public void moveTrack(final int from, final int to) {
        ui.post(new Runnable() {
            @Override public void run() { moveTrackNow(from, to); }
        });
    }

    /** 同步版：返回新的当前曲下标 */
    public int moveTrackNow(int from, int to) {
        synchronized (Player.this) {
            idx = QueueOps.move(tracks, from, to, idx);
        }
        DiagLog.log("拖动排序：" + from + " → " + to);
        return idx;
    }

    public synchronized String trackName(int i) {
        if (i < 0 || i >= tracks.size()) return "";
        return tracks.get(i).getName();
    }

    public synchronized String trackPath(int i) {
        if (i < 0 || i >= tracks.size()) return "";
        return tracks.get(i).getAbsolutePath();
    }

    /* ---------------- 控制 ---------------- */

    private void ensure() {
        /* 只有「从来没装过队列」才允许扫曲库兜底。
           场景的播放列表是空的就让它空着，不能一按播放就把整个曲库塞回来 */
        if (tracks.isEmpty() && !queueSet && dir.length() == 0) scan();
    }

    private void release() {
        Pcm p = pcm;
        /* 关掉之前先把位置和时长记下来：链路被外部动作断一下，
           进度条不该跟着归零，guard() 也靠这两个值接着放 */
        if (p != null) {
            long v = p.posMs();
            if (v > 0) markPos = v;
            long d = p.durMs();
            if (d > 0) markDur = d;
        }
        pcm = null;
        playing = false;
        DiagLog.log("释放解码链路（有pcm=" + (p != null) + "，来自 " + caller() + "）");
        if (p != null) p.close();
    }

    /** 谁把这条链路拆了：日志里带上调用点，省得每次都靠猜 */
    private static String caller() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 2; i < st.length && i < 8; i++) {
                String cn = st[i].getClassName();
                int dot = cn.lastIndexOf('.');
                if (dot >= 0) cn = cn.substring(dot + 1);
                if (cn.endsWith("Player") || cn.endsWith("Pcm")) continue;
                return cn + ":" + st[i].getLineNumber();
            }
        } catch (Throwable ignored) { }
        return "?";
    }

    /**
     * 播放守护：用户想放、但解码链路已经不在了，就从上次的位置续上。
     * 切监听设备 / 重建 AudioTrack / 系统把 MediaCodec 回收掉之后出现的就是这个局面——
     * 界面上表现为「歌曲还在，播放键变回 ▶、进度条归零，再点播放又从头并一路」。
     */
    public void guard() {
        if (!wantPlay || pcm != null) return;
        if (count() <= 0) return;
        long at = markPos;
        int i = idx < 0 ? 0 : idx;
        playAt(i, at);
        DiagLog.log("播放守护：链路没了，从 " + (at / 1000) + "s 续上（" + trackName(i) + "）");
    }

    /** 起一首：i<0 表示保持当前曲目 */
    public void play(final int index) {
        playAt(index, -1);
    }

    /**
     * 起一首并从 at 毫秒接着放。起播和跳转放在同一条消息里做完，
     * 免得「先起播、400ms 后再 seek」中间被别的动作插进来 ——
     * 那种时候 seek 撞上刚被拆掉的链路，就会变成反复重载（日志里连着好几条
     * 释放解码链路、每条 pcm=false）。
     */
    public void playAt(final int index, final long at) {
        ui.post(new Runnable() {
            @Override public void run() {
                ensure();
                if (tracks.isEmpty()) { DiagLog.log("播放失败：曲库为空（" + dir + "）"); return; }
                int i = index < 0 ? (idx < 0 ? 0 : idx) : index;
                if (i < 0 || i >= tracks.size()) i = 0;
                /* A-B 是对着某一首定的，换歌就作废；单曲循环重播同一首不算换歌 */
                if (i != idx) clearAB();
                release();
                /* 换歌才把「上次位置」清掉；同一首重建链路必须留着，不然续不上 */
                if (i != idx) { markPos = 0; markDur = 0; }
                wantPlay = true;
                idx = i;
                final Pcm[] ref = new Pcm[1];
                final Pcm p = new Pcm(tracks.get(i), new Runnable() {
                    @Override public void run() {
                        ui.post(new Runnable() {
                            @Override public void run() {
                                /* 只有它还占着 pcm 才连播，防止被切歌后旧实例的
                                   回调把新歌再推一跳（会变成连环跳） */
                                if (pcm != ref[0]) return;
                                int m = mode;
                                if (m == MODE_ONE) {
                                    /* 单曲循环：这一首放完原样重来 */
                                    Player.this.play(idx);
                                    return;
                                }
                                if (m == MODE_SHUFF) {
                                    /* 随机：别跳回当前这首，只有一首时才重播它自己 */
                                    if (tracks.size() <= 1) { Player.this.play(idx); return; }
                                    Player.this.play(pickShuff());
                                    return;
                                }
                                if (m == MODE_SEQ && idx >= tracks.size() - 1) {
                                    /* 顺序模式：放到最后一首就停在这儿，别偷偷绕回第一首 */
                                    wantPlay = false;      /* 这是真放完了，守护别再把它拉起来 */
                                    release();
                                    DiagLog.log("播放列表到底了（顺序模式），已停止");
                                    return;
                                }
                                Player.this.next();
                            }
                        });
                    }
                }, audioTrack, preferHw, ctx,
                        (ffmpegOn && ffmpegOpts.trim().length() > 0) ? ffmpegOpts : "", busSrc);
                ref[0] = p;
                p.setVolume(vol);
                pcm = p;
                playing = true;
                p.start();
                if (at > 1500) {
                    try { p.seek(at); } catch (Throwable ignored) { }
                }
                DiagLog.log("播放：" + trackName(i) + "（" + (i + 1) + "/" + tracks.size() + "）");
            }
        });
    }

    /**
     * 源属性改了要当场听得出差别：重建当前这首的解码链路，并从原位置接着放。
     * OBS 里改媒体源属性也是立刻重载源，不会等下一首。
     */
    public void reloadCurrent() {
        ui.post(new Runnable() {
            @Override public void run() {
                if (tracks.isEmpty()) return;
                final int keep = idx < 0 ? 0 : idx;
                Pcm p0 = pcm;
                final long at = p0 == null ? 0 : p0.posMs();
                release();
                play(keep);
                if (at > 1500) {
                    ui.postDelayed(new Runnable() {
                        @Override public void run() {
                            Pcm p = pcm;
                            if (p != null) p.seek(at);
                        }
                    }, 400);
                }
            }
        });
    }

    public void pause() {
        ui.post(new Runnable() {
            @Override public void run() {
                wantPlay = false;
                Pcm p = pcm;
                if (p != null) p.pause(true);
                playing = false;
            }
        });
    }

    public void resume() {
        ui.post(new Runnable() {
            @Override public void run() {
                wantPlay = true;
                Pcm p = pcm;
                if (p == null) {
                    /* 链路没了但用户按了播放：接着上次的位置放，不要从头再来一遍
                       （从头 = 听感上「同一轨道又起了一路」，进度也跟着归零） */
                    playAt(-1, markPos);
                    return;
                }
                p.pause(false);
                playing = true;
            }
        });
    }

    public void stop() {
        ui.post(new Runnable() {
            @Override public void run() {
                wantPlay = false;
                release();
                /* 手动停止就是回零：位置标记也一起清，别让进度条还挂在半路 */
                markPos = 0;
                markDur = 0;
            }
        });
    }

    /**
     * 随机挑一首：不挑当前这首，也不跟上一首随机结果重合（两首以上时）。
     * 随机模式里「上一曲」和「下一曲」都走这里——两边都是随机，只是方向按习惯留了两个键。
     */
    private int pickShuff() {
        int n = tracks.size();
        if (n <= 1) return Math.max(0, idx);
        int p = idx;
        for (int guard = 0; guard < 40; guard++) {
            p = (int) (Math.random() * n);
            if (p == idx) continue;
            if (n > 2 && p == lastPick) continue;
            lastPick = p;
            return p;
        }
        p = idx;
        while (p == idx) p = (int) (Math.random() * n);
        lastPick = p;
        return p;
    }

    public void next() {
        ui.post(new Runnable() {
            @Override public void run() {
                ensure();
                if (tracks.isEmpty()) return;
                if (mode == MODE_SHUFF && tracks.size() > 1) {
                    play(pickShuff());
                    return;
                }
                play((idx < 0) ? 0 : (idx + 1) % tracks.size());
            }
        });
    }

    public void prev() {
        ui.post(new Runnable() {
            @Override public void run() {
                ensure();
                if (tracks.isEmpty()) return;
                if (mode == MODE_SHUFF && tracks.size() > 1) {
                    /* 随机模式下「上一首」也是随机换一首，不回到列表里的前一行 */
                    play(pickShuff());
                    return;
                }
                play((idx <= 0) ? tracks.size() - 1 : idx - 1);
            }
        });
    }

    public void seek(final long ms) {
        Pcm p = pcm;
        if (p != null) p.seek(ms);
    }

    public void volume(final int v) {
        vol = Math.max(0, Math.min(100, v));
        Pcm p = pcm;
        if (p != null) p.setVolume(vol);
    }

    public int volumeValue() { return vol; }

    /**
     * PCM 流给 OBS 插件：把**所有开着输出的路**混成一条送出去（三个播放器实例就混三路），
     * 48k/双声道/16bit LE，分块写出，断开即返回。
     * DVD 外部音轨单独优先直通——它不挂播放列表，也不参与多路混音。
     */
    public void audioStream(OutputStream out) {
        audioStream(out, Pcm.RATE, Pcm.CH);
    }

    public void audioStream(OutputStream out, int outRate, int outCh) {
        PcmOut cv = new PcmOut(outRate, outCh);
        AudioBus bus = AudioBus.get();
        final int frames = Pcm.RATE / 20;                  /* 50 ms 一块 */
        short[] buf = new short[frames * Pcm.CH];
        boolean started = false;
        /* 一块音频对应的真实时长。没有它，没样本时只能毫秒级空转补静音，
         * 一秒能灌进几百倍的静音块，OBS 侧缓冲被冲爆 → 电平表在跳、耳朵没声音 */
        final long blockNs = 1_000_000_000L * frames / Math.max(1, outRate);
        long due = System.nanoTime();
        while (true) {
            Pcm ext = extPcm;
            if (ext != null) {
                short[] chunk = ext.take(frames, 120);
                if (chunk == null) {
                    if (ext.eof()) { sleepQuiet(60); continue; }
                    sleepQuiet(1);
                    continue;
                }
                if (!bus.shapeOut(AudioBus.PLAYER, chunk, chunk.length))
                    java.util.Arrays.fill(chunk, (short) 0);
                short[] conv = cv.convert(chunk, chunk.length);
                if (conv != null && conv.length > 0 && !writePcm(out, conv)) return;
                due = pace(due, blockNs);
                started = true;
                continue;
            }
            int n = bus.readOutMix(buf, frames);
            if (n <= 0) {
                if (!bus.anyOutputFeed()) {
                    if (started) break;
                    sleepQuiet(150);
                    continue;
                }
                /* 输出开着、这一轮暂时没样本：送静音块，别让 OBS 那边断流 */
                java.util.Arrays.fill(buf, (short) 0);
            }
            short[] conv2 = cv.convert(buf, buf.length);
            if (conv2 != null && conv2.length > 0 && !writePcm(out, conv2)) return;
            due = pace(due, blockNs);
            started = true;
        }
    }

    /**
     * 按 50 ms 一格的实时节奏走。
     * 落后超过 4 格（对端刚连上、或客户端卡过）就重新对齐，
     * 宁可慢一格也不要追帧狂灌——追帧就是把 OBS 的音频缓冲冲爆。
     */
    private static long pace(long due, long blockNs) {
        due += blockNs;
        long now = System.nanoTime();
        if (due < now - blockNs * 4) due = now;
        long wait = due - System.nanoTime();
        if (wait > 1_000_000L) sleepQuiet(wait / 1_000_000L);
        return due;
    }

    /** DVD/视频文件夹播放时挂进来的外部音轨，优先直通 */
    public void setExternalPcm(Pcm p) { extPcm = p; }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (Throwable ignored) { }
    }

    /** 16bit LE 交错写出去；断了返回 false，调用方收工 */
    private static boolean writePcm(OutputStream out, short[] buf) {
        byte[] b = new byte[buf.length * 2];
        for (int i = 0; i < buf.length; i++) {
            b[i * 2] = (byte) (buf[i] & 0xff);
            b[i * 2 + 1] = (byte) ((buf[i] >> 8) & 0xff);
        }
        try {
            out.write(b);
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /* ---------------- 状态 ---------------- */

    private long pos() {
        Pcm p = pcm;
        if (p == null) return markPos;
        long v = p.posMs();
        if (v > 0) markPos = v;
        return v;
    }

    private long dur() {
        Pcm p = pcm;
        if (p == null) return markDur;
        long v = p.durMs();
        if (v > 0) markDur = v;
        return v;
    }

    public String statusJson() {
        int i = idx, n;
        String name;
        synchronized (this) {
            n = tracks.size();
            name = trackName(i);
            if (dir.length() == 0) scan();
        }
        StringBuilder sb = new StringBuilder(170);
        sb.append("{\"ok\":true,\"idx\":").append(i)
          .append(",\"count\":").append(n)
          .append(",\"file\":\"").append(json(name)).append("\"")
          .append(",\"dir\":\"").append(json(dir)).append("\"")
          .append(",\"pos\":").append(pos())
          .append(",\"dur\":").append(dur())
          .append(",\"playing\":").append(playing)
          .append(",\"vol\":").append(vol)
          .append(",\"rate\":").append(Pcm.RATE)
          .append(",\"ch\":").append(Pcm.CH)
          .append("}");
        return sb.toString();
    }

    public String listJson() {
        /* 这里以前会「队列为空就扫曲库」——空场景一被网页拉列表就被灌满，删掉 */
        StringBuilder sb = new StringBuilder(260);
        sb.append("{\"ok\":true,\"dir\":\"").append(json(dir))
          .append("\",\"count\":").append(count())
          .append(",\"idx\":").append(idx)
          .append(",\"loop\":").append(loopList)
          .append(",\"mode\":").append(mode)
          .append(",\"modeKey\":\"").append(modeKey(mode)).append('"')
          .append(",\"abA\":").append(abA)
          .append(",\"abB\":").append(abB)
          .append(",\"hw\":").append(preferHw)
          .append(",\"track\":").append(audioTrack)
          .append(",\"ffmpeg\":\"").append(json(ffmpegOpts)).append('"')
          .append(",\"ffmpegOn\":").append(ffmpegOn)
          .append(",\"items\":[");
        synchronized (this) {
            for (int k = 0; k < tracks.size(); k++) {
                if (k > 0) sb.append(',');
                sb.append("{\"i\":").append(k)
                  .append(",\"name\":\"").append(json(tracks.get(k).getName())).append("\"}");
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    /* 给 APP 主界面定时刷新用的轻量读口 */
    public long posMs() { return pos(); }
    public long durMs() { return dur(); }
    public boolean isPlayingNow() { return playing; }
    public String nowName() { return trackName(idx); }
    /** 当前这首的完整路径（给 OBS 元数据页用）；没在播就是空串 */
    public String nowPath() { return trackPath(idx); }

    private static String json(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c < 0x20) b.append(' ');
            else b.append(c);
        }
        return b.toString();
    }
}
