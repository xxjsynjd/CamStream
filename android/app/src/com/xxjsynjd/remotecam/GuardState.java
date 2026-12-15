package com.xxjsynjd.remotecam;

import java.security.SecureRandom;

/**
 * 系统原生锁屏验证的状态机：重置配置口令前必须由设备凭据（PIN / 图案 / 密码 / 生物识别）确认。
 *
 * 流程：request() → GuardActivity 拉起系统确认对话框 → approve()/deny() → 网页或 CLI 轮询
 * stateJson() 拿到一次性令牌 → /api/passwd?reset=1&rtoken=… 消费令牌后写入新口令。
 */
public final class GuardState {

    /** 令牌 60 秒内有效，用过立刻作废 */
    private static final long TTL_MS = 60_000L;

    private static String token = "";
    private static long issuedAt = 0;
    private static String state = "idle";   // idle / pending / ok / deny
    private static String reason = "";

    public static synchronized void request() {
        token = "";
        issuedAt = 0;
        state = "pending";
        reason = "";
        DiagLog.log("请求系统锁屏验证（重置口令）");
    }

    /** GuardActivity 真的被创建过（用来判定系统界面是否被后台限制吞掉） */
    private static long shownAt = 0;

    public static synchronized void markShown() {
        shownAt = System.currentTimeMillis();
    }

    public static synchronized boolean shownWithin(long ms) {
        return shownAt > 0 && (System.currentTimeMillis() - shownAt) < ms;
    }

    public static synchronized void approve() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        token = sb.toString();
        issuedAt = System.currentTimeMillis();
        state = "ok";
        reason = "";
        DiagLog.log("系统锁屏验证通过，已发放一次性重置令牌");
    }

    public static synchronized void deny(String why) {
        token = "";
        issuedAt = 0;
        state = "deny";
        reason = (why == null || why.length() == 0) ? "denied" : why;
        DiagLog.log("系统锁屏验证未通过：" + reason);
    }

    public static synchronized String stateJson() {
        if ("ok".equals(state) && issuedAt > 0
                && System.currentTimeMillis() - issuedAt >= TTL_MS) {
            token = "";
            issuedAt = 0;
            state = "idle";
            reason = "expired";
        }
        long age = issuedAt == 0 ? -1 : (System.currentTimeMillis() - issuedAt) / 1000;
        boolean ok = "ok".equals(state);
        return "{\"state\":\"" + state + "\",\"reason\":\"" + reason + "\",\"token\":\""
                + (ok ? token : "") + "\",\"age\":" + age + "}";
    }

    /** 一次性消费：令牌匹配且未过期即通过，用过立刻作废 */
    public static synchronized boolean consume(String t) {
        if (t == null || t.length() == 0 || token.length() == 0) return false;
        if (!constantEq(token, t)) return false;
        if (System.currentTimeMillis() - issuedAt >= TTL_MS) {
            token = "";
            state = "idle";
            return false;
        }
        token = "";
        state = "idle";
        DiagLog.log("一次性重置令牌已核销");
        return true;
    }

    private static boolean constantEq(String a, String b) {
        if (a.length() != b.length()) return false;
        int d = 0;
        for (int i = 0; i < a.length(); i++) d |= a.charAt(i) ^ b.charAt(i);
        return d == 0;
    }
}
