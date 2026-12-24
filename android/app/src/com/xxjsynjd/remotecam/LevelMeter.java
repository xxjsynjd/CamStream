package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * OBS 同款电平表 —— 逐行照 frontend/components/VolumeMeter.cpp 移植。
 *
 * 颜色取源码默认值（VolumeMeter.cpp:291~318「Default meter settings」）：
 *   底图（暗）：nominal #267F26 / warning #7F7F26 / error #7F2626
 *   亮条      ：nominal #4CFF4C / warning #FFFF4C / error #FF4C4C
 *   clip 白 #FFFFFF，有效电平线 #000000，刻度 #000000
 * 尺寸也照原版：meterThickness clamp(3, 6)；通道间距 +1 px；输入指示 3 px，每声道各一条。
 *
 * dB→像素：OBS 是 position = meterLength - db*scale，scale = meterLength/(-60)，
 * 也就是「从起点量起的长度」= len*(1 + db/60)：-60→0、-20→2/3、-9→0.85、0→整条。
 *
 * 两遍绘制：backgroundCache 位图预渲染三层暗底 + 刻度数字，之后每帧只盖亮条、
 * 峰值保持线（3 px，按落点取 nominal/warning/error）、有效电平线（3 px 黑）、输入指示。
 * 横/竖两种摆法都照原版：竖表条沿 X 排列、长度轴向上；横表条沿 Y 排列、长度轴向右。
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

    private static final int MAG_COLOR = Color.rgb(0x00, 0x00, 0x00);
    private static final int TICK_COLOR = Color.rgb(0x00, 0x00, 0x00);
    private static final float TICK_SIZE = 2;                  /* OBS TICK_SIZE px */
    private static final int INDICATOR_THICKNESS = 3;          /* 输入指示 3 px */

    private final Paint p = new Paint();
    private final RectF rect = new RectF();
    private final float[] lv = new float[6];
    private final int src;
    private final float dp;
    private AudioBus bus;

    private Bitmap bgCache;
    private boolean cacheDim = true;
    private boolean vertical = true;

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

    /** 横竖切换（对应 OBS 的 VolumeMeter::vertical） */
    public void setVertical(boolean v) {
        if (vertical == v) return;
        vertical = v;
        bgCache = null;
        requestLayout();
        invalidate();
    }

    public boolean isVertical() { return vertical; }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        /* 竖表照 OBS 那样是细长的：整条 dB 刻度拉开才有用（原来 96 dp 太挤），
           主界面在 ScrollView 里，长出来的部分滚动看。横表本来就短。 */
        int w = (int) (dp * (vertical ? 42 : 156));
        int h = (int) (dp * (vertical ? 200 : 40));
        int wm = MeasureSpec.getMode(wSpec), hm = MeasureSpec.getMode(hSpec);
        if (wm == MeasureSpec.EXACTLY) {
            w = MeasureSpec.getSize(wSpec);
        } else if (!vertical && wm == MeasureSpec.AT_MOST) {
            /* OBS 的横表是铺满整块面板宽度的，不是固定一小截 */
            w = Math.max(MeasureSpec.getSize(wSpec), (int) (dp * 80));
        }
        if (hm == MeasureSpec.EXACTLY) h = MeasureSpec.getSize(hSpec);
        setMeasuredDimension(w, h);
    }

    private boolean lastClip;

    public float peakDb() { return Math.max(lv[0], lv[1]); }

    /** 有效电平（VU，300 ms 积分那条线）的 dB */
    public float magDb() { return Math.max(lv[4], lv[5]); }

    public boolean lastClip() { return lastClip; }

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
        float avail = vertical ? (getWidth() - 26 * dp) : (getHeight() - 14 * dp);
        float t = (avail - dp) / 2f;
        if (t < 3 * dp) t = 3 * dp;
        if (t > 6 * dp) t = 6 * dp;
        return t;
    }

    /** 长度轴的总长：竖表 = 高度-5dp，横表 = 宽度-5dp（OBS meterLength） */
    private float barLen() { return (vertical ? getHeight() : getWidth()) - 5 * dp; }

    /** 横表条的起点 x（左边留 3 px 输入指示 + 2 px 边距） */
    private float meterStart() { return 5 * dp; }

    /** dB → 从起点量起的长度（OBS: length = meterLength - db*scale） */
    private float lengthOf(float db) {
        if (db < AudioBus.MIN_DB) db = AudioBus.MIN_DB;
        if (db > 0) db = 0;
        /* 除的是正的 60，不是 MIN_DB(-60)：-60→0、-20→2/3、-9→0.85、0→整条 */
        return barLen() * (1f + db / 60f);
    }

    /** 按方向填一段长度（从起点量起），对应 OBS 的 fill() */
    private void fillLen(Canvas cv, int c, float lenPx, int color) {
        if (lenPx <= 0) return;
        p.setColor(color);
        float th = thickness(), gap = dp;
        if (vertical) {
            float x = c * (th + gap);
            float b = barLen();
            rect.set(x, b - lenPx, x + th, b);
        } else {
            float y = c * (th + gap);
            float s = meterStart();
            rect.set(s, y, s + lenPx, y + th);
        }
        cv.drawRect(rect, p);
    }

    private void buildBackgroundCache() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (bgCache != null && bgCache.getWidth() == w && bgCache.getHeight() == h) return;

        bgCache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bgCache);
        p.setStyle(Paint.Style.FILL);

        float th = thickness();
        float gap = dp;
        float len = barLen();

        int bgNominal = cacheDim ? BG_NOMINAL_OFF : BG_NOMINAL;
        int bgWarning = cacheDim ? BG_WARNING_OFF : BG_WARNING;
        int bgError = cacheDim ? BG_ERROR_OFF : BG_ERROR;

        float hWarn = lengthOf(AudioBus.WARN_DB);
        float hErr = lengthOf(AudioBus.ERR_DB);

        /* 三层暗色：整条 error → 叠 warning → 叠 nominal（跟 OBS 的 fillRect 三次一致） */
        for (int c = 0; c < 2; c++) {
            fillLen(cv, c, len, bgError);
            fillLen(cv, c, hErr, bgWarning);
            fillLen(cv, c, hWarn, bgNominal);
        }

        /* 刻度线 + 数字，0 到 -60，每 6 dB */
        p.setColor(TICK_COLOR);
        float capH = -p.ascent() * 0.72f;      /* 近似 Qt 的 capHeight */
        if (vertical) {
            float tickX = th * 2 + gap;        /* OBS: channels*(thickness+1)-1 */
            p.setTextAlign(Paint.Align.LEFT);
            for (int db = 0; db >= AudioBus.MIN_DB; db -= 6) {
                float y = len - lengthOf(db);
                rect.set(tickX, y - TICK_SIZE * dp / 2, tickX + TICK_SIZE * dp, y + TICK_SIZE * dp / 2);
                cv.drawRect(rect, p);
                String s = String.valueOf(db);
                if (db == 0) cv.drawText(s, tickX + 10 * dp, y + capH, p);
                else cv.drawText(s, tickX + 8 * dp, y + capH / 2, p);
            }
        } else {
            float tickY = th * 2 + gap;        /* OBS: channels*(thickness+1)-1 */
            float baseY = tickY + 4 * dp + capH;
            for (int db = 0; db >= AudioBus.MIN_DB; db -= 6) {
                float x = meterStart() + lengthOf(db);
                rect.set(x - TICK_SIZE * dp / 2, tickY, x + TICK_SIZE * dp / 2, tickY + TICK_SIZE * dp);
                cv.drawRect(rect, p);
                String s = String.valueOf(db);
                if (db == 0) {
                    p.setTextAlign(Paint.Align.RIGHT);   /* 别顶出右边界 */
                    cv.drawText(s, x, baseY, p);
                } else {
                    p.setTextAlign(Paint.Align.CENTER);
                    cv.drawText(s, x, baseY, p);
                }
            }
            p.setTextAlign(Paint.Align.LEFT);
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
        float len = barLen();
        float s = meterStart();

        int fgNominal = dim ? FG_NOMINAL_OFF : FG_NOMINAL;
        int fgWarning = dim ? FG_WARNING_OFF : FG_WARNING;
        int fgError = dim ? FG_ERROR_OFF : FG_ERROR;

        float hWarn = lengthOf(AudioBus.WARN_DB);
        float hErr = lengthOf(AudioBus.ERR_DB);

        p.setStyle(Paint.Style.FILL);
        for (int c = 0; c < 2; c++) {
            float a = c * (th + gap);          /* 竖：条的 x；横：条的 y */
            float peak = lv[c];
            float hold = lv[2 + c];
            float mag = lv[4 + c];

            if (clip) {
                /* OBS：clipping 时 peakPosition 顶到 meterLength，整条填 error 亮红 */
                fillLen(cv, c, len, fgError);
            } else {
                float hp = lengthOf(peak);
                /* 1) error 铺到峰值 → 2) warning 叠到 min(峰值,-9) → 3) nominal 叠到 min(峰值,-20) */
                fillLen(cv, c, hp, fgError);
                fillLen(cv, c, Math.min(hp, hErr), fgWarning);
                fillLen(cv, c, Math.min(hp, hWarn), fgNominal);
            }

            /* 峰值保持线：3 px，画在峰值外侧（OBS: pos-3 起），颜色按落点取 */
            float hh = lengthOf(hold);
            if (hh - 3 * dp > 0) {
                p.setColor(hh >= hErr ? fgError : (hh >= hWarn ? fgWarning : fgNominal));
                if (vertical) rect.set(a, len - hh - 3 * dp, a + th, len - hh);
                else rect.set(s + hh - 3 * dp, a, s + hh, a + th);
                cv.drawRect(rect, p);
            }

            /* 有效电平线：3 px 黑（magnitudeColor） */
            float hm = lengthOf(mag);
            if (hm - 3 * dp >= 0) {
                p.setColor(MAG_COLOR);
                if (vertical) rect.set(a, len - hm - 3 * dp, a + th, len - hm);
                else rect.set(s + hm - 3 * dp, a, s + hm, a + th);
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
            if (vertical) rect.set(a, getHeight() - INDICATOR_THICKNESS * dp, a + th, getHeight());
            else rect.set(0, a, INDICATOR_THICKNESS * dp, a + th);
            cv.drawRect(rect, p);
        }
    }
}
