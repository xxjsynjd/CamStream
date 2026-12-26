package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Termux 自动安装：按 ABI 下载官方 APK → 走 ApkProvider 拉起系统安装器 →
 * 监听 PACKAGE_ADDED，装完立刻回调继续初始化，中间不用用户跑浏览器 / 敲 adb。
 *
 * 唯一无法绕开的一步是系统安装界面本身（Android 没有任何免交互安装路径，除非有 root 或 pm install）。
 */
public final class TermuxInstall {

    public interface Cb { void done(boolean installed, String msg); }

    private static final String VER = "v0.118.3";
    private static final String BASE =
            "https://github.com/termux/termux-app/releases/download/" + VER + "/";
    private static boolean watching = false;

    private TermuxInstall() {}

    private static String assetName() {
        String abi = Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0
                ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
        if (abi.contains("arm64")) return "termux-app_" + VER + "+github-debug_arm64-v8a.apk";
        if (abi.contains("armeabi")) return "termux-app_" + VER + "+github-debug_armeabi-v7a.apk";
        if (abi.contains("x86_64")) return "termux-app_" + VER + "+github-debug_x86_64.apk";
        if (abi.contains("x86")) return "termux-app_" + VER + "+github-debug_x86.apk";
        return "termux-app_" + VER + "+github-debug_universal.apk";
    }

    public static boolean installed(Context c) {
        try { c.getPackageManager().getPackageInfo("com.termux", 0); return true; }
        catch (Throwable t) { return false; }
    }

    /** 全自动：没装就下好并拉安装器，装完回调；已装直接回调 true */
    public static void ensure(final Activity act, final Cb cb) {
        if (installed(act)) { cb.done(true, "already"); return; }

        /* 允许安装未知来源应用（Android 8+），没开就先把用户送到开关页 */
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(act, L.t("termuxAllowInstall"), Toast.LENGTH_LONG).show();
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Throwable ignored) {}
            cb.done(false, "need-install-permission");
            return;
        }

        final String name = assetName();
        final File out = new File(ApkProvider.dir(act), name);
        final Handler ui = new Handler(Looper.getMainLooper());

        new Thread(new Runnable() {
            @Override public void run() {
                String err = null;
                try {
                    if (!out.exists() || out.length() < 1024 * 1024) download(BASE + name, out, ui, act);
                } catch (Throwable t) {
                    err = String.valueOf(t);
                    DiagLog.log("Termux 下载失败：" + t);
                }
                final String fe = err;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (fe != null) {
                            Toast.makeText(act, L.t("termuxDownloadFail") + "\n" + fe, Toast.LENGTH_LONG).show();
                            cb.done(false, "download");
                            return;
                        }
                        watchInstall(act, cb);
                        launchInstaller(act, name);
                    }
                });
            }
        }, "termux-dl").start();
    }

    private static void download(String url, File out, Handler ui, final Activity act) throws Exception {
        if (Rules.evaluate(Rules.OUT, "github.com", 443, "") == Rules.DENY) {
            throw new Exception(L.t("rulesOutBlocked"));
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "CameraStreamingService");
        int code = c.getResponseCode();
        if (code != 200) throw new Exception("HTTP " + code);
        long total = c.getContentLength();
        InputStream in = c.getInputStream();
        File tmp = new File(out.getAbsolutePath() + ".part");
        FileOutputStream fo = new FileOutputStream(tmp);
        byte[] buf = new byte[65536];
        long got = 0;
        int n, last = -1;
        while ((n = in.read(buf)) > 0) {
            fo.write(buf, 0, n);
            got += n;
            int pct = total > 0 ? (int) (got * 100 / total) : -1;
            if (pct >= 0 && pct / 10 != last / 10) {
                last = pct;
                final int p = pct;
                ui.post(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(act, L.t("termuxDownloading") + " " + p + "%", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }
        fo.close();
        in.close();
        if (!tmp.renameTo(out)) { tmp.delete(); throw new Exception("rename failed"); }
        DiagLog.log("Termux APK 下载完成：" + out.getAbsolutePath() + " " + out.length() + "B");
    }

    private static void launchInstaller(Activity act, String name) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(ApkProvider.uriFor(name), "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            Toast.makeText(act, L.t("termuxInstallPrompt"), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            DiagLog.log("拉起安装器失败：" + t);
            Toast.makeText(act, L.t("termuxDownloadFail") + "\n" + t, Toast.LENGTH_LONG).show();
        }
    }

    /** 装完立刻继续：监听 com.termux 的 PACKAGE_ADDED */
    private static void watchInstall(final Activity act, final Cb cb) {
        if (watching) return;
        watching = true;
        final Handler ui = new Handler(Looper.getMainLooper());
        final BroadcastReceiver rx = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (!Intent.ACTION_PACKAGE_ADDED.equals(i.getAction())) return;
                Uri d = i.getData();
                if (d == null || !"com.termux".equals(d.getSchemeSpecificPart())) return;
                try { act.unregisterReceiver(this); } catch (Throwable ignored) {}
                watching = false;
                DiagLog.log("Termux 装好了，继续初始化");
                cb.done(true, "installed");
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        f.addDataScheme("package");
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                act.registerReceiver(rx, f, Context.RECEIVER_EXPORTED);
            } else {
                act.registerReceiver(rx, f);
            }
        } catch (Throwable t) {
            watching = false;
            DiagLog.log("注册安装监听失败：" + t);
        }
        /* 兜底：5 分钟内没等到广播就自己起一遍（用户可能取消过安装） */
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (!watching) return;
                if (installed(act)) {
                    try { act.unregisterReceiver(rx); } catch (Throwable ignored) {}
                    watching = false;
                    cb.done(true, "polled");
                }
            }
        }, 150000);
    }
}
