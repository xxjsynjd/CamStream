package com.xxjsynjd.remotecam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 操作过程都在通知面板里说清楚：改之前讲改什么、为什么改；改完讲下一步要下什么、这工具干什么用；
 * 最后给一个「确认 / 取消」按钮，让用户告诉 APP「Termux 那边组件到底装好没有」。
 * 这条确认链路只走应用内广播，不需要任何提权通道。
 */
public final class Notify {

    private static final String CHANNEL = "camstream_ops";
    private static final int ID_INFO = 0x5101;
    private static final int ID_ASK = 0x5102;
    private static final int ID_PROGRESS = 0x5103;

    public static final String ACTION_CONFIRM = "com.xxjsynjd.remotecam.NOTIFY_CONFIRM";
    public static final String ACTION_CANCEL = "com.xxjsynjd.remotecam.NOTIFY_CANCEL";

    private Notify() {}

    private static NotificationManager nm(Context c) {
        return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager m = nm(c);
        if (m == null || m.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL,
                L.t("notifyChannel"), NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription(L.t("notifyChannelDesc"));
        m.createNotificationChannel(ch);
    }

    private static Notification.Builder base(Context c, String title, String text, boolean ongoing) {
        ensureChannel(c);
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(c, CHANNEL)
                : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing);
        return b;
    }

    /** 过程告知（不需要用户操作） */
    public static void info(Context c, String title, String text) {
        try {
            NotificationManager m = nm(c);
            if (m == null) return;
            m.notify(ID_INFO, base(c, title, text, false).build());
        } catch (Throwable t) {
            DiagLog.log("通知发不出去：" + t);
        }
    }

    /** 带确认/取消的通知：点哪个都会回到 APP 里继续或中止 */
    public static void ask(Context c, String title, String text, String okLabel, String noLabel) {
        ask(c, title, text, okLabel, noLabel, null);
    }

    /**
     * 带确认/取消的通知，外加一条 Toast 把「终端里该敲什么、敲完去哪点下一步」讲到脸上：
     * 通知面板容易划走，Toast 就在眼前，用户不用翻回去猜。
     */
    public static void ask(Context c, String title, String text,
                           String okLabel, String noLabel, String cmd) {
        if (cmd != null && cmd.length() > 0) toastRun(c, cmd);
        try {
            NotificationManager m = nm(c);
            if (m == null) return;
            PendingIntent ok = PendingIntent.getBroadcast(c, 11,
                    new Intent(ACTION_CONFIRM).setPackage(c.getPackageName()),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            PendingIntent no = PendingIntent.getBroadcast(c, 12,
                    new Intent(ACTION_CANCEL).setPackage(c.getPackageName()),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            /* Icon / Notification.Action 都是 API 23 起才有，老机器上只发纯文本通知 */
            if (Build.VERSION.SDK_INT < 23) {
                m.notify(ID_ASK, base(c, title, text, false).build());
                return;
            }
            Notification.Builder b = base(c, title, text, true)
                    .addAction(new Notification.Action.Builder(
                            android.graphics.drawable.Icon.createWithResource(c, android.R.drawable.checkbox_on_background),
                            okLabel, ok).build())
                    .addAction(new Notification.Action.Builder(
                            android.graphics.drawable.Icon.createWithResource(c, android.R.drawable.ic_menu_close_clear_cancel),
                            noLabel, no).build());
            m.notify(ID_ASK, b.build());
        } catch (Throwable t) {
            DiagLog.log("确认通知发不出去：" + t);
        }
    }

    /**
     * 后台跑东西时的进度条：命令全在 Termux 里后台执行，用户不用盯着终端，
     * 抬头看通知面板就知道走到哪了。pct 传 -1 表示还在探路、给不出百分比。
     */
    public static void progress(Context c, String text, int pct) {
        try {
            NotificationManager m = nm(c);
            if (m == null) return;
            Notification.Builder b = base(c, L.t("ntProgTitle"), text, true);
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                    .setOnlyAlertOnce(true)
                    .setProgress(100, pct < 0 ? 0 : pct, pct < 0);
            m.notify(ID_PROGRESS, b.build());
        } catch (Throwable t) {
            DiagLog.log("进度通知发不出去：" + t);
        }
    }

    /** 收掉进度条（跑完了或断了都调，别让它一直挂在通知面板上转） */
    public static void progressEnd(Context c) {
        try {
            NotificationManager m = nm(c);
            if (m != null) m.cancel(ID_PROGRESS);
        } catch (Throwable ignored) {}
    }

    /** 「运行：xxx / 运行完成请在通知面板点击下一步。」—— 只在主线程能弹 Toast，回调线程一律转过去 */
    private static void toastRun(final Context c, final String cmd) {
        final Context app = c.getApplicationContext();
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override public void run() {
                    try {
                        android.widget.Toast.makeText(app,
                                String.format(L.t("ntToastRun"), cmd) + "\n" + L.t("ntToastNext"),
                                android.widget.Toast.LENGTH_LONG).show();
                    } catch (Throwable t) {
                        DiagLog.log("Toast 弹不出来：" + t);
                    }
                }
            });
        } catch (Throwable t) {
            DiagLog.log("Toast 弹不出来：" + t);
        }
    }

    public static void clear(Context c) {
        try {
            NotificationManager m = nm(c);
            if (m != null) { m.cancel(ID_INFO); m.cancel(ID_ASK); }
        } catch (Throwable ignored) {}
    }
}
