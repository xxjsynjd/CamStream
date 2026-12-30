package com.xxjsynjd.remotecam;

/**
 * OBS 元数据页用的小工具：JSON 字符串转义 + 封面版本号。
 *
 * 版本号必须跟着歌走，否则网页那边 <img src> 不变，换歌了封面还是上一张。
 */
public final class NpJson {

    private NpJson() { }

    /** 只处理 JSON 必转义的几个字符；控制字符一律变成空格，别把 JSON 弄坏 */
    public static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(' ');
            else b.append(c);
        }
        return b.toString();
    }

    /** 封面版本号：路径 + 图长，换歌或换图都会变 */
    public static String ver(String path, SongTag t) {
        int h = (path == null ? 0 : path.hashCode());
        int n = (t == null || t.cover == null) ? 0 : t.cover.length;
        return Integer.toHexString(h) + "-" + Integer.toHexString(n);
    }
}
