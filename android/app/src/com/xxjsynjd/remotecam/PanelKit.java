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

    public static final int BG_WINDOW = Color.parseColor("#1D1F26");
    public static final int GREY6 = Color.parseColor("#272A33");
    public static final int GREY4 = Color.parseColor("#3C404D");
    public static final int GREY3 = Color.parseColor("#464B59");
    public static final int BORDER = Color.parseColor("#3C404D");
    public static final int PRIMARY = Color.parseColor("#284CB8");
    public static final int TEXT = Color.parseColor("#FFFFFF");
    public static final int TEXT_MUTED = Color.parseColor("#969696");

    private PanelKit() { }

    /** 圆角矩形背景（1px 边框），对话框本体和按钮都用它 */
    public static GradientDrawable roundBg(int fill, int stroke, float dp, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp * radiusDp);
        if (stroke != 0) g.setStroke(Math.max(1, Math.round(dp)), stroke);
        return g;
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
