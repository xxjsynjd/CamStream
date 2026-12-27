package com.xxjsynjd.remotecam;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Termux 环境安装/更新：全部命令都借 Termux 自己的 RUN_COMMAND 通道执行，
 * 二进制走 RUN_COMMAND_STDIN（base64）传进去，不依赖 /sdcard 共享存储授权。
 *
 * 注意：这条通道由 com.termux.permission.RUN_COMMAND 保护，且要求 Termux 侧
 * ~/.termux/termux.properties 里 allow-external-apps = true；两者缺一个就只能走 ADB 或手动改。
 */
public final class TermuxSetup {

    private static final String ACTION_RESULT = "com.xxjsynjd.remotecam.TERMUX_RUN_RESULT";
    /** Termux 定义的 dangerous 权限：声明 + 运行时授予才允许送命令 */
    public static final String PERM_RUN = "com.termux.permission.RUN_COMMAND";

    private static final String TERMUX_PKG = "com.termux";
    private static final String TERMUX_SVC = "com.termux.app.RunCommandService";
    private static final String RUN_ACTION = "com.termux.RUN_COMMAND";
    private static final String BIN = "/data/data/com.termux/files/usr/bin";

    /** 一次 RUN_COMMAND 的结果 */
    public static final class R {
        public boolean reached;      /* 通道本身通不通（参数/权限都满足） */
        public int exitCode = Integer.MIN_VALUE;
        public String stdout = "";
        public String stderr = "";
        public String note = "";
        public boolean ok() { return reached && exitCode == 0; }
        public String brief() {
            if (!reached) return note.isEmpty() ? "Termux 通道不可用" : note;
            String t = stdout.trim();
            if (t.isEmpty()) t = stderr.trim();
            if (t.length() > 300) t = t.substring(0, 300) + "…";
            return "exit=" + exitCode + (t.isEmpty() ? "" : "\n" + t);
        }
    }

    private TermuxSetup() {}

    /** 前端跑一条 bash 脚本（bg=true 后台执行，拿得到 stdout/exitCode） */
    public static R run(Context ctx, String script, String stdinB64, long timeoutMs) {
        R r = new R();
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
                /* Termux 是另一个 UID，NOT_EXPORTED 会把它发回来的回执直接丢掉
                   （命令照跑，APP 永远等不到结果）——这里必须是 EXPORTED */
                ctx.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(rx, filter);
            }
        } catch (Throwable t) {
            r.note = "注册回调失败：" + t;
            return r;
        }
        DiagLog.log("TermuxSetup 权限态：" + permState(ctx));
        /* 权限没给就别发 Intent 了：Android 10 及以下这种权限弹不出框，
           发出去只会拿到 SecurityException，被误读成「服务起不来」 */
        try {
            if (Build.VERSION.SDK_INT >= 23 && ctx.checkSelfPermission(PERM_RUN)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                r.note = "缺权限 Termux RUN_COMMAND：系统未授予该权限";
                DiagLog.log("TermuxSetup 跳过调用：" + r.note);
                return r;
            }
        } catch (Throwable ignored) {}
        try {
            PendingIntent pi = PendingIntent.getBroadcast(ctx,
                    2000 + (int) (System.currentTimeMillis() % 1000),
                    new Intent(ACTION_RESULT).setPackage(ctx.getPackageName()),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);

            /* 两段式：先按后台任务发（不切会话 = 1）。
               万一这台机器的 Termux 对后台任务不回执，退回「前台新会话」重发一次 ——
               后者正是「打开控制台」一直在用、所有设备都验证过能跑的那条路 */
            Bundle b = send(ctx, script, stdinB64, true, "1", pi, timeoutMs, queue, r);
            if (b == null && r.note.isEmpty()) {
                DiagLog.log("TermuxSetup 后台模式无回执，退回前台新会话重试");
                b = send(ctx, script, stdinB64, false, "2", pi, 15000L, queue, r);
            }
            if (b == null) {
                if (r.note.isEmpty()) {
                    r.note = "Termux 没把结果送回来：命令可能已经执行了，去 Termux 里看一眼；"
                           + "要是没执行，先手动打开一次 Termux 再点。";
                    DiagLog.log("TermuxSetup 超时：" + script.substring(0, Math.min(60, script.length())));
                }
                return r;
            }
            r.reached = true;
            /* Termux 0.118+ 把结果塞在 result 这个子 Bundle 里（ResultReturner），
               老版本才平铺在 extras 上。以前只读顶层，于是 exitCode 永远取默认值
               Integer.MIN_VALUE，明明跑成功了也报 Operation failed */
            Bundle inner = null;
            try { inner = b.getBundle("result"); } catch (Throwable ignored) {}
            if (inner != null) {
                DiagLog.log("TermuxSetup 回执在 result 子包，keys=" + inner.keySet());
                b = inner;
            } else {
                DiagLog.log("TermuxSetup 回执平铺，keys=" + b.keySet());
            }
            r.exitCode = b.getInt("exitCode", Integer.MIN_VALUE);
            r.stdout = safe(b.getString("stdout"));
            r.stderr = safe(b.getString("stderr"));
            DiagLog.log("TermuxSetup 完成 exit=" + r.exitCode + " out=" + r.stdout.trim());
            return r;
        } catch (Throwable t) {
            r.note = "调用异常：" + t;
            DiagLog.log("TermuxSetup 异常：" + t);
            return r;
        } finally {
            try { ctx.unregisterReceiver(rx); } catch (Throwable ignored) {}
        }
    }


    /**
     * 前台新会话执行 —— 和「打开控制台」完全同一组参数（BACKGROUND=false、SESSION_ACTION=2），
     * 不等回执。这条是所有设备上都验证过能跑的那条路；结果留在 Termux 终端里给人看。
     */
    public static R runVisible(Context ctx, String script, String stdinB64) {
        R r = new R();
        if (!installedPkg(ctx)) { r.note = "没装 Termux"; return r; }
        try {
            if (Build.VERSION.SDK_INT >= 23 && ctx.checkSelfPermission(PERM_RUN)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                r.note = "缺权限 Termux RUN_COMMAND：系统未授予该权限";
                DiagLog.log("Termux 前台会话跳过：" + r.note);
                return r;
            }
        } catch (Throwable ignored) {}
        Intent it = new Intent(RUN_ACTION);
        it.setClassName(TERMUX_PKG, TERMUX_SVC);
        it.putExtra("com.termux.RUN_COMMAND_PATH", BIN + "/bash");
        it.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", script});
        it.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
        it.putExtra("com.termux.RUN_COMMAND_BACKGROUND", false);
        it.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "2");
        if (stdinB64 != null && !stdinB64.isEmpty()) {
            it.putExtra("com.termux.RUN_COMMAND_STDIN", stdinB64);
        }
        try {
            ctx.startService(it);
        } catch (Throwable t1) {
            DiagLog.log("Termux 前台会话 startService 失败：" + t1);
            try {
                ctx.startForegroundService(it);
            } catch (Throwable t2) {
                DiagLog.log("Termux 前台会话 startForegroundService 失败：" + t2);
                r.note = "起不来 Termux 服务：" + t2;
                return r;
            }
        }
        DiagLog.log("Termux 前台会话已发（不等回执），脚本前 30 字＝"
                + script.substring(0, Math.min(30, script.length())));
        r.reached = true;
        r.exitCode = 0;   /* 结果不在这里判，脚本会在终端里打 CAMCTL_OK / ENV_DONE */
        return r;
    }

    static boolean installedPkg(Context c) {
        try { c.getPackageManager().getPackageInfo(TERMUX_PKG, 0); return true; }
        catch (Throwable t) { return false; }
    }

    /** 发一次 RUN_COMMAND；返回回执 Bundle，超时或服务拒绝返回 null（错误写进 r.note） */
    private static Bundle send(Context ctx, String script, String stdinB64,
                               boolean bg, String sessionAction, PendingIntent pi,
                               long timeoutMs, BlockingQueue<Bundle> queue, R r) {
        Intent it = new Intent(RUN_ACTION);
        it.setClassName(TERMUX_PKG, TERMUX_SVC);
        it.putExtra("com.termux.RUN_COMMAND_PATH", BIN + "/bash");
        it.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", script});
        it.putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home");
        it.putExtra("com.termux.RUN_COMMAND_BACKGROUND", bg);
        /* 后台任务必须用 1（不切换会话）。用 0（切到会话 0）时 Termux 没有可挂的会话，
           命令既不执行也不回执 —— 以前三个按钮（更新 camctl / 初始化环境 / 读目录）
           全卡在这一个值上，而「打开控制台」用的是 2 + 前台，所以只有它是好的 */
        it.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", sessionAction);
        if (stdinB64 != null && !stdinB64.isEmpty()) {
            it.putExtra("com.termux.RUN_COMMAND_STDIN", stdinB64);
        }
        it.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);
        try {
            ctx.startService(it);
        } catch (Throwable t1) {
            DiagLog.log("TermuxSetup startService 失败：" + t1);
            try {
                ctx.startForegroundService(it);
            } catch (Throwable t2) {
                DiagLog.log("TermuxSetup startForegroundService 失败：" + t2);
                if (t2 instanceof SecurityException
                        || String.valueOf(t2).contains("permission")) {
                    r.note = "缺权限 Termux RUN_COMMAND：" + t2;
                } else {
                    r.note = "起不来 Termux 服务：" + t2;
                }
                return null;
            }
        }
        DiagLog.log("TermuxSetup 已发：bg=" + bg + " session=" + sessionAction);
        try {
            return queue.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /* 通道失败的原因要分开报，别再一律甩「去开 allow-external-apps」——
       没装 Termux、权限被拒、服务起不来、开了但没回执，这四种处置完全不同 */
    public static final int DIAG_OK = 0;
    public static final int DIAG_NOT_INSTALLED = 1;
    public static final int DIAG_NO_PERM = 2;
    public static final int DIAG_NO_SERVICE = 3;
    public static final int DIAG_NO_REPLY = 4;

    /** 权限到底有没有生效：checkSelfPermission 说通过、系统 startService 还拒，
        Android 上只能靠 AppOps 层再看一眼（MIUI 之类会把 op 单独设成 ignore） */
    public static String permState(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            boolean g = ctx.checkSelfPermission(PERM_RUN)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
            sb.append("checkSelfPermission=").append(g ? "GRANTED" : "DENIED");
        } catch (Throwable t) {
            sb.append("checkSelfPermission=err(").append(t).append(")");
        }
        try {
            android.app.AppOpsManager am = (android.app.AppOpsManager)
                    ctx.getSystemService(Context.APP_OPS_SERVICE);
            int mode = am.unsafeCheckOpNoThrow(PERM_RUN,
                    android.os.Process.myUid(), ctx.getPackageName());
            sb.append(" appops=").append(mode == android.app.AppOpsManager.MODE_ALLOWED
                    ? "ALLOWED" : ("mode" + mode));
        } catch (Throwable t) {
            sb.append(" appops=err");
        }
        return sb.toString();
    }

    /**
     * 只做本地判断（装没装、权限有没有），不再发包探活。
     * 以前这里靠回执判断，回执在部分 ROM 上永远收不到，于是每次都被判成
     * 「通道坏了」，进而弹「请去开 allow-external-apps」——这才是那几条错误引导的来源。
     */
    public static int diagnose(Context ctx) {
        if (!installedPkg(ctx)) return DIAG_NOT_INSTALLED;
        try {
            if (Build.VERSION.SDK_INT >= 23
                    && ctx.checkSelfPermission(PERM_RUN)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return DIAG_NO_PERM;
            }
        } catch (Throwable ignored) {}
        return DIAG_OK;
    }

    /** 通道可用性只看本地条件（安装 + 权限），不发包、不等回执 */
    public static boolean channelOk(Context ctx) {
        return diagnose(ctx) == DIAG_OK;
    }

    /**
     * 把 APK 里带的 camctl 覆盖安装到 $PREFIX/bin/camctl。
     *
     * 两条投递路都留着，由脚本自己挑，APP 不再等回执（部分 ROM 上 Termux 的结果广播到不了，
     * 等回执只会把「已经跑完」误报成通道坏了）：
     *   ① 先把二进制落到 /sdcard/CamStream/camctl-aarch64.new，脚本优先从这儿 cp；
     *   ② 落不了盘（没给存储权限）就用 RUN_COMMAND_STDIN 走管道。
     */
    public static R updateCamctl(Context ctx, long timeoutMs) {
        String sock = "/sdcard/CamStream/camctl-aarch64.new";
        boolean staged = false;
        String b64 = null;
        try {
            byte[] bin = readAsset(ctx, "camctl-aarch64");
            try {
                java.io.File dir = new java.io.File("/sdcard/CamStream");
                if (!dir.exists()) dir.mkdirs();
                java.io.FileOutputStream fo = new java.io.FileOutputStream(sock + ".part");
                fo.write(bin);
                fo.close();
                java.io.File part = new java.io.File(sock + ".part");
                java.io.File dst = new java.io.File(sock);
                if (dst.exists()) dst.delete();
                staged = part.renameTo(dst);
            } catch (Throwable t) {
                DiagLog.log("camctl 落盘失败，改走 stdin：" + t);
            }
            /* 两条路同时备好：脚本先试 /sdcard 那份，读不到就吃管道里的这份 */
            b64 = Base64.encodeToString(bin, Base64.NO_WRAP);
        } catch (Throwable t) {
            R r = new R();
            r.note = "读不到随包 camctl：" + t;
            return r;
        }
        String script =
                "NEW=\"$PREFIX/bin/.camctl.new\"\n"
              + "mkdir -p \"$PREFIX/bin\"\n"
              + "sz=0\n"
              + "if [ -f '" + sock + "' ]; then cp -f '" + sock + "' \"$NEW\"; sz=$(wc -c < \"$NEW\"); fi\n"
              + "if [ \"$sz\" -lt 51200 ]; then base64 -d > \"$NEW\" 2>/dev/null; sz=$(wc -c < \"$NEW\"); fi\n"
              + "if [ \"$sz\" -lt 51200 ]; then rm -f \"$NEW\";"
              + " echo \"CAMCTL_FAIL size=$sz（既读不到 /sdcard 也没收到管道数据）\";"
              + " else chmod 755 \"$NEW\"; mv -f \"$NEW\" \"$PREFIX/bin/camctl\";"
              + " echo \"CAMCTL_OK size=$sz\"; \"$PREFIX/bin/camctl\" help 2>&1 | head -2; fi\n"
              + "rm -f '" + sock + "'\n"
              + "echo\necho '[CamStream] 上面就是结果：看到 CAMCTL_OK 即成功，可关闭这个会话'\n"
              + "exec \"$PREFIX/bin/bash\"\n";
        return runVisible(ctx, script, b64);
    }

    /** 初始化 Termux 环境：打开 allow-external-apps，刷新 camctl，检查 curl */
    public static R initEnv(Context ctx, long timeoutMs) {
        String script =
                "set -e\n"
              + "mkdir -p \"$HOME/.termux\"\n"
              + "touch \"$HOME/.termux/termux.properties\"\n"
              + "if grep -q '^allow-external-apps' \"$HOME/.termux/termux.properties\"; then\n"
              + "  sed -i 's/^allow-external-apps.*/allow-external-apps = true/' \"$HOME/.termux/termux.properties\"\n"
              + "else\n"
              + "  echo 'allow-external-apps = true' >> \"$HOME/.termux/termux.properties\"\n"
              + "fi\n"
              + "echo PROP_OK\n"
              + "command -v curl >/dev/null 2>&1 && echo CURL_OK || echo CURL_MISSING\n"
              + "command -v base64 >/dev/null 2>&1 && echo BASE64_OK || echo BASE64_MISSING\n"
              + "echo ENV_DONE\n"
              + "echo\necho '[CamStream] 环境初始化完成，可关闭这个会话'\n"
              + "exec \"$PREFIX/bin/bash\"\n";
        return runVisible(ctx, script, null);
    }

    static byte[] readAsset(Context ctx, String name) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    private static String safe(String s) { return s == null ? "" : s; }
}
