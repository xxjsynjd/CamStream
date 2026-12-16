package com.xxjsynjd.remotecam;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * 后台保活用的 1px 透明悬浮层。
 *
 * 相机在后台时会被系统按「不可见」降级：实测退出 APP 后采集掉到 1 fps 甚至 0，
 * 前台立刻回到 22 fps。加一层不可触摸、不可聚焦的极透明覆盖窗口，
 * 让进程在 AMS 眼里仍算可见，相机管线就不会被降速。
 *
 * 只占 1x1 像素、alpha 0.01，肉眼不可见，也不吃触摸事件。
 */
public final class OverlayKeepAlive {

    private WindowManager wm;
    private View view;
    private boolean added;

    public synchronized void start(Context c) {
        if (added) return;

        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(c)) {
            DiagLog.log("悬浮窗保活：没有「显示在其他应用上层」权限，跳过（后台帧率可能被压）");
            return;
        }

        try {
            wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            view = new View(c);

            int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT);

            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = 0;
            lp.y = 0;
            lp.alpha = 0.01f;

            wm.addView(view, lp);
            added = true;
            DiagLog.log("悬浮窗保活：已添加 1px 透明层（进程保持可见，后台不再降帧）");
        } catch (Throwable t) {
            DiagLog.log("悬浮窗保活添加失败：" + t);
        }
    }

    public synchronized void stop() {
        if (!added || wm == null || view == null) {
            added = false;
            return;
        }
        try {
            wm.removeView(view);
        } catch (Throwable ignored) {
        }
        added = false;
        wm = null;
        view = null;
        DiagLog.log("悬浮窗保活：已移除");
    }
}
