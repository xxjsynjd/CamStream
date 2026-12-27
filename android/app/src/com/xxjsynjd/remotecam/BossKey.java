package com.xxjsynjd.remotecam;

import android.view.KeyEvent;

/**
 * 老板键组合键：OBS 那种 "Ctrl+Alt+X" 的写法，只用修饰键 + 主键判断，不看物理布局。
 */
public final class BossKey {

    /** 可选的热键（存的是 code，用 code 换文案） */
    public static final String[] CODES = {"ctrl+alt+b", "ctrl+alt+h", "ctrl+shift+b", "f9"};

    private BossKey() {
    }

    public static String label(String code) {
        if ("ctrl+alt+h".equals(code)) return "Ctrl + Alt + H";
        if ("ctrl+shift+b".equals(code)) return "Ctrl + Shift + B";
        if ("f9".equals(code)) return "F9";
        return "Ctrl + Alt + B";
    }

    /** 该组合键是否命中这次按键 */
    public static boolean matches(String code, KeyEvent e) {
        if (code == null) code = CODES[0];
        boolean ctrl = e.isCtrlPressed(), alt = e.isAltPressed(), shift = e.isShiftPressed();
        if ("f9".equals(code)) {
            return e.getKeyCode() == KeyEvent.KEYCODE_F9 && !ctrl && !alt && !shift;
        }
        int want;
        if ("ctrl+alt+h".equals(code)) want = KeyEvent.KEYCODE_H;
        else if ("ctrl+shift+b".equals(code)) want = KeyEvent.KEYCODE_B;
        else want = KeyEvent.KEYCODE_B;

        boolean needAlt = !"ctrl+shift+b".equals(code);
        boolean needShift = "ctrl+shift+b".equals(code);
        if (!ctrl || alt != needAlt || shift != needShift) return false;
        return e.getKeyCode() == want;
    }
}
