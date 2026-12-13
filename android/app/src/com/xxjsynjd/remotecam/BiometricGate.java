package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Build;
import android.os.CancellationSignal;

/**
 * 放行前的系统身份校验：锁屏密码 / 指纹 / 人脸。
 * API 29+ 走 BiometricPrompt（允许设备凭据回退），更低版本走锁屏确认界面。
 */
public final class BiometricGate {

    public static final int REQ = 0x5A11;

    public interface Cb {
        void onResult(boolean ok, boolean cancelled);
    }

    private static Cb pending;

    private BiometricGate() {}

    public static boolean available(Context c) {
        try {
            KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isDeviceSecure();
        } catch (Throwable t) {
            return false;
        }
    }

    public static void verify(final Activity a, final Cb cb) {
        if (!available(a)) {
            /* 没设锁屏就没法验证，不能把功能锁死，放行并记一条 */
            DiagLog.log("设备未设锁屏，跳过身份校验");
            cb.onResult(true, false);
            return;
        }
        pending = cb;
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.hardware.biometrics.BiometricPrompt.Builder b =
                        new android.hardware.biometrics.BiometricPrompt.Builder(a)
                                .setTitle(L.t("bioTitle"))
                                .setSubtitle(L.t("bioSub"))
                                .setDeviceCredentialAllowed(true)
                                .setNegativeButton(L.t("cancel"), a.getMainExecutor(),
                                        new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface d, int w) {
                                                finish(false, true);
                                            }
                                        });
                b.build().authenticate(new CancellationSignal(), a.getMainExecutor(),
                        new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(
                                    android.hardware.biometrics.BiometricPrompt.AuthenticationResult r) {
                                finish(true, false);
                            }

                            @Override
                            public void onAuthenticationFailed() {
                                /* 按错了还能再试，不结束 */
                            }

                            @Override
                            public void onAuthenticationError(int code, CharSequence msg) {
                                DiagLog.log("身份校验中止 code=" + code + " " + msg);
                                /* 5=ERROR_CANCELED,10=ERROR_USER_CANCELED,13=ERROR_NEGATIVE_BUTTON */
                                boolean cancelled = (code == 5 || code == 10 || code == 13);
                                finish(false, cancelled);
                            }
                        });
                return;
            } catch (Throwable t) {
                DiagLog.log("BiometricPrompt 不可用，回退锁屏校验：" + t);
            }
        }
        keyguard(a);
    }

    private static void keyguard(Activity a) {
        try {
            KeyguardManager km = (KeyguardManager) a.getSystemService(Context.KEYGUARD_SERVICE);
            Intent i = km.createConfirmDeviceCredentialIntent(L.t("bioTitle"), L.t("bioSub"));
            if (i != null) {
                a.startActivityForResult(i, REQ);
                return;
            }
        } catch (Throwable t) {
            DiagLog.log("锁屏校验打不开：" + t);
        }
        DiagLog.log("系统没有可用的身份校验入口，放行");
        finish(true, false);
    }

    /** 在 Activity.onActivityResult 里转发；返回 true 表示已由这里处理 */
    public static boolean onActivityResult(int req, int res) {
        if (req != REQ) return false;
        finish(res == Activity.RESULT_OK, res != Activity.RESULT_OK);
        return true;
    }

    private static void finish(boolean ok, boolean cancelled) {
        Cb c = pending;
        pending = null;
        if (c != null) c.onResult(ok, cancelled);
    }
}
