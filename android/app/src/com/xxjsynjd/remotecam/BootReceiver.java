package com.xxjsynjd.remotecam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启：系统登录完成后按设置把推流服务拉起来，不打开界面。
 *
 * 开关在「设置 → 启动」里（默认关）。系统层面还有一道：MIUI / 部分国ROM 要把本应用
 * 加进「自启动」白名单，否则 BOOT_COMPLETED 根本发不到这里。
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String QUICKBOOT = "android.intent.action.QUICKBOOT_POWERON";

    @Override public void onReceive(Context ctx, Intent it) {
        if (ctx == null || it == null) return;
        String a = it.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !QUICKBOOT.equals(a)) return;

        Config c = new Config(ctx);
        if (!c.bootStart()) return;
        if (CameraServerService.running) {
            DiagLog.log("开机自启：服务已经在跑，跳过");
            return;
        }
        if (!CameraServerService.hasCameraPermission(ctx)) {
            /* 没授权就不硬来：等用户打开 APP 自己授权，之后下次开机才生效 */
            DiagLog.log("开机自启：没有相机权限，跳过");
            return;
        }
        DiagLog.log("开机自启：按设置拉起推流服务");
        Intent s = new Intent(ctx, CameraServerService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(s);
            else ctx.startService(s);
        } catch (Throwable e) {
            DiagLog.log("开机自启启动失败：" + e);
        }
    }
}
