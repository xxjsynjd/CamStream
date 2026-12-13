package com.xxjsynjd.remotecam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 控制广播接收器：真正无界面的 Intent 通道。
 * camctl 用 am broadcast 打到这里，接收器只负责把服务拉起来 / 发停止指令，
 * 不解锁屏幕、不显示任何 Activity。
 */
public class CtlReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.xxjsynjd.remotecam.CTL";

    @Override
    public void onReceive(Context c, Intent i) {
        String cmd = i == null ? null : i.getStringExtra("cmd");
        DiagLog.log("控制广播 cmd=" + (cmd == null ? "start" : cmd));
        try {
            Intent si = new Intent(c, CameraServerService.class);
            if ("stop".equals(cmd)) {
                si.setAction("stop");
                c.startService(si);
            } else if (Build.VERSION.SDK_INT >= 26) {
                c.startForegroundService(si);
            } else {
                c.startService(si);
            }
        } catch (Exception e) {
            DiagLog.log("广播启动前台服务被拒：" + e);
            try {
                c.startService(new Intent(c, CameraServerService.class));
                DiagLog.log("降级 startService 已下发");
            } catch (Exception e2) {
                DiagLog.log("降级也失败：" + e2);
            }
        }
    }
}
