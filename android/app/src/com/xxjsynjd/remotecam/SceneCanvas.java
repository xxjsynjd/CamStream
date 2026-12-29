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
 * 场景编辑画布。
 *
 * 跟 OBS 一样：**画幅只是镜头框，空间是无限延伸的**——源可以摆到画幅外、甚至完全在画外，
 * 编辑器会自动把镜头拉远，让你始终看得见所有源和画幅。
 *
 * 坐标一律是「画幅」为单位：x=0 是画幅左边缘，x=1 是右边缘，负数/大于 1 就是画幅外。
 * 手指按住框内拖动是移动，按住右下角小方块拖动是缩放/裁剪（看修饰键）。
 */
public class SceneCanvas extends View {

    public static final class Layer {
        public String inst = "";
        public String label = "";
        public float x, y, w, h;
        public int op = 100;
        public boolean crop;          /* 裁剪过没有（cw/ch < 1 就是裁过） */
        /* 源图上的可见窗口（0~1）：框变小同时窗口等比变小，像素密度不变，所以裁和缩互不干扰 */
        public float cx = 0f, cy = 0f, cw = 1f, ch = 1f;
        public Bitmap still;          /* 静帧预览，没有就是灰块 */
    }

    public interface OnEdit {
        void onRect(int i, Layer ly);
        void onSelect(int i);
        void onCrop(int i, Layer ly);     /* 裁剪标记变了要落盘 */
    }

    private final List<Layer> layers = new ArrayList<Layer>();
    private final Paint fill = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint placeholder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();
    private final android.graphics.Rect tmpI = new android.graphics.Rect();
    private final Paint camPlate = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint camText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outFrame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outLabel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frameLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frameLabel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    /* 摄像头底图：跟输出画面一样 cover 铺满画幅 */
    private Bitmap cam;
    /* edge 档时输出范围（0~1），范围外要压暗，跟实际输出对齐 */
    private boolean edgeMode;
    private float outR = 1f, outB = 1f;

    /** 拖手柄时的修饰：0 等比缩放，1 自由缩放（音量上），2 裁剪（音量下），3 可移出画幅（音量上+下） */
    public static final int MOD_ASPECT = 0, MOD_FREE = 1, MOD_CROP = 2, MOD_OUTSIDE = 3;
    private int mod = MOD_ASPECT;
    private float ratio0 = 1f;        /* 起拖时的宽高比，等比缩放靠它 */

    /* 镜头：把「场景坐标」映射到视图像素。框画幅 = (0,0)-(1,1)，画幅外也能看到 */
    private float camScale = 1f, camLeft = 0f, camTop = 0f;
    private final RectF frameRect = new RectF();
    private static final float PAD = 0.05f;          /* 镜头留白（占场景跨度比例） */
    private static final float LIMIT = 6f;           /* 画外拖动的硬边界，防止拖丢 */

    private int sel = -1;
    private int mode;                 /* 0 空闲 1 移动 2 缩放 */
    private float downSx, downSy;     /* 按下点的场景坐标 */
    private float startX, startY, startW, startH;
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

        camPlate.setColor(Color.parseColor("#1B1F27"));
        camText.setColor(Color.parseColor("#3C4350"));
        camText.setTextSize(dp * 16);
        camText.setTextAlign(Paint.Align.CENTER);
        dim.setColor(Color.parseColor("#B3000000"));
        outFrame.setStyle(Paint.Style.STROKE);
        outFrame.setStrokeWidth(dp * 1.5f);
        outFrame.setColor(Color.parseColor("#FFC53D"));
        outFrame.setPathEffect(new android.graphics.DashPathEffect(new float[] { dp * 6, dp * 4 }, 0));
        outLabel.setColor(Color.parseColor("#FFC53D"));
        outLabel.setTextSize(dp * 11);

        frameLine.setStyle(Paint.Style.STROKE);
        frameLine.setStrokeWidth(dp * 1);
        frameLine.setColor(Color.parseColor("#5A6272"));
        frameLabel.setColor(Color.parseColor("#5A6272"));
        frameLabel.setTextSize(dp * 10);
        bgPaint.setColor(Color.parseColor("#0B0D12"));
    }

    public void setOnEdit(OnEdit l) { cb = l; }

    public void setLayers(List<Layer> ls, int selected) {
        layers.clear();
        layers.addAll(ls);
        sel = selected;
        invalidate();
    }

    public void setModifier(int m) { mod = m; }

    public void setCamera(Bitmap b) {
        cam = b;
        invalidate();
    }

    /** 跟"场景画面尺寸"档位对齐：edge 档下输出只到内容右/下边缘 */
    public void setOutput(boolean edge, float r, float b) {
        edgeMode = edge;
        outR = Math.max(0.02f, Math.min(1f, r));
        outB = Math.max(0.02f, Math.min(1f, b));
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

    /**
     * 算镜头：把所有源 + 画幅 (0,0)-(1,1) 都框进来，等比放进视图，四周留一点白。
     * 源被拖到画幅外时镜头自动拉远，所以画布看起来是"无限延伸"的。
     */
    private void computeCamera() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        float left = 0f, top = 0f, right = 1f, bottom = 1f;
        for (Layer ly : layers) {
            left = Math.min(left, ly.x);
            top = Math.min(top, ly.y);
            right = Math.max(right, ly.x + ly.w);
            bottom = Math.max(bottom, ly.y + ly.h);
        }
        float sw = Math.max(0.2f, right - left);
        float sh = Math.max(0.2f, bottom - top);
        float padX = sw * PAD, padY = sh * PAD;
        left -= padX; right += padX; top -= padY; bottom += padY;
        sw = right - left; sh = bottom - top;

        float s = Math.min(getWidth() / sw, getHeight() / sh);
        camScale = s;
        /* 居中 */
        camLeft = left - ((getWidth() / s) - sw) / 2f;
        camTop = top - ((getHeight() / s) - sh) / 2f;

        frameRect.set(toX(0), toY(0), toX(1), toY(1));
    }

    private float toX(float sx) { return (sx - camLeft) * camScale; }
    private float toY(float sy) { return (sy - camTop) * camScale; }
    private float toSceneX(float px) { return camLeft + px / camScale; }
    private float toSceneY(float py) { return camTop + py / camScale; }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        computeCamera();
        int W = getWidth(), H = getHeight();
        RectF full = new RectF(frameRect);

        /* 0) 画幅外：比画幅暗一档，表示"这里不会被推出去" */
        c.drawRect(0, 0, W, H, bgPaint);

        /* 1) 画幅里：摄像头 cover 铺满整幅，没有帧就画一块 CAM 冷板 */
        c.save();
        c.clipRect(full);
        if (cam != null && !cam.isRecycled()) {
            RectF src = coverRect(cam.getWidth(), cam.getHeight(),
                    Math.round(full.width()), Math.round(full.height()));
            src.round(tmpI);
            c.drawBitmap(cam, tmpI, full, fill);
        } else {
            c.drawRect(full, camPlate);
            c.drawText("CAMERA", full.centerX(), full.centerY(), camText);
        }
        c.restore();

        /* 2) 图层：列表越靠前越在上层，跟源面板同一个顺序；画幅外的也照画，方便摆 */
        for (int i = layers.size() - 1; i >= 0; i--) {
            Layer ly = layers.get(i);
            rectOf(ly, tmp);
            fill.setAlpha(Math.max(0, Math.min(255, ly.op * 255 / 100)));
            if (ly.still != null && !ly.still.isRecycled()) {
                /* 源窗口（裁剪）直接映射到框：裁多少只看窗口，缩多少只看框，两者互不覆盖 */
                int bw = ly.still.getWidth(), bh = ly.still.getHeight();
                tmpI.set(Math.round(ly.cx * bw), Math.round(ly.cy * bh),
                        Math.round((ly.cx + ly.cw) * bw), Math.round((ly.cy + ly.ch) * bh));
                if (tmpI.width() < 1) tmpI.right = tmpI.left + 1;
                if (tmpI.height() < 1) tmpI.bottom = tmpI.top + 1;
                c.drawBitmap(ly.still, tmpI, tmp, fill);
            } else {
                c.drawRect(tmp, placeholder);
            }
            fill.setAlpha(255);
            if (i == sel) {
                c.drawRect(tmp, frame);
                float s = Math.max(dp * 10, Math.min(dp * 18, tmp.width() / 3));
                c.drawRect(tmp.right - s, tmp.bottom - s, tmp.right, tmp.bottom, handle);
            }
            c.drawText(ly.label == null ? ly.inst : ly.label, tmp.left + dp * 4, tmp.top + dp * 14, text);
        }

        /* 3) edge 档：把最后真正会推出去的那块框出来，框外的部分压暗，所见即输出 */
        if (edgeMode && (outR < 0.999f || outB < 0.999f)) {
            RectF keep = new RectF(full.left, full.top,
                    full.left + full.width() * outR, full.top + full.height() * outB);
            if (keep.right < full.right)
                c.drawRect(keep.right, full.top, full.right, full.bottom, dim);
            if (keep.bottom < full.bottom)
                c.drawRect(full.left, keep.bottom, full.right, full.bottom, dim);
            c.drawRect(keep, outFrame);
            c.drawText(Math.round(outR * 100) + "% × " + Math.round(outB * 100) + "%",
                    keep.left + dp * 6, keep.top + dp * 16, outLabel);
        }

        /* 画幅边框：告诉人哪块会被推出去 */
        c.drawRect(full, frameLine);
        c.drawText("输出画面", full.left + dp * 6, full.top - dp * 6, frameLabel);

        if (layers.isEmpty()) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.parseColor("#6B7280"));
            p.setTextSize(dp * 14);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("这个场景还没有可编辑的画面源", W / 2f, H / 2f, p);
        }
    }

    /** cover：按「填满不拉伸」取源矩形，跟输出那边同一套口径 */
    private static RectF coverRect(int sw, int sh, int dw, int dh) {
        RectF r = new RectF(0, 0, sw, sh);
        if (sw <= 0 || sh <= 0) return r;
        float sAsp = sw / (float) sh, dAsp = dw / (float) dh;
        if (sAsp > dAsp) {                    /* 源更宽：左右各裁一点 */
            float w = sh * dAsp;
            float dx = (sw - w) / 2f;
            r.set(dx, 0, dx + w, sh);
        } else {                              /* 源更高：上下各裁一点 */
            float h = sw / dAsp;
            float dy = (sh - h) / 2f;
            r.set(0, dy, sw, dy + h);
        }
        return r;
    }

    private void rectOf(Layer ly, RectF out) {
        out.set(toX(ly.x), toY(ly.y), toX(ly.x + ly.w), toY(ly.y + ly.h));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (layers.isEmpty()) return false;
        float px = e.getX(), py = e.getY();
        float sx = toSceneX(px), sy = toSceneY(py);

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
                downSx = sx;
                downSy = sy;
                startX = ly.x; startY = ly.y; startW = ly.w; startH = ly.h;
                ratio0 = ly.h / Math.max(0.01f, ly.w);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mode == 0 || sel < 0) return false;
                Layer ly = layers.get(sel);
                float dx = sx - downSx, dy = sy - downSy;
                if (mode == 1) {
                    float nx = startX + dx, ny = startY + dy;
                    if (mod == MOD_OUTSIDE) {
                        /* 音量上+下：可以拖到画幅外，画布无限延伸 */
                        nx = clamp(nx, -LIMIT, LIMIT);
                        ny = clamp(ny, -LIMIT, LIMIT);
                    } else {
                        nx = clamp(nx, 0f, Math.max(0f, 1f - ly.w));
                        ny = clamp(ny, 0f, Math.max(0f, 1f - ly.h));
                    }
                    ly.x = nx;
                    ly.y = ny;
                } else if (mod == MOD_CROP) {
                    /* 裁剪：框变小→源窗口等比变小，像素密度不变，所以"裁"不会把画面缩掉 */
                    float nw = clamp(startW + dx, 0.05f, 4f);
                    float nh = clamp(startH + dy, 0.05f, 4f);
                    /* 边界：框最多放到"源窗口刚好用尽"为止。再放就变成缩放了，那是另一件事 */
                    float maxW = ly.w * ((1f - ly.cx) / Math.max(0.001f, ly.cw));
                    float maxH = ly.h * ((1f - ly.cy) / Math.max(0.001f, ly.ch));
                    nw = Math.min(nw, maxW);
                    nh = Math.min(nh, maxH);
                    float fw2 = nw / Math.max(0.01f, ly.w);
                    float fh2 = nh / Math.max(0.01f, ly.h);
                    ly.cw = clamp(ly.cw * fw2, 0.02f, 1f - ly.cx);
                    ly.ch = clamp(ly.ch * fh2, 0.02f, 1f - ly.cy);
                    ly.w = nw;
                    ly.h = nh;
                    ly.crop = (ly.cw < 0.999f || ly.ch < 0.999f);
                    if (cb != null) cb.onCrop(sel, ly);
                } else if (mod == MOD_FREE) {
                    /* 音量上键：自由缩放，只动框，源窗口不动 */
                    ly.w = clamp(startW + dx, 0.05f, 4f);
                    ly.h = clamp(startH + dy, 0.05f, 4f);
                } else {
                    /* 默认：等比缩放，只动框，源窗口不动 */
                    float w = clamp(startW + dx, 0.05f, 4f);
                    ly.w = w;
                    ly.h = clamp(w * ratio0, 0.05f, 4f);
                }
                if (cb != null) cb.onRect(sel, ly);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = 0;
                invalidate();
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
