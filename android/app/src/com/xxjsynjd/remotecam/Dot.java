package com.xxjsynjd.remotecam;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/**
 * OBS 的单选框指示器，照 Yami 的 radio_unchecked.svg / radio_checked.svg 画：
 *   未选：一圆环，环宽 6.25%（60/960），直径 79%（100…860），色 #969696；
 *   选中：同色外环 + 中间实心圆点（直径 37.5%，300…660），整体变 #D2D2D2（--white3）。
 * 同 Mark 一样没有任何填充底色。
 */
public class Dot extends Drawable {

    private final boolean checked;
    private final int size;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    public Dot(boolean checked, float dp) {
        this.checked = checked;
        this.size = Math.round(18 * dp);
    }

    @Override public int getIntrinsicWidth() { return size; }

    @Override public int getIntrinsicHeight() { return size; }

    @Override public void draw(Canvas c) {
        float half = size / 2f;
        float stroke = size * 0.0625f;          /* 60/960 */
        float rOuter = size * 0.46875f;         /* 450/960，描边居中正好吃到 100…860 */

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        p.setColor(checked ? 0xFFD2D2D2 : 0xFF969696);
        c.drawCircle(half, half, rOuter - stroke / 2f, p);

        if (checked) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFD2D2D2);
            c.drawCircle(half, half, size * 0.1875f, p);   /* 180/960 */
        }
    }

    @Override public void setAlpha(int a) { p.setAlpha(a); }

    @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
