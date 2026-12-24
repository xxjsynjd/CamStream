package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * OBS 同款电平表（移植自 frontend/components/VolumeMeter.cpp 的绘制逻辑）：
 *   · 横向条，左端 -60 dBFS，右端 0 dBFS，档位线 -20 dB（黄）/ -9 dB（红）
 *   · 峰值条：绿 → 黄 → 红 分段填色；峰值 ≥ 0 dB 时整条爆表红
 *   · 峰值保持线：3 px 实心，保持 20 秒后落回当前峰值
 *   · 有效电平线：3 px，300 ms 积分
 *   · 左端 3 px 输入指示：按输入峰值落点取绿/黄/红/爆表色
 * 立体声两声道各画一条，爆表时那条声道整条变红（另一条不受影响）。
 */
public class LevelMeter extends View {

    private static final int C_GREEN = Color.rgb(0x2E, 0xC4, 0x6B);
    private static final int C_YELLOW = Color.rgb(0xF2, 0xC4, 0x4C);
    private static final int C_RED = Color.rgb(0xE8, 0x4A, 0x4A);
    private static final int C_CLIP = Color.rgb(0xFF, 0x2D, 0x2D);
    private static final int C_GREEN_OFF = Color.rgb(0x2A, 0x47, 0x33);
    private static final int C_YELLOW_OFF = Color.rgb(0x4A, 0x42, 0x28);
    private static final int C_RED_OFF = Color.rgb(0x4A, 0x2C, 0x2C);
    private static final int C_TRACK = Color.rgb(0x1B, 0x1F, 0x26);
    private static final int C_MAG = Color.rgb(0xE6, 0xEA, 0xF0);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
    }

    private AudioBus bus() {
        if (bus == null) bus = AudioBus.get();
        return bus;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = (int) (dp * 26);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas cv) {
        AudioBus b = bus();
        boolean clip = b.snapshot(src, lv);
        boolean dim = !b.isOutput(src) || b.isMuted(src);

        float indicator = 3 * dp;
        float meterStart = indicator + 2 * dp;
        float meterLength = getWidth() - meterStart - dp;
        if (meterLength < 8 * dp) meterLength = 8 * dp;

        float barH = 7 * dp;
        float gap = 3 * dp;
        float top = (getHeight() - (barH * 2 + gap)) / 2f;

        paint.setStyle(Paint.Style.FILL);

        /* 刻度：每 6 dB 一根竖线（OBS TICK_DB_INTERVAL），-20 / -9 那两根亮一点 */
        paint.setStrokeWidth(1f);
        for (int db = -54; db <= 0; db += 6) {
            boolean mark = db == -18 || db == -12 || db == -6 || db == 0;
            paint.setColor(mark ? Color.rgb(0x35, 0x3B, 0x45) : Color.rgb(0x25, 0x2A, 0x32));
            float x = meterStart + meterLength * (1f + db / AudioBus.MIN_DB);
            cv.drawLine(x, top - 1 * dp, x, top + barH * 2 + gap + 1 * dp, paint);
        }

        for (int c = 0; c < 2; c++) {
            float y = top + c * (barH + gap);
            rect.set(meterStart, y, meterStart + meterLength, y + barH);
            paint.setColor(C_TRACK);
            cv.drawRoundRect(rect, barH / 2, barH / 2, paint);

            float peak = lv[c];
            float hold = lv[2 + c];
            float mag = lv[4 + c];

            float warnX = xOf(AudioBus.WARN_DB, meterStart, meterLength);
            float errX = xOf(AudioBus.ERR_DB, meterStart, meterLength);
            float clipX = xOf(AudioBus.CLIP_DB, meterStart, meterLength);

            if (clip) {
                /* 爆表：这条声道整条红（OBS 里那个 clipping 闪烁 1 秒） */
                rect.set(meterStart, y, clipX, y + barH);
                paint.setColor(dim ? C_RED_OFF : C_CLIP);
                cv.drawRoundRect(rect, barH / 2, barH / 2, paint);
            } else {
                float peakX = xOf(peak, meterStart, meterLength);
                if (peakX > meterStart) {
                    fillSegment(cv, meterStart, Math.min(peakX, warnX), y, barH,
                            dim ? C_GREEN_OFF : C_GREEN);
                    if (peakX > warnX) {
                        fillSegment(cv, warnX, Math.min(peakX, errX), y, barH,
                                dim ? C_YELLOW_OFF : C_YELLOW);
                    }
                    if (peakX > errX) {
                        fillSegment(cv, errX, Math.min(peakX, clipX), y, barH,
                                dim ? C_RED_OFF : C_RED);
                    }
                }
            }

            /* 峰值保持线：落在哪一档就用哪一档的颜色 */
            float holdX = xOf(hold, meterStart, meterLength);
            if (holdX - 3 * dp > meterStart) {
                int hc = AudioBus.peakColor(hold,
                        dim ? C_GREEN_OFF : C_GREEN,
                        dim ? C_YELLOW_OFF : C_YELLOW,
                        dim ? C_RED_OFF : C_RED,
                        C_CLIP);
                paint.setColor(hc);
                rect.set(holdX - 3 * dp, y, holdX, y + barH);
                cv.drawRect(rect, paint);
            }

            /* 有效电平线（OBS 的 magnitude indicator） */
            float magX = xOf(mag, meterStart, meterLength);
            if (magX - 3 * dp >= meterStart) {
                paint.setColor(dim ? Color.rgb(0x55, 0x5B, 0x66) : C_MAG);
                rect.set(magX - 3 * dp, y, magX, y + barH);
                cv.drawRect(rect, paint);
            }
        }

        /* 左端输入指示：按输入峰值落点取色（OBS 的 input indicator） */
        float inputDb = lv[2];
        float inputR = lv[3];
        float inDb = Math.max(inputDb, inputR);
        int ic = AudioBus.peakColor(inDb,
                dim ? C_GREEN_OFF : C_GREEN,
                dim ? C_YELLOW_OFF : C_YELLOW,
                dim ? C_RED_OFF : C_RED,
                C_CLIP);
        paint.setColor(ic);
        rect.set(0, top, indicator, top + barH * 2 + gap);
        cv.drawRect(rect, paint);
    }

    private static void fillSegment(Canvas cv, float x0, float x1, float y, float h, int color) {
        if (x1 <= x0) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
        cv.drawRect(x0, y, x1, y + h, p);
    }

    private static float xOf(float db, float start, float len) {
        float d = db;
        if (d < AudioBus.MIN_DB) d = AudioBus.MIN_DB;
        if (d > 0f) d = 0f;
        return start + len * (1f + d / AudioBus.MIN_DB);
    }
}
