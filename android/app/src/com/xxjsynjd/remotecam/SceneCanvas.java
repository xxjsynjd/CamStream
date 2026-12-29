package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 场景编辑画布：黑底，把每一路源的「当前画面」（没有画面就用灰块）按矩形画出来，
 * 手指按住框内拖动就是移动，按住右下角那个小方块拖动就是改大小。
 *
 * 坐标一律用 0~1 的相对值，跟输出分辨率解耦 —— 编辑时按画布大小换算，运行时按 720p/1080p 换算。
 */
public class SceneCanvas extends View {

    public static final class Layer {
        public String inst = "";
        public String label = "";
        public float x, y, w, h;
        public int op = 100;
        public Bitmap still;          /* 静帧预览，没有就是灰块 */
    }

    public interface OnEdit {
        void onRect(int i, Layer ly);
        void onSelect(int i);
    }

    private final List<Layer> layers = new ArrayList<Layer>();
    private final Paint fill = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint placeholder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();
    private final float dp;

    private int sel = -1;
    private int mode;                 /* 0 空闲 1 移动 2 缩放 */
    private float grabX, grabY;       /* 手指按下时相对图层左上角的比例偏移 */
    private OnEdit cb;

    public SceneCanvas(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(dp * 2);
        frame.setColor(Color.parseColor("#8FD8FF"));
        handle.setColor(Color.parseColor("#284CB8"));
        text.setColor(Color.WHITE);
        text.setTextSize(dp * 12);
        text.setShadowLayer(dp * 2, 0, dp, Color.BLACK);
        placeholder.setColor(Color.parseColor("#2A2E38"));
        setBackgroundColor(Color.BLACK);
    }

    public void setOnEdit(OnEdit l) { cb = l; }

    public void setLayers(List<Layer> ls, int selected) {
        layers.clear();
        layers.addAll(ls);
        sel = selected;
        invalidate();
    }

    public void setSelected(int i) {
        sel = i;
        invalidate();
    }

    public int selected() { return sel; }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = MeasureSpec.getSize(hSpec);
        /* 画布固定 16:9，除非宿主给了更矮的高度 */
        int want = Math.round(w * 9f / 16f);
        if (h > 0 && h < want) want = h;
        setMeasuredDimension(w, want);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        int W = getWidth(), H = getHeight();
        for (int i = layers.size() - 1; i >= 0; i--) {
            Layer ly = layers.get(i);
            rectOf(ly, tmp);
            fill.setAlpha(Math.max(0, Math.min(255, ly.op * 255 / 100)));
            if (ly.still != null && !ly.still.isRecycled()) {
                c.drawBitmap(ly.still, null, tmp, fill);
            } else {
                c.drawRect(tmp, placeholder);
            }
            fill.setAlpha(255);
            if (i == sel) {
                c.drawRect(tmp, frame);
                float s = dp * 18;
                c.drawRect(tmp.right - s, tmp.bottom - s, tmp.right, tmp.bottom, handle);
            }
            c.drawText(ly.label == null ? ly.inst : ly.label, tmp.left + dp * 4, tmp.top + dp * 14, text);
        }
        if (layers.isEmpty()) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.parseColor("#6B7280"));
            p.setTextSize(dp * 14);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("这个场景还没有可编辑的画面源", W / 2f, H / 2f, p);
        }
    }

    private void rectOf(Layer ly, RectF out) {
        out.set(ly.x * getWidth(), ly.y * getHeight(),
                (ly.x + ly.w) * getWidth(), (ly.y + ly.h) * getHeight());
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (layers.isEmpty()) return false;
        float px = e.getX(), py = e.getY();
        int W = getWidth(), H = getHeight();

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int hit = -1;
                for (int i = 0; i < layers.size(); i++) {     /* 靠前的在上层，先判它 */
                    rectOf(layers.get(i), tmp);
                    if (tmp.contains(px, py)) { hit = i; break; }
                }
                if (hit < 0) { sel = -1; invalidate(); return false; }
                if (hit != sel) {
                    sel = hit;
                    if (cb != null) cb.onSelect(sel);
                }
                Layer ly = layers.get(sel);
                rectOf(ly, tmp);
                float s = dp * 24;
                mode = (px > tmp.right - s && py > tmp.bottom - s) ? 2 : 1;
                grabX = (px / (float) W - ly.x);
                grabY = (py / (float) H - ly.y);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mode == 0 || sel < 0) return false;
                Layer ly = layers.get(sel);
                float fx = px / (float) W, fy = py / (float) H;
                if (mode == 1) {
                    ly.x = clamp(fx - grabX, 0f, 1f - ly.w);
                    ly.y = clamp(fy - grabY, 0f, 1f - ly.h);
                } else {
                    ly.w = clamp(fx - ly.x, 0.05f, 1f - ly.x);
                    ly.h = clamp(fy - ly.y, 0.05f, 1f - ly.y);
                }
                if (cb != null) cb.onRect(sel, ly);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = 0;
                return true;
        }
        return super.onTouchEvent(e);
    }

    private static float clamp(float v, float lo, float hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }
}
