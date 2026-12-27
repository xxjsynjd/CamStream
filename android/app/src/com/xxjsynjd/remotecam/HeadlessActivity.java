package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;

/**
 * 无显示窗口的启动器。
 * Termux 的 am 不能跨 UID 直接 startService（exported 也不行，实测报 Not found），
 * 但可以 am start 一个 Activity。这里用 NoDisplay 主题，只负责把服务拉起来 /
 * 发出停止指令，然后立即 finish，全程不显示任何界面。
 *
 * 1.7.114：本组件同样必须 exported，进来先认启动方。判定说明——
 * 普通 APP 用 startActivity 启动一定带自己的 uid，不会不可确定；
 * 只有 am / shell 这条路径才会出现 uid=-1，因此「不可确定」按 am 路径放行。
 */
public class HeadlessActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Secure.apply(this);

        int uid = getLaunchedFromUid();
        boolean ok;
        if (uid == -1) {
            String lp = getLaunchedFromPackage();
            ok = (lp == null || "com.termux".equals(lp));
            DiagLog.log("无头启动：uid 不可确定（launchedFromPackage=" + lp
                    + "），按 am/shell 路径放行");
        } else {
            ok = CtlReceiver.callerTrusted(this, uid);
        }
        if (!ok) {
            DiagLog.log("无头启动被拒：启动方 uid=" + uid + " 不在白名单");
            finish();
            return;
        }

        String cmd = null;
        Intent me = getIntent();
        if (me != null) cmd = me.getStringExtra("cmd");
        try {
            Intent si = new Intent(this, CameraServerService.class);
            if ("stop".equals(cmd)) {
                si.setAction("stop");
                startService(si);          // 前台 Activity 里发 stop，不受后台限制
            } else if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(si);
            } else {
                startService(si);
            }
            DiagLog.log("无头启动器 cmd=" + (cmd == null ? "start" : cmd));
        } catch (Exception e) {
            DiagLog.log("无头启动失败：" + e);
        }
        finish();
    }
}
