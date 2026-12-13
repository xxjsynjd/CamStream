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

    private TermuxFs() {}

    /** 执行 ls -1p <path>，返回 stdout；超时或 Termux 不可用返回 null */
    public static String list(Context ctx, final String path, long timeoutMs) {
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
                ctx.registerReceiver(rx, filter, Context.RECEIVER_NOT_EXPORTED);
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
            it.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0");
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
