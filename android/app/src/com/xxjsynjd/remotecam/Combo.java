package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * OBS 的 QComboBox（非可编辑那种），替掉系统 Spinner：
 *   本体：--input_bg #3C404D 底、圆角 4px、白字、右侧 1px --grey6 分隔线 + 白色实心三角（Chevron）；
 *   展开：用 MixerPopup 那个自绘菜单（底 #1D1F26、1px 边框、按下 --primary #284CB8），
 *        宽度与下拉框对齐，不再有系统那种小白框弹层。
 */
public class Combo extends TextView {

    public interface OnPick { void onPick(int index); }

    private final float dp;
    private String[] items = new String[0];
    private int cur = -1;
    private OnPick cb;

    public Combo(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        setTextSize(13);
        setTextColor(PanelKit.TEXT);
        setSingleLine(true);
        setEllipsize(TextUtils.TruncateAt.END);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding((int) (dp * 10), (int) (dp * 8), (int) (dp * 4), (int) (dp * 8));
        setBackground(PanelKit.inputBg(dp));
        Drawable arrow = new Chevron(dp);
        setCompoundDrawablesWithIntrinsicBounds(null, null, arrow, null);
        setCompoundDrawablePadding((int) (dp * 6));
        setClickable(true);
    }

    public void setItems(String[] it) {
        items = (it == null) ? new String[0] : it;
        if (cur >= items.length) cur = items.length > 0 ? 0 : -1;
        sync();
    }

    public String[] getItems() { return items; }

    public void setSelected(int i) {
        cur = i;
        sync();
    }

    public int getSelected() { return cur; }

    public String nameAt(int i) {
        return (i >= 0 && i < items.length) ? items[i] : null;
    }

    public String selectedName() { return nameAt(cur); }

    public void setOnPick(OnPick l) { cb = l; }

    private void sync() {
        setText(cur >= 0 && cur < items.length ? items[cur] : "");
    }

    @Override public boolean performClick() {
        if (items.length == 0) return false;
        List<MixerPopup.Item> rows = new ArrayList<MixerPopup.Item>();
        for (int i = 0; i < items.length; i++) rows.add(new MixerPopup.Item(i, items[i]));

        int[] loc = new int[2];
        getLocationOnScreen(loc);
        MixerPopup.show((android.app.Activity) getContext(), this,
                loc[0], loc[1] + getHeight() + Math.round(dp * 2),
                rows,
                new MixerPopup.OnPick() {
                    @Override public void onPick(int id) {
                        if (id < 0 || id >= items.length) return;
                        boolean changed = (id != cur);
                        cur = id;
                        sync();
                        if (changed && cb != null) cb.onPick(id);
                    }
                },
                null,
                getWidth());
        return true;
    }
}
