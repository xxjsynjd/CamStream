package com.xxjsynjd.remotecam;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 借 Termux 的「外部执行」通道（com.termux.RUN_COMMAND Intent）列目录。
 * 前提：~/.termux/termux.properties 里 allow-external-apps = true。
 */
public final class TermuxFs {

    private static final String ACTION_RESULT = "com.xxjsynjd.remotecam.TERMUX_FS_RESULT";
    private static final String TERMUX_PKG = "com.termux";
    private static final String TERMUX_SVC = "com.termux.app.RunCommandService";
    private static final String RUN_ACTION = "com.termux.RUN_COMMAND";

    /** Termux 自己声明的 dangerous 权限，Manifest 里只声明不管用，还得运行时授予 */
    public static final String PERM_RUN = "com.termux.permission.RUN_COMMAND";

    /**
     * 没授权时不要往 Termux 发 Intent：发了必然被拒，只会让日志变成一句含糊的「不可用」。
     * 这个权限只能由前台 requestPermissions 授予（系统弹框），后台组件没法自己拿。
     */
    public static boolean permitted(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            return ctx.checkSelfPermission(PERM_RUN)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private TermuxFs() {}

    /**
     * 在 Termux 终端里打开 camctl 控制台（返回 null 表示已发出，否则为错误串）：
     * 走同一条 RUN_COMMAND 通道，BACKGROUND=false + 新建会话（不顶掉用户正在用的那个），
     * 命令只有 cd ~ 和 camctl config，效果等于自己在 Termux 里敲（进配置视图，<> / [] 提示符那套）；
     * 这条命令跑完会话就结束，尾部不再套 bash。
     * Termux 没装 / 没开 allow-external-apps 时返回 false，由调用方回退到复制命令。
     */
    public static String openConsole(Context ctx) {
        final String bin = "/data/data/com.termux/files/usr/bin";
        Intent it = new Intent(RUN_ACTION);
        it.setClassName(TERMUX_PKG, TERMUX_SVC);
        it.putExtra("com.termux.RUN_COMMAND_PATH", bin + "/bash");
        it.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{
                "-lc", "cd ~; " + bin + "/camctl config"});
        it.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
        it.putExtra("com.termux.RUN_COMMAND_BACKGROUND", false);
        /* 2 = 新建会话，避免把用户正在用的那个终端顶掉 */
        it.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "2");
        try {
            ctx.startService(it);
            DiagLog.log("Termux 控制台：startService 已发出");
            return null;
        } catch (Throwable t1) {
            DiagLog.log("Termux 控制台 startService 失败：" + t1);
            try {
                ctx.startForegroundService(it);
                DiagLog.log("Termux 控制台：startForegroundService 已发出");
                return null;
            } catch (Throwable t2) {
                DiagLog.log("Termux 控制台 startForegroundService 失败：" + t2);
                return String.valueOf(t2);
            }
        }
    }

    /** 执行 ls -1p <path>，返回 stdout；超时或 Termux 不可用返回 null */
    public static String list(Context ctx, final String path, long timeoutMs) {
        /* 没授权就别发包了：Termux 收下也会拒，白等一个超时 */
        if (!permitted(ctx)) return null;
        final BlockingQueue<Bundle> queue = new ArrayBlockingQueue<Bundle>(1);
        final BroadcastReceiver rx = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                Bundle b = i.getExtras();
                if (b != null) queue.offer(b);
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_RESULT);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(rx, filter);
            }
        } catch (Throwable t) {
            return null;
        }
        try {
            Intent result = new Intent(ACTION_RESULT).setPackage(ctx.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, result,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);

            Intent it = new Intent(RUN_ACTION);
            it.setClassName(TERMUX_PKG, TERMUX_SVC);
            it.putExtra("com.termux.RUN_COMMAND_PATH",
                    "/data/data/com.termux/files/usr/bin/ls");
            it.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-1p", path});
            it.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/usr");
            it.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
            it.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "1");
            it.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);

            try {
                ctx.startService(it);
            } catch (Throwable t1) {
                try {
                    ctx.startForegroundService(it);
                } catch (Throwable t2) {
                    return null;
                }
            }

            Bundle b = queue.poll(timeoutMs, TimeUnit.MILLISECONDS);
            if (b == null) return null;
            String out = b.getString("stdout");
            if (out == null || out.trim().isEmpty()) {
                String all = b.getString("result");
                if (all != null && !all.trim().isEmpty()) out = all;
            }
            int code = b.getInt("exitCode", Integer.MIN_VALUE);
            if (code != 0 && code != Integer.MIN_VALUE && (out == null || out.trim().isEmpty())) return null;
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            try { ctx.unregisterReceiver(rx); } catch (Throwable ignored) {}
        }
    }
}
