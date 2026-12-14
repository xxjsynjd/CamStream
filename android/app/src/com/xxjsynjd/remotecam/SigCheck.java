package com.xxjsynjd.remotecam;

import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 请求签名校验：X-App-Sig: ts=<unix秒>;nonce=<16hex>;sig=<hex>
 * 签名内容 = app + "\n" + path(含 query) + "\n" + ts + "\n" + nonce
 * 规则：时间窗 30 秒、nonce 一次性（10 分钟内不许重复）、常量时间比较。
 */
public final class SigCheck {

    public static final String HEADER = "x-app-sig";
    private static final long WINDOW_S = 30;
    private static final int NONCE_MAX = 1024;

    /** nonce -> 时间戳（过期清理） */
    private static final LinkedHashMap<String, Long> SEEN =
            new LinkedHashMap<String, Long>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> e) {
                    return size() > NONCE_MAX;
                }
            };

    private SigCheck() {}

    public static final int OK = 0, NO_PAIR = -1, BAD_TS = -2, REPLAY = -3, BAD_SIG = -4, BAD_FORMAT = -5;

    public static String reason(int code) {
        switch (code) {
            case OK: return "ok";
            case NO_PAIR: return "app not paired";
            case BAD_TS: return "timestamp out of window";
            case REPLAY: return "nonce replayed";
            case BAD_SIG: return "signature mismatch";
            default: return "malformed X-App-Sig";
        }
    }

    public static int verify(String app, String path, String header) {
        byte[] key = PairStore.find(app);
        if (key == null) return NO_PAIR;
        if (header == null) return BAD_FORMAT;

        String ts = null, nonce = null, sig = null;
        for (String part : header.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            String k = p.substring(0, eq).trim();
            String v = p.substring(eq + 1).trim();
            if ("ts".equalsIgnoreCase(k)) ts = v;
            else if ("nonce".equalsIgnoreCase(k)) nonce = v;
            else if ("sig".equalsIgnoreCase(k)) sig = v;
        }
        if (ts == null || nonce == null || sig == null) return BAD_FORMAT;

        long t;
        try {
            t = Long.parseLong(ts);
        } catch (Throwable x) {
            return BAD_FORMAT;
        }
        long now = System.currentTimeMillis() / 1000L;
        if (Math.abs(now - t) > WINDOW_S) return BAD_TS;
        if (nonce.length() < 8 || nonce.length() > 64) return BAD_FORMAT;

        synchronized (SEEN) {
            Long old = SEEN.get(nonce);
            if (old != null && Math.abs(now - old.longValue()) <= 600) return REPLAY;
            SEEN.put(nonce, Long.valueOf(now));
        }

        String msg = app + "\n" + path + "\n" + ts + "\n" + nonce;
        String want = hmacHex(key, msg);
        if (want == null) return BAD_SIG;
        return constantTimeEq(want, sig.toLowerCase()) ? OK : BAD_SIG;
    }

    private static String hmacHex(byte[] key, String msg) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] d = m.doFinal(msg.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            DiagLog.log("签名计算失败：" + t);
            return null;
        }
    }

    private static boolean constantTimeEq(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) diff |= (a.charAt(i) ^ b.charAt(i));
        return diff == 0;
    }

    /** 客户端调试用：给定密钥与路径，算出该带什么头 */
    public static String sign(byte[] key, String app, String path) {
        String ts = Long.toString(System.currentTimeMillis() / 1000L);
        String nonce = Long.toHexString(System.nanoTime()) + Long.toHexString((long) (Math.random() * 1e16));
        String msg = app + "\n" + path + "\n" + ts + "\n" + nonce;
        String sig = hmacHex(key, msg);
        return "ts=" + ts + ";nonce=" + nonce + ";sig=" + sig;
    }

    /** 供 MessageDigest 复用，避免各处重复 import */
    public static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }
}
