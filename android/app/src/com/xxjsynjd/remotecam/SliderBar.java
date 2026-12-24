package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * OBS 主题那种滑块：一条圆角矩形的槽 + 同宽的圆角矩形已填充段 + 一个圆角矩形把手。
 * 用来替掉 Android 原生 SeekBar（系统那套是细线 + 圆点，跟界面不是一个风格）。
 *
 * 点哪跳哪、按住能拖，跟 Qt/OBS 的滑杆手感一致；进度条和高级混音器里的增益都走这一个。
 */
public class SliderBar extends View {

    public interface OnChange {
        void onProgress(int value, boolean fromUser);
        void onStart();
        void onStop();
    }

    private final Paint slotP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobDown = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dp;

    private int max = 100;
    private int progress;
    private boolean dragging;
    private OnChange cb;

    public SliderBar(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        /* 全部照 Yami 主题 QSS 的实际值：
           groove 高 4px、圆角 2px、底色 --grey4 #3C404D；
           sub-page/已填充 --blue2 #476BD7、圆角 2px；
           handle 20x10px、圆角 --border_radius 4px、--white1 纯白，按下变 --white3 #D2D2D2 */
        slotP.setColor(Color.parseColor("#3C404D"));
        fillP.setColor(Color.parseColor("#476BD7"));
        knobP.setColor(Color.parseColor("#FFFFFF"));
        knobDown.setColor(Color.parseColor("#D2D2D2"));
        knobDown.setStyle(Paint.Style.FILL);
        setFocusable(true);
    }

    public void setOnChange(OnChange l) { cb = l; }

    public void setFillColor(int color) { fillP.setColor(color); invalidate(); }

    public void setMax(int m) {
        max = Math.max(1, m);
        if (progress > max) progress = max;
        invalidate();
    }

    /** 程序侧设置（tick 刷新、初始化）：静默，不回调 */
    public void setProgress(int p) {
        if (dragging) return;
        p = Math.max(0, Math.min(max, p));
        if (p == progress) return;
        progress = p;
        invalidate();
    }

    public int getProgress() { return progress; }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int wMode = MeasureSpec.getMode(wSpec), hMode = MeasureSpec.getMode(hSpec);
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        if (wMode == MeasureSpec.UNSPECIFIED) w = (int) (dp * 200);
        setMeasuredDimension(w, hMode == MeasureSpec.EXACTLY ? h : (int) (dp * 34));
    }

    private float padH() { return dp * 9; }        /* 两边让出把手一半，拖到 0/满时把手不出界 */

    private float posOf(int v) {
        float t = (float) v / max;
        return padH() + t * (getWidth() - padH() * 2);
    }

    private int valueOf(float x) {
        float w = Math.max(1f, getWidth() - padH() * 2);
        float t = (x - padH()) / w;
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        return Math.round(t * max);
    }

    @Override protected void onDraw(Canvas cv) {
        float cy = getHeight() / 2f;
        float thick = dp * 4f, rad = dp * 2f;
        float l = padH(), rt = getWidth() - padH();
        float kx = posOf(progress);

        r.set(l, cy - thick / 2f, rt, cy + thick / 2f);
        cv.drawRoundRect(r, rad, rad, slotP);
        if (kx > l) {
            r.set(l, cy - thick / 2f, kx, cy + thick / 2f);
            cv.drawRoundRect(r, rad, rad, fillP);
        }
        /* 把手：20x10px 的扁圆角矩形，槽只有 4px，上下各露 3px（QSS 里就是 margin: -3px 0） */
        float kw = dp * 20f, kh = dp * 10f;
        r.set(kx - kw / 2f, cy - kh / 2f, kx + kw / 2f, cy + kh / 2f);
        cv.drawRoundRect(r, dp * 4f, dp * 4f, dragging ? knobDown : knobP);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (cb != null) cb.onStart();
                touch(e);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) touch(e);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) touch(e);
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (cb != null) cb.onStop();
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void touch(MotionEvent e) {
        int v = valueOf(e.getX());
        if (v == progress) {
            /* 值没变也要把手跟手（点在同一档上时至少视觉别卡在原地） */
            invalidate();
            return;
        }
        progress = v;
        invalidate();
        if (cb != null) cb.onProgress(v, true);
    }
}
