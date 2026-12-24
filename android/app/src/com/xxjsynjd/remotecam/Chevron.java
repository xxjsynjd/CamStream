package com.xxjsynjd.remotecam;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * OBS 的 QComboBox 右侧那块 drop-down：
 *   QSS 写的是 border-left: 1px solid --grey6(#272A33)、宽 = --input_height；
 *   箭头用 Dark/collapse.svg —— 16×16 视图里一个实心向下三角
 *   （顶点 (8,11)、(14,5)、(2,5)，即宽 12/16、高 6/16），填充 #FEFEFE。
 */
public class Chevron extends Drawable {

    private static final int LINE = 0xFF272A33;
    private static final int ARROW = 0xFFFEFEFE;

    private final float dp;
    private final int w;
    private final int h;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tri = new Path();

    public Chevron(float dp) {
        this.dp = dp;
        this.w = Math.round(26 * dp);
        this.h = Math.round(18 * dp);
    }

    @Override public int getIntrinsicWidth() { return w; }

    @Override public int getIntrinsicHeight() { return h; }

    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        float bw = b.width(), bh = b.height();
        float hair = Math.max(1, dp);

        p.setStyle(Paint.Style.FILL);
        p.setColor(LINE);
        c.drawRect(b.left, b.top, b.left + hair, b.bottom, p);

        /* 三角按 collapse.svg 的比例（16 视图里 12 宽 6 高）等比放到这块高度里 */
        float tw = bh * 12f / 16f;
        float th = bh * 6f / 16f;
        float cx = b.left + hair + (bw - hair) / 2f;
        float cy = b.top + bh / 2f;

        tri.reset();
        tri.moveTo(cx - tw / 2f, cy - th / 2f);
        tri.lineTo(cx + tw / 2f, cy - th / 2f);
        tri.lineTo(cx, cy + th / 2f);
        tri.close();

        p.setColor(ARROW);
        c.drawPath(tri, p);
    }

    @Override public void setAlpha(int a) { p.setAlpha(a); }

    @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
