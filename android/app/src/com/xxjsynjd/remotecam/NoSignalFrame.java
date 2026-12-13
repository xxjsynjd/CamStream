package com.xxjsynjd.remotecam;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;

/**
 * 没带 CamManifest.xml（或没声明权限）时推的画面：黑底 + No Signal Input。
 * 这是客户端「没资格」时的固定输出，与「被用户拒绝」的 Permission denied 分开。
 */
public final class NoSignalFrame {

    private static byte[] cache;
    private static long cacheAt;
    private static String cacheReason;

    private NoSignalFrame() {}

    public static synchronized byte[] jpeg(String ip, String ua, String reason) {
        long now = System.currentTimeMillis();
        String key = (reason == null ? "" : reason);
        if (cache != null && key.equals(cacheReason) && now - cacheAt < 12000L) return cache;

        int w = 1280, h = 720;
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bm);
        cv.drawColor(Color.BLACK);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setColor(Color.rgb(235, 235, 235));
        p.setTextSize(84f);
        p.setTextAlign(Paint.Align.CENTER);
        cv.drawText("No Signal Input", w / 2f, h / 2f - 20f, p);

        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(32f);
        p.setColor(Color.rgb(160, 160, 160));
        String line2 = (ip == null ? "?" : ip) + "  ·  " + Acl.tag(ua);
        cv.drawText(line2, w / 2f, h / 2f + 50f, p);

        p.setTextSize(26f);
        p.setColor(Color.rgb(120, 120, 120));
        cv.drawText(reason == null ? "CamManifest.xml missing" : reason,
                w / 2f, h / 2f + 96f, p);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.JPEG, 88, bos);
        bm.recycle();

        cache = bos.toByteArray();
        cacheAt = now;
        cacheReason = key;
        return cache;
    }
}
