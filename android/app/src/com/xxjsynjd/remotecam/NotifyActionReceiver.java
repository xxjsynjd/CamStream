package com.xxjsynjd.remotecam;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 通知上的「确认 / 取消」：纯应用内广播，不需要任何提权。
 * 确认 → 把 MainActivity 拉到前台并告诉它「Termux 组件已就绪，继续下一步」。
 */
public class NotifyActionReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent in) {
        if (in == null || in.getAction() == null) return;
        String a = in.getAction();
        Notify.clear(ctx);
        if (Notify.ACTION_CANCEL.equals(a)) {
            DiagLog.log("用户在通知里点了取消：暂不继续");
            return;
        }
        if (Notify.ACTION_CONFIRM.equals(a)) {
            DiagLog.log("用户在通知里确认：Termux 组件已就绪，继续");
            try {
                Intent go = new Intent(ctx, MainActivity.class);
                go.putExtra(MainActivity.EXTRA_TERMUX_READY, true);
                go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                ctx.startActivity(go);
            } catch (Throwable t) {
                DiagLog.log("确认后拉不起主界面：" + t);
            }
        }
    }
}
