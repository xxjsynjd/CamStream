package com.xxjsynjd.remotecam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;

/**
 * 控制广播接收器：真正无界面的 Intent 通道。
 * camctl 用 am broadcast 打到这里，接收器只负责把服务拉起来 / 发停止指令，
 * 不解锁屏幕、不显示任何 Activity。
 *
 * 1.7.114：组件必须保持 exported（Termux 跨 UID 才发得过来），但同机任何 APP
 * 也能伪造一模一样的显式 Intent，所以进来先认调用方，只放行 Termux / adb shell / root。
 */
public class CtlReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.xxjsynjd.remotecam.CTL";

    /**
     * 调用方白名单。Termux 各发行渠道包名都是 com.termux，一处判定即可覆盖。
     * 0 = root，2000 = adb shell。
     */
    static boolean callerTrusted(Context c, int uid) {
        if (uid == 0 || uid == 2000) return true;
        try {
            String[] pk = c.getPackageManager().getPackagesForUid(uid);
            if (pk != null) {
                for (String p : pk) {
                    if ("com.termux".equals(p)) return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    public void onReceive(Context c, Intent i) {
        int uid = Binder.getCallingUid();
        if (!callerTrusted(c, uid)) {
            DiagLog.log("控制广播被拒：调用方 uid=" + uid + " 不在白名单");
            return;
        }

        String cmd = i == null ? null : i.getStringExtra("cmd");
        DiagLog.log("控制广播 cmd=" + (cmd == null ? "start" : cmd) + " 来自 uid=" + uid);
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
            DiagLog.log("广播启动前台服务被拒（Android 12+ 后台启动限制）：" + e);
            try {
                /* 系统只认「用户可见」的启动：直接把界面拉起来，让 Activity 走正常 FGS 启动 */
                Intent ui = new Intent(c, MainActivity.class);
                ui.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(ui);
                DiagLog.log("已改为拉起 APP 前台完成启动");
            } catch (Exception e3) {
                DiagLog.log("拉起 APP 也失败：" + e3);
            }
            try {
                c.startService(new Intent(c, CameraServerService.class));
                DiagLog.log("降级 startService 已下发");
            } catch (Exception e2) {
                DiagLog.log("降级也失败：" + e2);
            }
        }
    }
}
