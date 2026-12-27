package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * 照 Yami 主题做的对话框，替掉系统的 AlertDialog（那个是 Material 的白/灰面板）。
 *
 * 面板：--bg_window #1D1F26 底、1px --border_color(#3C404D) 边框、6dp 圆角、16dp 内边距；
 * 标题：白 15sp（同 OBS 的窗口标题观感）；
 * 正文：--white4 #B4B4B4 13sp；
 * 列表项：按下态用 QMenu::item:selected 的 --primary #284CB8，圆角 4dp；
 * 按钮：QPushButton —— 常态 #3C404D、按下 #1D1F26、圆角 4px、白字 13sp，右下角排列。
 *
 * 链式方法名与 AlertDialog.Builder 保持一致（setTitle/setMessage/setView/setItems/
 * setPositiveButton/setNegativeButton/setNeutralButton/setCancelable），
 * 所以原来的匿名监听器一行都不用改。
 */
public class ObsDialog {

    public static final int POSITIVE = 1;
    public static final int NEGATIVE = 2;
    public static final int NEUTRAL = 3;

    private final Activity act;
    private CharSequence title;
    private CharSequence message;
    private View body;
    private String[] items;
    private DialogInterface.OnClickListener itemsCb;
    private final ArrayList<Object[]> btns = new ArrayList<Object[]>();
    private boolean cancelable = true;
    private boolean cancelOutside = true;
    private Dialog dlg;

    public ObsDialog(Activity a) { act = a; }

    public ObsDialog setTitle(CharSequence t) { title = t; return this; }

    public ObsDialog setMessage(CharSequence m) { message = m; return this; }

    public ObsDialog setView(View v) { body = v; return this; }

    public ObsDialog setItems(String[] it, DialogInterface.OnClickListener cb) {
        items = it;
        itemsCb = cb;
        return this;
    }

    public ObsDialog setPositiveButton(CharSequence t, DialogInterface.OnClickListener cb) {
        btns.add(new Object[]{POSITIVE, t, cb});
        return this;
    }

    public ObsDialog setNegativeButton(CharSequence t, DialogInterface.OnClickListener cb) {
        btns.add(new Object[]{NEGATIVE, t, cb});
        return this;
    }

    public ObsDialog setNeutralButton(CharSequence t, DialogInterface.OnClickListener cb) {
        btns.add(new Object[]{NEUTRAL, t, cb});
        return this;
    }

    public ObsDialog setCancelable(boolean b) {
        cancelable = b;
        cancelOutside = b;
        return this;
    }

    public ObsDialog setCanceledOnTouchOutside(boolean b) {
        cancelOutside = b;
        return this;
    }

    public void dismiss() {
        if (dlg != null) dlg.dismiss();
    }

    public void show() {
        final float dp = act.getResources().getDisplayMetrics().density;
        int pad = (int) (dp * 16);

        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(pad, pad, pad, pad);
        panel.setBackground(PanelKit.roundBg(PanelKit.BG_WINDOW, PanelKit.BORDER, dp, 6));

        LinearLayout content = new LinearLayout(act);
        content.setOrientation(LinearLayout.VERTICAL);

        if (title != null) {
            TextView t = new TextView(act);
            t.setText(title);
            t.setTextColor(PanelKit.TEXT);
            t.setTextSize(15);
            t.setPadding(0, 0, 0, (int) (dp * 8));
            content.addView(t);
        }

        if (message != null) {
            TextView m = new TextView(act);
            m.setText(message);
            m.setTextColor(Color.parseColor("#B4B4B4"));   /* --white4 */
            m.setTextSize(13);
            m.setLineSpacing(dp * 3, 1f);
            m.setTextIsSelectable(true);
            content.addView(m);
        }

        if (body != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = (int) (dp * 10);
            body.setLayoutParams(lp);
            PanelKit.themeAll(body, dp);      /* 里面的系统输入框/勾选框一起换掉 */
            PanelKit.fixTextOnDark(body);      /* 深色面板上原来黑字的标签要提亮 */
            content.addView(body);
        }

        if (items != null) {
            LinearLayout list = new LinearLayout(act);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(0, (int) (dp * 8), 0, 0);
            for (int i = 0; i < items.length; i++) {
                final int idx = i;
                TextView row = new TextView(act);
                row.setText(items[i]);
                row.setTextColor(PanelKit.TEXT);
                row.setTextSize(13);
                row.setPadding((int) (dp * 10), (int) (dp * 9), (int) (dp * 10), (int) (dp * 9));
                row.setBackground(itemBg(dp));
                row.setClickable(true);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        dismiss();
                        if (itemsCb != null) itemsCb.onClick(dlg, idx);
                    }
                });
                list.addView(row);
            }
            content.addView(list);
        }

        DisplayMetrics dm = act.getResources().getDisplayMetrics();
        ScrollMax sc = new ScrollMax(act, (int) (dm.heightPixels * 0.62f));
        sc.addView(content);
        panel.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (!btns.isEmpty()) {
            /* 文案短就并排靠右（OBS 的观感）；有一句长到放不下就改竖排、每行一个整按钮，
               否则长句子会被压成一行碎字 */
            int totalChars = 0;
            for (Object[] b : btns) totalChars += String.valueOf(b[1]).length();
            final boolean stacked = totalChars > 14;

            LinearLayout row = new LinearLayout(act);
            row.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            row.setGravity(stacked ? Gravity.END : Gravity.END);
            row.setPadding(0, (int) (dp * 14), 0, 0);
            /* OBS/Qt 的次序：确定在左、中立居中、取消在最右（Windows 上 QDialogButtonBox
               就是 WinOk 打头），整排贴着面板右下角 */
            addBtn(row, POSITIVE, dp, false, stacked);
            addBtn(row, NEUTRAL, dp, true, stacked);
            addBtn(row, NEGATIVE, dp, true, stacked);
            panel.addView(row);
        }

        dlg = new Dialog(act);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setContentView(panel);
        dlg.setCancelable(cancelable);
        dlg.setCanceledOnTouchOutside(cancelOutside);
        Window w = dlg.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dlg.show();
        if (dlg.getWindow() != null) {
            /* 宽度在 show 之后设才生效；圆角靠 panel 自己的背景，窗口底要透明 */
            dlg.getWindow().setLayout((int) (dm.widthPixels * 0.9f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void addBtn(LinearLayout row, int kind, float dp, boolean marginLeft, boolean stacked) {
        for (final Object[] b : btns) {
            if (((Integer) b[0]) != kind) continue;
            TextView tv = new TextView(act);
            tv.setText((CharSequence) b[1]);
            tv.setTextColor(PanelKit.TEXT);
            tv.setTextSize(13);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding((int) (dp * 16), (int) (dp * 9), (int) (dp * 16), (int) (dp * 9));
            tv.setBackground(kind == POSITIVE ? primaryBtnBg(dp) : PanelKit.buttonBg(dp));
            tv.setClickable(true);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dismiss();
                    DialogInterface.OnClickListener cb = (DialogInterface.OnClickListener) b[2];
                    if (cb != null) cb.onClick(dlg, 0);
                }
            });
            LinearLayout.LayoutParams lp = stacked
                    ? new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (stacked) {
                lp.topMargin = (int) (dp * 8);      /* 竖排时靠上留白，不挤成一坨 */
                tv.setSingleLine(false);
            } else if (marginLeft) {
                lp.leftMargin = (int) (dp * 8);
            }
            row.addView(tv, lp);
            return;
        }
    }

    /** 默认按钮（OBS 的确定键）：--primary 描边，其余同 QPushButton */
    private Drawable primaryBtnBg(float dp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed},
                PanelKit.roundBg(PanelKit.BG_WINDOW, PanelKit.PRIMARY, dp, 4));
        s.addState(new int[]{}, PanelKit.roundBg(PanelKit.GREY4, PanelKit.PRIMARY, dp, 4));
        return s;
    }

    /** 列表项：常态透明，按下 --primary 蓝底圆角（QMenu::item:selected） */
    private Drawable itemBg(float dp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed},
                PanelKit.roundBg(PanelKit.PRIMARY, PanelKit.PRIMARY, dp, 4));
        s.addState(new int[]{}, PanelKit.roundBg(Color.TRANSPARENT, 0, dp, 0));
        return s;
    }

    /** 内容太多时限高，不出屏（原生 ScrollView 没有 maxHeight） */
    private static class ScrollMax extends ScrollView {
        private final int maxH;

        ScrollMax(Context c, int maxH) {
            super(c);
            this.maxH = maxH;
        }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
        }
    }
}
