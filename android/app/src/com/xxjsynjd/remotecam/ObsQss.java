package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 加载 OBS 的样式表（*.qss，或者主题文件 *.obt），把里面的颜色套到本应用上。
 *
 * Android 没有 Qt 的 QSS 渲染器，所以这里只取「颜色」这一层，取的也是 OBS 里真正
 * 决定观感的那几个槽位：
 *   1) 主题变量表：  --bg_window: var(--grey7);  --primary: var(--blue3);
 *      （Yami.obt 就是这种，值是 var() 引用，所以要顺着引用再解析一层）
 *   2) 普通 QSS 块： QWidget { background-color: #222; color: #eee; }
 * 取到之后覆盖 PanelKit 的调色板，再让界面重建一遍，所有控件就跟着变了。
 *
 * 认不出任何颜色就当作没加载，原样式动都不动。
 */
public final class ObsQss {

    private static final String FILE_NAME = "obs_theme.qss";
    /** 样式表一般几十 KB，超过这个数直接当无效文件，别把内存吃光 */
    private static final int MAX_BYTES = 512 * 1024;

    private static final int SLOT_ROOT = 0, SLOT_WINDOW = 1, SLOT_GREY6 = 2, SLOT_GREY4 = 3,
            SLOT_GREY3 = 4, SLOT_BORDER = 5, SLOT_PRIMARY = 6, SLOT_TEXT = 7, SLOT_MUTED = 8;
    private static final int SLOT_COUNT = 9;

    private static final Pattern VAR = Pattern.compile(
            "(?m)^\\s*--([A-Za-z0-9_\\-]+)\\s*:\\s*([^;\\r\\n]+);");
    private static final Pattern BLOCK = Pattern.compile("(?s)([^{}]{1,400})\\{([^{}]{0,3000})\\}");
    private static final Pattern REF = Pattern.compile("var\\(\\s*--([A-Za-z0-9_\\-]+)\\s*\\)");
    private static final Pattern HEX = Pattern.compile("#([0-9a-fA-F]{3,8})\\b");
    private static final Pattern RGBA = Pattern.compile(
            "rgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})");
    private static final Pattern PROP = Pattern.compile(
            "(background(?:-color)?|color|border(?:-color)?|selection-background-color)\\s*:\\s*([^;]+);");

    private ObsQss() { }

    public static File file(Context c) {
        return new File(c.getFilesDir(), FILE_NAME);
    }

    public static boolean active(Context c) {
        return file(c).isFile();
    }

    /** 启动时把上次加载的样式重新套上（界面还没建，改调色板就够了） */
    public static void applySaved(Context c) {
        try {
            File f = file(c);
            if (!f.isFile()) return;
            int[] slots = new int[SLOT_COUNT];
            int hits = parse(readText(new FileInputStream(f)), slots);
            if (hits > 0) {
                applySlots(slots);
                DiagLog.log("自定义 QSS：已应用 " + hits + " 处颜色");
            }
        } catch (Throwable t) {
            DiagLog.log("自定义 QSS 应用失败：" + t);
        }
    }

    /**
     * 读用户选的文件并立刻生效。
     * 返回认出来的颜色数量；0 表示这文件里没有可用颜色（此时什么都没改）。
     */
    public static int load(Context c, Uri uri) throws Throwable {
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) return 0;
        String text = readText(in);
        int[] slots = new int[SLOT_COUNT];
        int hits = parse(text, slots);
        if (hits == 0) return 0;
        FileOutputStream fos = new FileOutputStream(file(c));
        fos.write(text.getBytes("UTF-8"));
        fos.flush();
        fos.close();
        applySlots(slots);
        DiagLog.log("自定义 QSS：" + hits + " 处颜色，" + text.length() + " 字符");
        return hits;
    }

    /** 恢复默认样式（下次启动也不会再套） */
    public static void clear(Context c) {
        File f = file(c);
        if (f.isFile()) {
            if (!f.delete()) DiagLog.log("自定义 QSS：删除失败");
        }
        PanelKit.reset();
    }

    /* ---------------- 解析 ---------------- */

    private static void applySlots(int[] s) {
        int window = s[SLOT_WINDOW];
        int root = s[SLOT_ROOT];
        if (root == 0 && window != 0) {
            /* 深色主题：根底比窗口再暗一档；浅色主题直接用窗口色，别把浅色压成灰 */
            int lum = (int) (0.299 * ((window >> 16) & 0xff)
                    + 0.587 * ((window >> 8) & 0xff) + 0.114 * (window & 0xff));
            root = lum > 140 ? window : PanelKit.blend(window, 0xFF000000, 0.35f);
        }
        int border = s[SLOT_BORDER];
        if (border == 0) border = s[SLOT_GREY4];
        if (border == 0) border = s[SLOT_GREY3];
        PanelKit.apply(root, window, s[SLOT_GREY6], s[SLOT_GREY4], s[SLOT_GREY3],
                border, s[SLOT_PRIMARY], s[SLOT_TEXT], s[SLOT_MUTED]);
    }

    /** 把文本里的颜色填进 slots，返回填了几个 */
    static int parse(String text, int[] slots) {
        if (text == null) return 0;

        /* 先把所有 --变量 收进表：Yami 这类主题的值都是 var(--grey7) 引用 */
        HashMap<String, String> vars = new HashMap<String, String>();
        Matcher mv = VAR.matcher(text);
        while (mv.find()) {
            String k = mv.group(1).toLowerCase();
            if (!vars.containsKey(k)) vars.put(k, mv.group(2).trim());
        }

        int hits = 0;

        /* 语义变量按固定优先级取：先到先得，--bg_window 该赢过色板名 --grey7 */
        String[] semNames = {"bg_window", "bg_base", "input_bg", "button_bg",
                "bg_secondary", "bg_tertiary", "bg_primary", "border_color",
                "primary", "text_muted", "text"};
        int[] semSlots = {SLOT_WINDOW, SLOT_ROOT, SLOT_GREY4, SLOT_GREY4,
                SLOT_GREY6, SLOT_GREY6, SLOT_GREY3, SLOT_BORDER,
                SLOT_PRIMARY, SLOT_MUTED, SLOT_TEXT};
        for (int i = 0; i < semNames.length; i++) {
            int slot = semSlots[i];
            if (slots[slot] != 0) continue;
            String raw = vars.get(semNames[i]);
            if (raw == null) continue;
            int col = resolveColor(raw, vars, 0);
            if (col != 0) { slots[slot] = col; hits++; }
        }

        /* 普通 QSS 块：QWidget { background-color: ... } 这种 */
        Matcher mb = BLOCK.matcher(text);
        while (mb.find()) {
            String sel = mb.group(1).toLowerCase();
            int selSlot = slotOfSelector(sel);
            Matcher mp = PROP.matcher(mb.group(2));
            while (mp.find()) {
                String prop = mp.group(1).toLowerCase();
                int col = resolveColor(mp.group(2), vars, 0);
                if (col == 0) continue;
                int slot;
                if (prop.equals("color")) {
                    slot = SLOT_TEXT;               /* 文字色和底色是两个槽，别混 */
                } else if (prop.startsWith("border")) {
                    slot = SLOT_BORDER;
                } else {
                    slot = selSlot >= 0 ? selSlot : SLOT_WINDOW;
                }
                if (slots[slot] != 0) continue;     /* 变量表已经明确给过的不覆盖 */
                slots[slot] = col;
                hits++;
            }
        }

        /* 还没着落的中间色，用色板名兜一下 */
        if (slots[SLOT_GREY6] == 0) hits += pick(slots, vars, "grey6", SLOT_GREY6);
        if (slots[SLOT_GREY3] == 0) hits += pick(slots, vars, "grey3", SLOT_GREY3);
        if (slots[SLOT_GREY4] == 0) hits += pick(slots, vars, "grey4", SLOT_GREY4);

        return hits;
    }

    private static int pick(int[] slots, HashMap<String, String> vars, String name, int slot) {
        String raw = vars.get(name);
        if (raw == null) return 0;
        int col = resolveColor(raw, vars, 0);
        if (col == 0) return 0;
        slots[slot] = col;
        return 1;
    }

    /** 解一层 var(--x) 引用再取颜色（OBS 主题都是这么套的），最多顺 6 层 */
    private static int resolveColor(String val, HashMap<String, String> vars, int depth) {
        if (val == null || depth > 6) return 0;
        Matcher m = REF.matcher(val);
        if (m.find()) {
            String ref = vars.get(m.group(1).toLowerCase());
            if (ref == null) return 0;
            return resolveColor(ref, vars, depth + 1);
        }
        return colorOf(val);
    }

    /** QSS 选择器 → 槽位（只认最常见的几个） */
    private static int slotOfSelector(String sel) {
        if (sel.contains("::tab") && sel.contains("selected")) return SLOT_PRIMARY;
        if (sel.contains("item:selected") || sel.contains(":checked")) return SLOT_PRIMARY;
        if (sel.contains("qpushbutton") || sel.contains("qlineedit")
                || sel.contains("qcombobox") || sel.contains("qspinbox")
                || sel.contains("qslider") || sel.contains("qcheckbox")) return SLOT_GREY4;
        if (sel.contains("qtabbar") || sel.contains("qtabwidget")
                || sel.contains("qmenu") || sel.contains("qtooltip")
                || sel.contains("qframe")) return SLOT_GREY6;
        if (sel.contains("qwidget") || sel.contains("qmainwindow")
                || sel.contains("qdialog") || sel.trim().equals("*")
                || sel.trim().isEmpty()) return SLOT_WINDOW;
        return -1;
    }

    /** 从一段值里抠出一个颜色（#hex / rgb() / 少量颜色名） */
    private static int colorOf(String val) {
        if (val == null) return 0;
        Matcher mh = HEX.matcher(val);
        if (mh.find()) {
            String h = mh.group(1);
            try {
                if (h.length() == 3) {
                    int r = Integer.parseInt(h.substring(0, 1), 16) * 17;
                    int g = Integer.parseInt(h.substring(1, 2), 16) * 17;
                    int b = Integer.parseInt(h.substring(2, 3), 16) * 17;
                    return 0xff000000 | (r << 16) | (g << 8) | b;
                }
                if (h.length() == 6) return 0xff000000 | Integer.parseInt(h, 16);
                if (h.length() == 8) {
                    /* QSS 里是 #AARRGGBB，和 Android 的 ARGB 顺序一致；全透明的忽略 */
                    int v = (int) Long.parseLong(h, 16);
                    if ((v >>> 24) == 0) return 0;
                    return v;
                }
            } catch (Throwable ignored) {
                return 0;
            }
        }
        Matcher mr = RGBA.matcher(val);
        if (mr.find()) {
            try {
                int r = Math.min(255, Integer.parseInt(mr.group(1)));
                int g = Math.min(255, Integer.parseInt(mr.group(2)));
                int b = Math.min(255, Integer.parseInt(mr.group(3)));
                return 0xff000000 | (r << 16) | (g << 8) | b;
            } catch (Throwable ignored) {
                return 0;
            }
        }
        String v = val.trim().toLowerCase();
        if (v.equals("white")) return Color.WHITE;
        if (v.equals("black")) return Color.BLACK;
        if (v.equals("gray") || v.equals("grey")) return 0xff808080;
        return 0;
    }

    private static String readText(InputStream in) throws Throwable {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                total += n;
                if (total > MAX_BYTES) throw new IllegalStateException("文件太大");
            }
            byte[] all = bo.toByteArray();
            int off = 0;
            /* 去掉 UTF-8 BOM，不然第一行变量会认不出来 */
            if (all.length >= 3 && (all[0] & 0xff) == 0xef
                    && (all[1] & 0xff) == 0xbb && (all[2] & 0xff) == 0xbf) off = 3;
            return new String(all, off, all.length - off, "UTF-8");
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }
}
