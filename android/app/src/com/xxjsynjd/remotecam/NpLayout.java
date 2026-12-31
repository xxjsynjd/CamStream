package com.xxjsynjd.remotecam;

/**
 * 「歌曲信息贴到视频画面里」的排版计算。
 *
 * 故意做成纯 Java（不碰 Android）：字号、条宽、截断、会不会压出画面，
 * 都能在云主机上 javac + java 直接跑，不用装到手机上才看出来。
 *
 * 坐标系：贴左下角；整条 = [封面] + [标题行 / 副标题行]。
 */
public final class NpLayout {

    /** 整条外框（帧内像素） */
    public int x, y, w, h;
    /** 封面边长；0 表示没有封面，文字直接顶到左边距 */
    public int cover;
    /** 文字区左上角、实际用到的宽度 */
    public int textX, textW;
    /** 圆角半径、内边距 */
    public int radius, pad;
    /** 两行字号、基线 */
    public int titleSize, subSize, line1Y, line2Y;
    /** 有没有第二行 */
    public boolean twoLine;
    /** 截断后的实际文本 */
    public String t1 = "", t2 = "";

    /**
     * @param fw        帧宽
     * @param fh        帧高
     * @param withCover 有没有封面图可画
     * @param title     标题（歌名，没有就用文件名）
     * @param sub       副标题（艺术家 · 专辑），可为空
     */
    public static NpLayout of(int fw, int fh, boolean withCover, String title, String sub) {
        NpLayout L = new NpLayout();
        if (fw <= 0 || fh <= 0) return L;

        L.pad = Math.max(4, Math.round(fh * 0.011f));
        L.radius = Math.max(3, Math.round(fh * 0.007f));
        L.titleSize = Math.max(10, Math.round(fh * 0.021f));
        L.subSize = Math.max(9, Math.round(fh * 0.014f));
        L.cover = withCover ? Math.max(20, Math.round(fh * 0.080f)) : 0;

        String sub0 = sub == null ? "" : sub.trim();
        L.twoLine = sub0.length() > 0;

        int headW = L.cover > 0 ? L.cover + L.pad : 0;
        /* 整条最多占画面 55%，再宽就一味占屏了 */
        int maxTextW = Math.round(fw * 0.62f) - headW - L.pad;
        if (maxTextW < L.titleSize * 4) maxTextW = Math.round(fw * 0.86f) - headW - L.pad;
        if (maxTextW < 1) maxTextW = 1;

        L.t1 = fit(title == null ? "" : title.trim(), maxTextW, L.titleSize, true);
        L.t2 = L.twoLine ? fit(sub0, maxTextW, L.subSize, true) : "";
        L.textW = Math.max(estWidth(L.t1, L.titleSize),
                L.twoLine ? estWidth(L.t2, L.subSize) : 0);
        if (L.textW > maxTextW) L.textW = maxTextW;

        L.w = L.pad + headW + L.textW + L.pad;
        if (L.w > fw) L.w = fw;

        int textH = L.titleSize + (L.twoLine ? Math.round(L.subSize * 1.35f) : 0);
        int innerH = Math.max(L.cover, textH);
        L.h = innerH + L.pad * 2;

        L.x = L.pad;                                /* 左边距 = pad */
        L.y = fh - L.pad - L.h;                     /* 底边距 = pad */
        if (L.y < 0) L.y = 0;
        if (L.x + L.w > fw) L.x = Math.max(0, fw - L.w);

        L.textX = L.x + L.pad + headW;
        /* 文字块在内高里垂直居中 */
        int top = L.y + L.pad + (innerH - textH) / 2;
        /* 基线 ≈ 行顶 + 0.96em（近似 ascent 补偿） */
        L.line1Y = top + Math.round(L.titleSize * 0.96f);
        L.line2Y = L.line1Y + Math.round(L.subSize * 1.35f);
        return L;
    }

    /** 估算文本宽度：中日韩 1em，ASCII 0.55em */
    public static int estWidth(String s, int size) {
        if (s == null) return 0;
        float w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            w += (c < 0x2E80) ? size * 0.55f : size;
        }
        return Math.round(w);
    }

    /** 按宽度截断，超出补省略号（ellipsis=false 时只截不补） */
    public static String fit(String s, int maxW, int textSize, boolean ellipsis) {
        if (s == null || s.length() == 0 || maxW <= 0) return "";
        float limit = ellipsis ? maxW - textSize : maxW;
        if (limit <= 0) return "";
        StringBuilder sb = new StringBuilder();
        float used = 0;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            float w = (c < 0x2E80) ? textSize * 0.55f : textSize;
            if (used + w > limit) break;
            sb.append(c);
            used += w;
            i++;
        }
        if (sb.length() == 0) return ellipsis ? "…" : "";
        if (i < s.length() && ellipsis) sb.append('…');
        return sb.toString();
    }
}
