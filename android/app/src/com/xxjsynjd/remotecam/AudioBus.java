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
    public static final int SRC_COUNT = 2;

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

    private final boolean[] outOn = {true, true};
    private final boolean[] monOn = {false, false};
    private final boolean[] muted = {false, false};
    private final float[] gainDb = {0f, 0f};
    private final int[] syncMs = {0, 0};

    private SharedPreferences prefs;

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
        for (int i = 0; i < SRC_COUNT; i++) clipAt[i] = -100000L;
    }

    private void attach(Context ctx) {
        if (ctx == null || prefs != null) return;
        try {
            prefs = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
            for (int s = 0; s < SRC_COUNT; s++) {
                outOn[s] = prefs.getBoolean("out" + s, true);
                muted[s] = prefs.getBoolean("mute" + s, false);
                gainDb[s] = prefs.getFloat("gain" + s, 0f);
                syncMs[s] = prefs.getInt("sync" + s, 0);
                /* 监听不跨启动恢复：上次忘了关，下次一开 APP 就啸叫/漏音 */
                monOn[s] = false;
            }
        } catch (Throwable t) {
            DiagLog.log("音频总线：读偏好失败 " + t);
        }
    }

    private void save(int src) {
        if (prefs == null) return;
        try {
            prefs.edit()
                    .putBoolean("out" + src, outOn[src])
                    .putBoolean("mon" + src, monOn[src])
                    .putBoolean("mute" + src, muted[src])
                    .putFloat("gain" + src, gainDb[src])
                    .putInt("sync" + src, syncMs[src])
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 对外：开关 ---------------- */

    /** 输出模式：这一路送去 OBS */
    public boolean isOutput(int src) { return outOn[src]; }

    public void setOutput(int src, boolean on) {
        outOn[src] = on;
        save(src);
        DiagLog.log("音频总线：" + nameOf(src) + " 输出模式 " + (on ? "开" : "关"));
    }

    /** 监听模式：这一路在手机扬声器出声 */
    public boolean isMonitor(int src) { return monOn[src]; }

    public void setMonitor(int src, boolean on) {
        monOn[src] = on;
        save(src);
        if (on) startMonitor();
        else if (!monOn[MIC] && !monOn[PLAYER]) stopMonitor();
        DiagLog.log("音频总线：" + nameOf(src) + " 监听模式 " + (on ? "开" : "关"));
    }

    public boolean isMuted(int src) { return muted[src]; }

    public void setMuted(int src, boolean on) {
        muted[src] = on;
        save(src);
    }

    public float gainDb(int src) { return gainDb[src]; }

    public void setGainDb(int src, float db) {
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
        return src == MIC ? "麦克风" : "播放器";
    }

    /* ---------------- 采样入口：Mic / Pcm 的解码线程调 ---------------- */

    /**
     * 一路 48 kHz 双声道 16 bit 交错样本进来：算电平（按 OBS 的 post-fader 口径，
     * 也就是把增益和静音都算进去），顺便灌进监听环形缓冲。
     */
    public void tap(int src, short[] buf, int len) {
        if (buf == null || len < CH) return;
        int frames = len / CH;
        float g = muted[src] ? 0f : (float) Math.pow(10.0, gainDb[src] / 20.0);
        if (g < 0f) g = 0f;

        short[] mon = null;
        if (monOn[src]) {
            mon = monScratch;
            if (mon.length < len) mon = new short[len];
        }

        double sumL = 0, sumR = 0;
        int peakL = 0, peakR = 0;
        boolean clip = false;
        for (int f = 0, i = 0; f < frames; f++) {
            int l = Math.round(buf[i++] * g);
            int r = Math.round(buf[i++] * g);
            if (l > 32767) { l = 32767; clip = true; }
            else if (l < -32768) { l = -32768; clip = true; }
            if (r > 32767) { r = 32767; clip = true; }
            else if (r < -32768) { r = -32768; clip = true; }
            sumL += (double) l * l;
            sumR += (double) r * r;
            if (Math.abs(l) > peakL) peakL = Math.abs(l);
            if (Math.abs(r) > peakR) peakR = Math.abs(r);
            if (mon != null) { mon[f * 2] = (short) l; mon[f * 2 + 1] = (short) r; }
        }

        long now = System.currentTimeMillis();
        int base = src * 2;
        synchronized (lk) {
            updateChannel(base, peakL, sumL / frames, now);
            updateChannel(base + 1, peakR, sumR / frames, now);
            if (clip) clipAt[src] = now;
        }
        if (mon != null) monRing[src].write(mon, len);
    }

    private short[] monScratch = new short[RATE / 20 * CH * 4];

    private void updateChannel(int idx, int peakAbs, double meanSquare, long now) {
        float p = peakAbs <= 0 ? MIN_DB : (float) (20.0 * Math.log10(peakAbs / 32768.0));
        if (p < MIN_DB) p = MIN_DB;
        if (p > 6f) p = 6f;
        float m = meanSquare <= 1e-9 ? MIN_DB : (float) (10.0 * Math.log10(meanSquare / (32768.0 * 32768.0)));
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

    private final Mon[] monRing = {new Mon(), new Mon()};
    private AudioTrack track;
    private Thread mixThread;
    private volatile boolean mixRun;

    private synchronized void startMonitor() {
        if (track != null) return;
        try {
            int min = AudioTrack.getMinBufferSize(RATE,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) min = RATE / 5 * CH * 2;
            track = new AudioTrack(AudioManager.STREAM_MUSIC, RATE,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                    min * 2, AudioTrack.MODE_STREAM);
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                DiagLog.log("监听：AudioTrack 初始化失败");
                try { track.release(); } catch (Throwable ignored) { }
                track = null;
                return;
            }
            track.play();
            mixRun = true;
            mixThread = new Thread(new Runnable() {
                @Override public void run() { mixLoop(); }
            }, "cam-monitor");
            mixThread.setDaemon(true);
            mixThread.start();
            DiagLog.log("监听：已开启（" + RATE + "Hz 双声道，混音输出到扬声器）");
        } catch (Throwable t) {
            DiagLog.log("监听：开启失败 " + t);
            track = null;
        }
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
            try { th.join(200); } catch (Throwable ignored) { }
        }
        DiagLog.log("监听：已关闭");
    }

    private void mixLoop() {
        final int frames = 960;                    /* 20 ms 一块 */
        short[] mix = new short[frames * CH];
        short[] tmp = new short[frames * CH];
        while (mixRun) {
            AudioTrack t = track;
            if (t == null) break;
            java.util.Arrays.fill(mix, (short) 0);
            boolean any = false;
            for (int s = 0; s < SRC_COUNT; s++) {
                if (!monOn[s] || muted[s]) continue;
                int delay = syncMs[s] * RATE / 1000;
                int got = monRing[s].read(tmp, frames, delay);
                if (got <= 0) continue;
                float g = (float) Math.pow(10.0, gainDb[s] / 20.0);
                for (int i = 0; i < got; i++) {
                    int v = mix[i] + Math.round(tmp[i] * g);
                    if (v > 32767) v = 32767;
                    else if (v < -32768) v = -32768;
                    mix[i] = (short) v;
                }
                any = true;
            }
            try {
                t.write(mix, 0, mix.length);       /* 阻塞写，自带实时节拍 */
            } catch (Throwable e) {
                break;
            }
            if (!any) {
                try { Thread.sleep(2); } catch (Throwable ignored) { }
            }
        }
    }

    /** 一路音源的监听环形缓冲（3 秒，够 2 秒同步偏移用），带延迟读取 */
    private static final class Mon {
        private final short[] buf = new short[RATE * 3 * CH];
        private long w, r;

        synchronized void write(short[] a, int len) {
            for (int i = 0; i < len; i++) buf[(int) ((w + i) % buf.length)] = a[i];
            w += len;
            if (w - r > buf.length) r = w - buf.length;
            notifyAll();
        }

        synchronized int read(short[] dst, int frames, int delaySamples) {
            int need = frames * CH;
            long want = w - delaySamples - need;
            if (want < 0) return 0;
            if (want < r) want = r;
            if (w - want < need) return 0;
            for (int i = 0; i < need; i++) dst[i] = buf[(int) ((want + i) % buf.length)];
            r = want + need;
            return need;
        }

        synchronized void clear() { r = w; }
    }
}
