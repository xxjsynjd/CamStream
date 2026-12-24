package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * OBS 混音器里那根单源音量推子（VolumeSlider 的结构）：一条槽 + 每 6 dB 一道刻度
 * + 0 dB 那道加亮加长 + 一个小把手，拖动改这一路音源的增益。
 *
 * 值域、步进跟「高级混音器」里那根滑块完全一致（-60…+6 dB，0.5 dB 一档），
 * 两边读写的是同一个 AudioBus.gainDb，所以本来就是绑在一起的：
 * 拖这根推子，高级混音器里那个数就变；在高级混音器里拖，这根把手也会跟着回来。
 */
public class Fader extends View {

    public interface OnDb { void onDb(float db); }

    private static final float RANGE = AudioBus.GAIN_MAX_DB - AudioBus.GAIN_MIN_DB;   /* 66 dB */

    private final boolean vertical;
    private final Paint slotP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    private final float dp;
    private float db;
    private boolean dragging;
    private OnDb cb;

    public Fader(Context c, boolean vertical) {
        super(c);
        this.vertical = vertical;
        dp = c.getResources().getDisplayMetrics().density;
        slotP.setColor(Color.parseColor("#23272E"));
        slotP.setStyle(Paint.Style.FILL);
        fillP.setColor(Color.parseColor("#3E4A5A"));
        fillP.setStyle(Paint.Style.FILL);
        tickP.setStrokeWidth(Math.max(1f, dp));
        tickP.setColor(Color.parseColor("#4A5058"));
        knobP.setColor(Color.parseColor("#C8CDD6"));
        knobP.setStyle(Paint.Style.FILL);
        setFocusable(true);
    }

    public void setOnDb(OnDb l) { cb = l; }

    /** 外部（高级混音器、配置恢复）改了增益：只更新显示，不再回调，免得打架 */
    public void syncDb(float d) {
        if (dragging) return;
        if (Math.abs(d - db) < 0.001f) return;
        db = clamp(d);
        invalidate();
    }

    private float clamp(float d) {
        if (d < AudioBus.GAIN_MIN_DB) d = AudioBus.GAIN_MIN_DB;
        if (d > AudioBus.GAIN_MAX_DB) d = AudioBus.GAIN_MAX_DB;
        return Math.round(d * 2f) / 2f;         /* 0.5 dB 一档，跟面板一样 */
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int wMode = MeasureSpec.getMode(wSpec), hMode = MeasureSpec.getMode(hSpec);
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        int wantW = (int) (dp * (vertical ? 22 : 120));
        int wantH = (int) (dp * (vertical ? 200 : 26));
        if (vertical) {
            setMeasuredDimension(wMode == MeasureSpec.EXACTLY ? w : wantW,
                    hMode == MeasureSpec.EXACTLY ? h : wantH);
        } else {
            setMeasuredDimension(wMode == MeasureSpec.UNSPECIFIED ? wantW : w,
                    hMode == MeasureSpec.EXACTLY ? h : wantH);
        }
    }

    private float pad() { return dp * 6; }

    private float along() {     /* 槽可用长度 */
        if (vertical) return Math.max(1f, getHeight() - pad() * 2);
        return Math.max(1f, getWidth() - pad() * 2);
    }

    private float posOf(float d) {   /* 竖：0 在顶(+6) → 1 在底(-60)；横：0 在左(-60) → 1 在右(+6) */
        float t = (d - AudioBus.GAIN_MIN_DB) / RANGE;
        if (vertical) return (1f - t) * along() + pad();
        return t * along() + pad();
    }

    private float dbOf(float p) {
        float t = (p - pad()) / along();
        if (vertical) t = 1f - t;
        return clamp(AudioBus.GAIN_MIN_DB + t * RANGE);
    }

    @Override protected void onDraw(Canvas cv) {
        float thick = dp * 2f;
        if (vertical) {
            float cx = getWidth() / 2f;
            float top = pad(), bot = getHeight() - pad();
            /* 刻度先画，槽盖在上面 */
            int steps = (int) (RANGE / 6f);
            for (int i = 0; i <= steps; i++) {
                float d = AudioBus.GAIN_MIN_DB + i * 6f;
                float y = posOf(d);
                boolean zero = Math.abs(d) < 0.01f;
                tickP.setColor(Color.parseColor(zero ? "#9AA3B2" : "#4A5058"));
                float len = zero ? dp * 7 : dp * 4;
                cv.drawLine(cx - thick / 2 - dp * 2 - len, y, cx - thick / 2 - dp * 2, y, tickP);
            }
            float ky = posOf(db);
            r.set(cx - thick / 2, top, cx + thick / 2, bot);
            cv.drawRoundRect(r, thick / 2, thick / 2, slotP);
            r.set(cx - thick / 2, ky, cx + thick / 2, bot);
            cv.drawRoundRect(r, thick / 2, thick / 2, fillP);
            float kw = Math.min(getWidth() - dp * 2, dp * 18), kh = dp * 6;
            r.set(cx - kw / 2, ky - kh / 2, cx + kw / 2, ky + kh / 2);
            cv.drawRoundRect(r, dp * 2, dp * 2, knobP);
        } else {
            float cy = getHeight() / 2f;
            float l = pad(), rt = getWidth() - pad();
            int steps = (int) (RANGE / 6f);
            for (int i = 0; i <= steps; i++) {
                float d = AudioBus.GAIN_MIN_DB + i * 6f;
                float x = posOf(d);
                boolean zero = Math.abs(d) < 0.01f;
                tickP.setColor(Color.parseColor(zero ? "#9AA3B2" : "#4A5058"));
                float len = zero ? dp * 6 : dp * 3;
                cv.drawLine(x, cy + thick / 2 + dp * 1.5f, x, cy + thick / 2 + dp * 1.5f + len, tickP);
            }
            float kx = posOf(db);
            r.set(l, cy - thick / 2, rt, cy + thick / 2);
            cv.drawRoundRect(r, thick / 2, thick / 2, slotP);
            r.set(l, cy - thick / 2, kx, cy + thick / 2);
            cv.drawRoundRect(r, thick / 2, thick / 2, fillP);
            float kw = dp * 6, kh = Math.min(getHeight() - dp * 2, dp * 18);
            r.set(kx - kw / 2, cy - kh / 2, kx + kw / 2, cy + kh / 2);
            cv.drawRoundRect(r, dp * 2, dp * 2, knobP);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                /* 竖表外面套着 HorizontalScrollView，按在推子上就别让它抢走手势 */
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                apply(e);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) apply(e);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) apply(e);
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void apply(MotionEvent e) {
        float d = dbOf(vertical ? e.getY() : e.getX());
        if (Math.abs(d - db) < 0.001f) return;
        db = d;
        invalidate();
        if (cb != null) cb.onDb(db);
    }
}
