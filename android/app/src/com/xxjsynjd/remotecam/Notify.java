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

    public static void clear(Context c) {
        try {
            NotificationManager m = nm(c);
            if (m != null) { m.cancel(ID_INFO); m.cancel(ID_ASK); }
        } catch (Throwable ignored) {}
    }
}
