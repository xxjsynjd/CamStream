package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Size;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Camera2 持续取帧 —— 占用式（hold）实现。
 *
 * 核心原则（对应现场反复出现 CAMERA_IN_USE 的根因）：
 *  1. 只要参数是「热更」级别（质量 / 帧率上限 / 方向 / 变焦），一律不碰 CameraDevice，
 *     相机句柄始终被本进程持有，别的 App 抢不走，自己也不会跟自己抢。
 *  2. 只有换 camera id、换分辨率、换输出格式时才重建会话，且重建前必须等到
 *     StateCallback.onClosed —— 底层 HAL 真正释放后才允许 open，杜绝
 *     「close 完立刻 open → CAMERA_IN_USE(4) → 退避 15 秒 → 黑屏」的连锁。
 *  3. 相机回调挂常驻线程，绝不随重建被 quit，否则 onClosed 永远收不到、闭锁永远打不开。
 *
 * 两种取帧模式：
 *   MODE_YUV  YUV_420_888 取帧，App 内转 NV21 再压 JPEG（默认，兼容性最好）
 *   MODE_JPEG ImageReader 直出 JPEG（部分 HAL 在重复请求里不支持，会报 ERROR_CAMERA_DEVICE=4）
 */
public class CameraCore {

    public static final String MODE_YUV = "yuv";
    public static final String MODE_JPEG = "jpeg";

    public interface Listener {
        void onFrame(byte[] jpeg);
    }

    public interface ErrorListener {
        void onCameraError(String reason);
    }

    private static final String TAG = "CamStream";

    private final Context ctx;

    /** 相机状态回调线程：常驻，生命周期 = 本对象 */
    private HandlerThread cbThread;
    private Handler cbHandler;
    /** 帧处理线程：编码 JPEG 比较重，不跟状态回调抢 */
    private HandlerThread frameThread;
    private Handler frameHandler;

    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private CaptureRequest request;

    private volatile boolean running;
    private volatile boolean userStopped;
    private volatile boolean shuttingDown;
    private Listener listener;
    private ErrorListener errorListener;

    private String mode = MODE_YUV;
    private String rotationCfg = "auto";
    private int camId = 0;
    private volatile int rotation = 0;
    /** 输出（编码）分辨率档位，src=不缩 */
    private String outPreset = "src";
    private int jpegQuality = 80;
    /* 缩放滤波器与动态码率（1.7.143） */
    private String vFilter = "bilinear";
    private boolean dynRate = false;
    private volatile int dynQ = 80;
    private int slowRun = 0, fastRun = 0;
    private volatile long minIntervalMs = 66;
    private long lastEmitAt;

    private volatile int frameCount;
    private volatile long lastFrameAt;
    private volatile int width, height;
    private volatile Surface recordSurface;
    private volatile float zoom = 1.0f;
    private volatile float maxZoom = 1.0f;
    private volatile Rect activeArea;

    /** 当前生效的采集外形，用来判断能否热更 */
    private int curCamId = -1, curW, curH;
    private String curMode = MODE_YUV;

    /** watchdog / 错误恢复要求下一次 start 强制重建会话（热更修不了卡死的 session） */
    private volatile boolean forceRebuild;

    /** 设备关闭闭锁：devClosed=true 表示当前代设备已真正释放 */
    private final Object closeLock = new Object();
    private volatile boolean devClosed = true;
    private volatile int devGen = 0;

    public CameraCore(Context ctx) {
        this.ctx = ctx;
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public int getFrameCount() { return frameCount; }
    public long getLastFrameAt() { return lastFrameAt; }
    public boolean isUserStopped() { return userStopped; }
    public int getRotation() { return rotation; }
    /** 是否正持有 CameraDevice（锁相机生效中） */
    public boolean isHolding() { return device != null; }

    /** 看门狗/错误恢复用：下一次 start 必须重建会话 */
    public void requestRebuild() { forceRebuild = true; }

    public void setErrorListener(ErrorListener l) { errorListener = l; }

    private void reportError(String why) {
        Log.w(TAG, "摄像头异常: " + why);
        if (errorListener != null) errorListener.onCameraError(why);
    }

    public static int[] pickSize(Context ctx, int camId, int wantW, int wantH, String mode) {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            CameraCharacteristics ch = cm.getCameraCharacteristics(String.valueOf(camId));
            StreamConfigurationMap map =
                    ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) return new int[]{wantW, wantH};

            int fmt = MODE_YUV.equals(mode) ? ImageFormat.YUV_420_888 : ImageFormat.JPEG;
            Size[] sizes = map.getOutputSizes(fmt);
            // USB 外接相机常常只给 JPEG/YUY2，YUV 列表为空时退回另一套格式列表
            if (sizes == null || sizes.length == 0) {
                fmt = MODE_YUV.equals(mode) ? ImageFormat.JPEG : ImageFormat.YUV_420_888;
                sizes = map.getOutputSizes(fmt);
            }
            if (sizes == null || sizes.length == 0) return new int[]{wantW, wantH};

            double wantRatio = (double) wantW / (double) wantH;
            Size best = null;
            double bestScore = Double.MAX_VALUE;
            for (Size s : sizes) {
                double ratio = (double) s.getWidth() / (double) s.getHeight();
                double score = Math.abs(ratio - wantRatio) * 4000.0
                        + Math.abs(s.getWidth() - wantW);
                if (score < bestScore) {
                    bestScore = score;
                    best = s;
                }
            }
            if (best == null) return new int[]{wantW, wantH};
            return new int[]{best.getWidth(), best.getHeight()};
        } catch (Throwable e) {
            return new int[]{wantW, wantH};
        }
    }

    public List<String> listPresetsForCamera(int camId, String mode) {
        List<String> out = new ArrayList<>();
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            CameraCharacteristics ch = cm.getCameraCharacteristics(String.valueOf(camId));
            StreamConfigurationMap map =
                    ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) return out;
            int fmt = MODE_YUV.equals(mode) ? ImageFormat.YUV_420_888 : ImageFormat.JPEG;
            Size[] sizes = map.getOutputSizes(fmt);
            if (sizes == null || sizes.length == 0) {
                fmt = MODE_YUV.equals(mode) ? ImageFormat.JPEG : ImageFormat.YUV_420_888;
                sizes = map.getOutputSizes(fmt);
            }
            if (sizes != null) for (Size s : sizes) out.add(s.getWidth() + "x" + s.getHeight());
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 启动 / 更新采集。
     * 参数只涉及质量、帧率上限、方向时走热更，相机不动；否则安全重建。
     */
    public synchronized void start(int camId, int w, int h, int quality, String md, int maxFps,
                                   String rot, Listener l) {
        listener = l;
        userStopped = false;

        String newMode = md == null ? MODE_YUV : md;
        int fps = Math.max(1, Math.min(60, maxFps));
        long interval = (long) (1000.0 / fps);

        boolean sameShape = !forceRebuild && device != null
                && camId == curCamId && w == curW && h == curH
                && newMode.equals(curMode);
        if (forceRebuild) {
            forceRebuild = false;
            DiagLog.log("强制重建标记生效，跳过热更路径");
        }

        // 先落"不需要重建"的参数
        String oldOut = outPreset;
        String oldVF = vFilter;
        boolean oldDyn = dynRate;
        try {
            Config cc = new Config(ctx);
            outPreset = cc.outPreset();
            /* 只有客户端明确点名要某个输出尺寸（如 "2160x1215"）时才缩放；
               留空 / src 一律按采集到的原始尺寸出图，不裁不缩 —— 用户要的是
               「视频不被裁剪，源画布随方向一起转」，尺寸由采集分辨率决定。 */
            vFilter = cc.vFilter();
            dynRate = cc.dynRate();
        } catch (Throwable ignored) { }
        if (oldDyn != dynRate) { dynQ = jpegQuality; slowRun = 0; fastRun = 0; }
        int oldQuality = jpegQuality;
        jpegQuality = quality;
        jpegQuality = quality;
        minIntervalMs = interval;
        this.camId = camId;
        rotationCfg = rot == null ? "auto" : rot;
        int oldRot = rotation;
        rotation = resolveRotation();
        mode = newMode;

        if (sameShape) {
            running = true;
            lastEmitAt = 0;
            // JPEG 直出的质量和方向都写在 CaptureRequest 里，变了必须重设重复请求
            if (!MODE_YUV.equals(mode) && (oldRot != rotation || oldQuality != quality)) {
                applyRepeating();
            }
            DiagLog.log("采集参数热更新（相机保持占用 cam=" + camId + "）：质量 " + quality
                    + " 帧率上限 " + fps + " 方向 " + rotation);
            return;
        }

        DiagLog.log("重建采集会话：cam=" + camId + " " + w + "x" + h + " 模式 " + newMode
                + "（旧状态：" + curCamId + " " + curW + "x" + curH + " " + curMode + "）");
        teardown(true);

        curCamId = camId;
        curW = w;
        curH = h;
        curMode = newMode;
        width = w;
        height = h;
        lastEmitAt = 0;
        running = true;

        ensureThreads();
        try {
            openReader(w, h, newMode);
            openCamera();
        } catch (Throwable e) {
            running = false;
            reportError("打开摄像头抛异常: " + e);
        }
    }

    private void ensureThreads() {
        if (cbThread == null) {
            cbThread = new HandlerThread("camera-cb");
            cbThread.start();
            cbHandler = new Handler(cbThread.getLooper());
        }
        if (frameThread == null) {
            frameThread = new HandlerThread("camera-frame");
            frameThread.start();
            frameHandler = new Handler(frameThread.getLooper());
        }
    }

    private void openReader(int w, int h, String md) {
        int fmt = MODE_YUV.equals(md) ? ImageFormat.YUV_420_888 : ImageFormat.JPEG;
        reader = ImageReader.newInstance(w, h, fmt, 3);
        reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override
            public void onImageAvailable(ImageReader r) {
                if (shuttingDown || !running) {
                    Image stale = null;
                    try { stale = r.acquireLatestImage(); } catch (Throwable ignored) {}
                    if (stale != null) stale.close();
                    return;
                }
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img == null) return;
                    long now = System.currentTimeMillis();
                    if (now - lastEmitAt < minIntervalMs) return;
                    byte[] data = MODE_YUV.equals(mode) ? yuvToJpeg(img) : jpegDirect(img);
                    if (data == null || data.length < 128) return;
                    lastEmitAt = now;
                    frameCount++;
                    lastFrameAt = now;
                    Listener ls = listener;
                    if (ls != null) ls.onFrame(data);
                } catch (Throwable e) {
                    Log.w(TAG, "取帧异常: " + e);
                } finally {
                    if (img != null) img.close();
                }
            }
        }, frameHandler);
    }

    private void openCamera() {
        final int gen = ++devGen;
        synchronized (closeLock) { devClosed = false; }

        CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
        try {
        cm.openCamera(String.valueOf(camId), new CameraDevice.StateCallback() {
            @Override
            public void onOpened(CameraDevice cam) {
                if (gen != devGen) {          // 过期的打开结果，立刻还回去
                    try { cam.close(); } catch (Throwable ignored) {}
                    return;
                }
                device = cam;
                synchronized (closeLock) { devClosed = false; }
                try {
                    CameraCharacteristics ch = cm.getCameraCharacteristics(String.valueOf(camId));
                    activeArea = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                    Float mz = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                    if (mz != null) maxZoom = Math.max(1.0f, mz);
                    Log.i(TAG, "相机已占用 cam=" + camId + "，变焦范围 1.0x - " + maxZoom + "x");
                } catch (Throwable t) {
                    Log.w(TAG, "读变焦参数失败: " + t);
                }
                createSession(gen);
            }

            @Override
            public void onDisconnected(CameraDevice cam) {
                try { cam.close(); } catch (Throwable ignored) {}
                if (gen != devGen) return;
                device = null;
                running = false;
                releaseClosed();
                reportError("设备断开");
            }

            @Override
            public void onError(CameraDevice cam, int error) {
                try { cam.close(); } catch (Throwable ignored) {}
                if (gen != devGen) return;
                device = null;
                running = false;
                releaseClosed();
                reportError("设备错误 " + error + "（" + errName(error) + "）");
            }

            @Override
            public void onClosed(CameraDevice cam) {
                if (gen != devGen) return;    // 旧代的关闭，不影响新代
                if (device == cam) device = null;
                releaseClosed();
                Log.i(TAG, "相机已释放 cam=" + camId);
            }
        }, cbHandler);
        } catch (Throwable e) {
            releaseClosed();
            reportError("打开摄像头抛异常: " + e);
        }
    }

    private void releaseClosed() {
        synchronized (closeLock) {
            devClosed = true;
            closeLock.notifyAll();
        }
    }

    /** 等到当前代设备真正 onClosed（或超时）再返回，避免 close→open 竞态 */
    private void awaitClosed(long ms) {
        long end = System.currentTimeMillis() + ms;
        synchronized (closeLock) {
            while (!devClosed) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) {
                    DiagLog.log("等待相机释放超时（" + ms + "ms），仍继续重开");
                    return;
                }
                try {
                    closeLock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private int resolveRotation() {
        if ("auto".equals(rotationCfg)) {
            try {
                CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
                CameraCharacteristics ch =
                        cm.getCameraCharacteristics(String.valueOf(camId));
                Integer o = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
                return o == null ? 0 : ((o % 360) + 360) % 360;
            } catch (Throwable e) {
                return 0;
            }
        }
        try {
            int v = Integer.parseInt(rotationCfg.trim());
            return ((v % 360) + 360) % 360;
        } catch (Throwable e) {
            return 0;
        }
    }

    /** NV21 顺时针旋转，返回新缓冲（尺寸互换） */
    private static byte[] rotateNV21(byte[] src, int w, int h, int deg) {
        deg = ((deg % 360) + 360) % 360;
        if (deg == 0) return src;

        if (deg == 180) {
            byte[] dst = new byte[src.length];
            int ySize = w * h;
            for (int i = 0; i < ySize; i++) dst[ySize - 1 - i] = src[i];
            int pairs = (src.length - ySize) / 2;
            for (int k = 0; k < pairs; k++) {
                int sp = ySize + k * 2, dp = ySize + (pairs - 1 - k) * 2;
                dst[dp] = src[sp];
                dst[dp + 1] = src[sp + 1];
            }
            return dst;
        }

        int dw = h, dh = w;
        byte[] dst = new byte[src.length];

        for (int y = 0; y < h; y++) {
            int rowS = y * w;
            for (int x = 0; x < w; x++) {
                int dx, dy;
                if (deg == 90) { dx = h - 1 - y; dy = x; }
                else           { dx = y; dy = w - 1 - x; }
                dst[dy * dw + dx] = src[rowS + x];
            }
        }

        int uw = w / 2, uh = h / 2, duw = dw / 2;
        int sUv = w * h, dUv = dw * dh;
        for (int y = 0; y < uh; y++) {
            for (int x = 0; x < uw; x++) {
                int sp = sUv + (y * uw + x) * 2;
                int dx, dy;
                if (deg == 90) { dx = uh - 1 - y; dy = x; }
                else           { dx = y; dy = uw - 1 - x; }
                int dp = dUv + (dy * duw + dx) * 2;
                dst[dp] = src[sp];
                dst[dp + 1] = src[sp + 1];
            }
        }
        return dst;
    }

    private static String errName(int e) {
        switch (e) {
            case 1: return "CAMERA_IN_USE 被占用";
            case 2: return "MAX_CAMERAS_IN_USE 超上限";
            case 3: return "CAMERA_DISABLED 被禁用";
            case 4: return "CAMERA_DEVICE 设备级故障";
            case 5: return "CAMERA_SERVICE 服务异常";
            default: return "未知";
        }
    }

    /** YUV_420_888 -> NV21 -> JPEG */
    private byte[] yuvToJpeg(Image img) {
        int w = img.getWidth(), h = img.getHeight();
        Image.Plane[] planes = img.getPlanes();
        ByteBuffer yB = planes[0].getBuffer();
        ByteBuffer uB = planes[1].getBuffer();
        ByteBuffer vB = planes[2].getBuffer();

        int yRowStride = planes[0].getRowStride();
        int yPixStride = planes[0].getPixelStride();
        int uvRowStride = planes[1].getRowStride();
        int uvPixStride = planes[1].getPixelStride();

        byte[] nv21 = new byte[w * h * 3 / 2];
        int pos = 0;

        if (yPixStride == 1) {
            for (int row = 0; row < h; row++) {
                yB.position(row * yRowStride);
                yB.get(nv21, pos, w);
                pos += w;
            }
        } else {
            for (int row = 0; row < h; row++) {
                for (int col = 0; col < w; col++) {
                    nv21[pos + col] = yB.get(row * yRowStride + col * yPixStride);
                }
                pos += w;
            }
        }

        int uvH = h / 2, uvW = w / 2;
        for (int row = 0; row < uvH; row++) {
            int base = row * uvRowStride;
            for (int col = 0; col < uvW; col++) {
                int idx = base + col * uvPixStride;
                nv21[pos++] = vB.get(idx);
                nv21[pos++] = uB.get(idx);
            }
        }

        int ow = w, oh = h;
        if (rotation != 0) {
            nv21 = rotateNV21(nv21, w, h, rotation);
            if (rotation % 180 != 0) { ow = h; oh = w; }
        }

        /* 不裁不缩：旋转后按原始尺寸直接编码。以前这里按 outPreset 等比缩放，
           缩完多出来的地方补黑 —— 就是画面上下那两条黑边的来源。 */

        YuvImage yuv = new YuvImage(nv21, ImageFormat.NV21, ow, oh, null);
        ByteArrayOutputStream bos = new ByteArrayOutputStream(ow * oh / 4);
        yuv.compressToJpeg(new Rect(0, 0, ow, oh), dynRate ? dynQ : jpegQuality, bos);
        return bos.toByteArray();
    }

    /**
     * NV21 缩放到 dw x dh，Y 与 UV 都走同一套滤波器（对应 OBS 的 Downscale Filter）：
     * disable=点采样、bilinear=双线性、bicubic=Catmull-Rom、lanczos=Lanczos2、area=区间均值。
     */
    private static byte[] scaleNV21(byte[] src, int sw, int sh, int dw, int dh, String filter) {
        byte[] dst = new byte[dw * dh * 3 / 2];
        resizePlane(src, 0, sw, sh, 1, dst, 0, dw, dh, 1, filter);
        int suvW = sw / 2, suvH = sh / 2, duvW = dw / 2, duvH = dh / 2;
        if (duvW < 1 || duvH < 1) return dst;
        byte[] tmp = new byte[duvW * duvH];
        for (int c = 0; c < 2; c++) {
            resizePlane(src, sw * sh + c, suvW, suvH, 2, tmp, 0, duvW, duvH, 1, filter);
            int di = dw * dh + c;
            for (int i = 0; i < tmp.length; i++) dst[di + i * 2] = tmp[i];
        }
        return dst;
    }

    private static float sinc(float x) {
        if (x == 0f) return 1f;
        double p = Math.PI * x;
        return (float) (Math.sin(p) / p);
    }

    private static float tapWeight(String f, float t) {
        float a = Math.abs(t);
        if ("bicubic".equals(f)) {
            if (a < 1f) return ((1.5f * a - 2.5f) * a) * a + 1f;
            if (a < 2f) return (((-0.5f * a + 2.5f) * a - 4f) * a + 2f);
            return 0f;
        }
        if ("lanczos".equals(f)) {
            if (a >= 2f) return 0f;
            return sinc(t) * sinc(t * 0.5f);
        }
        return a < 1f ? 1f - a : 0f;
    }

    /**
     * 单平面重采样：src 从 sOff 起、按 sStep 取像素、行跨 sw*sStep；先水平再垂直。
     */
    private static void resizePlane(byte[] s, int sOff, int sw, int sh, int sStep,
                                    byte[] d, int dOff, int dw, int dh, int dStep, String filter) {
        boolean nearest = "disable".equals(filter);
        boolean area = "area".equals(filter);
        float kx = (float) sw / dw, ky = (float) sh / dh;

        if (nearest) {
            for (int y = 0; y < dh; y++) {
                int sy = Math.min((int) ((y + 0.5f) * ky), sh - 1);
                int sRow = sOff + sy * sw * sStep;
                int dRow = dOff + y * dw * dStep;
                for (int x = 0; x < dw; x++) {
                    int sx = Math.min((int) ((x + 0.5f) * kx), sw - 1);
                    d[dRow + x * dStep] = s[sRow + sx * sStep];
                }
            }
            return;
        }

        /* 水平 pass 的抽头表：dw 组，每组 4 个索引 + 4 个权重（area 走区间均值表） */
        int[] hI0 = new int[dw], hI1 = new int[dw];
        float[] hW0 = new float[dw], hW1 = new float[dw], hW2 = new float[dw], hW3 = new float[dw];
        int[] aFrom = new int[dw], aTo = new int[dw];
        for (int x = 0; x < dw; x++) {
            if (area) {
                int f0 = (int) Math.floor(x * kx);
                int f1 = (int) Math.ceil((x + 1) * kx);
                if (f1 <= f0) f1 = f0 + 1;
                aFrom[x] = Math.max(0, f0);
                aTo[x] = Math.min(sw, f1);
            } else {
                float pos = (x + 0.5f) * kx - 0.5f;
                int i0 = (int) Math.floor(pos);
                float sum = 0f, w0, w1, w2, w3;
                w0 = tapWeight(filter, (i0 - pos));
                w1 = tapWeight(filter, (i0 + 1 - pos));
                w2 = tapWeight(filter, (i0 + 2 - pos));
                w3 = tapWeight(filter, (i0 + 3 - pos));
                sum = w0 + w1 + w2 + w3;
                if (sum == 0f) { w1 = 1f; sum = 1f; }
                hI0[x] = i0; hI1[x] = i0 + 3;
                hW0[x] = w0 / sum; hW1[x] = w1 / sum; hW2[x] = w2 / sum; hW3[x] = w3 / sum;
            }
        }

        byte[] tmp = new byte[dw * sh];
        for (int y = 0; y < sh; y++) {
            int sRow = sOff + y * sw * sStep;
            int tRow = y * dw;
            for (int x = 0; x < dw; x++) {
                int v;
                if (area) {
                    int from = aFrom[x], to = aTo[x], acc = 0;
                    for (int i = from; i < to; i++) acc += s[sRow + i * sStep] & 0xff;
                    v = acc / Math.max(1, to - from);
                } else {
                    int i0 = hI0[x];
                    int i1 = clampIdx(i0, sw), i2 = clampIdx(i0 + 1, sw);
                    int i3 = clampIdx(i0 + 2, sw), i4 = clampIdx(i0 + 3, sw);
                    float f = (s[sRow + i1 * sStep] & 0xff) * hW0[x]
                            + (s[sRow + i2 * sStep] & 0xff) * hW1[x]
                            + (s[sRow + i3 * sStep] & 0xff) * hW2[x]
                            + (s[sRow + i4 * sStep] & 0xff) * hW3[x];
                    v = (int) (f + 0.5f);
                }
                tmp[tRow + x] = (byte) (v < 0 ? 0 : (v > 255 ? 255 : v));
            }
        }

        /* 垂直 pass：tmp(dw x sh) → d(dw x dh) */
        int[] vI0 = new int[dh];
        float[] vW0 = new float[dh], vW1 = new float[dh], vW2 = new float[dh], vW3 = new float[dh];
        int[] bFrom = new int[dh], bTo = new int[dh];
        for (int y = 0; y < dh; y++) {
            if (area) {
                int f0 = (int) Math.floor(y * ky);
                int f1 = (int) Math.ceil((y + 1) * ky);
                if (f1 <= f0) f1 = f0 + 1;
                bFrom[y] = Math.max(0, f0);
                bTo[y] = Math.min(sh, f1);
            } else {
                float pos = (y + 0.5f) * ky - 0.5f;
                int i0 = (int) Math.floor(pos);
                float w0 = tapWeight(filter, i0 - pos);
                float w1 = tapWeight(filter, i0 + 1 - pos);
                float w2 = tapWeight(filter, i0 + 2 - pos);
                float w3 = tapWeight(filter, i0 + 3 - pos);
                float sum = w0 + w1 + w2 + w3;
                if (sum == 0f) { w1 = 1f; sum = 1f; }
                vI0[y] = i0;
                vW0[y] = w0 / sum; vW1[y] = w1 / sum; vW2[y] = w2 / sum; vW3[y] = w3 / sum;
            }
        }

        for (int y = 0; y < dh; y++) {
            int dRow = dOff + y * dw * dStep;
            if (area) {
                int from = bFrom[y], to = bTo[y], n = Math.max(1, to - from);
                for (int x = 0; x < dw; x++) {
                    int acc = 0;
                    for (int j = from; j < to; j++) acc += tmp[j * dw + x] & 0xff;
                    d[dRow + x * dStep] = (byte) (acc / n);
                }
            } else {
                int r1 = clampIdx(vI0[y], sh) * dw;
                int r2 = clampIdx(vI0[y] + 1, sh) * dw;
                int r3 = clampIdx(vI0[y] + 2, sh) * dw;
                int r4 = clampIdx(vI0[y] + 3, sh) * dw;
                for (int x = 0; x < dw; x++) {
                    float f = (tmp[r1 + x] & 0xff) * vW0[y]
                            + (tmp[r2 + x] & 0xff) * vW1[y]
                            + (tmp[r3 + x] & 0xff) * vW2[y]
                            + (tmp[r4 + x] & 0xff) * vW3[y];
                    int v = (int) (f + 0.5f);
                    d[dRow + x * dStep] = (byte) (v < 0 ? 0 : (v > 255 ? 255 : v));
                }
            }
        }
    }

    private static int clampIdx(int i, int n) {
        return i < 0 ? 0 : (i >= n ? n - 1 : i);
    }

    /**
     * 动态码率：HttpServer 每写完一帧调一次，按实际发送耗时升降 JPEG 质量。
     * 连续 3 帧都超过帧预算的 75% 就降，连续 8 帧都在 35% 以下就升。
     */
    public void noteSend(int bytes, long ms) {
        if (!dynRate) return;
        long budget = Math.max(20L, minIntervalMs);
        if (ms * 100 > budget * 75) {
            slowRun++; fastRun = 0;
            if (slowRun >= 3) {
                int q = Math.max(35, dynQ - 6);
                if (q != dynQ) {
                    dynQ = q;
                    DiagLog.log("动态码率：发送偏慢（" + ms + "ms/" + bytes / 1024 + "KB），画质降到 " + q);
                }
                slowRun = 0;
            }
        } else if (ms * 100 < budget * 35) {
            fastRun++; slowRun = 0;
            if (fastRun >= 8) {
                int q = Math.min(jpegQuality, dynQ + 4);
                if (q != dynQ) {
                    dynQ = q;
                    DiagLog.log("动态码率：网络顺畅，画质回升到 " + q);
                }
                fastRun = 0;
            }
        } else {
            slowRun = 0; fastRun = 0;
        }
    }

    /** 当前实际在用的 JPEG 质量（动态码率开启时是它，否则就是设置里的画质） */
    public int qualityNow() { return dynRate ? dynQ : jpegQuality; }


    /** 把画面四周的纯黑边框裁掉。
     *
     * 为什么需要：不少机型在 Camera2 下请求 16:9 尺寸时，HAL 不裁传感器 4:3 的有效区，
     * 而是两侧（或上下）补黑 —— 于是帧里自带黑边，客户端怎么转都躲不掉。
     * 这里按「整行/整列最大亮度都极低」判定为黑边，四边各最多裁 45%，裁完还需保留一半以上面积。
     */
    private static Bitmap cropBlack(Bitmap b) {
        if (b == null) return b;
        int w = b.getWidth(), h = b.getHeight();
        if (w < 96 || h < 96) return b;
        int[] px;
        try {
            px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h);
        } catch (Throwable t) {
            return b;
        }
        int maxY = (int) (h * 0.45f), maxX = (int) (w * 0.45f);
        int top = 0, bot = 0, left = 0, right = 0;
        while (top < maxY && rowDark(px, w, h, top)) top++;
        while (bot < maxY && rowDark(px, w, h, h - 1 - bot)) bot++;
        while (left < maxX && colDark(px, w, h, left)) left++;
        while (right < maxX && colDark(px, w, h, w - 1 - right)) right++;
        if (top + bot + left + right == 0) return b;
        int nw = w - left - right, nh = h - top - bot;
        if (nw < 96 || nh < 96) return b;
        if ((long) nw * nh * 2 < (long) w * h) return b;   /* 裁得太多，宁可不裁 */
        try {
            return Bitmap.createBitmap(b, left, top, nw, nh);
        } catch (Throwable t) {
            return b;
        }
    }

    /** 该行是否整行都是黑的（每 8 像素取一点，最亮的也低于阈值才算） */
    private static boolean rowDark(int[] px, int w, int h, int y) {
        int base = y * w;
        for (int x = 0; x < w; x += 8) {
            int c = px[base + x];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, bl = c & 0xFF;
            if ((r + g + bl) / 3 > 14) return false;
        }
        return true;
    }

    /** 该列是否整列都是黑的 */
    private static boolean colDark(int[] px, int w, int h, int x) {
        for (int y = 0; y < h; y += 8) {
            int c = px[y * w + x];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, bl = c & 0xFF;
            if ((r + g + bl) / 3 > 14) return false;
        }
        return true;
    }

    private byte[] jpegDirect(Image img) {
        ByteBuffer buf = img.getPlanes()[0].getBuffer();
        byte[] data = new byte[buf.remaining()];
        buf.get(data);

        boolean rot = rotation != 0;
        String p = outPreset;
        boolean srcPreset = (p == null || p.length() == 0 || "src".equals(p));
        if (!rot && srcPreset) return data;   /* 一路不转、也不指定输出尺寸：原样直出 */

        /* 不指定输出尺寸时：只把像素转过去，输出宽高随之互换（如 1920x1080 → 1080x1920），
           一像素都不裁、不缩、不补黑边。源画布尺寸因此跟着方向一起转。 */

        Bitmap bm = null, rb = null, out = null;
        try {
            bm = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (bm == null) return data;

            int sw = bm.getWidth(), sh = bm.getHeight();
            /* 1) 先把像素真的转过来（本机 HAL 只写 EXIF 不转像素，rot 怎么选都是同一张横帧） */
            Matrix m = new Matrix();
            if (rot) m.postRotate(rotation);
            rb = Bitmap.createBitmap(bm, 0, 0, sw, sh, m, true);
            if (rb == null) return data;
            int rw = rb.getWidth(), rh = rb.getHeight();

            /* 2) 再按输出尺寸把画面居中裁好、缩放到位 —— 这一步也在服务端做完，
                 客户端拿到的就是可以直接铺满画布的成品帧 */
            if (srcPreset) {
                /* 纯旋转：转好的整幅帧先裁掉相机 HAL 补的纯黑边框，再按旋转后的原始尺寸编码。
                   —— 黑边是帧里自带的，不裁掉的话客户端怎么转都看得见。 */
                Bitmap cb = cropBlack(rb);
                ByteArrayOutputStream bo0 = new ByteArrayOutputStream(data.length + 4096);
                cb.compress(Bitmap.CompressFormat.JPEG, qualityNow(), bo0);
                if (cb != rb && cb != bm && cb != null) { try { cb.recycle(); } catch (Throwable ignored) { } }
                byte[] r0 = bo0.toByteArray();
                return r0.length == 0 ? data : r0;
            }
            int[] t = Config.presetSize(p);
            int tw = t[0], th = t[1];
            if (tw <= 0 || th <= 0) return data;

            float k = Math.max((float) tw / rw, (float) th / rh);
            int cw = Math.max(1, Math.round(tw / k));
            int chh = Math.max(1, Math.round(th / k));
            if (cw > rw) cw = rw;
            if (chh > rh) chh = rh;
            int cx = (rw - cw) / 2, cy = (rh - chh) / 2;

            out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            Rect srcR = new Rect(cx, cy, cx + cw, cy + chh);
            Rect dstR = new Rect(0, 0, tw, th);
            Paint pt = new Paint(Paint.FILTER_BITMAP_FLAG);
            cv.drawBitmap(rb, srcR, dstR, pt);

            ByteArrayOutputStream bo = new ByteArrayOutputStream(tw * th / 4);
            out.compress(Bitmap.CompressFormat.JPEG, qualityNow(), bo);
            byte[] res = bo.toByteArray();
            return res.length == 0 ? data : res;
        } catch (Throwable t) {
            reportError("jpeg 通道旋转/裁剪失败（已退回原帧）: " + t);
            return data;
        } finally {
            if (out != null && out != rb && out != bm) out.recycle();
            if (rb != null && rb != bm) rb.recycle();
            if (bm != null) bm.recycle();
        }
    }

    /** 当前会话的目标面：取帧 Surface，录像时再加编码器 Surface */
    private List<Surface> targets() {
        List<Surface> list = new ArrayList<Surface>();
        if (reader != null) list.add(reader.getSurface());
        Surface rs = recordSurface;
        if (rs != null && rs.isValid()) list.add(rs);
        return list;
    }

    /** 按当前状态（含变焦）构造重复请求 */
    private CaptureRequest buildRequest() throws Exception {
        CameraDevice d = device;
        if (d == null) throw new IllegalStateException("device 未就绪");
        CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
        for (Surface s : targets()) b.addTarget(s);
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        if (!MODE_YUV.equals(mode)) {
            b.set(CaptureRequest.JPEG_QUALITY, (byte) jpegQuality);
            /* 方向由服务端自己转像素（jpegDirect），这里传 0：
               HAL 别再写 EXIF，客户端也不会照着再转一遍而横躺。 */
            b.set(CaptureRequest.JPEG_ORIENTATION, 0);
        }
        Rect area = activeArea;
        float z = zoom;
        if (area != null && z > 1.001f) {
            int cw = Math.round(area.width() / z);
            int chh = Math.round(area.height() / z);
            int cx = area.centerX() - cw / 2;
            int cy = area.centerY() - chh / 2;
            b.set(CaptureRequest.SCALER_CROP_REGION, new Rect(cx, cy, cx + cw, cy + chh));
        }
        return b.build();
    }

    /** 热更：只重设重复请求，不碰 CameraDevice */
    private void applyRepeating() {
        if (session == null || device == null) return;
        try {
            request = buildRequest();
            session.setRepeatingRequest(request, captureCallback, cbHandler);
        } catch (Throwable t) {
            reportError("重设请求失败: " + t);
        }
    }

    /** 录像：把编码器的输入面挂进会话；传 null 拆除 */
    public void setRecordSurface(Surface s) {
        recordSurface = s;
        if (!running || device == null || reader == null) return;
        try { if (session != null) session.close(); } catch (Throwable ignored) {}
        session = null;
        createSession(devGen);
    }

    /** 数字变焦，1.0 为原图，上限由设备决定（热更，不重建） */
    public void setZoom(float z) {
        float max = maxZoom > 1.0f ? maxZoom : 1.0f;
        if (z < 1.0f) z = 1.0f;
        if (z > max) z = max;
        zoom = z;
        applyRepeating();
    }

    public float getZoom() { return zoom; }

    public float getMaxZoom() { return maxZoom; }

    private void createSession(final int gen) {
        CameraDevice d = device;
        if (d == null || gen != devGen) return;
        try {
            d.createCaptureSession(targets(),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession s) {
                            if (gen != devGen) {
                                try { s.close(); } catch (Throwable ignored) {}
                                return;
                            }
                            session = s;
                            try {
                                request = buildRequest();
                                s.setRepeatingRequest(request, captureCallback, cbHandler);
                                Log.i(TAG, "采集已启动 " + width + "x" + height
                                        + " 模式=" + mode);
                            } catch (Throwable e) {
                                reportError("下发请求失败: " + e);
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession s) {
                            reportError("会话配置失败（尺寸或格式不被支持）");
                        }
                    }, cbHandler);
        } catch (Throwable e) {
            reportError("建会话异常: " + e);
        }
    }

    private final CameraCaptureSession.CaptureCallback captureCallback =
            new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureFailed(CameraCaptureSession s, CaptureRequest req,
                                            android.hardware.camera2.CaptureFailure f) {
                    Log.w(TAG, "单帧采集失败，重设重复请求");
                    try {
                        if (request != null && session != null) {
                            session.setRepeatingRequest(request, this, cbHandler);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };

    /** 用户主动停（服务停止），会释放相机 */
    public synchronized void stop() {
        userStopped = true;
        DiagLog.log("停止采集，释放相机");
        teardown(true);
    }

    /** 服务销毁：释放相机并关掉常驻线程 */
    public synchronized void shutdown() {
        shuttingDown = true;
        userStopped = true;
        teardown(true);
        try { if (cbThread != null) cbThread.quitSafely(); } catch (Throwable ignored) {}
        cbThread = null;
        cbHandler = null;
        try { if (frameThread != null) frameThread.quitSafely(); } catch (Throwable ignored) {}
        frameThread = null;
        frameHandler = null;
        DiagLog.log("采集模块已关闭");
    }

    /** 关会话/设备/Reader；waitClosed=true 时等 onClosed 再返回 */
    private void teardown(boolean waitClosed) {
        running = false;

        try { if (session != null) session.stopRepeating(); } catch (Throwable ignored) {}
        try { if (session != null) session.close(); } catch (Throwable ignored) {}
        session = null;

        boolean had = device != null;
        synchronized (closeLock) { if (had) devClosed = false; }
        try { if (device != null) device.close(); } catch (Throwable ignored) {}
        device = null;

        try { if (reader != null) reader.close(); } catch (Throwable ignored) {}
        reader = null;
        request = null;

        if (waitClosed && had) awaitClosed(1200);
    }
}
