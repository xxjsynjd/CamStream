package com.xxjsynjd.remotecam;

/**
 * 版本号的三种形态，各管一件事，别混用：
 *
 * <ul>
 *   <li><b>比较</b>：用 {@code PackageInfo.versionName} 的原始值（纯数字点分），
 *       见 {@link Updater#currentVersion}。带中文的别称绝不进比较逻辑。</li>
 *   <li><b>显示</b>：{@link #display(String)}——「1.7.178 · 中文版」，
 *       别称来自 {@link BuildInfo#LABEL}，构建时用 {@code VER_LABEL="中文版" bash build.sh} 注入。</li>
 *   <li><b>文件名</b>：{@link #safe(String)}——只留数字和点，
 *       导出源码包、落盘文件名都用它，免得 SAF 或某些文件管理器对中文名犯病。</li>
 * </ul>
 */
public final class Ver {

    private Ver() {
    }

    /** 1.7.178（别称空）/ 1.7.178 · 中文版（别称非空） */
    public static String display(String versionName) {
        String n = versionName == null ? "" : versionName.trim();
        String l = BuildInfo.LABEL == null ? "" : BuildInfo.LABEL.trim();
        if (l.length() == 0) return n;
        if (n.length() == 0) return l;
        return n + " · " + l;
    }

    /** 只留数字与点，首尾的点去掉；一个数字都没有时退回 "0" */
    public static String safe(String versionName) {
        if (versionName == null) return "0";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < versionName.length(); i++) {
            char c = versionName.charAt(i);
            if ((c >= '0' && c <= '9') || c == '.') b.append(c);
        }
        String r = b.toString();
        int s = 0, e = r.length();
        while (s < e && r.charAt(s) == '.') s++;
        while (e > s && r.charAt(e - 1) == '.') e--;
        r = r.substring(s, e);
        return r.length() == 0 ? "0" : r;
    }
}
