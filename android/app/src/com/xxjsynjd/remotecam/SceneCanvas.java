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
 * 场景编辑画布（滚动式）。
 *
 * 画布空间按 OBS 语义是无限延伸的：画幅只是镜头框 (0,0)-(1,1)，源可以摆到框外。
 * 视图自己有一套 zoom + 平移，单指拖空白处平移、双指捏合缩放，「适应」一键把内容装满屏。
 *
 * 坐标一律以「画幅」为单位：x=0 画幅左边缘，x=1 右边缘，负数/大于 1 就是框外。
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
    private final RectF vFrame = new RectF();
    private final RectF frm = new RectF(0f, 0f, 1f, 1f);
    private boolean hasFrame = false;
    /** 基准框：判断"在不在框里"永远拿它当尺子，交集不回头改它，免得越拖越小 */
    private final RectF base = new RectF();
    private boolean hasBase = false;
    /** 定框那一刻，框里那批内容的位置（用来把框跟着内容一起平移，尺寸不变） */
    private final RectF frel = new RectF();
    /** 框里那批内容的身份（按源标识记，界面重建 Layer 对象也不会丢） */
    private final java.util.List<String> members = new java.util.ArrayList<>();
    private boolean followFrame = false;
    private boolean hasRel = false;
    /** 这一轮走哪一支：0=内容全在框里（左上钉住只动右下） 1=压着框边（框按框内像素的边走） 2=整块在外（框跟着它走） */
    private int frameMode = 0;
    /** 手指正按着图层（拖动/缩放中）。只有干活的时候框才跟着变，静止时不动，免得一进编辑器框就缩 */
    private boolean touching = false;
    private OnFrame frameCb = null;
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

    /** 拖手柄时的修饰：0 等比缩放，1 自由缩放（音量上），2 裁剪（音量下），3 可移出画幅（音量上+下） */
    public static final int MOD_ASPECT = 0, MOD_FREE = 1, MOD_CROP = 2, MOD_OUTSIDE = 3;
    private int mod = MOD_ASPECT;
    private float ratio0 = 1f;

    /* 「不限定视频模式」：打开后拖图层可以离开画幅（等同音量上+下），默认关 */
    private boolean freeMove = true;

    /* 自动取景：跟 1.8.8 那套镜头一样，内容跑到视野外就自动把镜头拉远，
       这样源摆到画幅外也永远看得见。手动捏合/平移/缩放之后交还给用户 */
    private boolean autoFit = true;

    /* 视图：zoom + 平移（场景单位，视图左上角对应的场景坐标） */
    private float zoom = 1f;
    private float camLeft = 0f, camTop = 0f;
    private static final float ZMIN = 0.25f, ZMAX = 5f;
    private static final float LIMIT = 6f;           /* 画外拖动兜底硬边界，防拖丢 */

    private int sel = -1;
    private int mode;                 /* 0 空闲 1 移动 2 缩放 3 平移视图 4 捏合 */
    private float downSx, downSy;
    private float startX, startY, startW, startH;
    private float panPx, panPy, panLeft0, panTop0;
    private float pinchD0, pinchZ0, pinchFx, pinchFy;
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
        camText.setColor(Color.parseColor("#3C4658"));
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
        bgPaint.setColor(Color.parseColor("#0A0C10"));
    }

    public void setOnEdit(OnEdit l) { cb = l; }

    public void setLayers(List<Layer> ls, int selected) {
        layers.clear();
        layers.addAll(ls);
        sel = selected;
        if (hasFrame && !hasAnyMember()) pickMembers();
        if (autoFit) post(new Runnable() {
            @Override public void run() { fit(); }
        });
        invalidate();
    }

    public void setModifier(int m) { mod = m; }

    /** 自动取景开关：点「适应」恢复自动，手动缩放/平移后自动关掉 */
    public void setAutoFit(boolean on) { autoFit = on; }

    /**
     * 画幅（输出框）在场景里的范围 = 输出边界。
     * 关：就是所有源的范围（输出边界由内容决定，不是相机那块 0..1），源动框跟着动。
     * 开：框冻死在打开那一刻，源可以出框，框外像素不输出。
     */
    public void frameRect(RectF out) {
        /* 开：框冻死，谁也不跟 */
        if (freeMove && hasFrame) { out.set(frm); return; }
        if (hasFrame && hasBase) {
            /* 关：分两支
               ① 内容全部待在框里 → 左上钉住，右下角按内容走（跟着位置缩放）
               ② 内容有一部分探出框 → 整框跟它平移，尺寸不变，探出去的部分仍在框外
               框外整块的东西永远不参与 */
            out.set(base);
            RectF m = new RectF();
            if (!hasRel || !curMemberBox(m)) return;
            if (frameMode == 0) {
                /* 全在框里：左上钉死，右下跟着内容 */
                out.set(base.left, base.top,
                        Math.max(base.left + 0.02f, m.right),
                        Math.max(base.top + 0.02f, m.bottom));
                return;
            }
            if (frameMode == 1) {
                if (!touching) return;
                /* 压着框边：框按"落在框里那部分像素"的上下左右边走。
                   整块都已经出去了，就退回"框跟着它走"，别把框缩没 */
                boolean apart = m.right <= base.left || m.left >= base.right
                        || m.bottom <= base.top || m.top >= base.bottom;
                if (apart) { followMembers(out); return; }
                float l = Math.max(base.left, m.left), t = Math.max(base.top, m.top);
                float r = Math.min(base.right, m.right), b = Math.min(base.bottom, m.bottom);
                if (r - l < 0.02f) r = l + 0.02f;
                if (b - t < 0.02f) b = t + 0.02f;
                out.set(l, t, r, b);
                return;
            }
            /* 整块在框外：框跟着它走，尺寸不变 */
            followMembers(out);
            return;
        }
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (Layer ly : layers) {
            l = Math.min(l, ly.x); t = Math.min(t, ly.y);
            r = Math.max(r, ly.x + ly.w); b = Math.max(b, ly.y + ly.h);
        }
        if (l > r) { out.set(0f, 0f, 1f, 1f); return; }
        if (r - l < 0.02f) r = l + 0.02f;
        if (b - t < 0.02f) b = t + 0.02f;
        out.set(l, t, r, b);
    }

    /** 框按"框里那批内容的整体位移"平移，尺寸一点不动 */
    private boolean followMembers(RectF out) {
        if (!hasRel) return false;
        RectF m = new RectF();
        if (!curMemberBox(m)) return false;
        float dx = (m.left + m.right) / 2 - (frel.left + frel.right) / 2;
        float dy = (m.top + m.bottom) / 2 - (frel.top + frel.bottom) / 2;
        out.offset(dx, dy);
        return true;
    }

    private boolean hasAnyMember() {
        for (Layer ly : layers) if (ly.inst != null && members.contains(ly.inst)) return true;
        return false;
    }

    /** 框里那批内容的包围盒（按成员身份，不看它现在飘到哪） */
    private boolean curMemberBox(RectF out) {
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (Layer ly : layers) {
            if (ly.inst == null || !members.contains(ly.inst)) continue;
            l = Math.min(l, ly.x); t = Math.min(t, ly.y);
            r = Math.max(r, ly.x + ly.w); b = Math.max(b, ly.y + ly.h);
        }
        if (l > r) return false;
        out.set(l, t, r, b);
        return true;
    }

    /** 现在这批内容相对框处在哪一支 */
    private int frameBranch() {
        RectF m = new RectF();
        if (!curMemberBox(m)) return 0;
        boolean inside = m.left >= base.left - 0.0001f && m.top >= base.top - 0.0001f
                && m.right <= base.right + 0.0001f && m.bottom <= base.bottom + 0.0001f;
        if (inside) return 0;
        boolean apart = m.right <= base.left || m.left >= base.right
                || m.bottom <= base.top || m.top >= base.bottom;
        return apart ? 2 : 1;
    }

    /** 重新认定成员：谁压在基准框里算谁 */
    private void pickMembers() {
        members.clear();
        for (Layer ly : layers) if (ly.inst != null && hitsFrame(ly)) members.add(ly.inst);
        RectF m = new RectF();
        if (curMemberBox(m)) frel.set(m); else frel.set(frm);
        hasRel = true;
        frameMode = frameBranch();
    }

    /** 松手：把现在看到的框定下来，成员重认，并落盘 */
    public void commitFrame() {
        if (!hasFrame) return;
        RectF v = new RectF();
        frameRect(v);
        frm.set(v);
        /* 只有"对象全在框里""整块在外面平移"这两种，基准才跟着挪；
           压边时的交集只当显示/输出用，不回头改基准，否则框会一轮轮缩没 */
        if (frameMode == 0 || frameMode == 2) {
            base.set(v);
            hasBase = true;
        }
        if (!hasAnyMember()) pickMembers();
        else {
            RectF m = new RectF();
            if (curMemberBox(m)) frel.set(m); else frel.set(base);
            frameMode = frameBranch();
        }
        if (frameCb != null) frameCb.onFrame(frm.left, frm.top, frm.right, frm.bottom);
        invalidate();
    }

    /** 框里那批内容的位置（落盘用） */
    public float[] frameRelArr() { return new float[]{frel.left, frel.top, frel.right, frel.bottom}; }

    /** 层有没有像素压在基准框里 */
    private boolean hitsFrame(Layer ly) {
        return !(ly.x + ly.w <= base.left || ly.x >= base.right
                || ly.y + ly.h <= base.top || ly.y >= base.bottom);
    }

    /** 框里那批内容的包围盒 */
    private boolean memberBox(RectF out) {
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (Layer ly : layers) {
            if (!hitsFrame(ly)) continue;
            l = Math.min(l, ly.x); t = Math.min(t, ly.y);
            r = Math.max(r, ly.x + ly.w); b = Math.max(b, ly.y + ly.h);
        }
        if (l > r) return false;
        out.set(l, t, r, b);
        return true;
    }

    /** 框里那批内容当前的位置（给持久化用） */
    public void getFrameRel(RectF out) { out.set(frel); }

    public void setFrameRel(float x0, float y0, float x1, float y1) {
        frel.set(x0, y0, x1, y1);
        hasRel = x1 > x0 && y1 > y0;
    }

    /** 载入持久画幅（关闭「不限定视频模式」时用） */
    public void setFrame(float x0, float y0, float x1, float y1) {
        frm.set(Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1));
        if (frm.width() < 0.02f) frm.right = frm.left + 0.02f;
        if (frm.height() < 0.02f) frm.bottom = frm.top + 0.02f;
        hasFrame = true;
        if (!hasBase) setBase(x0, y0, x1, y1);
        RectF m = new RectF();
        if (memberBox(m)) { frel.set(m); hasRel = true; }
        else { frel.set(frm); hasRel = true; }
        invalidate();
    }

    /** 基准框（尺子）：只有在"对象全在框里"和"整块在外平移"时才跟着变 */
    public void setBase(float x0, float y0, float x1, float y1) {
        base.set(Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1));
        if (base.width() < 0.02f) base.right = base.left + 0.02f;
        if (base.height() < 0.02f) base.bottom = base.top + 0.02f;
        hasBase = true;
        pickMembers();
        invalidate();
    }

    public float[] baseArr() { return new float[]{base.left, base.top, base.right, base.bottom}; }

    /** 画幅扩了要落盘 */
    public interface OnFrame { void onFrame(float x0, float y0, float x1, float y1); }

    public void setFrameListener(OnFrame l) { frameCb = l; }

    /**
     * 重算定界框（只在「不限定视频模式」关闭时跑）：
     * 框 = 全部源的范围。输出边界就是内容本身，源动框跟着动、源缩放框跟着缩放，
     * 框外的像素按像素裁掉。开启时框冻结，这里直接返回。
     */
    void recomputeFrame() {
        if (freeMove || !hasFrame) return;    /* 开着：框冻死 */
        invalidate();                         /* 关着：框按基准框现算，基准本身不动 */
    }

    /** 画幅 + 所有源的包围盒 */
    private RectF bounds(RectF out) {
        frameRect(out);
        for (Layer ly : layers) {
            if (ly.x < out.left) out.left = ly.x;
            if (ly.y < out.top) out.top = ly.y;
            if (ly.x + ly.w > out.right) out.right = ly.x + ly.w;
            if (ly.y + ly.h > out.bottom) out.bottom = ly.y + ly.h;
        }
        return out;
    }

    /**
     * 内容出了视野就重新取景。拖动中调用时把基准一起挪，保证手指下的点不跳。
     */
    private void keepVisible(float px, float py) {
        if (!autoFit || getWidth() <= 0 || getHeight() <= 0) return;
        RectF b = bounds(new RectF());
        float vw = getWidth() / pxX(), vh = getHeight() / pxY();
        float m = dp * 12 / Math.max(1f, pxX());
        boolean inside = b.left >= camLeft + m && b.top >= camTop + m
                && b.right <= camLeft + vw - m && b.bottom <= camTop + vh - m;
        if (inside) return;
        float osx = toSceneX(px), osy = toSceneY(py);
        fit();
        if (mode == 1) {                     /* 拖动中：把起点同步平移，dx 不会突变 */
            float nsx = toSceneX(px), nsy = toSceneY(py);
            startX += nsx - osx;
            startY += nsy - osy;
            downSx = nsx;
            downSy = nsy;
        }
    }

    /** 「不限定视频模式」：开了就能把源拖出画幅 */
    public void setFreeMove(boolean on) {
        if (on) {
            /* 开之前先把当前那个框拍下来，开了就用这一份，谁也别想动它 */
            frameRect(vFrame);
            frm.set(vFrame);
            base.set(vFrame);
            hasBase = true;
            hasFrame = true;
            pickMembers();
            if (frameCb != null) frameCb.onFrame(frm.left, frm.top, frm.right, frm.bottom);
        }
        freeMove = on;
        invalidate();
    }

    public void setCamera(Bitmap b) {
        cam = b;
        invalidate();
    }

    public void setSelected(int i) {
        sel = i;
        invalidate();
    }

    public int selected() { return sel; }

    /* ---------------- 视图变换 ---------------- */

    private float pxX() { return Math.max(1f, getWidth() * zoom); }
    private float pxY() { return Math.max(1f, getHeight() * zoom); }

    private float toX(float sx) { return (sx - camLeft) * pxX(); }
    private float toY(float sy) { return (sy - camTop) * pxY(); }
    private float toSceneX(float px) { return camLeft + px / pxX(); }
    private float toSceneY(float py) { return camTop + py / pxY(); }

    /** 一键适应：把画幅 + 所有源都框进视图 */
    public void fit() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        frameRect(vFrame);
        float l = vFrame.left, t = vFrame.top, r = vFrame.right, b = vFrame.bottom;
        for (Layer ly : layers) {
            l = Math.min(l, ly.x);
            t = Math.min(t, ly.y);
            r = Math.max(r, ly.x + ly.w);
            b = Math.max(b, ly.y + ly.h);
        }
        float sw = Math.max(0.2f, r - l), sh = Math.max(0.2f, b - t);
        l -= sw * 0.06f; r += sw * 0.06f;
        t -= sh * 0.06f; b += sh * 0.06f;
        sw = r - l; sh = b - t;
        /* 1 单位 x 占 pxX，1 单位 y 占 pxY，两边要同时装下 */
        float z = Math.min(getWidth() / (sw * getWidth()), getHeight() / (sh * getHeight()));
        /* 自动取景可以比手动缩放的下限更小，内容多也得全装进来 */
        zoom = Math.max(0.02f, Math.min(ZMAX, z));
        camLeft = l - ((getWidth() / (getWidth() * zoom)) - sw) / 2f;
        camTop = t - ((getHeight() / (getHeight() * zoom)) - sh) / 2f;
        invalidate();
    }

    /** 按钮缩放：以视图中心为锚 */
    public void zoomBy(float f) {
        autoFit = false;
        float cx = toSceneX(getWidth() / 2f), cy = toSceneY(getHeight() / 2f);
        zoom = Math.max(ZMIN, Math.min(ZMAX, zoom * f));
        camLeft = cx - (getWidth() / 2f) / pxX();
        camTop = cy - (getHeight() / 2f) / pxY();
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (autoFit) fit();
    }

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
        /* 画幅在屏幕上的矩形（关闭时跟着源走） */
        frameRect(vFrame);
        RectF full = new RectF(toX(vFrame.left), toY(vFrame.top),
                toX(vFrame.right), toY(vFrame.bottom));

        /* 0) 画幅外：暗底，表示"这里不会被推出去"；铺一层网格方便判断位置 */
        c.drawRect(0, 0, W, H, bgPaint);
        grid(c, W, H);

        /* 1) 画幅里：摄像头 cover 铺满整幅，没有帧就画一块 CAM 冷板 */
        c.save();
        c.clipRect(full);
        c.drawRect(full, camPlate);
        if (cam != null && !cam.isRecycled()) {
            RectF src = coverRect(cam.getWidth(), cam.getHeight(),
                    Math.round(full.width()), Math.round(full.height()));
            src.round(tmpI);
            c.drawBitmap(cam, tmpI, full, fill);
        } else {
            c.drawText("CAMERA", full.centerX(), full.centerY(), camText);
        }
        c.restore();

        /* 2) 画幅外压暗：输出只取画幅里这一块。压暗画在图层下面，
              否则源一拖出画幅就被暗幕盖住，看不见也抓不住 —— 输出里不显示 ≠ 编辑器里看不见 */
        if (full.left > 0 || full.top > 0 || full.right < getWidth() || full.bottom < getHeight()) {
            if (full.top > 0) c.drawRect(0, 0, getWidth(), full.top, dim);
            if (full.bottom < getHeight()) c.drawRect(0, full.bottom, getWidth(), getHeight(), dim);
            if (full.left > 0) c.drawRect(0, full.top, full.left, full.bottom, dim);
            if (full.right < getWidth()) c.drawRect(full.right, full.top, getWidth(), full.bottom, dim);
        }

        /* 3) 图层：列表越靠前越在上层，跟源面板同一个顺序；画幅外的也照画 */
        for (int i = layers.size() - 1; i >= 0; i--) {
            Layer ly = layers.get(i);
            rectOf(ly, tmp);
            fill.setAlpha(Math.max(0, Math.min(255, ly.op * 255 / 100)));
            if (ly.still != null && !ly.still.isRecycled()) {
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
                float s = handleOf(tmp);
                c.drawRect(tmp.right - s, tmp.bottom - s, tmp.right, tmp.bottom, handle);
            }
            c.drawText(ly.label == null ? ly.inst : ly.label, tmp.left + dp * 4, tmp.top + dp * 14, text);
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

    /** 画幅外的网格：一层很淡的参考线，滚到哪都有参照 */
    private void grid(Canvas c, int W, int H) {
        frameRect(vFrame);
        float x0 = toX(vFrame.left), x1 = toX(vFrame.right);
        float wx = x1 - x0;
        if (wx < dp * 6) return;               /* 缩太小就不画了，免得糊成一片 */
        for (int i = -40; i <= 40; i++) {
            if (i == 0 || i == 1) continue;
            float x = x0 + i * wx;
            if (x < -1 || x > W + 1) continue;
            c.drawLine(x, 0, x, H, gridPaint);
        }
        float y0 = toY(vFrame.top), wy = toY(vFrame.bottom) - y0;
        for (int i = -40; i <= 40; i++) {
            if (i == 0 || i == 1) continue;
            float y = y0 + i * wy;
            if (y < -1 || y > H + 1) continue;
            c.drawLine(0, y, W, y, gridPaint);
        }
    }

    private final Paint gridPaint = new Paint();

    {
        gridPaint.setColor(Color.parseColor("#191D26"));
        gridPaint.setStrokeWidth(1f);
    }

    /** cover：按「填满不拉伸」取源矩形，跟输出那边同一套口径 */
    private static RectF coverRect(int sw, int sh, int dw, int dh) {
        RectF r = new RectF(0, 0, sw, sh);
        if (sw <= 0 || sh <= 0) return r;
        float sAsp = sw / (float) sh, dAsp = dw / (float) dh;
        if (sAsp > dAsp) {
            float w = sh * dAsp;
            float dx = (sw - w) / 2f;
            r.set(dx, 0, dx + w, sh);
        } else {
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
        float px = e.getX(), py = e.getY();

        /* 双指：捏合缩放视图，锚在中点 */
        if (e.getPointerCount() >= 2) {
            float x0 = e.getX(0), y0 = e.getY(0), x1 = e.getX(1), y1 = e.getY(1);
            float d = (float) Math.hypot(x1 - x0, y1 - y0);
            float mx = (x0 + x1) / 2f, my = (y0 + y1) / 2f;
            if (mode != 4 && (e.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
                    || e.getActionMasked() == MotionEvent.ACTION_MOVE)) {
                mode = 4;
                autoFit = false;
                pinchD0 = Math.max(1f, d);
                pinchZ0 = zoom;
                pinchFx = toSceneX(mx);
                pinchFy = toSceneY(my);
            }
            if (mode == 4) {
                float nz = Math.max(ZMIN, Math.min(ZMAX, pinchZ0 * (d / pinchD0)));
                zoom = nz;
                /* 让捏合中点下的场景点不动 */
                camLeft = pinchFx - mx / pxX();
                camTop = pinchFy - my / pxY();
                invalidate();
                return true;
            }
        }

        if (layers.isEmpty() && e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mode = 3;
            panPx = px; panPy = py; panLeft0 = camLeft; panTop0 = camTop;
            return true;
        }

        float sx = toSceneX(px), sy = toSceneY(py);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int hit = -1;
                for (int i = 0; i < layers.size(); i++) {     /* 靠前的在上层，先判它 */
                    rectOf(layers.get(i), tmp);
                    if (tmp.contains(px, py)) { hit = i; break; }
                }
                if (hit < 0) {
                    /* 没点到图层 = 拖画布（滚动式） */
                    mode = 3;
                    autoFit = false;
                    panPx = px; panPy = py; panLeft0 = camLeft; panTop0 = camTop;
                    return true;
                }
                if (hit != sel) {
                    sel = hit;
                    if (cb != null) cb.onSelect(sel);
                }
                Layer ly = layers.get(sel);
                if (!freeMove) frameMode = frameBranch();   /* 这一轮的分支此刻定下来，途中不再变 */
                touching = true;
                rectOf(ly, tmp);
                float s = handleOf(tmp);
                float mi = handleOf(tmp);
                boolean inBox = px >= tmp.left && px <= tmp.right && py >= tmp.top && py <= tmp.bottom;
                mode = (inBox && px > tmp.right - mi && py > tmp.bottom - mi) ? 2 : 1;
                downSx = sx; downSy = sy;
                startX = ly.x; startY = ly.y; startW = ly.w; startH = ly.h;
                ratio0 = ly.h / Math.max(0.01f, ly.w);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mode == 4) {
                    /* 捏合缩放结束后松掉一根手指：剩下那根不能接着当缩放用，
                       否则会拿上一段手势的起点算增量，图层一下被缩成一小块 */
                    if (e.getPointerCount() < 2) mode = 0;
                    return true;
                }
                if (mode == 3) {
                    camLeft = panLeft0 - (px - panPx) / pxX();
                    camTop = panTop0 - (py - panPy) / pxY();
                    invalidate();
                    return true;
                }
                if (mode == 0 || sel < 0) return false;
                Layer ly = layers.get(sel);
                float dx = sx - downSx, dy = sy - downSy;
                if (mode == 1) {
                    float nx = startX + dx, ny = startY + dy;
                    /* 两种模式都不夹在画幅里：
                       关着时画幅跟着源走（源动，框跟着动）；打开时框钉死，源出框那部分不输出。
                       边界只看自己（±LIMIT 帧），不参照别的源，免得被别人的摆放夹住 */
                    nx = clamp(nx, -LIMIT, LIMIT);
                    ny = clamp(ny, -LIMIT, LIMIT);
                    ly.x = nx;
                    ly.y = ny;
                    /* 框的跟随统一由 frameRect 按"框里内容的整体位移"算，这里不再二次平移 */
                    recomputeFrame();
                } else if (mod == MOD_CROP) {
                    /* 裁剪：框变小→源窗口等比变小，像素密度不变，所以"裁"不会把画面缩掉 */
                    float nw = clamp(startW + dx, 0.02f, 4f);
                    float nh = clamp(startH + dy, 0.02f, 4f);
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
                    /* 自由缩放：两个方向各自变，但不许缩到屏幕上薄成一条线，否则再也抓不回来 */
                    float minW = Math.max(0.02f, dp * 10 / pxX());
                    float minH = Math.max(0.02f, dp * 10 / pxY());
                    ly.w = clamp(startW + dx, minW, 4f);
                    ly.h = clamp(startH + dy, minH, 4f);
                } else {
                    float w = clamp(startW + dx, Math.max(0.02f, dp * 10 / pxX()), 4f);
                    ly.w = w;
                    ly.h = clamp(w * ratio0, Math.max(0.02f, dp * 10 / pxY()), 4f);
                }
                recomputeFrame();
                if (cb != null) cb.onRect(sel, ly);
                keepVisible(px, py);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_UP:
                /* 手指数量一变就结束当前手势，下一次 DOWN 重新取基准 */
                if (mode == 1 || mode == 2) commitFrame();
                touching = false;
                mode = 0;
                keepVisible(px, py);
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }

    /**
     * 手柄的范围：固定 dp*24 在框被缩小之后会盖满整个框，
     * 于是"想移动"变成"一直在缩放"，框再小就彻底挪不动。
     * 按框的尺寸自适应，始终给框中间留一块能直接拖动的地方。
     */
    private float handleOf(RectF r) {
        float cap = Math.min(r.width(), r.height()) * 0.45f;
        float s = Math.min(dp * 24, cap);
        return Math.max(Math.min(dp * 8, cap), s);
    }

    private static float clamp(float v, float lo, float hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }
}
