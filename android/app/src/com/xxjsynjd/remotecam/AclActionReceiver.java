package com.xxjsynjd.remotecam;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 通知上的三个按钮走这里 */
public class AclActionReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.xxjsynjd.remotecam.ACL_ACTION";

    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null) return;
        String k = i.getStringExtra(AuthActivity.EXTRA_KEY);
        int r = i.getIntExtra("result", AuthPrompt.RESULT_DENY);
        if (k == null) return;
        DiagLog.log("通知上选择了授权结果：" + r + " " + k);
        AuthPrompt.submit(k, r);
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(k.hashCode());
        } catch (Exception ignored) {
        }
    }
}
