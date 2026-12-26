package com.xxjsynjd.remotecam;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;

/**
 * PCM 播放引擎：自己解封装 + 解码成 PCM，绝不写 AudioTrack。
 *
 * 默认手机不出声 —— 声音只往 /api/audio 送，由 OBS 那边的插件当音频源放；
 * 只有用户在音频区手动开「监听」时，才会另走 AudioTrack 出声。
 * 输出统一成 48 kHz / 双声道 / 16 bit 小端交错，插件端不用再重采样。
 *
 * 缓冲满了就丢最老的（没人拉流时按 1x 速度往前跑，进度不会卡住）；
 * 音频线程只看这几个 volatile 字段，seek / 音量 / 暂停都是打标记不抢锁。
 */
public class Pcm {

    public static final int RATE = 48000;
    public static final int CH = 2;

    private static final int MAX_FRAMES = RATE * 3;   /* 3 秒就够，别攒 */

    private final File file;

    private volatile boolean run = true;
    private volatile boolean ownerClosed;   /* 被 Player 主动关掉：不算自然播完，别触发连播 */
    private volatile boolean paused;
    private volatile boolean eof;
    private volatile long posMs;
    private volatile long durMs;
    private volatile long seekReq = -1;
    private volatile float vol = 1f;

    private final ArrayDeque<short[]> q = new ArrayDeque<short[]>();
    private int qFrames;
    private long dropFrames;

    private final Runnable onEof;
    private Thread th;

    /** 媒体源属性：用第几条音轨、要不要优先硬件解码 */
    private final int audioTrackIdx;
    private final boolean preferHw;
    /** 源属性里的「使用下列 FFmpeg 选项」：非空就走内置 ffmpeg（Termux 同款做法） */
    private final android.content.Context fctx;
    private final String ffOpts;
    /** 当前 ffmpeg 进程：seek / 切歌时要 destroy 一下，否则 read 卡在管道上不返回 */
    private volatile Process proc;

    /** 这条 Pcm 挂音频总线哪一路：麦克风 0、主播放器 1、再添加的实例 2… */
    private int src = AudioBus.PLAYER;

    public Pcm(File f, Runnable eofCallback) {
        this(f, eofCallback, 0, true);
    }

    public Pcm(File f, Runnable eofCallback, int trackIdx, boolean hw) {
        this(f, eofCallback, trackIdx, hw, null, "");
    }

    public Pcm(File f, Runnable eofCallback, int trackIdx, boolean hw,
               android.content.Context c, String ffmpegOpts) {
        file = f;
        onEof = eofCallback;
        audioTrackIdx = Math.max(0, trackIdx);
        preferHw = hw;
        fctx = c;
        ffOpts = ffmpegOpts == null ? "" : ffmpegOpts.trim();
    }

    public Pcm(File f, Runnable eofCallback, int trackIdx, boolean hw,
               android.content.Context c, String ffmpegOpts, int busSrc) {
        this(f, eofCallback, trackIdx, hw, c, ffmpegOpts);
        src = busSrc;
    }

    public void start() {
        th = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "pcm-" + file.getName());
        th.start();
    }

    public void close() {
        ownerClosed = true;
        run = false;
        Process p0 = proc;
        if (p0 != null) { try { p0.destroy(); } catch (Throwable ignored) { } }
        Thread t = th;
        if (t != null) {
            try { t.join(300); } catch (Throwable ignored) { }
        }
        th = null;
    }

    public void pause(boolean p) {
        paused = p;
        /* 暂停立刻安静：监听环和 AudioTrack 里还压着几十毫秒的旧块，
           不清的话听感就是「按了暂停还拖着尾音」 */
        if (p) {
            try {
                AudioBus.get().setSrcSilent(src, true);
                AudioBus.get().flushMonitor(src);
            } catch (Throwable ignored) { }
            synchronized (this) { q.clear(); qFrames = 0; }
        } else {
            try { AudioBus.get().setSrcSilent(src, false); } catch (Throwable ignored) { }
            wakeT0 = -1;                 /* 恢复时重算时基，见 loop 里 */
        }
    }

    private volatile long wakeT0 = -1;
    public boolean isPaused() { return paused; }
    public void setVolume(int v) { vol = Math.max(0, Math.min(100, v)) / 100f; }
    public void seek(long ms) {
        seekReq = Math.max(0, ms);
        Process p0 = proc;
        if (p0 != null) { try { p0.destroy(); } catch (Throwable ignored) { } }
        try { AudioBus.get().flushMonitor(src); } catch (Throwable ignored) { }
    }
    public long posMs() { return posMs; }
    public long durMs() { return durMs; }
    public boolean eof() { return eof; }
    public long dropped() { return dropFrames; }

    /** 扔掉积压：新客户端接进来时先清空，免得一上来先播 3 秒旧数据 */
    public synchronized void discard() {
        q.clear();
        qFrames = 0;
        notifyAll();
    }

    /** 取一帧（CH 声道）音频，最多等 waitMs；没数据返回 null */
    public synchronized short[] take(int frames, int waitMs) {
        long end = System.currentTimeMillis() + Math.max(0, waitMs);
        while (qFrames < frames) {
            if (eof || !run) break;
            long left = end - System.currentTimeMillis();
            if (left <= 0) break;
            try { wait(left); } catch (Throwable ignored) { }
        }
        if (qFrames <= 0) return null;
        int n = Math.min(frames, qFrames);
        short[] out = new short[n * CH];
        int got = 0;
        while (got < n) {
            short[] head = q.poll();
            if (head == null) break;
            int take = Math.min(head.length / CH, n - got);
            System.arraycopy(head, 0, out, got * CH, take * CH);
            if (take < head.length / CH) {
                int rest = head.length - take * CH;
                short[] tail = new short[rest];
                System.arraycopy(head, take * CH, tail, 0, rest);
                q.offerFirst(tail);
            }
            got += take;
        }
        qFrames -= got;
        notifyAll();
        if (got == 0) return null;
        if (got < n) {
            short[] trim = new short[got * CH];
            System.arraycopy(out, 0, trim, 0, got * CH);
            return trim;
        }
        return out;
    }

    private synchronized void push(short[] buf) {
        int frames = buf.length / CH;
        q.offer(buf);
        qFrames += frames;
        while (qFrames > MAX_FRAMES && !q.isEmpty()) {
            short[] old = q.poll();
            if (old == null) break;
            qFrames -= old.length / CH;
            dropFrames += old.length / CH;
        }
        notifyAll();
    }

    /**
     * 按「优先硬件解码」挑解码器：挑不到就退回系统默认。
     * OBS 里这个开关默认开着，关掉时走软解（省得某些机器的硬解色彩/采样率不老实）。
     */
    private static MediaCodec createDecoder(String mime, boolean preferHw) {
        try {
            android.media.MediaCodecList list =
                    new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS);
            MediaCodec fallback = null;
            for (android.media.MediaCodecInfo ci : list.getCodecInfos()) {
                if (ci.isEncoder()) continue;
                boolean typeOk = false;
                String[] types = ci.getSupportedTypes();
                if (types != null) for (String t : types) {
                    if (t != null && t.equalsIgnoreCase(mime)) { typeOk = true; break; }
                }
                if (!typeOk) continue;
                boolean sw;
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    sw = ci.isSoftwareOnly();
                } else {
                    String n = ci.getName() == null ? "" : ci.getName().toLowerCase();
                    sw = n.startsWith("omx.google.") || n.contains(".sw.") || n.contains("software");
                }
                if (preferHw != sw) {
                    try {
                        return MediaCodec.createByCodecName(ci.getName());
                    } catch (Throwable ignored) { }
                }
                if (fallback == null) {
                    try {
                        fallback = MediaCodec.createByCodecName(ci.getName());
                    } catch (Throwable ignored) { }
                }
            }
            if (fallback != null) return fallback;
        } catch (Throwable ignored) { }
        try {
            return MediaCodec.createDecoderByType(mime);
        } catch (Throwable t) {
            throw new RuntimeException(t);      /* 交给 loop 的 catch 统一记日志 */
        }
    }

    /* ---------------- 解码 ---------------- */

    private void loop() {
        /* 源属性勾了「使用下列 FFmpeg 选项」：不再走 MediaCodec，交给内置 ffmpeg */
        if (ffOpts.length() > 0 && fctx != null && Ffmpeg.runnable(fctx)) {
            ffmpegLoop();
            return;
        }
        MediaExtractor ex = null;
        MediaCodec dec = null;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(file.getAbsolutePath());
            /* 先把这个文件里所有音轨列出来，属性页选的第几轨就取第几轨 */
            java.util.List<Integer> audioTracks = new java.util.ArrayList<Integer>();
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat mf = ex.getTrackFormat(i);
                String mime = mf.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) audioTracks.add(i);
            }
            if (audioTracks.isEmpty()) {
                DiagLog.log("没有音轨：" + file.getName());
                eof = true;
                fireEof();
                return;
            }
            int pick = Math.min(audioTrackIdx, audioTracks.size() - 1);
            int track = audioTracks.get(pick);
            MediaFormat fmt = ex.getTrackFormat(track);
            ex.selectTrack(track);
            durMs = fmt.containsKey(MediaFormat.KEY_DURATION)
                    ? fmt.getLong(MediaFormat.KEY_DURATION) / 1000 : 0;

            String mime = fmt.getString(MediaFormat.KEY_MIME);
            int srcRate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int srcCh = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : CH;
            dec = createDecoder(mime, preferHw);
            dec.configure(fmt, null, null, 0);
            dec.start();
            DiagLog.log("解码：" + file.getName() + " " + srcRate + "Hz/" + srcCh + "ch");

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inDone = false, outDone = false;
            double carry = 0;                    /* 重采样相位：负值表示跨块 */
            float[] prev = new float[CH];
            long framesOut = 0;
            long baseMs = 0;      /* 本段起点：seek 到 60s 后，位置要在这个基准上累加 */
            long wallBase = System.currentTimeMillis();
            int dbgIn = 0, dbgOut = 0;

            while (run && !outDone) {
                long sk = seekReq;
                if (sk >= 0) {
                    seekReq = -1;
                    try {
                        ex.seekTo(sk * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                        dec.flush();
                    } catch (Throwable t) { DiagLog.log("seek 失败：" + t); }
                    synchronized (this) { q.clear(); qFrames = 0; }
                    inDone = false;
                    carry = 0;
                    prev[0] = prev[1] = 0;
                    framesOut = 0;
                    baseMs = sk;
                    wallBase = System.currentTimeMillis();
                    posMs = sk;
                    DiagLog.log("跳到 " + (sk / 1000) + "s：" + file.getName());
                }

                if (paused) {
                    try { Thread.sleep(30); } catch (Throwable ignored) { }
                    continue;
                }
                if (wakeT0 < 0) {
                    /* 刚从暂停里回来：wallBase 还停在暂停那一刻，due 早就过期了，
                       不管的话一恢复就全速解码「快进」。这里把时基重新钉到当前帧位置。
                       顺带把解码器前面攒的那几帧丢掉，从下一帧开始。 */
                    wakeT0 = System.currentTimeMillis();
                    wallBase = wakeT0 - framesOut * 1000L / RATE;
                }

                if (!inDone) {
                    int iq = dec.dequeueInputBuffer(8000);
                    if (iq >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(iq);
                        if (ib != null) ib.clear();
                        int sz = ib == null ? -1 : ex.readSampleData(ib, 0);
                        if (dbgIn++ < 4) {
                            DiagLog.log("IN iq=" + iq + " sz=" + sz + " track="
                                    + ex.getSampleTrackIndex() + " t=" + ex.getSampleTime());
                        }
                        if (sz < 0) {
                            dec.queueInputBuffer(iq, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            dec.queueInputBuffer(iq, 0, sz, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }

                int oi = dec.dequeueOutputBuffer(info, 8000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                        srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                        srcCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    DiagLog.log("解码输出格式： " + srcRate + "Hz/" + srcCh + "ch");
                }
                if (oi >= 0) {
                    if (dbgOut++ < 4) {
                        DiagLog.log("OUT oi=" + oi + " size=" + info.size + " flags="
                                + info.flags + " rate=" + srcRate + " ch=" + srcCh);
                    }
                    ByteBuffer ob = dec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        short[] s = toShorts(ob);
                        int n = s.length / srcCh;
                        if (n > 0) {
                            short[] out = resample(s, n, srcCh, srcRate, prev, carry);
                            /* carry 的更新在 resample 里通过数组回写 */
                            carry = carryPhase[0];
                            if (out.length > 0) {
                                applyVol(out);
                                /* 进音频总线：电平表 + 监听环（音量滑块之后，跟 OBS 的 post-fader 一致） */
                                AudioBus.get().tap(src, out, out.length);
                                push(out);
                                framesOut += out.length / CH;
                                /* 早前漏了 baseMs：seek 过之后这里从 0 重新数，
                                   表现就是「时间跳过去了，进度条却回到原点」 */
                                posMs = baseMs + (long) (framesOut * 1000L / RATE);
                                /* 按 1x 实时速度产出：不然解码器几秒钟就把整首解完，
                                   缓冲全被丢掉，进度也一路狂跑 */
                                long due = wallBase + framesOut * 1000L / RATE;
                                long nap = due - System.currentTimeMillis();
                                if (nap > 2 && nap < 600) {
                                    try { Thread.sleep(nap); } catch (Throwable ignored) { }
                                } else if (nap < -150) {
                                    /* 落后超过 150 ms 就别再追了：追就是「无缘无故快进」 */
                                    wallBase = System.currentTimeMillis() - framesOut * 1000L / RATE;
                                }
                            }
                        }
                    }
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    dec.releaseOutputBuffer(oi, false);
                    if (eos) { outDone = true; }
                }
            }

            eof = true;
            if (ownerClosed) {
                DiagLog.log("停止：" + file.getName() + "（被切歌打断，不解码到底）");
            } else {
                posMs = durMs > 0 ? durMs : posMs;
                DiagLog.log("播放完：" + file.getName() + "（丢帧 " + dropFrames + "）");
                fireEof();
            }
        } catch (Throwable t) {
            DiagLog.log("解码出错：" + t + " file=" + file.getName());
            eof = true;
        } finally {
            try { if (dec != null) { dec.stop(); dec.release(); } } catch (Throwable ignored) { }
            try { if (ex != null) ex.release(); } catch (Throwable ignored) { }
        }
    }

    /**
     * 内置 ffmpeg 出 PCM 的播放分支。
     * ffmpeg 那边已经统一成 48k / 双声道 / s16le，这里只负责按 1x 节拍把字节
     * 变成 short[] 进同一套总线；seek 就杀掉进程带 -ss 重开。
     */
    private void ffmpegLoop() {
        Process pr = null;
        java.io.InputStream is = null;
        long startMs = 0;
        long framesOut = 0;
        long wallBase = System.currentTimeMillis();
        byte[] raw = new byte[16384];
        byte[] rest = new byte[0];
        try {
            durMs = probeDuration();
            DiagLog.log("FFmpeg 模式：" + file.getName() + " 选项「" + ffOpts + "」");
            while (run) {
                long sk = seekReq;
                if (sk >= 0) {
                    seekReq = -1;
                    closeProc(pr);
                    pr = null;
                    is = null;
                    synchronized (this) { q.clear(); qFrames = 0; }
                    startMs = sk;
                    framesOut = 0;
                    wallBase = System.currentTimeMillis();
                    posMs = sk;
                    DiagLog.log("跳到 " + (sk / 1000) + "s（ffmpeg）：" + file.getName());
                }
                if (pr == null) {
                    pr = Ffmpeg.openPcm(fctx, file, ffOpts, startMs);
                    proc = pr;
                    is = pr.getInputStream();
                    drainStderr(pr);
                }
                if (paused) {
                    try { Thread.sleep(30); } catch (Throwable ignored) { }
                    continue;
                }
                int n = is.read(raw);
                if (n < 0) {
                    if (!run) break;                 /* close 打断 */
                    if (seekReq >= 0) continue;      /* seek 打断：回顶部带 -ss 重开 */
                    break;                           /* 正常放完 */
                }
                if (n == 0) continue;
                /* 4 字节一帧（2 声道 × 16bit），奇数尾巴留到下一轮拼 */
                byte[] buf;
                if (rest.length > 0) {
                    buf = new byte[rest.length + n];
                    System.arraycopy(rest, 0, buf, 0, rest.length);
                    System.arraycopy(raw, 0, buf, rest.length, n);
                } else {
                    buf = java.util.Arrays.copyOf(raw, n);
                }
                int usable = buf.length - (buf.length % 4);
                rest = usable == buf.length ? new byte[0]
                        : java.util.Arrays.copyOfRange(buf, usable, buf.length);
                if (usable == 0) continue;
                short[] s = new short[usable / 2];
                java.nio.ByteBuffer.wrap(buf, 0, usable).order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer().get(s);
                applyVol(s);
                AudioBus.get().tap(src, s, s.length);
                push(s);
                framesOut += s.length / CH;
                posMs = startMs + framesOut * 1000L / RATE;
                long due = wallBase + framesOut * 1000L / RATE;
                long nap = due - System.currentTimeMillis();
                if (nap > 2 && nap < 600) {
                    try { Thread.sleep(nap); } catch (Throwable ignored) { }
                } else if (nap < -600) {
                    wallBase = System.currentTimeMillis() - framesOut * 1000L / RATE;
                }
            }
            int code = 0;
            try { if (pr != null) code = pr.waitFor(); } catch (Throwable ignored) { }
            eof = true;
            if (ownerClosed) {
                DiagLog.log("停止：" + file.getName() + "（被切歌打断）");
            } else {
                posMs = durMs > 0 ? durMs : posMs;
                DiagLog.log("播放完：" + file.getName() + "（ffmpeg，退出码 " + code + "）");
                fireEof();
            }
        } catch (Throwable t) {
            DiagLog.log("FFmpeg 播放出错：" + t + " file=" + file.getName());
            eof = true;
        } finally {
            proc = null;
            closeProc(pr);
        }
    }

    private void closeProc(Process pr) {
        if (pr == null) return;
        try { pr.destroy(); } catch (Throwable ignored) { }
        try { pr.getInputStream().close(); } catch (Throwable ignored) { }
    }

    /** stderr 单独线程读完写日志，别让 ffmpeg 因为管道写满卡住 */
    private void drainStderr(final Process pr) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                java.io.BufferedReader r = null;
                try {
                    r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(pr.getErrorStream()));
                    String line;
                    int c = 0;
                    while ((line = r.readLine()) != null) {
                        if (c++ < 40) DiagLog.log("ffmpeg: " + line);
                    }
                } catch (Throwable ignored) {
                } finally {
                    try { if (r != null) r.close(); } catch (Throwable ignored) { }
                }
            }
        }, "ffmpeg-err");
        t.setDaemon(true);
        t.start();
    }

    private long probeDuration() {
        android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
        try {
            mmr.setDataSource(file.getAbsolutePath());
            String d = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (d != null) return Long.parseLong(d);
        } catch (Throwable ignored) {
        } finally {
            try { mmr.release(); } catch (Throwable ignored) { }
        }
        return 0;
    }

    private void fireEof() {
        if (onEof != null) {
            try { onEof.run(); } catch (Throwable ignored) { }
        }
    }

    private static short[] toShorts(ByteBuffer b) {
        ByteBuffer le = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        short[] s = new short[le.remaining() / 2];
        le.asShortBuffer().get(s);
        return s;
    }

    /* resample 的相位要通过 carryPhase[0] 传回调用处 */
    private final double[] carryPhase = new double[1];

    /**
     * 任意采样率 / 声道 → 48 kHz 双声道，线性插值。
     * prev 存上一块最后两个声道值，carry 是相位（负数表示要借用 prev）。
     */
    private short[] resample(short[] src, int n, int ch, int rate,
                             float[] prev, double carryIn) {
        if (n <= 0) { carryPhase[0] = carryIn; return new short[0]; }
        double step = (double) rate / RATE;
        double p = carryIn;                       /* <0 表示从 prev 起步 */
        int maxOut = (int) ((n - p) / step) + 2;
        short[] out = new short[Math.max(0, maxOut) * CH];
        int o = 0;
        for (int k = 0; k < maxOut; k++) {
            int i0 = (int) Math.floor(p);
            float fr = (float) (p - i0);
            for (int c = 0; c < CH; c++) {
                float a, b;
                if (i0 < 0) { a = prev[c]; b = chSample(src, 0, ch, c); }
                else if (i0 >= n - 1) { a = chSample(src, n - 1, ch, c); b = a; }
                else { a = chSample(src, i0, ch, c); b = chSample(src, i0 + 1, ch, c); }
                out[o++] = (short) (a + (b - a) * fr);
            }
            p += step;
            if (p >= n) break;
        }
        /* 记下最后两个真实样本，下一块插值时用；相位换成相对下一块的负数 */
        if (n >= 1) {
            for (int c = 0; c < CH; c++) prev[c] = chSample(src, n - 1, ch, c);
        }
        carryPhase[0] = p - n;
        return o == out.length ? out : trim(out, o);
    }

    private static float chSample(short[] s, int frame, int ch, int c) {
        if (ch == 1) return s[frame];
        if (ch == 2) return s[frame * 2 + c];
        /* 多声道：取前两路，其余忽略 */
        return s[frame * ch + Math.min(c, ch - 1)];
    }

    private static short[] trim(short[] a, int n) {
        short[] r = new short[n];
        System.arraycopy(a, 0, r, 0, n);
        return r;
    }

    private void applyVol(short[] buf) {
        float v = vol;
        if (v >= 0.999f) return;
        for (int i = 0; i < buf.length; i++) buf[i] = (short) (buf[i] * v);
    }
}
