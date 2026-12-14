package com.xxjsynjd.remotecam;

/**
 * 用户态身份（每个 APP 一个 ID）：客户端在请求头里自报
 *   X-App-Id: <pkg>/<证书SHA-256前16位>[:<显示名>]
 * 也接受 name|pkg|fp 这种竖线写法，统一归一成 a/b/c。
 *
 * 作用：同一台机器上不同 APP 走不同的授权条目——「拉黑某个 APP 不影响另一个」，
 * 并且允许在白名单 /sdcard/CamStream/appid.allow 里按 APP 直接放行。
 * 注意：这是用户态的自证身份，真正防伪靠配对签名（客户端自报可以被伪装，
 * 所以默认还要过 AuthPrompt 人工确认，指纹只是让用户看得见「是谁」）。
 */
public final class AppId {

    public static final String HEADER = "x-app-id";
    public static final String ANON = "anon";

    private AppId() {}

    public static String normalize(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.length() == 0) return "";
        s = s.replace('|', '/');
        if (s.length() > 96) s = s.substring(0, 96);
        return s;
    }

    public static String tag(String v) {
        String s = normalize(v);
        return s.length() == 0 ? ANON : s;
    }

    public static boolean anonymous(String v) {
        return ANON.equals(tag(v));
    }
}
