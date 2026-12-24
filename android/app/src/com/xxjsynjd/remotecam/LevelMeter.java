package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * OBS 同款电平表 —— 逐行照 frontend/components/VolumeMeter.cpp 移植，竖向，就是混音器里那两根细条。
 *
 * 颜色全部取源码头里那套默认值（VolumeMeter.cpp:291~318「Default meter settings」）：
 *   底图（暗）：nominal #267F26 / warning #7F7F26 / error #7F2626
 *   亮条      ：nominal #4CFF4C / warning #FFFF4C / error #FF4C4C
 *   clip 白 #FFFFFF，有效电平线 #000000，刻度 #000000
 * 尺寸也照原版：meterThickness 默认 3 px、doLayout 里 clamp(3, 6)；通道间距 +1 px；
 * INDICATOR_THICKNESS = 3 px 的输入指示，每声道各自一条。
 *
 * 两遍绘制：backgroundCache 位图预渲染三层暗底 + 刻度数字，之后每帧只盖亮条、
 * 峰值保持线（3 px，按落点取 nominal/warning/error）、有效电平线（3 px 黑）、输入指示。
 */
public class LevelMeter extends View {

    /* ---- VolumeMeter.cpp 默认色 ---- */
    private static final int BG_NOMINAL = Color.rgb(0x26, 0x7F, 0x26);
    private static final int BG_WARNING = Color.rgb(0x7F, 0x7F, 0x26);
    private static final int BG_ERROR = Color.rgb(0x7F, 0x26, 0x26);
    private static final int FG_NOMINAL = Color.rgb(0x4C, 0xFF, 0x4C);
    private static final int FG_WARNING = Color.rgb(0xFF, 0xFF, 0x4C);
    private static final int FG_ERROR = Color.rgb(0xFF, 0x4C, 0x4C);
    private static final int FG_CLIP = Color.rgb(0xFF, 0xFF, 0xFF);

    /* ---- 禁用色（muted / 输出关闭时 OBS 换这一套） ---- */
    private static final int BG_NOMINAL_OFF = Color.rgb(90, 90, 90);
    private static final int BG_WARNING_OFF = Color.rgb(117, 117, 117);
    private static final int BG_ERROR_OFF = Color.rgb(65, 65, 65);
    private static final int FG_NOMINAL_OFF = Color.rgb(163, 163, 163);
    private static final int FG_WARNING_OFF = Color.rgb(217, 217, 217);
    private static final int FG_ERROR_OFF = Color.rgb(113, 113, 113);

    private static final int MAG_COLOR = Color.rgb(0x00, 0x00, 0x00); /* magnitudeColor 黑 */
    private static final int TICK_COLOR = Color.rgb(0x00, 0x00, 0x00); /* majorTickColor 黑 */
    private static final int TICK_SIZE = 2;                          /* TICK_SIZE px */
    private static final int INDICATOR_THICKNESS = 3;                /* 输入指示 3 px */

    private final Paint p = new Paint();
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
        p.setAntiAlias(false);          /* OBS 的 fillRect 不走抗锯齿，边缘是硬的 */
        p.setTextSize(7f * dp);
    }

    private AudioBus bus() {
        if (bus == null) bus = AudioBus.get();
        return bus;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension((int) (dp * 42), (int) (dp * 96));
    }

    private boolean lastClip;

    /** 上一帧峰值（dB，两声道取大的），给右边的数字用，避免再算一遍弹道 */
    public float peakDb() { return Math.max(lv[0], lv[1]); }

    /** 有效电平（VU，300 ms 积分那条线）的 dB，两声道取大的 */
    public float magDb() { return Math.max(lv[4], lv[5]); }

    public boolean lastClip() { return lastClip; }

    /** UI 定时器每帧调：只有「禁用色」变了才丢底图 */
    public void refresh() {
        boolean dim = !bus().isOutput(src) || bus().isMuted(src);
        if (dim != cacheDim) {
            cacheDim = dim;
            bgCache = null;
        }
        invalidate();
    }

    /* meterThickness：OBS doLayout 里 clamp(meterSize, 3, 6) */
    private float thickness() {
        float avail = getWidth() - 26 * dp;          /* 扣掉刻度数字区 */
        float t = (avail - dp) / 2f;
        if (t < 3 * dp) t = 3 * dp;
        if (t > 6 * dp) t = 6 * dp;
        return t;
    }

    private float meterBottom() { return getHeight() - INDICATOR_THICKNESS * dp - 2 * dp; }

    /** dB → 距底部的高度（OBS: position = meterLength - db*scale） */
    private float heightOf(float db) {
        float len = meterBottom();
        if (db < AudioBus.MIN_DB) db = AudioBus.MIN_DB;
        if (db > 0) db = 0;
        /* OBS: position = meterLength - db*scale, scale = meterLength/minimumLevel(-60)，
           换成「距底部的高度」就是 len*(1 + db/60)：-60→0、-20→2/3、-9→0.85、0→整条。
           注意这里除的是正的 60，不是 MIN_DB(-60)，除 MIN_DB 会把符号翻过来。 */
        return len * (1f + db / 60f);
    }

    private void buildBackgroundCache() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (bgCache != null && bgCache.getWidth() == w && bgCache.getHeight() == h) return;

        bgCache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bgCache);
        p.setStyle(Paint.Style.FILL);

        float th = thickness();
        float gap = dp;                                  /* 通道间 +1 px */
        float bottom = meterBottom();
        float tickX = th * 2 + gap;                       /* OBS: channels*(thickness+1)-1 */

        int bgNominal = cacheDim ? BG_NOMINAL_OFF : BG_NOMINAL;
        int bgWarning = cacheDim ? BG_WARNING_OFF : BG_WARNING;
        int bgError = cacheDim ? BG_ERROR_OFF : BG_ERROR;

        float hWarn = heightOf(AudioBus.WARN_DB);
        float hErr = heightOf(AudioBus.ERR_DB);

        /* 三层暗色：从底往上，error 铺满、叠 warning、再叠 nominal（跟 OBS 的 fillRect 三次一致） */
        for (int c = 0; c < 2; c++) {
            float x = c * (th + gap);
            p.setColor(bgError);
            rect.set(x, bottom - bottom, x + th, bottom);
            cv.drawRect(rect, p);
            p.setColor(bgWarning);
            rect.set(x, bottom - hErr, x + th, bottom);
            cv.drawRect(rect, p);
            p.setColor(bgNominal);
            rect.set(x, bottom - hWarn, x + th, bottom);
            cv.drawRect(rect, p);
        }

        /* 刻度线 + 数字，0 到 -60，每 6 dB（paintVTicks） */
        p.setColor(TICK_COLOR);
        p.setTextAlign(Paint.Align.LEFT);
        float capH = -p.ascent() * 0.72f;   /* 近似 Qt 的 capHeight */
        for (int db = 0; db >= AudioBus.MIN_DB; db -= 6) {
            float y = bottom - heightOf(db);
            rect.set(tickX, y - TICK_SIZE * dp / 2, tickX + TICK_SIZE * dp, y + TICK_SIZE * dp / 2);
            cv.drawRect(rect, p);
            String s = String.valueOf(db);
            if (db == 0) cv.drawText(s, tickX + 10 * dp, y + capH, p);
            else cv.drawText(s, tickX + 8 * dp, y + capH / 2, p);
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

        float th = thickness();
        float gap = dp;
        float bottom = meterBottom();

        int fgNominal = dim ? FG_NOMINAL_OFF : FG_NOMINAL;
        int fgWarning = dim ? FG_WARNING_OFF : FG_WARNING;
        int fgError = dim ? FG_ERROR_OFF : FG_ERROR;

        float hWarn = heightOf(AudioBus.WARN_DB);
        float hErr = heightOf(AudioBus.ERR_DB);

        p.setStyle(Paint.Style.FILL);
        for (int c = 0; c < 2; c++) {
            float x = c * (th + gap);
            float peak = lv[c];
            float hold = lv[2 + c];
            float mag = lv[4 + c];

            if (clip) {
                /* OBS：clipping 时 peakPosition 直接顶到 meterLength，整条填 error 亮红 */
                p.setColor(fgError);
                rect.set(x, 0, x + th, bottom);
                cv.drawRect(rect, p);
            } else {
                float hp = heightOf(peak);
                /* 1) error 铺到峰值（整条从底起） */
                if (hp > 0) {
                    p.setColor(fgError);
                    rect.set(x, bottom - hp, x + th, bottom);
                    cv.drawRect(rect, p);
                    /* 2) warning 叠到 min(峰值, -9) */
                    float hw = Math.min(hp, hErr);
                    if (hw > 0) {
                        p.setColor(fgWarning);
                        rect.set(x, bottom - hw, x + th, bottom);
                        cv.drawRect(rect, p);
                        /* 3) nominal 叠到 min(峰值, -20) */
                        float hn = Math.min(hp, hWarn);
                        if (hn > 0) {
                            p.setColor(fgNominal);
                            rect.set(x, bottom - hn, x + th, bottom);
                            cv.drawRect(rect, p);
                        }
                    }
                }
            }

            /* 峰值保持线：3 px，画在峰值位置上方，颜色按落点取 nominal/warning/error */
            float hh = heightOf(hold);
            if (hh - 3 * dp > 0) {
                p.setColor(hh >= hErr ? fgError : (hh >= hWarn ? fgWarning : fgNominal));
                rect.set(x, bottom - hh - 3 * dp, x + th, bottom - hh);
                cv.drawRect(rect, p);
            }

            /* 有效电平线：3 px 黑（magnitudeColor） */
            float hm = heightOf(mag);
            if (hm - 3 * dp >= 0) {
                p.setColor(MAG_COLOR);
                rect.set(x, bottom - hm - 3 * dp, x + th, bottom - hm);
                cv.drawRect(rect, p);
            }

            /* 输入指示：每声道各自 3 px，颜色 getPeakColor(inputPeakHold) */
            float inDb = lv[2 + c];
            int inColor = dim ? FG_NOMINAL_OFF
                    : (inDb < -50f ? BG_NOMINAL
                    : (inDb < AudioBus.WARN_DB ? FG_NOMINAL
                    : (inDb < AudioBus.ERR_DB ? FG_WARNING
                    : (inDb < 0f ? FG_ERROR : FG_CLIP))));
            p.setColor(inColor);
            rect.set(x, getHeight() - INDICATOR_THICKNESS * dp, x + th, getHeight());
            cv.drawRect(rect, p);
        }
    }
}
