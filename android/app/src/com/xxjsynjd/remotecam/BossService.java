package com.xxjsynjd.remotecam;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Intent;
import android.hardware.input.InputManager;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 老板键的全局热键部分，等价于 OBS 的 Global Hotkey：
 * 靠无障碍服务的按键过滤（flagRequestFilterKeyEvents）在**任何界面**上截获组合键。
 * 只在外接了物理键盘时响应；内置音量键那种前台连按由 MainActivity 自己处理。
 * 命中后：停推流 + 回桌面，不发通知、不出声。
 */
public class BossService extends AccessibilityService {

    private static volatile boolean connected;

    public static boolean connected() {
        return connected;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        try {
            AccessibilityServiceInfo si = getServiceInfo();
            if (si != null) {
                si.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                setServiceInfo(si);
            }
        } catch (Throwable ignored) {
        }
        DiagLog.log("老板键：无障碍服务已连接");
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        try {
            Config c = new Config(this);
            if (!c.bossOn()) return false;
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (!hasExternalKeyboard()) return false;
            if (!BossKey.matches(c.bossHotkey(), event)) return false;
            panic();
            return true;
        } catch (Throwable e) {
            DiagLog.log("老板键异常：" + e);
            return false;
        }
    }

    /** 真·全局：所有应用界面都能收到，所以在这里就把它吞掉 */
    private void panic() {
        DiagLog.log("老板键（全局热键）：停止推流并回桌面");
        try {
            Intent it = new Intent(this, CameraServerService.class);
            it.setAction("stop");
            startService(it);
        } catch (Throwable e) {
            /* 后台启动受限时走已有控制广播通道 */
            try {
                Intent b = new Intent(this, CtlReceiver.class);
                b.setAction(CtlReceiver.ACTION);
                b.putExtra("cmd", "stop");
                sendBroadcast(b);
                DiagLog.log("老板键：startService 被拒，已改发控制广播");
            } catch (Throwable ignored) {
            }
        }
        try {
            performGlobalAction(GLOBAL_ACTION_HOME);
        } catch (Throwable ignored) {
        }
    }

    /** 有没有外接键盘：USB / 蓝牙键盘才算，内置输入法键盘不算 */
    boolean hasExternalKeyboard() {
        try {
            InputManager im = (InputManager) getSystemService(INPUT_SERVICE);
            if (im == null) return false;
            for (int id : im.getInputDeviceIds()) {
                InputDevice d = im.getInputDevice(id);
                if (d == null) continue;
                boolean kb = (d.getSources() & InputDevice.SOURCE_KEYBOARD) != 0;
                if (!kb) continue;
                if (d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_NONE) continue;
                if (Build.VERSION.SDK_INT >= 29) {
                    if (d.isExternal()) return true;
                } else if (id > 0) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        /* 只用来收键盘事件，不读界面内容 */
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        connected = false;
        DiagLog.log("老板键：无障碍服务已断开");
        return super.onUnbind(intent);
    }
}
