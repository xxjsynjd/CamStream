package com.xxjsynjd.remotecam;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.OutputStream;

/**
 * 手机麦克风输入：AudioRecord 采 MIC → 重采样成 48k/双声道/16bit LE → 环形缓冲，
 * 由 HttpServer 的 GET /api/mic 按 50ms 一块（19200 字节）吐给 OBS 插件。
 *
 * 和 Player 一样：默认绝不写 AudioTrack，声音只走网络；只有用户在音频区手动开「监听」才出声。
 */
public final class Mic {

    public static final int RATE = 48000;
    public static final int CH = 2;
    private static final int SRC_RATE = 44100;
    private static final int CAP = RATE * CH * 2;         /* 2 秒余量 */

    private static Mic inst;

    private final short[] ring = new short[CAP];
    private int rPos, wPos, count;

    private volatile boolean running;
    private Thread worker;
    private AudioRecord rec;

    private Mic() { }

    public static synchronized Mic get() {
        if (inst == null) inst = new Mic();
        return inst;
    }

    /** 开关状态（不看实例是否存在，服务没起时也算关） */
    public static synchronized boolean isOn() {
        return inst != null && inst.running;
    }

    public static synchronized void stopAll() {
        if (inst != null) inst.stop();
    }

    public synchronized boolean running() { return running; }

    /** 采样率 / 声道，供 HTTP 头拼 Content-Type */
    public static int rate() { return RATE; }

    /**
     * 打开麦克风。没给 RECORD_AUDIO 权限时只记日志、保持关闭，不抛异常。
     */
    public synchronized void start(android.content.Context ctx) {
        if (running) return;
        if (ctx == null) return;
        try {
            if (ctx.checkSelfPermission("android.permission.RECORD_AUDIO")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                DiagLog.log("麦克风：没有 RECORD_AUDIO 权限，保持关闭");
                return;
            }
        } catch (Throwable t) {
            DiagLog.log("麦克风：权限检查失败 " + t);
        }

        running = true;
        rPos = wPos = count = 0;
        worker = new Thread(new Runnable() {
            @Override
            public void run() { loop(); }
        }, "cam-mic");
        worker.setDaemon(true);
        worker.start();
        DiagLog.log("麦克风：已开启（" + SRC_RATE + "Hz → " + RATE
                + "Hz 双声道 16bit，走 /api/mic）");
    }

    public synchronized void stop() {
        if (!running && worker == null) return;
        running = false;
        notifyAll();
        AudioRecord r = rec;
        rec = null;
        if (r != null) {
            try { r.stop(); } catch (Throwable ignored) { }
            try { r.release(); } catch (Throwable ignored) { }
        }
        Thread w = worker;
        worker = null;
        if (w != null && w != Thread.currentThread()) {
            try { w.join(300); } catch (Throwable ignored) { }
        }
        DiagLog.log("麦克风：已关闭");
    }

    /* ---------------- 采集线程 ---------------- */

    private void loop() {
        int min = AudioRecord.getMinBufferSize(SRC_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) min = SRC_RATE / 5 * 2;
        int bufBytes = Math.max(min * 2, SRC_RATE / 5 * 2);

        AudioRecord r;
        try {
            r = new AudioRecord(MediaRecorder.AudioSource.MIC, SRC_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes);
        } catch (Throwable t) {
            DiagLog.log("麦克风：AudioRecord 创建失败 " + t);
            running = false;
            return;
        }
        if (r.getState() != AudioRecord.STATE_INITIALIZED) {
            DiagLog.log("麦克风：AudioRecord 初始化失败（可能被别的应用占用）");
            r.release();
            running = false;
            return;
        }

        rec = r;
        try {
            r.startRecording();
        } catch (Throwable t) {
            DiagLog.log("麦克风：startRecording 失败 " + t);
            r.release();
            rec = null;
            running = false;
            return;
        }

        short[] in = new short[SRC_RATE / 50];      /* 20ms 一块 */
        short[] out = new short[in.length * RATE / SRC_RATE + 8];
        short prev = 0;
        double t = 0.0;                              /* 到下一个输出点的剩余量 */
        final double step = (double) SRC_RATE / RATE;

        while (running) {
            int n;
            try {
                n = r.read(in, 0, in.length);
            } catch (Throwable e) {
                DiagLog.log("麦克风：读取失败 " + e);
                break;
            }
            if (n <= 0) {
                try { Thread.sleep(5); } catch (Throwable ignored) { }
                continue;
            }

            /* 44.1k → 48k 线性插值，再复制成双声道 */
            int oc = 0;
            for (int i = 0; i < n; i++) {
                short cur = in[i];
                while (t < 1.0) {
                    short v = (short) Math.round(prev + (cur - prev) * t);
                    if (oc + 2 > out.length) break;
                    out[oc++] = v;
                    out[oc++] = v;
                    t += step;
                }
                t -= 1.0;
                prev = cur;
            }
            if (oc > 0) {
                /* 进总线：算电平（OBS 口径的 post-fader）、灌监听环 */
                AudioBus.get().tap(AudioBus.MIC, out, oc);
                push(out, oc);
            }
        }

        try { r.stop(); } catch (Throwable ignored) { }
        try { r.release(); } catch (Throwable ignored) { }
        if (rec == r) rec = null;
        running = false;
    }

    /* ---------------- 环形缓冲 ---------------- */

    private synchronized void push(short[] a, int len) {
        for (int i = 0; i < len; i++) {
            if (count >= CAP) {                 /* 满则丢最旧，保证低延迟 */
                rPos = (rPos + 1) % CAP;
                count--;
            }
            ring[wPos] = a[i];
            wPos = (wPos + 1) % CAP;
            count++;
        }
        notifyAll();
    }

    private synchronized short[] take(int frames, int timeoutMs) {
        int need = frames * CH;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (count < need) {
            if (!running && count == 0) return null;
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) return null;
            try {
                wait(left);
            } catch (Throwable e) {
                return null;
            }
        }
        short[] o = new short[need];
        for (int i = 0; i < need; i++) {
            o[i] = ring[rPos];
            rPos = (rPos + 1) % CAP;
        }
        count -= need;
        return o;
    }

    /** 裸 PCM 写出，50ms 一块（4800 帧 = 19200 字节），断连即返回 */
    public void stream(OutputStream outStream) {
        while (running || count > 0) {
            short[] buf = take(RATE / 20, 120);   /* 50ms 一块 */
            if (buf == null) {
                if (!running) break;      /* 关掉了就别在这儿空转 */
                continue;
            }
            /* 输出模式关掉或静音时发静音而不是断流：OBS 那边的音频源不会掉线 */
            if (!AudioBus.get().shapeOut(AudioBus.MIC, buf, buf.length)) {
                java.util.Arrays.fill(buf, (short) 0);
            }
            byte[] b = new byte[buf.length * 2];
            for (int i = 0; i < buf.length; i++) {
                b[i * 2] = (byte) (buf[i] & 0xff);
                b[i * 2 + 1] = (byte) ((buf[i] >> 8) & 0xff);
            }
            try {
                outStream.write(b);
                outStream.flush();
            } catch (Throwable th) {
                return;
            }
        }
    }
}
