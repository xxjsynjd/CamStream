package com.xxjsynjd.remotecam;

import java.security.SecureRandom;

/**
 * 网页端登录令牌：浏览器没法算 HMAC，也不一定有 WebCrypto（明文 http 下没有），
 * 所以走「配对码换 token」：/api/web/pair?pair=XXXXXX → token，之后请求带 X-Web-Token。
 * 服务端只记一个当前 token，重新配对即作废旧 token；8 小时过期。
 */
public final class WebAuth {

    public static final String HEADER = "x-web-token";
    private static final long TTL_MS = 8L * 3600 * 1000;

    private static volatile String token;
    private static volatile long issuedAt;

    private WebAuth() {}

    public static synchronized String issue() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        token = sb.toString();
        issuedAt = System.currentTimeMillis();
        return token;
    }

    public static synchronized boolean check(String given) {
        if (given == null || token == null) return false;
        if (System.currentTimeMillis() - issuedAt > TTL_MS) { token = null; return false; }
        if (given.length() != token.length()) return false;
        int d = 0;
        for (int i = 0; i < token.length(); i++) d |= (given.charAt(i) ^ token.charAt(i));
        return d == 0;
    }

    public static synchronized void revoke() { token = null; }
}
