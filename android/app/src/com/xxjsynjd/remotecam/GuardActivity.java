package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

/**
 * 系统原生锁屏验证对话框。
 *
 * 用 KeyguardManager.createConfirmDeviceCredentialIntent 拉起系统自己的"验证身份"界面
 * （PIN / 图案 / 密码 / 生物识别都由系统绘制，APP 不接触凭据），通过后发一次性令牌。
 */
public class GuardActivity extends Activity {

    public static final String ACTION = "com.xxjsynjd.remotecam.GUARD";
    private static final int REQ_CREDENTIAL = 1001;
    private static final String TAG_TITLE = "重置配置口令";
    private static final String TAG_DESC = "请用系统锁屏验证身份，通过后即可重置 CamStream 口令";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Secure.apply(this);
        GuardState.markShown();
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                GuardState.deny("unsupported_sdk");
                finish();
                return;
            }
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null) {
                GuardState.deny("no_keyguard");
                finish();
                return;
            }
            if (!km.isDeviceSecure()) {
                GuardState.deny("no_device_credential");
                finish();
                return;
            }
            Intent it = km.createConfirmDeviceCredentialIntent(TAG_TITLE, TAG_DESC);
            if (it == null) {
                GuardState.deny("unsupported");
                finish();
                return;
            }
            startActivityForResult(it, REQ_CREDENTIAL);
        } catch (Exception e) {
            GuardState.deny("launch_failed:" + e.getClass().getSimpleName());
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CREDENTIAL) {
            if (resultCode == RESULT_OK) GuardState.approve();
            else GuardState.deny("user_cancelled");
        }
        finish();
    }
}
