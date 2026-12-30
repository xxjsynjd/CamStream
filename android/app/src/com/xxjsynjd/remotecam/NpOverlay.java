package com.xxjsynjd.remotecam;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;

/**
 * 把「正在播放的歌」烧进输出帧。
 *
 * 用途：观众/录屏/推流那边不需要再加一层浏览器源，画面里就有歌名、艺术家和封面。
 * 代价：这一帧要「解码 → 画一层 → 再编码」，比直转原始 JPEG 多花 CPU，
 * 所以开关在设置里，关掉就退回零成本的直转。
 */
public final class NpOverlay {

    private static Bitmap src, dst, covBitmap;
    private static String covKey = "";
    private static final Canvas cv = new Canvas();
    private static final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint pic = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final Rect rSrc = new Rect();
    private static final Rect rDst = new Rect();
    private static final RectF rf = new RectF();

    /** 上限：一帧叠完的 JPEG 一般不会超过这个，省得反复扩容 */
    private static final ByteArrayOutputStream BAOS = new ByteArrayOutputStream(1 << 20);

    private NpOverlay() { }

    /**
     * @param jpeg    原始帧
     * @param title   第一行（歌名；没有标签时由调用方传文件名）
     * @param sub     第二行（艺术家 · 专辑），可空
     * @param cover   封面原始字节，可空
     * @param ver     封面版本号（换歌/换图才变），用于缓存解码结果
     * @param quality JPEG 重编码质量 1..100
     * @return 叠好的 JPEG；任何一步失败都原样返回入参，绝不让流断掉
     */
    public static synchronized byte[] draw(byte[] jpeg, String title, String sub,
                                           byte[] cover, String ver, int quality) {
        if (jpeg == null || jpeg.length == 0) return jpeg;
        if (quality < 40) quality = 40;
        if (quality > 95) quality = 95;
        try {
            Bitmap frame = decode(jpeg);
            if (frame == null) return jpeg;
            src = frame;

            int w = frame.getWidth(), h = frame.getHeight();
            /* 超大画幅叠加太吃内存（源帧 + 输出帧各一份），超过 4K 就不叠 */
            if ((long) w * h > 4096L * 2160L) return jpeg;
            if (dst == null || dst.isRecycled() || dst.getWidth() != w || dst.getHeight() != h) {
                dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }

            Bitmap cov = cover(cover, ver);
            NpLayout L = NpLayout.of(w, h, cov != null, title, sub);

            cv.setBitmap(dst);
            cv.drawBitmap(frame, 0f, 0f, null);

            /* 半透明黑底，保证白字压在任何画面上都读得出来 */
            fill.setColor(0xB4000000);
            rf.set(L.x, L.y, L.x + L.w, L.y + L.h);
            cv.drawRoundRect(rf, L.radius, L.radius, fill);

            if (cov != null) {
                int size = L.cover;
                int cx = L.x + L.pad, cy = L.y + L.pad;
                rSrc.set(0, 0, cov.getWidth(), cov.getHeight());
                rDst.set(cx, cy, cx + size, cy + size);
                cv.drawBitmap(cov, rSrc, rDst, pic);
            }

            txt.setTypeface(Typeface.DEFAULT_BOLD);
            txt.setTextSize(L.titleSize);
            txt.setColor(0xFFF7F8FA);
            cv.drawText(L.t1, L.textX, L.line1Y, txt);

            if (L.twoLine) {
                txt.setTypeface(Typeface.DEFAULT);
                txt.setTextSize(L.subSize);
                txt.setColor(0xFFB9C1CB);
                cv.drawText(L.t2, L.textX, L.line2Y, txt);
            }

            cv.setBitmap(null);

            BAOS.reset();
            if (!dst.compress(Bitmap.CompressFormat.JPEG, quality, BAOS)) return jpeg;
            return BAOS.toByteArray();
        } catch (Throwable t) {
            return jpeg;
        }
    }

    /** 解码一套帧；能复用上一帧的内存就复用，避免每帧新开一块 8MB */
    private static Bitmap decode(byte[] jpeg) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        if (src != null && !src.isRecycled()) {
            o.inBitmap = src;
            o.inMutable = true;
        }
        try {
            Bitmap b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
            if (b != null) return b;
        } catch (Throwable ignored) { }
        try {
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length,
                    new BitmapFactory.Options());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 封面按版本号缓存，只解一次 */
    private static Bitmap cover(byte[] data, String ver) {
        if (data == null || data.length == 0) {
            covBitmap = null;
            covKey = "";
            return null;
        }
        String k = (ver == null ? "" : ver) + "/" + data.length;
        if (covBitmap != null && !covBitmap.isRecycled() && k.equals(covKey)) return covBitmap;
        try {
            /* 封面只用来画 100~300px 的小方块，先按 bounds 算出采样率，别把 3000px 的原图解进内存 */
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, b);
            int sample = 1;
            while (b.outWidth / (sample * 2) >= 512 || b.outHeight / (sample * 2) >= 512) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            covBitmap = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            covKey = k;
        } catch (Throwable t) {
            covBitmap = null;
            covKey = "";
        }
        return covBitmap;
    }
}
