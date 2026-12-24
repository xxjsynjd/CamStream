package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

/**
 * OBS 风格的弹出菜单（替掉系统 PopupMenu 那套白底卡片）：
 *  - 菜单位置由调用方给屏幕坐标，左上角就落在手指按下的地方，出界自动往回缩；
 *  - 项的外观照 Yami 主题 QMenu：底 --bg_window #1D1F26、外框 1px --border_color #3C404D、
 *    项圆角 4px、文字纯白；
 *  - 按下（相当于桌面版的点选）时整行刷成 QMenu::item:selected 的值：背景 --primary #284CB8
 *    + 1px --primary_light #476BD7 边框，抬手复原；
 *  - 禁用项文字用 --text_disabled（--white5 #969696），不响应。
 */
public final class MixerPopup {

    public interface OnPick { void onPick(int id); }

    /** 子菜单项被点：把被点那项的右上角屏幕坐标交回去，下一层菜单从这里展开 */
    public interface OnSub { void onSub(int id, float screenX, float screenY); }

    public static final class Item {
        public final int id;
        public final String label;
        public final boolean enabled;
        public final boolean sub;
        public final boolean checkable;    /* 这一类项前面有勾选框 */
        public final boolean checked;      /* 勾没勾 */

        public Item(int id, String label) { this(id, label, true, false, false, false); }

        public Item(int id, String label, boolean enabled, boolean sub) {
            this(id, label, enabled, sub, false, false);
        }

        public Item(int id, String label, boolean enabled, boolean sub, boolean checked) {
            this(id, label, enabled, sub, true, checked);
        }

        public Item(int id, String label, boolean enabled, boolean sub,
                    boolean checkable, boolean checked) {
            this.id = id;
            this.label = label;
            this.enabled = enabled;
            this.sub = sub;
            this.checkable = checkable;
            this.checked = checked;
        }
    }

    /* Yami 主题 QMenu 的实测值 */
    private static final int C_BG = Color.parseColor("#1D1F26");            /* --bg_window (grey7) */
    private static final int C_BORDER = Color.parseColor("#3C404D");        /* --border_color (grey4) */
    /* 点上去 = QMenu::item:selected：底 --primary(--blue3 #284CB8)、边框 --primary_light(--blue2 #476BD7) */
    private static final int C_SEL_BG = Color.parseColor("#284CB8");
    private static final int C_SEL_BORDER = Color.parseColor("#476BD7");
    private static final int C_TEXT = Color.parseColor("#FFFFFF");          /* --text */
    private static final int C_TEXT_OFF = Color.parseColor("#969696");      /* --text_disabled (white5) */

    private MixerPopup() { }

    public static void show(final Activity act, final View anchor,
                            float screenX, float screenY,
                            final java.util.List<Item> items,
                            final OnPick pick, final OnSub sub) {
        show(act, anchor, screenX, screenY, items, pick, sub, 0);
    }

    /** minWidth > 0 时整个弹层至少这么宽，且每一项都撑满（下拉框就用这个） */
    public static void show(final Activity act, final View anchor,
                            float screenX, float screenY,
                            final java.util.List<Item> items,
                            final OnPick pick, final OnSub sub, final int minWidth) {
        final float dp = act.getResources().getDisplayMetrics().density;

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Math.max(1, (int) dp);          /* QMenu 的 padding: --spacing_base，1–2px */
        box.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_BG);
        bg.setStroke(Math.max(1, (int) dp), C_BORDER);
        box.setBackground(bg);

        final PopupWindow[] holder = new PopupWindow[1];
        final int corner = (int) (dp * 4), hair = Math.max(1, (int) dp);

        for (int i = 0; i < items.size(); i++) {
            final Item it = items.get(i);

            TextView tv = new TextView(act);
            tv.setText(it.sub ? it.label + "  \u203A" : it.label);
            if (it.checkable) {
                /* 左侧自绘勾选框（OBS 的方框＋勾），有勾没勾都占同样宽度 */
                tv.setCompoundDrawablesWithIntrinsicBounds(new Mark(it.checked, dp), null, null, null);
                tv.setCompoundDrawablePadding((int) (dp * 8));
            }
            tv.setTextSize(13);
            tv.setTextColor(it.enabled ? C_TEXT : C_TEXT_OFF);
            tv.setPadding((int) (dp * 12), (int) (dp * 7), (int) (dp * 12), (int) (dp * 7));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    minWidth > 0 ? ViewGroup.LayoutParams.MATCH_PARENT
                                 : ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = Math.max(1, (int) (dp * 1.5f));
            tv.setLayoutParams(lp);

            final GradientDrawable normal = new GradientDrawable();
            normal.setColor(Color.TRANSPARENT);
            normal.setCornerRadius(corner);
            normal.setStroke(hair, Color.TRANSPARENT);

            final GradientDrawable sel = new GradientDrawable();
            sel.setColor(C_SEL_BG);
            sel.setCornerRadius(corner);
            sel.setStroke(hair, C_SEL_BORDER);

            tv.setBackground(normal);

            if (it.enabled) {
                /* 手指按下去 = OBS 的 item:selected：整行刷蓝，抬手复原 */
                tv.setOnTouchListener(new View.OnTouchListener() {
                    @Override public boolean onTouch(View v, MotionEvent e) {
                        int a = e.getActionMasked();
                        if (a == MotionEvent.ACTION_DOWN) v.setBackground(sel);
                        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL)
                            v.setBackground(normal);
                        return false;               /* 消费留给 click 判定 */
                    }
                });
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        int[] loc = new int[2];
                        v.getLocationOnScreen(loc);
                        if (holder[0] != null) holder[0].dismiss();
                        if (it.sub && sub != null) {
                            sub.onSub(it.id, loc[0] + v.getWidth(), loc[1]);
                        } else if (pick != null) {
                            pick.onPick(it.id);
                        }
                    }
                });
            }
            box.addView(tv);
        }

        box.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int w = box.getMeasuredWidth(), h = box.getMeasuredHeight();
        if (minWidth > 0 && w < minWidth) w = minWidth;

        PopupWindow pop = new PopupWindow(box, w, h, true);
        pop.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        pop.setOutsideTouchable(true);
        holder[0] = pop;

        /* 屏幕坐标 → 窗口坐标，左上角钉在手指那一点 */
        int[] root = new int[2];
        anchor.getRootView().getLocationOnScreen(root);
        DisplayMetrics dm = act.getResources().getDisplayMetrics();
        int x = Math.round(screenX) - root[0];
        int y = Math.round(screenY) - root[1];
        if (x + w > dm.widthPixels) x = dm.widthPixels - w;
        if (y + h > dm.heightPixels) y = dm.heightPixels - h;
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        pop.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y);
    }
}
