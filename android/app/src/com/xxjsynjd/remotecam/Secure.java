package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.view.WindowManager;

/**
 * 禁止截屏模式：开关打开时给窗口加 FLAG_SECURE。
 * 系统层面生效——截图、录屏、投屏、最近任务缩略图都拿不到这块画面（呈现为黑/空白），
 * 推流出去的摄像头画面不受影响。
 * 每个界面 onCreate 里调一次，保证整个 APP 都护住，不只是主界面。
 */
public final class Secure {

    private Secure() {
    }

    public static void apply(Activity a) {
        if (a == null) return;
        try {
            if (new Config(a).hideFromCapture()) {
                a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            } else {
                a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }
        } catch (Throwable ignored) {
        }
    }
}
