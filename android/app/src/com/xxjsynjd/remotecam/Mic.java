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
    /** 属性页显示用：实际开起来的 source / 采样率 */
    private static volatile String lastDesc = "";
    private Thread worker;
    private AudioRecord rec;
    /** 用户在设置里选的输入设备存档串（空=禁用，default=系统默认） */
    private String devToken = AudioDevs.DEFAULT;
    private android.content.Context devCtx;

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

    /** 属性页「设备」那一行：空串表示还没开过 */
    public static String describe() { return lastDesc; }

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
        try {
            devCtx = ctx.getApplicationContext();
            devToken = new Config(ctx).micDev();
        } catch (Throwable ignored) {
            devToken = AudioDevs.DEFAULT;
        }
        worker = new Thread(new Runnable() {
            @Override
            public void run() { loop(); }
        }, "cam-mic");
        worker.setDaemon(true);
        worker.start();
        DiagLog.log("麦克风：已开启（采集后统一转 " + RATE + "Hz 双声道 16bit，走 /api/mic）");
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

    /* 打开采集器：优先 UNPROCESSED（关掉厂商 AGC/降噪，电平才是真实输入），
       采样率优先 48k（省掉重采样），都不行再退回 MIC / 44.1k。
       返回实际采样率，0 表示都没开起来。 */
    private int openRecorder() {
        int[] rates = { RATE, SRC_RATE, 16000 };
        int[] srcs = { MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC };
        for (int ai = 0; ai < srcs.length; ai++) {
            int asrc = srcs[ai];
            for (int ri = 0; ri < rates.length; ri++) {
                int rate = rates[ri];
                int min = AudioRecord.getMinBufferSize(rate,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) continue;
                int bufBytes = Math.max(min * 2, rate / 5 * 2);
                AudioRecord r;
                try {
                    r = new AudioRecord(asrc, rate,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
                } catch (Throwable t) {
                    continue;
                }
                if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                    try { r.release(); } catch (Throwable ignored) { }
                    continue;
                }
                /* 指定输入设备：找不到就留在系统默认上，不阻断采集 */
                String devNote = "";
                try {
                    android.media.AudioDeviceInfo dev = AudioDevs.resolve(
                            AudioDevs.inputs(devCtx), devToken);
                    if (dev != null) {
                        boolean ok = AudioDevs.prefer(r, dev);
                        devNote = " · " + AudioDevs.label(dev) + (ok ? "" : "（指定失败，走默认）");
                    }
                } catch (Throwable t) {
                    DiagLog.log("麦克风：指定输入设备失败 " + t);
                }
                rec = r;
                lastDesc = (asrc == MediaRecorder.AudioSource.UNPROCESSED ? "UNPROCESSED" : "MIC")
                        + " · " + rate + " Hz 单声道 → " + RATE + " Hz 双声道" + devNote;
                DiagLog.log("麦克风：AudioRecord 就绪 source="
                        + (asrc == MediaRecorder.AudioSource.UNPROCESSED ? "UNPROCESSED" : "MIC")
                        + " " + rate + "Hz 单声道");
                return rate;
            }
        }
        return 0;
    }

    private void loop() {
        final int rate = openRecorder();
        if (rate == 0) {
            DiagLog.log("麦克风：AudioRecord 初始化失败（可能被别的应用占用）");
            running = false;
            return;
        }
        AudioRecord r = rec;
        try {
            r.startRecording();
        } catch (Throwable t) {
            DiagLog.log("麦克风：startRecording 失败 " + t);
            try { r.release(); } catch (Throwable ignored) { }
            rec = null;
            running = false;
            return;
        }

        final int block = Math.max(160, rate / 50);   /* 20ms 一块 */
        short[] in = new short[block];
        /* 每块最多吐 block*RATE/rate 个采样点，双声道 → 长度要乘 CH */
        short[] out = new short[block * RATE / rate * CH + 8];
        short prev = 0;
        double t = 0.0;                                /* 到下一个输出点的剩余量 */
        final double step = (double) rate / RATE;
        long nextLog = System.currentTimeMillis() + 2000;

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

            /* 任意采样率 → 48k 线性插值，再复制成双声道 */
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
            if (System.currentTimeMillis() >= nextLog) {
                nextLog = System.currentTimeMillis() + 2000;
                DiagLog.log("麦克风电平：" + String.format(java.util.Locale.US, "%.1f",
                        AudioBus.get().peakDbOf(AudioBus.MIC)) + " dBFS");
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

    /** 裸 PCM 写出，50ms 一块，断连即返回；rate/ch 为输出端要的采样率与声道 */
    public void stream(OutputStream outStream) {
        stream(outStream, Pcm.RATE, Pcm.CH);
    }

    public void stream(OutputStream outStream, int outRate, int outCh) {
        PcmOut cv = new PcmOut(outRate, outCh);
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
            short[] conv = cv.convert(buf, buf.length);
            if (conv == null || conv.length == 0) continue;
            byte[] b = new byte[conv.length * 2];
            for (int i = 0; i < conv.length; i++) {
                b[i * 2] = (byte) (conv[i] & 0xff);
                b[i * 2 + 1] = (byte) ((conv[i] >> 8) & 0xff);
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
