package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;

/**
 * 控件样式表：值都从 Yami.obt 的变量表里取的。
 *   对话框底  --bg_window(--grey7) #1D1F26
 *   输入框/按钮底 --input_bg(--grey4) #3C404D，圆角 --border_radius 4px
 *   输入框 focus：底 #1D1F26 + 1px --primary(#284CB8)
 *   按钮 hover #464B59、按下 #1D1F26
 *   正文 --text #FFFFFF，次要 --text_muted(--white5) #969696
 */
public final class PanelKit {

    /* 默认值一律留一份，加载自定义 QSS 之后还能原样退回来 */
    private static final int D_ROOT = Color.parseColor("#111318");
    private static final int D_WINDOW = Color.parseColor("#1D1F26");
    private static final int D_GREY6 = Color.parseColor("#272A33");
    private static final int D_GREY4 = Color.parseColor("#3C404D");
    private static final int D_GREY3 = Color.parseColor("#464B59");
    private static final int D_BORDER = Color.parseColor("#3C404D");
    private static final int D_PRIMARY = Color.parseColor("#284CB8");
    /** Yami: --primary_light: var(--blue2) #476BD7 */
    private static final int D_PRIMARY_LIGHT = Color.parseColor("#476BD7");
    private static final int D_TEXT = Color.parseColor("#FFFFFF");
    private static final int D_TEXT_MUTED = Color.parseColor("#969696");
    private static final int D_SELECT = Color.parseColor("#2A2116");

    /* 这些不能写 final：加载 OBS 样式表时要在运行时改，final 会被编译期内联 */
    public static int BG_ROOT = D_ROOT;
    public static int BG_WINDOW = D_WINDOW;
    public static int GREY6 = D_GREY6;
    public static int GREY4 = D_GREY4;
    public static int GREY3 = D_GREY3;
    public static int BORDER = D_BORDER;
    public static int PRIMARY = D_PRIMARY;
    /** --primary_light：列表选中项的 1px 描边 */
    public static int PRIMARY_LIGHT = D_PRIMARY_LIGHT;
    public static int TEXT = D_TEXT;
    public static int TEXT_MUTED = D_TEXT_MUTED;
    /** 播放列表当前行的高亮底（Yami 里是偏暖的一层） */
    public static int SELECT = D_SELECT;

    /** 用 QSS 里取到的颜色整体替换；传 0 的项保持不动 */
    public static void apply(int root, int window, int grey6, int grey4, int grey3,
                             int border, int primary, int text, int muted) {
        if (root != 0) BG_ROOT = root;
        if (window != 0) BG_WINDOW = window;
        if (grey6 != 0) GREY6 = grey6;
        if (grey4 != 0) GREY4 = grey4;
        if (grey3 != 0) GREY3 = grey3;
        if (border != 0) BORDER = border;
        if (primary != 0) {
            PRIMARY = primary;
            PRIMARY_LIGHT = blend(primary, 0xFFFFFFFF, 0.18f);
            SELECT = blend(primary, 0xFF000000, 0.78f);
        }
        if (text != 0) TEXT = text;
        if (muted != 0) TEXT_MUTED = muted;
    }

    public static void reset() {
        BG_ROOT = D_ROOT;
        BG_WINDOW = D_WINDOW;
        GREY6 = D_GREY6;
        GREY4 = D_GREY4;
        GREY3 = D_GREY3;
        BORDER = D_BORDER;
        PRIMARY = D_PRIMARY;
        PRIMARY_LIGHT = D_PRIMARY_LIGHT;
        TEXT = D_TEXT;
        TEXT_MUTED = D_TEXT_MUTED;
        SELECT = D_SELECT;
    }

    /** 混色：towards 占 k（0..1） */
    public static int blend(int a, int b, float k) {
        if (k <= 0f) return a;
        if (k >= 1f) return b;
        int ar = (a >> 16) & 0xff, ag = (a >> 8) & 0xff, ab = a & 0xff;
        int br = (b >> 16) & 0xff, bg = (b >> 8) & 0xff, bb = b & 0xff;
        int r = Math.round(ar + (br - ar) * k);
        int g = Math.round(ag + (bg - ag) * k);
        int bl = Math.round(ab + (bb - ab) * k);
        return 0xff000000 | (r << 16) | (g << 8) | bl;
    }

    /** 列表隔行底色 */
    public static int rowBg(int i) {
        return (i % 2 == 0) ? BG_ROOT : blend(BG_ROOT, GREY6, 0.5f);
    }

    private PanelKit() { }

    /** 圆角矩形背景（1px 边框），对话框本体和按钮都用它 */
    public static GradientDrawable roundBg(int fill, int stroke, float dp, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp * radiusDp);
        if (stroke != 0) g.setStroke(Math.max(1, Math.round(dp)), stroke);
        return g;
    }

    /**
     * OBS Yami 列表项（QListWidget::item）：
     *   选中 —— 底 var(--primary) #284CB8、1px 边 var(--primary_light) #476BD7、4px 圆角
     *   常态 —— 底跟列表底同色、无描边（Yami 里 item 的 border 是 transparent）
     */
    public static GradientDrawable itemBg(boolean on, float dp, int base) {
        return on ? roundBg(PRIMARY, PRIMARY_LIGHT, dp, 4) : roundBg(base, 0, dp, 4);
    }

    /** QLineEdit / QSpinBox：常态 #3C404D，聚焦变 #1D1F26 + 蓝框 */
    public static Drawable inputBg(float dp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, roundBg(BG_WINDOW, PRIMARY, dp, 4));
        s.addState(new int[]{}, roundBg(GREY4, GREY4, dp, 4));
        return s;
    }

    /** QPushButton：常态 #3C404D，按下 #1D1F26（--button_bg_down） */
    public static Drawable buttonBg(float dp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, roundBg(BG_WINDOW, BORDER, dp, 4));
        s.addState(new int[]{}, roundBg(GREY4, GREY4, dp, 4));
        return s;
    }

    /** 面板里的小字标签 */
    public static TextView sectionLabel(Context c, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextColor(TEXT_MUTED);
        tv.setTextSize(12);
        return tv;
    }

    /** 系统 Button → OBS 的 QPushButton（不做全大写转换，保持 i18n 原文） */
    public static void obsButton(Button b, float dp) {
        b.setAllCaps(false);
        b.setBackground(buttonBg(dp));
        b.setTextColor(TEXT);
        b.setTextSize(13);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setPadding((int) (dp * 14), (int) (dp * 9), (int) (dp * 14), (int) (dp * 9));
        if (Build.VERSION.SDK_INT >= 21) {
            b.setStateListAnimator(null);   /* 去掉 Material 按钮按下时那层抬升阴影 */
        }
    }

    /** 系统 CheckBox → OBS 的方框+勾；勾选状态逻辑仍由系统 CheckBox 自己管 */
    public static void obsCheck(CheckBox c, float dp) {
        c.setButtonDrawable(new MarkState(dp));
        if (Build.VERSION.SDK_INT >= 21) {
            c.setButtonTintList(null);      /* 不然指示器会被 colorAccent 染成蓝色 */
            c.setButtonTintMode(null);
        }
        c.setTextColor(TEXT);
        c.setTextSize(13);
        c.setPadding(0, (int) (dp * 6), (int) (dp * 10), (int) (dp * 6));
    }

    /** 系统 RadioButton → OBS 的圆环+实心点（逻辑仍由 RadioButton 自己管） */
    public static void obsRadio(RadioButton r, float dp) {
        r.setButtonDrawable(new DotState(dp));
        if (Build.VERSION.SDK_INT >= 21) {
            r.setButtonTintList(null);
            r.setButtonTintMode(null);
        }
        r.setTextColor(TEXT);
        r.setTextSize(13);
        r.setPadding(0, (int) (dp * 6), (int) (dp * 10), (int) (dp * 6));
    }

    /** 系统 EditText → OBS 的 QLineEdit */
    public static void obsInput(EditText e, float dp) {
        e.setBackground(inputBg(dp));
        e.setTextColor(TEXT);
        e.setHintTextColor(TEXT_MUTED);
        e.setTextSize(13);
        e.setPadding((int) (dp * 10), (int) (dp * 7), (int) (dp * 10), (int) (dp * 7));
    }

    /** 深色面板里的普通 TextView：原来是黑字的会看不见，按亮度判断后提成白色 */
    public static void fixTextOnDark(View v) {
        if (v instanceof TextView
                && !(v instanceof Button)
                && !(v instanceof CheckBox)
                && !(v instanceof RadioButton)
                && !(v instanceof EditText)) {
            TextView tv = (TextView) v;
            int c = tv.getCurrentTextColor();
            float lum = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f;
            if (lum < 0.45f) tv.setTextColor(TEXT);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) fixTextOnDark(g.getChildAt(i));
        }
    }

    /** 把一棵界面树里剩下的系统控件一次性套成 OBS 的样式 */
    public static void themeAll(View v, float dp) {
        if (v instanceof CheckBox) obsCheck((CheckBox) v, dp);
        else if (v instanceof RadioButton) obsRadio((RadioButton) v, dp);
        else if (v instanceof Button) obsButton((Button) v, dp);
        else if (v instanceof EditText) obsInput((EditText) v, dp);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) themeAll(g.getChildAt(i), dp);
        }
    }
}
