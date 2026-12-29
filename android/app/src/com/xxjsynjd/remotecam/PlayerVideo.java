package com.xxjsynjd.remotecam;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.io.File;

/**
 * APP 播放输出：跟着 APP 自己的播放器（Player）走，而不是自己扫文件夹。
 *
 * 和 VideoSource 的区别：
 *  - VideoSource（source=dvd）自己按文件夹顺序连播，APP 界面管不着；
 *  - 这里只解「播放器当前那一首」的画面，播放/暂停/上一首/下一首/拖动进度
 *    全部以 APP 界面为准：暂停就停帧（保留最后一帧），换曲自动重开，
 *    seek 后用播放器位置重新对齐，避免画面和声音各走各的。
 *
 * 解码路线与 VideoSource 一致（MediaCodec 不给 Surface，YUV_420_888 → NV21 → JPEG），
 * 出帧仍然进 latest/seq，/video 那条链路不用改。
 */
public class PlayerVideo {

    public interface Listener {
        void onFrame(byte[] jpeg);
        void onFile(String name);
        void onError(String why);
    }

    private static final long SYNC_TOLERANCE_MS = 1200;   /* 画面与声音差超过这个就重新对齐 */

    private final Listener cb;
    /** 跟随哪个播放器实例；null = 主播放器（原来那套行为） */
    private final Player bound;
    private volatile boolean run = true;
    private Thread th;
    private volatile String cur = "";
    private volatile long lastFrameAt;
    /** 心跳：有没有帧都刷新，宿主拿它区分「卡死」和「本来就没画面」 */
    private volatile long aliveAt;
    private int quality = 80;
    private int maxFps = 15;
    private int rot = 0;

    public PlayerVideo(Listener l) { cb = l; bound = null; }

    /** 绑定到场景里某一路播放器实例（player#2…），解的是它当前那一首的画面 */
    public PlayerVideo(Player p, Listener l) { cb = l; bound = p; }

    private Player player() { return bound != null ? bound : Player.peek(); }

    public String current() { return cur; }
    public long lastFrameAt() { return lastFrameAt; }
    public long aliveAt() { return aliveAt; }
    public boolean running() { return run && th != null && th.isAlive(); }

    public void stop() {
        run = false;
        Thread t = th;
        th = null;
        if (t != null) t.interrupt();
    }

    public void start(int quality, int maxFps, int rot) {
        stop();
        run = true;
        this.quality = quality;
        this.maxFps = Math.max(1, maxFps);
        this.rot = rot;
        th = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "appvideo");
        th.start();
    }

    private void loop() {
        String openedPath = "";
        while (run) {
            aliveAt = System.currentTimeMillis();
            Player pl = player();
            if (pl == null || !pl.isPlayingNow()) {
                /* 没在播：什么都不解，最后一帧留在 /video 上（相当于暂停画面） */
                SystemClock.sleep(300);
                continue;
            }
            String path = pl.trackPath(pl.index());
            if (path == null || path.isEmpty() || !new File(path).exists()) {
                SystemClock.sleep(500);
                continue;
            }
            if (!path.equals(openedPath)) {
                openedPath = path;
                cur = new File(path).getName();
                cb.onFile(cur);
                DiagLog.log("APP 播放输出：" + cur);
            }
            try {
                playOne(path, pl);
            } catch (Throwable t) {
                cb.onError("解码 " + cur + " 失败：" + t);
                DiagLog.log("APP 播放输出解码失败 " + cur + "：" + t);
                SystemClock.sleep(800);
            }
            /* playOne 正常返回（播完或被打断）后，如果播放器还停在同一首且还在播，
               说明已经到片尾——播放器那边会自己 next()，这里等着就好 */
        }
    }

    /** 解一首：每帧都与播放器状态对一次表 */
    private void playOne(String path, Player pl) throws java.io.IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        Image img = null;
        try {
            ex.setDataSource(path);
            int ti = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat m = ex.getTrackFormat(i);
                String mime = m.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    ti = i;
                    fmt = m;
                    break;
                }
            }
            if (ti < 0) {
                cb.onError("「" + cur + "」只有音轨，没有画面");
                DiagLog.log("APP 播放输出：这个文件没有视频轨，跳过解码（仍在放声音）");
                /* 没有画面就一直等着，别空转重试 */
                while (run && pl.isPlayingNow()
                        && path.equals(pl.trackPath(pl.index()))) {
                    aliveAt = System.currentTimeMillis();
                    SystemClock.sleep(400);
                }
                return;
            }

            ex.selectTrack(ti);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();

            /* 从播放器当前位置起步 */
            long startMs = pl.posMs();
            if (startMs > 300) {
                ex.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                dec.flush();
            }

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long t0 = -1;
            long frameGap = 1000L / Math.max(1, maxFps);
            long lastEmit = 0;
            boolean inputDone = false;

            while (run) {
                /* 播放器状态每帧对一次表：换曲 / 暂停 / 拖动进度 都要立刻响应 */
                if (!pl.isPlayingNow()) {
                    /* 暂停：不出帧，等恢复；中途换曲也在这里退出 */
                    while (run && !pl.isPlayingNow()
                            && path.equals(pl.trackPath(pl.index())))
                        SystemClock.sleep(150);
                    if (!path.equals(pl.trackPath(pl.index()))) return;
                    t0 = -1;                 /* 恢复后按新位置重新对时基 */
                    continue;
                }
                if (!path.equals(pl.trackPath(pl.index()))) return;

                long playerMs = pl.posMs();
                long shownMs = -1;           /* 当前解码位置（ms），用来发现拖动 */
                if (t0 > 0) shownMs = SystemClock.elapsedRealtime() - t0;

                /* 播放器跳了（拖动进度条 / 上一首按钮内部 seek）：重新定位 */
                if (shownMs > 0 && playerMs > 0
                        && Math.abs(playerMs - shownMs) > SYNC_TOLERANCE_MS) {
                    DiagLog.log("APP 播放输出：画面 " + shownMs + "ms 与播放器 "
                            + playerMs + "ms 偏差过大，重新对齐");
                    if (img != null) { img.close(); img = null; }
                    ex.seekTo(playerMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    dec.flush();
                    inputDone = false;
                    t0 = -1;
                    continue;
                }

                if (!inputDone) {
                    int in = dec.dequeueInputBuffer(2000);
                    if (in >= 0) {
                        java.nio.ByteBuffer buf = dec.getInputBuffer(in);
                        int n = ex.readSampleData(buf, 0);
                        if (n < 0) {
                            dec.queueInputBuffer(in, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = ex.getSampleTime();
                            dec.queueInputBuffer(in, 0, n, pts, 0);
                            ex.advance();
                        }
                    }
                }

                int out = dec.dequeueOutputBuffer(info, 4000);
                if (out >= 0) {
                    if (img != null) { img.close(); img = null; }
                    if (info.size != 0) {
                        img = dec.getOutputImage(out);
                        if (img != null) {
                            long ptsMs = info.presentationTimeUs / 1000;
                            if (t0 < 0) t0 = SystemClock.elapsedRealtime() - ptsMs;
                            long target = t0 + ptsMs;
                            long now = SystemClock.elapsedRealtime();
                            if (now > target + 250) t0 -= (now - target);
                            else if (target > now)
                                SystemClock.sleep(Math.min(200, target - now));
                            if (lastEmit == 0 || now - lastEmit >= frameGap - 4) {
                                byte[] jpeg = VideoSource.toJpeg(img, quality, rot);
                                if (jpeg != null) {
                                    lastEmit = now;
                                    lastFrameAt = System.currentTimeMillis();
                                    cb.onFrame(jpeg);
                                }
                            }
                        }
                    }
                    dec.releaseOutputBuffer(out, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0)
                        return;              /* 片尾：交给播放器 next() */
                } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    DiagLog.log("APP 播放输出格式：" + dec.getOutputFormat());
                }
            }
        } finally {
            if (img != null) { try { img.close(); } catch (Throwable ignored) { } }
            if (dec != null) {
                try { dec.stop(); } catch (Throwable ignored) { }
                try { dec.release(); } catch (Throwable ignored) { }
            }
            try { ex.release(); } catch (Throwable ignored) { }
        }
    }
}
