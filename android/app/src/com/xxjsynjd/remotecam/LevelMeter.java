package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * OBS 同款电平表（照 frontend/components/VolumeMeter.cpp 的绘制逻辑移植，竖向版，
 * 就是 OBS 音频混音器里那个样子）：
 *
 *   · 两根声道条并排，整条先铺三层暗色底（-60…-20 绿 / -20…-9 黄 / -9…0 红），
 *     再按当前电平把亮色盖上去 —— OBS 是先画 backgroundCache 再画前景条
 *   · 刻度每 6 dB 一个，右边写数字 0、-6、-12 … -60（OBS 的 TICK_DB_INTERVAL）
 *   · 峰值条 ≥ 0 dB 时整条爆表红，红 1 秒（CLIP_FLASH_DURATION_MS）
 *   · 峰值保持线保持 20 秒；有效电平线 300 ms 积分
 *   · 底部 3 px 输入指示，按输入峰值落点取色
 * 立体声两个声道分开画，爆表只红那一条。
 */
public class LevelMeter extends View {

    /* OBS 的配色分「暗底」和「亮条」两套：底是整条铺满的分段色 */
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
        int w = (int) (dp * 46);
        int h = (int) (dp * 96);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas cv) {
        AudioBus b = bus();
        boolean clip = b.snapshot(src, lv);
        boolean dim = !b.isOutput(src) || b.isMuted(src);

        float indicator = 3 * dp;                 /* 底部输入指示（OBS INDICATOR_THICKNESS） */
        float barW = 9 * dp;
        float barGap = 1 * dp;
        float tickW = 4 * dp;
        float labelW = 20 * dp;

        float bottom = getHeight() - indicator - 2 * dp;
        float top = 1 * dp;
        float len = bottom - top;
        float barsLeft = 0.5f * dp;
        float barsRight = barsLeft + barW * 2 + barGap;
        float tickX = barsRight + 1 * dp;
        float labelX = tickX + tickW;

        int bgNominal = dim ? BG_NOMINAL_OFF : BG_NOMINAL;
        int bgWarning = dim ? BG_WARNING_OFF : BG_WARNING;
        int bgError = dim ? BG_ERROR_OFF : BG_ERROR;
        int fgNominal = dim ? FG_OFF : FG_NOMINAL;
        int fgWarning = dim ? FG_OFF : FG_WARNING;
        int fgError = dim ? FG_OFF : FG_ERROR;

        float warnY = top + len * (1f - (1f + AudioBus.WARN_DB / AudioBus.MIN_DB));
        float errY = top + len * (1f - (1f + AudioBus.ERR_DB / AudioBus.MIN_DB));

        /* ---- 1. 整条铺暗色三段（OBS 的 backgroundCache） ---- */
        for (int c = 0; c < 2; c++) {
            float x = barsLeft + c * (barW + barGap);
            p.setStyle(Paint.Style.FILL);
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

        /* ---- 2. 刻度：每 6 dB 一根 2 px 线 + 数字（OBS 从 0 到 -60） ---- */
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f);
        p.setColor(TICK_COLOR);
        for (int db = 0; db >= AudioBus.MIN_DB; db -= 6) {
            float y = top + len * (1f - (1f + db / AudioBus.MIN_DB));
            cv.drawLine(tickX, y, tickX + tickW, y, p);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.LEFT);
            cv.drawText(String.valueOf(db), labelX, y + 2.6f * dp, p);
            p.setStyle(Paint.Style.STROKE);
        }

        /* ---- 3. 前景亮条 + 峰值保持线 + 有效电平线 ---- */
        for (int c = 0; c < 2; c++) {
            float x = barsLeft + c * (barW + barGap);
            float peak = lv[c];
            float hold = lv[2 + c];
            float mag = lv[4 + c];

            if (clip) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(FG_CLIP);
                rect.set(x, top, x + barW, bottom);
                cv.drawRect(rect, p);
            } else {
                float peakY = top + len * (1f - (1f + peak / AudioBus.MIN_DB));
                p.setStyle(Paint.Style.FILL);
                /* 绿：底 → -20 dB */
                p.setColor(fgNominal);
                rect.set(x, Math.max(peakY, warnY), x + barW, bottom);
                cv.drawRect(rect, p);
                /* 黄：-20 → -9 dB */
                if (peakY < warnY) {
                    p.setColor(fgWarning);
                    rect.set(x, Math.max(peakY, errY), x + barW, warnY);
                    cv.drawRect(rect, p);
                }
                /* 红：-9 → 0 dB */
                if (peakY < errY) {
                    p.setColor(fgError);
                    rect.set(x, peakY, x + barW, errY);
                    cv.drawRect(rect, p);
                }
            }

            /* 峰值保持线：3 px，落哪一档用哪一档的颜色 */
            float holdY = top + len * (1f - (1f + hold / AudioBus.MIN_DB));
            if (holdY < bottom - 3 * dp) {
                int hc = AudioBus.peakColor(hold, fgNominal, fgWarning, fgError, FG_CLIP);
                p.setStyle(Paint.Style.FILL);
                p.setColor(hc);
                rect.set(x, holdY - 1.5f * dp, x + barW, holdY + 1.5f * dp);
                cv.drawRect(rect, p);
            }

            /* 有效电平线（OBS magnitudeColor） */
            float magY = top + len * (1f - (1f + mag / AudioBus.MIN_DB));
            if (magY < bottom - 3 * dp) {
                p.setColor(dim ? Color.rgb(0x55, 0x5B, 0x66) : MAG_COLOR);
                rect.set(x, magY - 1.5f * dp, x + barW, magY + 1.5f * dp);
                cv.drawRect(rect, p);
            }
        }

        /* ---- 4. 底部输入指示（OBS 的 input indicator） ---- */
        float inDb = Math.max(lv[2], lv[3]);
        int ic = AudioBus.peakColor(inDb, fgNominal, fgWarning, fgError, FG_CLIP);
        p.setStyle(Paint.Style.FILL);
        p.setColor(ic);
        rect.set(barsLeft, getHeight() - indicator, barsRight, getHeight());
        cv.drawRect(rect, p);
    }
}
