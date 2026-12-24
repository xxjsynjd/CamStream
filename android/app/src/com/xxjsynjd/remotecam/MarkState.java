package com.xxjsynjd.remotecam;

import android.graphics.drawable.StateListDrawable;

/**
 * OBS 复选框的两种状态图（未勾 / 勾），挂到系统 CheckBox 的指示器上，
 * 由 CheckBox 自己的 checked 状态切换，勾选逻辑不用重写。
 */
public class MarkState extends StateListDrawable {

    public MarkState(float dp) {
        addState(new int[]{android.R.attr.state_checked}, new Mark(true, dp));
        addState(new int[]{}, new Mark(false, dp));
    }
}
