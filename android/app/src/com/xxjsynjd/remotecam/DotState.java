package com.xxjsynjd.remotecam;

import android.graphics.drawable.StateListDrawable;

/**
 * OBS 单选框的两种状态图（未选环 / 选中环+点），挂到系统 RadioButton 的指示器上，
 * 由 RadioButton 自己的 checked 状态切换，互斥逻辑不用重写。
 */
public class DotState extends StateListDrawable {

    public DotState(float dp) {
        addState(new int[]{android.R.attr.state_checked}, new Dot(true, dp));
        addState(new int[]{}, new Dot(false, dp));
    }
}
