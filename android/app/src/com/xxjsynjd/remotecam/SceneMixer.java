package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 场景合成器：把当前场景里挂的几路媒体源按各自的矩形叠成一张画面。
 *
 * 为什么要它：APP 原来的视频出口只有一路（cam / dvd / app 三选一，互斥），
 * 想同屏看到两路以上的画面，只能在这里把各路的 JPEG 逐帧合到一张画布上，
 * 合完再往 latest/seq 里塞 —— 对 /video、/snapshot、看门狗都是透明的。
 *
 * 图层几何存在场景的 props 里（跟 OBS 把源的位置存进场景一个意思）：
 *   player.x / player.y / player.w / player.h   0~1 的相对矩形
 *   player.op                                   不透明度 0~100
 *   scene.cam = "1"                             要不要把摄像头当背景垫在最底下
 *
 * 叠放顺序跟界面上的源列表一致：列表越靠前越在上层。
 */
public class SceneMixer {

    public interface Listener {
        void onFrame(byte[] jpeg);
        void onError(String why);
    }

    /** props 里几个键名的后缀（前面拼实例 id） */
    public static final String K_X = ".x";
    public static final String K_Y = ".y";
    public static final String K_W = ".w";
    public static final String K_H = ".h";
    public static final String K_OP = ".op";
    public static final String K_CAM = "scene.cam";

    private static final class Layer {
        boolean crop;
        float cx, cy, cw = 1f, ch = 1f;
        String inst = "";
        Player pl;
        PlayerVideo pv;
        volatile byte[] frame;           /* 解码线程刚吐出来的一帧 JPEG */
        volatile long frameAt;
        Bitmap bmp;                      /* 合成线程自己解出来的位图 */
        byte[] bmpFrom;                  /* 上面这张位图是从哪一帧解的，同一帧不重复解 */
        float x, y, w, h;
        int op = 100;
        boolean vis = true;      /* 眼睛：关掉的这一路还在播、还有声，只是不进画面 */
    }

    private final Context ctx;
    private final String col;
    private final String sceneName;
    private final int baseW, baseH, quality, maxFps;
    /** 实际输出尺寸：sizeMode=edge 时会按图层右/下边缘缩到内容范围 */
    private int outW, outH;
    private final Listener cb;
    private final List<Layer> layers = new ArrayList<Layer>();

    private volatile boolean run;
    private Thread comp;
    private Bitmap canvasBmp;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private volatile boolean camWanted;
    private volatile byte[] camFrame;
    private volatile long camAt;
    private Bitmap camBmp;
    private byte[] camFrom;

    private volatile long lastOutAt;
    private volatile int composed;

    public SceneMixer(Context c, String col, String sceneName,
                      int outW, int outH, int quality, int maxFps, Listener l) {
        this.ctx = c.getApplicationContext();
        this.col = col;
        this.sceneName = sceneName;
        this.baseW = Math.max(160, outW);
        this.baseH = Math.max(120, outH);
        this.outW = this.baseW;
        this.outH = this.baseH;
        this.quality = Math.max(30, Math.min(95, quality));
        this.maxFps = Math.max(1, Math.min(30, maxFps));
        this.cb = l;
    }

    /** 摄像头是场景的必选底层：只要在踩场景，就得有它 */
    public boolean wantsCamera() { return true; }

    public boolean running() { return run; }

    /** 正在出帧的那几路（含摄像头）：给客户端设备下拉用。
     *  staleMs 内有过帧才算"正在播放"，免得把挂在那儿没画面的源也列出来 */
    public java.util.List<String> liveInsts(long staleMs) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        long now = System.currentTimeMillis();
        if (camWanted && camFrame != null && camAt > 0 && now - camAt < staleMs) out.add("cam");
        for (Layer ly : layers) {
            if (ly.frame == null || ly.frameAt <= 0) continue;
            if (now - ly.frameAt > staleMs) continue;
            if (!out.contains(ly.inst)) out.add(ly.inst);
        }
        return out;
    }

    /** 场景里排着的每一路源（不看此刻有没有帧）。
     *  设备下拉要用这个：某一路暂时没出帧（刚起播、卡了一下）不该从下拉里消失，
     *  否则用户想切过去都切不到，只能看到前后摄。 */
    public java.util.List<String> srcInsts() {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        for (Layer ly : layers) {
            if (ly.inst != null && ly.inst.length() > 0 && !out.contains(ly.inst))
                out.add(ly.inst);
        }
        return out;
    }

    /** 单信号：直接把这路源的原始帧给出去（不重编码、不套场景布局）。cam = 摄像头 */
    public byte[] sourceFrame(String inst) {
        if (inst == null || inst.length() == 0) return null;
        if ("cam".equals(inst)) return camFrame;
        for (Layer ly : layers) {
            if (inst.equals(ly.inst)) return ly.frame;
        }
        return null;
    }

    public long lastFrameAt() { return lastOutAt; }

    /** 摄像头帧（服务那边把相机回调转过来） */
    public void setCameraFrame(byte[] jpeg) {
        camFrame = jpeg;
        camAt = System.currentTimeMillis();
    }

    public void start() {
        stop();
        PlaylistStore ps = PlaylistStore.get(ctx);
        PlaylistStore.Set set = ps.get(col);
        PlaylistStore.Scene sc = set == null ? null : set.scene(sceneName);
        if (sc == null) { cb.onError("场景不存在：" + sceneName); return; }

        camWanted = true;      /* 摄像头恒为底层 */
        List<String> srcs = new ArrayList<String>(sc.sources);

        for (String inst : srcs) {
            if (!PlaylistStore.isMedia(inst)) continue;
            Layer ly = new Layer();
            ly.inst = inst;
            ly.x = f(sc.props.get(inst + K_X), 0f);
            ly.y = f(sc.props.get(inst + K_Y), 0f);
            ly.w = f(sc.props.get(inst + K_W), 1f);
            ly.h = f(sc.props.get(inst + K_H), 1f);
            ly.op = (int) Math.max(0, Math.min(100, f(sc.props.get(inst + K_OP), 100f)));
            ly.vis = !"0".equals(sc.props.get(inst + ".vis"));
            ly.cx = f(sc.props.get(inst + ".cx"), 0f);
            ly.cy = f(sc.props.get(inst + ".cy"), 0f);
            ly.cw = f(sc.props.get(inst + ".cw"), 1f);
            ly.ch = f(sc.props.get(inst + ".ch"), 1f);
            if (ly.cw <= 0.01f) ly.cw = 1f;
            if (ly.ch <= 0.01f) ly.ch = 1f;
            ly.crop = (ly.cw < 0.999f || ly.ch < 0.999f);
            if (ly.w <= 0.01f) ly.w = 1f;
            if (ly.h <= 0.01f) ly.h = 1f;

            Player pl = Player.getOrCreate(ctx, PlaylistStore.busOf(inst));
            ly.pl = pl;
            ensurePlaying(ps, sc, inst, pl);

            final Layer fly = ly;
            ly.pv = new PlayerVideo(pl, new PlayerVideo.Listener() {
                @Override public void onFrame(byte[] jpeg) { fly.frame = jpeg; fly.frameAt = System.currentTimeMillis(); }
                @Override public void onFile(String name) { }
                @Override public void onError(String why) { DiagLog.log("场景图层 " + fly.inst + "：" + why); }
            });
            ly.pv.start(quality, maxFps, 0);
            layers.add(ly);
            DiagLog.log("场景图层 " + inst + " 矩形 " + ly.x + "," + ly.y + " " + ly.w + "x" + ly.h
                    + " 不透明 " + ly.op);
        }

        applySizeMode(sc);

        run = true;
        comp = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "scenemix");
        comp.start();
        DiagLog.log("场景合成启动：" + col + " / " + sceneName + " 图层 " + layers.size()
                + " 输出 " + outW + "x" + outH + " 摄像头背景 " + camWanted);
    }

    /**
     * 画布尺寸口径（设置 → 视频 → 场景画面尺寸）：
     *  - in   输入尺寸：跟采集/预设一致
     *  - edge 按图层右边缘/下边缘：把画布收到内容实际占用的那点范围，右边和下边的黑边不要
     */
    /* 画幅在场景坐标里的范围：不限定视频模式=钉死 (0,0)-(1,1)；
       开关两态：关=实时包围盒，开=冻结快照 */
    private float fx0 = 0f, fy0 = 0f, fx1 = 1f, fy1 = 1f;

    /* 输出边界 = 内容本身（所有可见源的范围），框外像素一律裁掉；
       开「不限定视频模式」时边界冻住，源出框的像素同样裁掉 */
    private void applyFrame(PlaylistStore.Scene sc) {
        if (new Config(ctx).freeMove()) {
            /* 开：边界冻住，用编辑器打开开关那一刻存下的快照 */
            try {
                PlaylistStore ps = PlaylistStore.get(ctx);
                {
                    float x0 = Float.parseFloat(ps.srcProp(col, sc.name, "@frame", "x0", "0"));
                    float y0 = Float.parseFloat(ps.srcProp(col, sc.name, "@frame", "y0", "0"));
                    float x1 = Float.parseFloat(ps.srcProp(col, sc.name, "@frame", "x1", "1"));
                    float y1 = Float.parseFloat(ps.srcProp(col, sc.name, "@frame", "y1", "1"));
                    if (x1 - x0 > 0.01f && y1 - y0 > 0.01f) {
                        fx0 = x0; fy0 = y0; fx1 = x1; fy1 = y1;
                        return;
                    }
                }
            } catch (Throwable t) { }
            /* 没有基准框：就按全部可见源 */
            float l2 = Float.MAX_VALUE, t2 = Float.MAX_VALUE, r2 = -Float.MAX_VALUE, b2 = -Float.MAX_VALUE;
            for (Layer ly : layers) {
                if (!ly.vis) continue;
                l2 = Math.min(l2, ly.x); t2 = Math.min(t2, ly.y);
                r2 = Math.max(r2, ly.x + ly.w); b2 = Math.max(b2, ly.y + ly.h);
            }
            if (l2 > r2) { fx0 = 0f; fy0 = 0f; fx1 = 1f; fy1 = 1f; return; }
            fx0 = l2; fy0 = t2; fx1 = r2; fy1 = b2;
            return;
        }
        /* 关：用编辑器算好的基准框（框跟着框里的内容平移过），源超出框的部分按像素裁掉 */
        float bx0 = 0f, by0 = 0f, bx1 = 1f, by1 = 1f;
        try {
            PlaylistStore ps2 = PlaylistStore.get(ctx);
            bx0 = Float.parseFloat(ps2.srcProp(col, sc.name, "@frame", "x0", "0"));
            by0 = Float.parseFloat(ps2.srcProp(col, sc.name, "@frame", "y0", "0"));
            bx1 = Float.parseFloat(ps2.srcProp(col, sc.name, "@frame", "x1", "1"));
            by1 = Float.parseFloat(ps2.srcProp(col, sc.name, "@frame", "y1", "1"));
        } catch (Throwable t) { }
        if (!(bx1 - bx0 > 0.01f && by1 - by0 > 0.01f)) {
            float l2 = Float.MAX_VALUE, t2 = Float.MAX_VALUE, r2 = -Float.MAX_VALUE, b2 = -Float.MAX_VALUE;
            for (Layer ly : layers) {
                if (!ly.vis) continue;
                l2 = Math.min(l2, ly.x); t2 = Math.min(t2, ly.y);
                r2 = Math.max(r2, ly.x + ly.w); b2 = Math.max(b2, ly.y + ly.h);
            }
            if (l2 > r2) { bx0 = 0f; by0 = 0f; bx1 = 1f; by1 = 1f; }
            else { bx0 = l2; by0 = t2; bx1 = r2; by1 = b2; }
        }
        /* 关：编辑器已经把框跟随内容算好并落盘了，这里直接用 */
        fx0 = bx0; fy0 = by0; fx1 = bx1; fy1 = by1;
    }

    private void applySizeMode(PlaylistStore.Scene sc) {
        applyFrame(sc);
        outW = baseW % 2 == 0 ? baseW : baseW - 1;
        outH = baseH % 2 == 0 ? baseH : baseH - 1;
    }

    private void ensurePlaying(PlaylistStore ps, PlaylistStore.Scene sc, String inst, Player pl) {
        try {
            if (pl.isPlayingNow()) return;
            if (pl.count() > 0) { pl.play(pl.index() < 0 ? 0 : pl.index()); return; }
            List<File> files = new ArrayList<File>();
            for (String p : ps.tracksOf(col, sceneName, inst)) {
                File f = new File(p);
                if (!(f.isFile() && f.length() > 0)) {
                    File alt = new File(new Config(ctx).playerDir(), f.getName());
                    if (alt.isFile() && alt.length() > 0) f = alt;
                }
                if (f.isFile() && f.length() > 0) files.add(f);
            }
            if (files.isEmpty()) { DiagLog.log("场景图层 " + inst + "：这一路没有曲目，先空着"); return; }
            pl.setQueue(files, 0, true);
        } catch (Throwable t) {
            DiagLog.log("场景图层 " + inst + " 起播失败：" + t);
        }
    }

    public void stop() {
        run = false;
        Thread t = comp;
        comp = null;
        if (t != null) t.interrupt();
        for (Layer ly : layers) {
            if (ly.pv != null) { try { ly.pv.stop(); } catch (Throwable ignored) { } }
            if (ly.bmp != null && !ly.bmp.isRecycled()) { try { ly.bmp.recycle(); } catch (Throwable ignored) { } }
            ly.bmp = null;
        }
        layers.clear();
        if (canvasBmp != null && !canvasBmp.isRecycled()) {
            try { canvasBmp.recycle(); } catch (Throwable ignored) { }
        }
        canvasBmp = null;
        if (camBmp != null && !camBmp.isRecycled()) {
            try { camBmp.recycle(); } catch (Throwable ignored) { }
        }
        camBmp = null;
        camFrame = null;
    }

    private void loop() {
        final long gap = 1000L / maxFps;
        while (run) {
            long t0 = SystemClock.elapsedRealtime();
            try { composeOnce(); } catch (Throwable t) { DiagLog.log("场景合成失败：" + t); }
            long spent = SystemClock.elapsedRealtime() - t0;
            long rest = gap - spent;
            if (rest > 0) SystemClock.sleep(rest);
            else SystemClock.sleep(2);
        }
    }

    private void composeOnce() {
        if (canvasBmp == null) {
            canvasBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        }
        Canvas c = new Canvas(canvasBmp);
        c.drawColor(Color.BLACK);
        /* 一个场景单位 = 固定多少个输出像素。画幅变大只是画布变大，
           里面的东西按原比例、原位置摆着，不会跟着被放大/挪位置 */
        float pxU = outW / Math.max(0.01f, fx1 - fx0);
        float pyU = outH / Math.max(0.01f, fy1 - fy0);

        /* 1) 摄像头当背景：铺满、按比例裁（不留黑边） */
        if (camWanted) {
            byte[] cf = camFrame;
            if (cf != null && cf != camFrom) {
                Bitmap nb = decode(cf, outW, outH);
                if (nb != null) {
                    if (camBmp != null && !camBmp.isRecycled()) camBmp.recycle();
                    camBmp = nb;
                    camFrom = cf;
                }
            }
            if (camBmp != null && !camBmp.isRecycled())
                drawCover(c, camBmp, new RectF((0f - fx0) * pxU, (0f - fy0) * pyU,
                        (1f - fx0) * pxU, (1f - fy0) * pyU), 255);
        }

        /* 2) 图层：列表越靠前越在上层，所以倒着画，先画的在底下 */
        for (int i = layers.size() - 1; i >= 0; i--) {
            Layer ly = layers.get(i);
            if (!ly.vis) continue;
            RectF dst = new RectF((ly.x - fx0) * pxU, (ly.y - fy0) * pyU,
                    (ly.x + ly.w - fx0) * pxU, (ly.y + ly.h - fy0) * pyU);
            if (dst.right <= dst.left || dst.bottom <= dst.top) continue;
            int px = Math.max(1, Math.round(dst.width()));
            int py = Math.max(1, Math.round(dst.height()));

            byte[] f = ly.frame;
            if (f != null && f != ly.bmpFrom) {
                Bitmap nb = decode(f, px, py);
                if (nb != null) {
                    if (ly.bmp != null && !ly.bmp.isRecycled()) ly.bmp.recycle();
                    ly.bmp = nb;
                    ly.bmpFrom = f;
                }
            }
            if (ly.bmp == null || ly.bmp.isRecycled()) continue;
            int a = (int) Math.max(0, Math.min(255, ly.op * 255 / 100));
            paint.setAlpha(a);
            /* 源窗口（裁剪）→ 框：裁多少看窗口，缩多少看框，互不覆盖，跟编辑器同一套 */
            int bw = ly.bmp.getWidth(), bh = ly.bmp.getHeight();
            Rect src2 = new Rect(Math.round(ly.cx * bw), Math.round(ly.cy * bh),
                    Math.round((ly.cx + ly.cw) * bw), Math.round((ly.cy + ly.ch) * bh));
            if (src2.width() < 1) src2.right = src2.left + 1;
            if (src2.height() < 1) src2.bottom = src2.top + 1;
            c.drawBitmap(ly.bmp, src2, dst, paint);
            paint.setAlpha(255);
        }

        ByteArrayOutputStream bos = new ByteArrayOutputStream(outW * outH / 6);
        canvasBmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
        byte[] jpeg = bos.toByteArray();
        if (jpeg != null && jpeg.length > 0) {
            lastOutAt = System.currentTimeMillis();
            composed++;
            cb.onFrame(jpeg);
        }
    }

    private Bitmap decode(byte[] jpeg, int w, int h) {
        if (jpeg == null || jpeg.length == 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int samp = 1;
            while (o.outWidth / (samp * 2) >= w && o.outHeight / (samp * 2) >= h) samp *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = samp;
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 铺满并居中裁（摄像头背景用，比例不对时不留黑边） */
    private void drawCover(Canvas c, Bitmap b, RectF dst, int alpha) {
        float bw = b.getWidth(), bh = b.getHeight();
        float scale = Math.max(dst.width() / bw, dst.height() / bh);
        float dw = bw * scale, dh = bh * scale;
        Matrix m = new Matrix();
        m.postScale(scale, scale);
        m.postTranslate(dst.centerX() - dw / 2f, dst.centerY() - dh / 2f);
        c.save();
        c.clipRect(dst);
        paint.setAlpha(alpha);
        c.drawBitmap(b, m, paint);
        paint.setAlpha(255);
        c.restore();
    }

    private static float f(String s, float dflt) {
        if (s == null || s.trim().isEmpty()) return dflt;
        try { return Float.parseFloat(s.trim()); } catch (Throwable t) { return dflt; }
    }
}
