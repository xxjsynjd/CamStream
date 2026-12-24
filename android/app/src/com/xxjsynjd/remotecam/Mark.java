package com.xxjsynjd.remotecam;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * OBS Yami 主题的复选框，照 checkbox_unchecked.svg / checkbox_checked.svg 的坐标画：
 *  - 方框：描边中心线 (11.58,12)–(115.58,116)、圆角 11.2、stroke 8（都在 128 视图里），
 *    颜色 #B0AFB3，没有填充（不是 Material 那种蓝底白勾）；
 *  - 勾：两条线 (29.2,66)→(54.4,91.2) 和 (98.2,38.1)→(45.2,91.2)，stroke 12，同色。
 * hover/focus 时整只变白并加粗（.svg 里是 _focus 那两版），触屏用不到，暂不实现。
 */
public class Mark extends Drawable {

    private static final int C = Color.parseColor("#B0AFB3");

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean checked;
    private final int size;

    public Mark(boolean checked, float dp) {
        this.checked = checked;
        this.size = Math.round(dp * 18f);      /* --icon_base ≈ 4px + 字号 */
        p.setColor(C);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }

    @Override public void draw(Canvas cv) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height());
        float x = b.left + (b.width() - s) / 2f;
        float y = b.top + (b.height() - s) / 2f;
        float k = s / 128f;

        /* 方框 */
        p.setStrokeWidth(8f * k);
        float[] rr = {x + 11.58f * k, y + 12f * k, x + 115.58f * k, y + 116f * k};
        cv.drawRoundRect(rr[0], rr[1], rr[2], rr[3], 11.2f * k, 11.2f * k, p);

        /* 勾 */
        if (checked) {
            p.setStrokeWidth(12f * k);
            cv.drawLine(x + 29.213f * k, y + 66.025f * k, x + 54.362f * k, y + 91.168f * k, p);
            cv.drawLine(x + 98.213f * k, y + 38.12f * k, x + 45.165f * k, y + 91.168f * k, p);
        }
    }

    @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }

    @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
