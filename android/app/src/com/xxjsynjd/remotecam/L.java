package com.xxjsynjd.remotecam;

import java.util.Locale;

/**
 * 极简界面语言：跟随系统语言，中文环境用中文，其余一律英文。
 * 不依赖 res/values，纯 Java 判断，避免打包时资源适配的复杂度。
 */
public final class L {

    private L() {
    }

    public static boolean zh() {
        Locale l = Locale.getDefault();
        if (l == null) return false;
        String code = l.getLanguage();
        if (code == null) return false;
        return code.toLowerCase(Locale.ROOT).startsWith("zh");
    }

    /** 中文环境返回 zh，否则返回 en */
    public static String t(String zh, String en) {
        return zh() ? zh : en;
    }
}
