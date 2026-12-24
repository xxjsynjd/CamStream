package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.widget.TextView;

/**
 * OBS 风格的复选框：左边是自绘的方框+勾（Mark，照 checkbox_*.svg），右边文字，整行可点。
 * 替掉系统的 CheckBox（Material 那种蓝底白勾跟 OBS 不是一个东西）。
 */
public class CheckRow extends TextView {

    public interface OnToggle { void onToggle(CheckRow row, boolean checked); }

    private final float dp;
    private boolean checked;
    private OnToggle cb;

    public CheckRow(Context c, String text, boolean checked) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        setText(text);
        setTextColor(PanelKit.TEXT);
        setTextSize(13);
        setCompoundDrawablePadding((int) (dp * 8));
        setPadding((int) (dp * 2), (int) (dp * 5), (int) (dp * 10), (int) (dp * 5));
        setClickable(true);
        this.checked = checked;
        applyMark();
    }

    public void setOnToggle(OnToggle l) { cb = l; }

    public boolean isChecked() { return checked; }

    public void setChecked(boolean v) {
        if (checked == v) return;
        checked = v;
        applyMark();
    }

    private void applyMark() {
        setCompoundDrawablesWithIntrinsicBounds(new Mark(checked, dp), null, null, null);
    }

    @Override public boolean performClick() {
        checked = !checked;
        applyMark();
        if (cb != null) cb.onToggle(this, checked);
        return super.performClick();
    }
}
