package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * 音频区的小图标按钮（不依赖 PNG/矢量资源，直接画）：
 *   OUT   → 喇叭（输出模式：这一路送去 OBS）
 *   MON   → 耳机（监听模式：这一路在手机扬声器出声）
 *   MIXER → 三根推子（打开高级混音器设置）
 * 开启时底色和图标一起点亮，关闭时灰掉。
 */
public class MixIcon extends View {

    public static final int OUT = 0;
    public static final int MON = 1;
    public static final int MIXER = 2;
    public static final int METER = 3;      /* 电平表横/竖切换 */
    public static final int OPTS = 4;       /* 混音器选项（显示隐藏轨道等） */

    private static final int C_ON = Color.rgb(0x2E, 0xC4, 0x6B);
    private static final int C_ON_BG = Color.rgb(0x14, 0x30, 0x1F);
    private static final int C_OFF = Color.rgb(0x7A, 0x82, 0x8E);
    private static final int C_OFF_BG = Color.rgb(0x1E, 0x22, 0x2A);
    private static final int C_WARN = Color.rgb(0xF2, 0xC4, 0x4C);
    /* C_WARN 留给以后带告警语义的图标用（例如麦克风监听啸叫提示） */

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();
    private final RectF bg = new RectF();
    private final float dp;
    private final int type;
    private boolean on;

    public MixIcon(Context c, int type) {
        super(c);
        this.type = type;
        this.dp = getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(true);
    }

    public void setOn(boolean v) {
        if (on != v) {
            on = v;
            invalidate();
        }
    }

    public boolean isOn() { return on; }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        /* 46×34，但父容器给的上限更小时要跟着缩（AT_MOST 不能硬顶 46，否则会被父边界切一半） */
        int w = (int) (dp * 46);
        int h = (int) (dp * 34);
        int wm = MeasureSpec.getMode(wSpec), hm = MeasureSpec.getMode(hSpec);
        if (wm == MeasureSpec.EXACTLY) w = MeasureSpec.getSize(wSpec);
        else if (wm == MeasureSpec.AT_MOST) w = Math.min(w, Math.max(MeasureSpec.getSize(wSpec), (int) (dp * 30)));
        if (hm == MeasureSpec.EXACTLY) h = MeasureSpec.getSize(hSpec);
        else if (hm == MeasureSpec.AT_MOST) h = Math.min(h, Math.max(MeasureSpec.getSize(hSpec), (int) (dp * 24)));
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight();
        float pad = Math.min(w, h) * 0.04f;      /* 留一点内边距，别让描边贴着边界 */
        bg.set(pad, pad, w - pad, h - pad);
        p.setStyle(Paint.Style.FILL);
        p.setColor(on ? C_ON_BG : C_OFF_BG);
        cv.drawRoundRect(bg, 10 * dp, 10 * dp, p);

        p.setColor(on ? C_ON : C_OFF);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.8f * dp);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);

        float cx = w / 2f, cy = h / 2f;
        float s = Math.min(w, h) * 0.27f;             /* 图标基准尺寸（略收，保证不顶边） */

        if (type == OUT) {
            /* 喇叭：矩形腔体 + 张开的喇叭口 + 两道声波 */
            path.reset();
            path.moveTo(cx - s * 1.05f, cy - s * 0.42f);
            path.lineTo(cx - s * 0.45f, cy - s * 0.42f);
            path.lineTo(cx + s * 0.20f, cy - s * 1.02f);
            path.lineTo(cx + s * 0.20f, cy + s * 1.02f);
            path.lineTo(cx - s * 0.45f, cy + s * 0.42f);
            path.lineTo(cx - s * 1.05f, cy + s * 0.42f);
            path.close();
            p.setStyle(Paint.Style.FILL);
            cv.drawPath(path, p);
            p.setStyle(Paint.Style.STROKE);
            for (int i = 0; i < 2; i++) {
                float r = s * (0.55f + i * 0.42f);
                oval.set(cx + s * 0.20f - r, cy - r, cx + s * 0.20f + r, cy + r);
                cv.drawArc(oval, -42, 84, false, p);
            }
            if (!on) {
                /* 关闭时补一道斜杠，别跟“正在输出”混了 */
                p.setColor(C_OFF);
                cv.drawLine(cx - s * 1.15f, cy - s * 1.15f, cx + s * 1.15f, cy + s * 1.15f, p);
            }
        } else if (type == MON) {
            /* 耳机：头梁弧 + 两个耳罩 */
            oval.set(cx - s * 1.0f, cy - s * 1.05f, cx + s * 1.0f, cy + s * 0.95f);
            cv.drawArc(oval, 180, 180, false, p);
            p.setStyle(Paint.Style.FILL);
            RectF e1 = new RectF(cx - s * 1.18f, cy - s * 0.18f, cx - s * 0.62f, cy + s * 0.85f);
            RectF e2 = new RectF(cx + s * 0.62f, cy - s * 0.18f, cx + s * 1.18f, cy + s * 0.85f);
            cv.drawRoundRect(e1, s * 0.22f, s * 0.22f, p);
            cv.drawRoundRect(e2, s * 0.22f, s * 0.22f, p);
            if (!on) {
                p.setColor(C_OFF);
                p.setStyle(Paint.Style.STROKE);
                cv.drawLine(cx - s * 1.15f, cy - s * 1.15f, cx + s * 1.15f, cy + s * 1.15f, p);
            }
        } else if (type == METER) {
            /* 横竖切换：一根竖条 + 一根横条 + 右上角的旋转箭头 */
            p.setStyle(Paint.Style.FILL);
            RectF vbar = new RectF(cx - s * 1.05f, cy - s * 1.02f, cx - s * 0.58f, cy + s * 0.30f);
            RectF hbar = new RectF(cx - s * 1.05f, cy + s * 0.52f, cx + s * 0.40f, cy + s * 0.98f);
            cv.drawRoundRect(vbar, s * 0.12f, s * 0.12f, p);
            cv.drawRoundRect(hbar, s * 0.12f, s * 0.12f, p);
            /* 旋转箭头：右上四分之一弧 + 三角头 */
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.7f * dp);
            oval.set(cx - s * 0.20f, cy - s * 1.05f, cx + s * 1.00f, cy + s * 0.15f);
            cv.drawArc(oval, -90, 90, false, p);
            p.setStyle(Paint.Style.FILL);
            path.reset();
            path.moveTo(cx + s * 0.95f, cy + s * 0.20f);
            path.lineTo(cx + s * 1.12f, cy - s * 0.28f);
            path.lineTo(cx + s * 0.62f, cy - s * 0.10f);
            path.close();
            cv.drawPath(path, p);
        } else if (type == OPTS) {
            /* 选项：三条左对齐、长短不一的横线（菜单/列表的意思） */
            float[] lens = {s * 1.90f, s * 1.25f, s * 1.60f};
            for (int i = 0; i < 3; i++) {
                float y = cy + (i - 1) * s * 0.66f;
                cv.drawLine(cx - s * 0.95f, y, cx - s * 0.95f + lens[i], y, p);
            }
        } else {
            /* 推子：三根竖轨 + 三个滑块（高低错开） */
            float[] knobY = {cy + s * 0.45f, cy - s * 0.55f, cy + s * 0.05f};
            for (int i = 0; i < 3; i++) {
                float x = cx + (i - 1) * s * 0.75f;
                cv.drawLine(x, cy - s * 1.0f, x, cy + s * 1.0f, p);
            }
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 3; i++) {
                float x = cx + (i - 1) * s * 0.75f;
                oval.set(x - s * 0.26f, knobY[i] - s * 0.16f, x + s * 0.26f, knobY[i] + s * 0.16f);
                cv.drawRoundRect(oval, s * 0.16f, s * 0.16f, p);
            }
        }
    }
}
