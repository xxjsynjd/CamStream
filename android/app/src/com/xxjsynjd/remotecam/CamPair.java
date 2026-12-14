package com.xxjsynjd.remotecam;

import android.os.SystemClock;

import java.security.SecureRandom;

/**
 * 清单配对码：APP 界面点「生成配对码」出一串 6 位数字，
 * 10 分钟内有效、成功取走一次即作废。用于 GET /api/manifest?pair=NNNNNN。
 */
public final class CamPair {

    private static final long TTL_MS = 10L * 60 * 1000;

    private static String code;
    private static long born;
    private static final SecureRandom rnd = new SecureRandom();

    private CamPair() {}

    public static synchronized String gen() {
        code = String.format("%06d", rnd.nextInt(1000000));
        born = SystemClock.elapsedRealtime();
        DiagLog.log("已生成清单配对码（10 分钟 / 一次）");
        return code;
    }

    public static synchronized String peek() {
        if (code == null) return null;
        if (SystemClock.elapsedRealtime() - born > TTL_MS) {
            code = null;
            return null;
        }
        return code;
    }

    public static synchronized boolean verify(String in) {
        if (code == null || in == null) return false;
        if (SystemClock.elapsedRealtime() - born > TTL_MS) {
            code = null;
            return false;
        }
        String a = in.trim();
        if (!code.equals(a)) return false;
        code = null; // 一次性
        return true;
    }
}
