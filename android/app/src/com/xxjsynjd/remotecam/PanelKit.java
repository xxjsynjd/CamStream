package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.Drawable;
import android.widget.TextView;

/**
 * 面板控件照 Yami 主题的实际值（都从 Yami.obt 的变量表里取的）：
 *   对话框底  --bg_window(--grey7) #1D1F26
 *   输入框/按钮底 --input_bg(--grey4) #3C404D，圆角 --border_radius 4px
 *   输入框 focus：底 #1D1F26 + 1px --primary(#284CB8)
 *   按钮 hover #464B59、按下 #1D1F26
 *   正文 --text #FFFFFF，次要 --text_muted(--white5) #969696
 */
public final class PanelKit {

    public static final int BG_WINDOW = Color.parseColor("#1D1F26");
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

    /** 面板里的小节分隔线，同 QMenu::separator：1px --border_color */
    public static TextView sectionLabel(Context c, String text, float dp) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextColor(TEXT_MUTED);
        tv.setTextSize(12);
        return tv;
    }
}
