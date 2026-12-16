package com.xxjsynjd.remotecam;

import android.content.Context;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 手机媒体播放器：APP / 网页 / CLI(camctl) 共用同一套控制面。
 *
 * 曲库＝一个目录里的音频/视频文件（默认 /sdcard/Music，空则退 /sdcard/Download）。
 * 所有对 MediaPlayer 的操作都 post 到主线程，避免 Looper 线程问题；
 * 读取状态只用 volatile 字段 + getCurrentPosition，跨线程安全。
 */
public class Player {

    private static volatile Player inst;

    public static synchronized Player get(Context ctx) {
        if (inst == null) inst = new Player(ctx.getApplicationContext());
        return inst;
    }

    public static Player peek() { return inst; }

    private static final String[] EXT = {
        ".mp3", ".m4a", ".aac", ".wav", ".ogg", ".oga", ".flac", ".opus",
        ".mp4", ".m4v", ".mkv", ".webm", ".3gp", ".ts"
    };

    private final Context ctx;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<File> tracks = new ArrayList<File>();

    private volatile MediaPlayer mp;
    private volatile int idx = -1;
    private volatile int vol = 100;
    private volatile boolean playing;
    private volatile boolean wantPlay;
    private volatile long pendingSeekMs = -1;
    private volatile String dir = "";

    private Player(Context c) {
        ctx = c;
    }

    /* ---------------- 曲库 ---------------- */

    public synchronized void scan() {
        String d = new Config(ctx).playerDir();
        File f = new File(d);
        if (!f.isDirectory()) {
            File alt = new File("/sdcard/Download");
            if (alt.isDirectory()) f = alt;
        }
        dir = f.getAbsolutePath();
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
        if (idx >= tracks.size()) idx = tracks.isEmpty() ? -1 : 0;
        DiagLog.log("媒体库：" + tracks.size() + " 首 / " + dir);
    }

    public synchronized int count() { return tracks.size(); }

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
        if (tracks.isEmpty()) scan();
    }

    private void release() {
        MediaPlayer p = mp;
        mp = null;
        playing = false;
        if (p != null) {
            try { p.reset(); p.release(); } catch (Throwable ignored) { }
        }
    }

    /** 起一首：i<0 表示保持当前曲目 */
    public void play(final int index) {
        ui.post(new Runnable() {
            @Override public void run() {
                ensure();
                if (tracks.isEmpty()) { DiagLog.log("播放失败：曲库为空（" + dir + "）"); return; }
                int i = index < 0 ? (idx < 0 ? 0 : idx) : index;
                if (i < 0 || i >= tracks.size()) i = 0;
                release();
                idx = i;
                wantPlay = true;
                pendingSeekMs = -1;
                MediaPlayer p = new MediaPlayer();
                p.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC);
                p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                    @Override public void onPrepared(MediaPlayer m) {
                        applyVolume(m);
                        if (pendingSeekMs > 0) {
                            try { m.seekTo((int) pendingSeekMs); } catch (Throwable ignored) { }
                            pendingSeekMs = -1;
                        }
                        if (wantPlay) {
                            try { m.start(); playing = true; } catch (Throwable t) { DiagLog.log("播放失败：" + t); }
                        }
                    }
                });
                p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                    @Override public void onCompletion(MediaPlayer m) { next(); }
                });
                p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                    @Override public boolean onError(MediaPlayer m, int what, int extra) {
                        DiagLog.log("播放出错 what=" + what + " extra=" + extra + " file=" + trackName(idx));
                        playing = false;
                        return true;
                    }
                });
                mp = p;
                try {
                    p.setDataSource(trackPath(i));
                    p.prepareAsync();
                    DiagLog.log("播放：" + trackName(i) + "（" + (i + 1) + "/" + tracks.size() + "）");
                } catch (Throwable t) {
                    DiagLog.log("打不开媒体：" + t);
                    playing = false;
                }
            }
        });
    }

    private void applyVolume(MediaPlayer p) {
        try {
            float v = Math.max(0, Math.min(100, vol)) / 100f;
            p.setVolume(v, v);
        } catch (Throwable ignored) { }
    }

    public void pause() {
        ui.post(new Runnable() {
            @Override public void run() {
                wantPlay = false;
                MediaPlayer p = mp;
                if (p != null && playing) {
                    try { p.pause(); } catch (Throwable ignored) { }
                }
                playing = false;
            }
        });
    }

    public void resume() {
        ui.post(new Runnable() {
            @Override public void run() {
                MediaPlayer p = mp;
                if (p == null) { play(-1); return; }
                wantPlay = true;
                try { p.start(); playing = true; } catch (Throwable ignored) { }
            }
        });
    }

    public void stop() {
        ui.post(new Runnable() {
            @Override public void run() { wantPlay = false; release(); }
        });
    }

    public void next() {
        ui.post(new Runnable() {
            @Override public void run() {
                ensure();
                if (tracks.isEmpty()) return;
                int n = (idx < 0) ? 0 : (idx + 1) % tracks.size();
                play(n);
            }
        });
    }

    public void prev() {
        ui.post(new Runnable() {
            @Override public void run() {
                ensure();
                if (tracks.isEmpty()) return;
                int n = (idx <= 0) ? tracks.size() - 1 : idx - 1;
                play(n);
            }
        });
    }

    public void seek(final long ms) {
        ui.post(new Runnable() {
            @Override public void run() {
                MediaPlayer p = mp;
                if (p == null) { pendingSeekMs = ms; return; }
                try { p.seekTo((int) Math.max(0, ms)); } catch (Throwable ignored) { }
            }
        });
    }

    public void volume(final int v) {
        vol = Math.max(0, Math.min(100, v));
        ui.post(new Runnable() {
            @Override public void run() {
                MediaPlayer p = mp;
                if (p != null) applyVolume(p);
            }
        });
    }

    public int volumeValue() { return vol; }

    /* ---------------- 状态 ---------------- */

    private long pos() {
        MediaPlayer p = mp;
        if (p == null) return 0;
        try { return Math.max(0, p.getCurrentPosition()); } catch (Throwable t) { return 0; }
    }

    private long dur() {
        MediaPlayer p = mp;
        if (p == null) return 0;
        try { return Math.max(0, p.getDuration()); } catch (Throwable t) { return 0; }
    }

    public String statusJson() {
        int i = idx, n;
        String name;
        synchronized (this) {
            n = tracks.size();
            name = trackName(i);
            if (dir.length() == 0) scan();
        }
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"ok\":true,\"idx\":").append(i)
          .append(",\"count\":").append(n)
          .append(",\"file\":\"").append(json(name)).append("\"")
          .append(",\"dir\":\"").append(json(dir)).append("\"")
          .append(",\"pos\":").append(pos())
          .append(",\"dur\":").append(dur())
          .append(",\"playing\":").append(playing)
          .append(",\"vol\":").append(vol)
          .append("}");
        return sb.toString();
    }

    public String listJson() {
        synchronized (this) {
            if (tracks.isEmpty()) scan();
        }
        StringBuilder sb = new StringBuilder(220);
        sb.append("{\"ok\":true,\"dir\":\"").append(json(dir))
          .append("\",\"count\":").append(count())
          .append(",\"idx\":").append(idx)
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
