package com.xxjsynjd.remotecam;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;

/**
 * 被拒时给客户端推的「黑屏字幕帧」：纯黑底 + Permission denied。
 * 缓存 15 秒，避免每帧重画。
 */
public final class DenyFrame {

    private static byte[] cache;
    private static long cacheAt;
    private static String cacheIp;
    private static String cacheUa;

    private DenyFrame() {
    }

    public static synchronized byte[] jpeg(String ip, String ua) {
        long now = System.currentTimeMillis();
        boolean same = (cacheIp != null && cacheIp.equals(ip)
                && cacheUa != null && cacheUa.equals(ua));
        if (cache != null && same && now - cacheAt < 15000L) return cache;

        int w = 1280, h = 720;
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bm);
        cv.drawColor(Color.BLACK);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setColor(Color.WHITE);
        p.setTextSize(82f);
        p.setTextAlign(Paint.Align.CENTER);

        String title = "Permission denied";
        cv.drawText(title, w / 2f, h / 2f - 30f, p);

        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(34f);
        p.setColor(Color.rgb(170, 170, 170));
        String line2 = (ip == null ? "?" : ip) + "  ·  " + Acl.tag(ua);
        cv.drawText(line2, w / 2f, h / 2f + 40f, p);

        p.setTextSize(28f);
        p.setColor(Color.rgb(120, 120, 120));
        cv.drawText(L.t("aclDeniedHint"), w / 2f, h / 2f + 90f, p);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.JPEG, 88, bos);
        bm.recycle();

        cache = bos.toByteArray();
        cacheAt = now;
        cacheIp = ip;
        cacheUa = ua;
        return cache;
    }
}
