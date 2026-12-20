package com.xxjsynjd.remotecam;

import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 视频文件来源：把文件夹里的视频当成「摄像头」。
 *
 * 解码不用 Surface（这台机的 MediaCodec 给 Surface 会抛无消息 IAE），
 * 直接 configure(null, null, 0)，输出用 getOutputImage() 拿 YUV_420_888，
 * 再走和 CameraCore 同一套 NV21 → YuvImage → JPEG，帧往 /video 那条链路扔。
 *
 * 播放节奏按 pts 对齐（不按解码速度跑），帧率上限由 maxFps 控制。
 * 一个文件播完自动切下一个，整夹播完回到第一个。
 */
public class VideoSource {

    /** 音轨出口：每换一个文件就给一个新的 Pcm，由宿主接到 /api/audio */
    public interface AudioSink {
        void onAudio(Pcm pcm);
    }

    public interface Listener {
        void onFrame(byte[] jpeg);
        void onFile(String name, int index, int total);
        void onError(String why);
    }

    private static final String[] EXT = {
            ".mp4", ".m4v", ".mkv", ".webm", ".ts", ".m2ts", ".mov", ".avi",
            ".3gp", ".flv", ".mpg", ".mpeg"
    };

    private final Listener cb;
    private final AudioSink audio;
    private Pcm pcm;
    private volatile boolean run = true;
    private Thread th;
    private volatile String cur = "";
    private volatile String dir = "";
    private int quality = 80;
    private int maxFps = 15;
    private int rot = 0;
    private volatile long lastFrameAt;

    public VideoSource(Listener l) { this(l, null); }

    public VideoSource(Listener l, AudioSink a) { cb = l; audio = a; }

    public String current() { return cur; }
    public String folder() { return dir; }
    public long lastFrameAt() { return lastFrameAt; }
    public boolean running() { return run && th != null && th.isAlive(); }

    public void stop() {
        run = false;
        Thread t = th;
        th = null;
        if (t != null) t.interrupt();
    }

    public void start(final String folder, final int quality, final int maxFps, final int rot) {
        stop();
        run = true;
        dir = folder == null ? "" : folder;
        this.quality = quality;
        this.maxFps = Math.max(1, maxFps);
        this.rot = rot;
        th = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "dvd");
        th.start();
    }

    private void loop() {
        List<File> files = listVideos(new File(dir));
        if (files.isEmpty()) {
            cb.onError("文件夹里没有视频：" + dir);
            return;
        }
        int i = 0;
        while (run) {
            File f = files.get(i);
            cur = f.getName();
            cb.onFile(f.getName(), i, files.size());
            DiagLog.log("DVD 播放 " + (i + 1) + "/" + files.size() + "：" + f.getName());
            try {
                playOne(f);
            } catch (Throwable t) {
                cb.onError("解码 " + f.getName() + " 失败：" + t);
                DiagLog.log("DVD 解码失败 " + f.getName() + "：" + t);
            }
            if (!run) break;
            i = (i + 1) % files.size();
        }
    }

    private static List<File> listVideos(File d) {
        List<File> out = new ArrayList<File>();
        File[] fs = d.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (!f.isFile()) continue;
            String n = f.getName().toLowerCase();
            for (String e : EXT) {
                if (n.endsWith(e)) { out.add(f); break; }
            }
        }
        File[] arr = out.toArray(new File[0]);
        Arrays.sort(arr, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        return new ArrayList<File>(Arrays.asList(arr));
    }

    /** 放一个文件直到放完／被叫停 */
    private void playOne(File f) throws Exception {
        startAudio(f);
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        Image img = null;
        try {
            ex.setDataSource(f.getAbsolutePath());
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
            if (ti < 0) return;

            ex.selectTrack(ti);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long t0 = -1;
            long frameGap = 1000L / Math.max(1, maxFps);
            long lastEmit = 0;
            boolean inputDone = false;

            while (run) {
                if (!inputDone) {
                    int in = dec.dequeueInputBuffer(2000);
                    if (in >= 0) {
                        ByteBuffer buf = dec.getInputBuffer(in);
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
                            if (now > target + 250) t0 -= (now - target);       /* 落后太多就重新对齐，别越拖越久 */
                            else if (target > now) SystemClock.sleep(Math.min(300, target - now));
                            if (lastEmit == 0 || now - lastEmit >= frameGap - 4) {
                                byte[] jpeg = toJpeg(img, quality, rot);
                                if (jpeg != null) {
                                    lastEmit = now;
                                    lastFrameAt = System.currentTimeMillis();
                                    cb.onFrame(jpeg);
                                }
                            }
                        }
                    }
                    dec.releaseOutputBuffer(out, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    DiagLog.log("DVD 输出格式：" + dec.getOutputFormat());
                }
            }
        } finally {
            if (img != null) { try { img.close(); } catch (Throwable ignored) { } }
            if (dec != null) {
                try { dec.stop(); } catch (Throwable ignored) { }
                try { dec.release(); } catch (Throwable ignored) { }
            }
            try { ex.release(); } catch (Throwable ignored) { }
            stopAudio();
        }
    }

    /** 音轨：和画面并行解同一个文件，解出 48k/双声道/16bit 直接给 /api/audio */
    private void startAudio(File f) {
        stopAudio();
        if (audio == null) return;
        try {
            pcm = new Pcm(f, null);
            pcm.start();
            audio.onAudio(pcm);
            DiagLog.log("DVD 音轨接入：" + f.getName());
        } catch (Throwable t) {
            DiagLog.log("DVD 音轨失败（无音轨或格式不支持）：" + f.getName() + " " + t);
            pcm = null;
        }
    }

    private void stopAudio() {
        Pcm p = pcm;
        pcm = null;
        if (p != null) {
            try { p.close(); } catch (Throwable ignored) { }
        }
    }

    /** YUV_420_888 -> NV21 -> JPEG（与 CameraCore 同一套；PlayerVideo 也复用） */
    public static byte[] toJpeg(Image img, int quality, int rot) {
        int w = img.getWidth(), h = img.getHeight();
        Image.Plane[] ps = img.getPlanes();
        ByteBuffer yB = ps[0].getBuffer(), uB = ps[1].getBuffer(), vB = ps[2].getBuffer();
        int yRow = ps[0].getRowStride(), yPix = ps[0].getPixelStride();
        int uvRow = ps[1].getRowStride(), uvPix = ps[1].getPixelStride();

        byte[] nv21 = new byte[w * h * 3 / 2];
        int pos = 0;
        if (yPix == 1) {
            for (int row = 0; row < h; row++) {
                yB.position(row * yRow);
                yB.get(nv21, pos, w);
                pos += w;
            }
        } else {
            for (int row = 0; row < h; row++) {
                for (int col = 0; col < w; col++) {
                    nv21[pos + col] = yB.get(row * yRow + col * yPix);
                }
                pos += w;
            }
        }
        int uvH = h / 2, uvW = w / 2;
        for (int row = 0; row < uvH; row++) {
            int base = row * uvRow;
            for (int col = 0; col < uvW; col++) {
                int idx = base + col * uvPix;
                nv21[pos++] = vB.get(idx);
                nv21[pos++] = uB.get(idx);
            }
        }

        int ow = w, oh = h;
        if (rot != 0) {
            nv21 = rotateNV21(nv21, w, h, rot);
            if (rot % 180 != 0) { ow = h; oh = w; }
        }
        android.graphics.YuvImage yu = new android.graphics.YuvImage(
                nv21, android.graphics.ImageFormat.NV21, ow, oh, null);
        ByteArrayOutputStream bos = new ByteArrayOutputStream(ow * oh / 4);
        yu.compressToJpeg(new android.graphics.Rect(0, 0, ow, oh), quality, bos);
        return bos.toByteArray();
    }

    /** NV21 顺时针旋转（90/180/270 生效，其他角度原样返回） */
    private static byte[] rotateNV21(byte[] src, int w, int h, int deg) {
        byte[] out = new byte[src.length];
        int idx = 0;
        if (deg == 90) {
            for (int x = 0; x < w; x++) {
                for (int y = h - 1; y >= 0; y--) out[idx++] = src[y * w + x];
            }
            for (int x = 0; x < w / 2; x++) {
                for (int y = h / 2 - 1; y >= 0; y--) {
                    int s = w * h + (y * w / 2 + x) * 2;
                    out[idx++] = src[s];
                    out[idx++] = src[s + 1];
                }
            }
            return out;
        }
        if (deg == 180) {
            for (int i = src.length - 2; i >= 0; i -= 2) {
                out[idx++] = src[i];
                out[idx++] = src[i + 1];
            }
            return out;
        }
        if (deg == 270) {
            for (int x = w - 1; x >= 0; x--) {
                for (int y = 0; y < h; y++) out[idx++] = src[y * w + x];
            }
            for (int x = w / 2 - 1; x >= 0; x--) {
                for (int y = 0; y < h / 2; y++) {
                    int s = w * h + (y * w / 2 + x) * 2;
                    out[idx++] = src[s];
                    out[idx++] = src[s + 1];
                }
            }
            return out;
        }
        System.arraycopy(src, 0, out, 0, src.length);
        return out;
    }
}
