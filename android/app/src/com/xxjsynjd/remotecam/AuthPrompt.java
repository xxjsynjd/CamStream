package com.xxjsynjd.remotecam;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 访问授权中枢：
 * 新客户端第一次来取流时，弹「允许使用摄像头吗」，等用户选，超时自动拒绝。
 */
public final class AuthPrompt {

    public static final int RESULT_ALLOW = 1;   // 允许（永久）
    public static final int RESULT_ONCE = 2;    // 仅本次使用
    public static final int RESULT_DENY = 3;    // 取消并拉黑

    private static final int WAIT_SECONDS = 25;
    private static final String CH = "acl_silent";

    static final class Pending {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile int result = 0;
    }

    private static final HashMap<String, Pending> WAIT = new HashMap<String, Pending>();

    private AuthPrompt() {
    }

    /** 返回 Acl.ALLOW 或 Acl.DENY */
    public static int decide(Context ctx, String ip, String ua) {
        return decide(ctx, ip, ua, null);
    }

    /** 带用户态身份（每个 APP 一个 ID）的授权：同一 IP 上不同 APP 各走各的条目 */
    public static int decide(Context ctx, String ip, String ua, String app) {
        Acl.init(ctx);
        int st = Acl.lookup(ip, ua, app);
        if (st == Acl.ALLOW || st == Acl.ONCE) return Acl.ALLOW;
        if (st == Acl.DENY) return Acl.DENY;

        String k = Acl.key(ip, ua, app);
        Pending p;
        boolean needAsk = false;
        synchronized (WAIT) {
            p = WAIT.get(k);
            if (p == null) {
                p = new Pending();
                WAIT.put(k, p);
                needAsk = true;
            }
        }
        if (needAsk) {
            DiagLog.log("新客户端请求取流：" + k + "，等用户确认");
            ask(ctx, k, ip, ua, app);
        }

        try {
            p.latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }

        synchronized (WAIT) {
            if (WAIT.get(k) == p) WAIT.remove(k);
        }

        int r = p.result;
        if (r == RESULT_ALLOW) {
            Acl.setByKey(k, Acl.ALLOW);
            DiagLog.log("已允许（永久）：" + k);
            return Acl.ALLOW;
        }
        if (r == RESULT_ONCE) {
            Acl.setByKey(k, Acl.ONCE);
            DiagLog.log("已允许（仅本次）：" + k);
            return Acl.ALLOW;
        }
        if (r == RESULT_DENY) {
            Acl.setByKey(k, Acl.DENY);
            DiagLog.log("已拉黑：" + k);
            return Acl.DENY;
        }
        DiagLog.log("授权超时未处理，本次拒绝：" + k);
        return Acl.DENY;
    }

    static void submit(String k, int r) {
        Pending p;
        synchronized (WAIT) {
            p = WAIT.get(k);
        }
        if (p != null) {
            p.result = r;
            p.latch.countDown();
        } else {
            // 没人等（比如用户点晚了），直接按 key 落盘
            Acl.setByKey(k, r == RESULT_DENY ? Acl.DENY
                    : (r == RESULT_ONCE ? Acl.ONCE : Acl.ALLOW));
        }
    }

    private static void ask(Context ctx, String k, String ip, String ua, String app) {
        boolean shown = false;
        try {
            Intent i = new Intent(ctx, AuthActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            i.putExtra(AuthActivity.EXTRA_KEY, k);
            i.putExtra(AuthActivity.EXTRA_IP, ip);
            i.putExtra(AuthActivity.EXTRA_UA, Acl.tag(ua));
            i.putExtra(AuthActivity.EXTRA_APP, AppId.tag(app));
            ctx.startActivity(i);
            shown = true;
        } catch (Exception e) {
            DiagLog.log("弹窗被系统拦了，改发通知：" + e);
        }
        notifyAsk(ctx, k, ip, ua, app, shown);
    }

    private static void notifyAsk(Context ctx, String k, String ip, String ua, String app, boolean silentTitle) {
        try {
            int lvl = ctx.getSharedPreferences("acl", Context.MODE_PRIVATE).getInt("notify_level", 1);
            if (lvl <= 0) {
                DiagLog.log("提醒时机设为不通知，跳过通知栏");
                return;
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                // 四个渠道对应滑块四档，importance 在渠道创建时确定
                String id = "acl_l" + lvl;
                int imp = lvl >= 3 ? NotificationManager.IMPORTANCE_HIGH
                        : (lvl == 2 ? NotificationManager.IMPORTANCE_DEFAULT
                        : NotificationManager.IMPORTANCE_LOW);
                NotificationChannel ch = new NotificationChannel(id, "Access", imp);
                if (lvl <= 1) {
                    ch.setSound(null, null);
                    ch.enableVibration(false);
                }
                ch.setShowBadge(true);
                nm.createNotificationChannel(ch);
                try { nm.deleteNotificationChannel("acl"); } catch (Exception ignored) {}
            }
            String title = L.t("aclTitle");
            String text = L.t("aclDevice") + " " + ip + "  ·  " + Acl.tag(ua)
                    + (AppId.anonymous(app) ? "" : "  ·  " + AppId.tag(app));

            PendingIntent pa = action(ctx, k, RESULT_ALLOW, 0);
            PendingIntent po = action(ctx, k, RESULT_ONCE, 1);
            PendingIntent pd = action(ctx, k, RESULT_DENY, 2);

            final String CHID = "acl_l" + Math.max(1, lvl);
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(ctx, CHID) : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setPriority(Notification.PRIORITY_LOW)
                    .setDefaults(0)
                    .setOnlyAlertOnce(true)
                    .setAutoCancel(true)
                    .addAction(new Notification.Action.Builder(null, L.t("aclAllow"), pa).build())
                    .addAction(new Notification.Action.Builder(null, L.t("aclOnce"), po).build())
                    .addAction(new Notification.Action.Builder(null, L.t("aclDeny"), pd).build());
            nm.notify(k.hashCode(), b.build());
        } catch (Exception e) {
            DiagLog.log("发授权通知失败：" + e);
        }
    }

    private static PendingIntent action(Context ctx, String k, int r, int code) {
        Intent i = new Intent(ctx, AclActionReceiver.class);
        i.setAction(AclActionReceiver.ACTION);
        i.putExtra(AuthActivity.EXTRA_KEY, k);
        i.putExtra("result", r);
        return PendingIntent.getBroadcast(ctx, k.hashCode() * 4 + code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
