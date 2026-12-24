package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * OBS 同款电平表（照 frontend/components/VolumeMeter.cpp 移植，竖向，就是混音器里那个样子）。
 *
 * 两遍绘制，跟 OBS 一模一样：
 *   ① backgroundCache：整条铺三层暗色分段（-60…-20 暗绿、-20…-9 暗黄、-9…0 暗红）、
 *      每 6 dB 的刻度和数字 0、-6 … -60 —— 预渲染成一张位图，尺寸/禁用色变了才重画；
 *   ② paintEvent 每帧只在这张底图上盖亮条、峰值保持线、有效电平线、底部输入指示。
 * 刷新节奏也照 OBS：它用一只 PreciseTimer 16 ms（约 60 fps）驱动所有表。
 *
 * 爆表：峰值 ≥ 0 dB 时整条亮红，红 1 秒（CLIP_FLASH_DURATION_MS）；两个声道分开画，只红那一条。
 */
public class LevelMeter extends View {

    /* OBS 的配色分「暗底」和「亮条」两套 */
    private static final int BG_NOMINAL = Color.rgb(0x1B, 0x40, 0x27);
    private static final int BG_WARNING = Color.rgb(0x40, 0x38, 0x1B);
    private static final int BG_ERROR = Color.rgb(0x40, 0x1F, 0x1F);
    private static final int FG_NOMINAL = Color.rgb(0x2E, 0xC4, 0x6B);
    private static final int FG_WARNING = Color.rgb(0xF2, 0xC4, 0x4C);
    private static final int FG_ERROR = Color.rgb(0xE8, 0x4A, 0x4A);
    private static final int FG_CLIP = Color.rgb(0xFF, 0x2D, 0x2D);
    private static final int BG_NOMINAL_OFF = Color.rgb(0x1A, 0x26, 0x1C);
    private static final int BG_WARNING_OFF = Color.rgb(0x26, 0x23, 0x1A);
    private static final int BG_ERROR_OFF = Color.rgb(0x26, 0x1A, 0x1A);
    private static final int FG_OFF = Color.rgb(0x45, 0x4B, 0x54);
    private static final int TICK_COLOR = Color.rgb(0x8A, 0x93, 0xA0);
    private static final int MAG_COLOR = Color.rgb(0xE6, 0xEA, 0xF0);

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float[] lv = new float[6];
    private final int src;
    private final float dp;
    private AudioBus bus;

    private Bitmap bgCache;
    private boolean cacheDim = true;

    public LevelMeter(Context c, int src) {
        super(c);
        this.src = src;
        this.dp = getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
        p.setTextSize(7.5f * dp);
        p.setTypeface(android.graphics.Typeface.MONOSPACE);
    }

    private AudioBus bus() {
        if (bus == null) bus = AudioBus.get();
        return bus;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension((int) (dp * 46), (int) (dp * 96));
    }

    private boolean lastClip;

    /** 上一帧的峰值（dB，取两声道大的那个），给右边的数字用，避免再算一遍弹道 */
    public float peakDb() { return Math.max(lv[0], lv[1]); }

    public boolean lastClip() { return lastClip; }

    /** UI 定时器每帧调这个：只有「禁用色」变了才丢底图重画 */
    public void refresh() {
        boolean dim = !bus().isOutput(src) || bus().isMuted(src);
        if (dim != cacheDim) {
            cacheDim = dim;
            bgCache = null;
        }
        invalidate();
    }

    private void buildBackgroundCache() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (bgCache != null && bgCache.getWidth() == w && bgCache.getHeight() == h) return;

        bgCache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bgCache);

        float barW = 9 * dp, barGap = 1 * dp, tickW = 4 * dp;
        float barsLeft = 0.5f * dp;
        float barsRight = barsLeft + barW * 2 + barGap;
        float tickX = barsRight + 1 * dp;
        float labelX = tickX + tickW;
        float indicator = 3 * dp;
        float bottom = h - indicator - 2 * dp;
        float top = 1 * dp;
        float len = bottom - top;

        int bgNominal = cacheDim ? BG_NOMINAL_OFF : BG_NOMINAL;
        int bgWarning = cacheDim ? BG_WARNING_OFF : BG_WARNING;
        int bgError = cacheDim ? BG_ERROR_OFF : BG_ERROR;

        float warnY = top + len * (1f - (1f + AudioBus.WARN_DB / AudioBus.MIN_DB));
        float errY = top + len * (1f - (1f + AudioBus.ERR_DB / AudioBus.MIN_DB));

        /* 三层暗色分段：垫满整条 */
        p.setStyle(Paint.Style.FILL);
        for (int c = 0; c < 2; c++) {
            float x = barsLeft + c * (barW + barGap);
            p.setColor(bgError);
            rect.set(x, top, x + barW, bottom);
            cv.drawRect(rect, p);
            p.setColor(bgWarning);
            rect.set(x, warnY, x + barW, bottom);
            cv.drawRect(rect, p);
            p.setColor(bgNominal);
            rect.set(x, errY, x + barW, bottom);
            cv.drawRect(rect, p);
        }

        /* 刻度 + 数字（0 到 -60，每 6 dB） */
        p.setColor(TICK_COLOR);
        for (int db = 0; db >= AudioBus.MIN_DB; db -= 6) {
            float y = top + len * (1f - (1f + db / AudioBus.MIN_DB));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1f);
            cv.drawLine(tickX, y, tickX + tickW, y, p);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.LEFT);
            cv.drawText(String.valueOf(db), labelX, y + 2.6f * dp, p);
        }
    }

    @Override
    protected void onDraw(Canvas cv) {
        buildBackgroundCache();
        if (bgCache != null) cv.drawBitmap(bgCache, 0, 0, null);

        AudioBus b = bus();
        boolean clip = b.snapshot(src, lv);
        lastClip = clip;
        boolean dim = !b.isOutput(src) || b.isMuted(src);

        float barW = 9 * dp, barGap = 1 * dp;
        float barsLeft = 0.5f * dp;
        float indicator = 3 * dp;
        float bottom = getHeight() - indicator - 2 * dp;
        float top = 1 * dp;
        float len = bottom - top;

        int fgNominal = dim ? FG_OFF : FG_NOMINAL;
        int fgWarning = dim ? FG_OFF : FG_WARNING;
        int fgError = dim ? FG_OFF : FG_ERROR;

        float warnY = top + len * (1f - (1f + AudioBus.WARN_DB / AudioBus.MIN_DB));
        float errY = top + len * (1f - (1f + AudioBus.ERR_DB / AudioBus.MIN_DB));

        p.setStyle(Paint.Style.FILL);
        for (int c = 0; c < 2; c++) {
            float x = barsLeft + c * (barW + barGap);
            float peak = lv[c];
            float hold = lv[2 + c];
            float mag = lv[4 + c];

            if (clip) {
                p.setColor(FG_CLIP);
                rect.set(x, top, x + barW, bottom);
                cv.drawRect(rect, p);
            } else {
                float peakY = top + len * (1f - (1f + peak / AudioBus.MIN_DB));
                p.setColor(fgNominal);
                rect.set(x, Math.max(peakY, warnY), x + barW, bottom);
                cv.drawRect(rect, p);
                if (peakY < warnY) {
                    p.setColor(fgWarning);
                    rect.set(x, Math.max(peakY, errY), x + barW, warnY);
                    cv.drawRect(rect, p);
                }
                if (peakY < errY) {
                    p.setColor(fgError);
                    rect.set(x, peakY, x + barW, errY);
                    cv.drawRect(rect, p);
                }
            }

            /* 峰值保持线（3 px） */
            float holdY = top + len * (1f - (1f + hold / AudioBus.MIN_DB));
            if (holdY < bottom - 3 * dp) {
                p.setColor(AudioBus.peakColor(hold, fgNominal, fgWarning, fgError, FG_CLIP));
                rect.set(x, holdY - 1.5f * dp, x + barW, holdY + 1.5f * dp);
                cv.drawRect(rect, p);
            }

            /* 有效电平线 */
            float magY = top + len * (1f - (1f + mag / AudioBus.MIN_DB));
            if (magY < bottom - 3 * dp) {
                p.setColor(dim ? Color.rgb(0x55, 0x5B, 0x66) : MAG_COLOR);
                rect.set(x, magY - 1.5f * dp, x + barW, magY + 1.5f * dp);
                cv.drawRect(rect, p);
            }
        }

        /* 底部输入指示：按输入峰值落点取色 */
        float inDb = Math.max(lv[2], lv[3]);
        p.setColor(AudioBus.peakColor(inDb, fgNominal, fgWarning, fgError, FG_CLIP));
        rect.set(barsLeft, getHeight() - indicator, barsLeft + barW * 2 + barGap, getHeight());
        cv.drawRect(rect, p);
    }
}
