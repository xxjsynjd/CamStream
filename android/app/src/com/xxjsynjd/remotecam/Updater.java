package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 更新来源：本项目的 GitHub Release。
 * 拉 latest release 的 tag 与 .apk 资产，比 versionName，新版本用 DownloadManager 拉到公共下载目录。
 */
public final class Updater {

    private static final String API =
            "https://api.github.com/repos/xxjsynjd/CamStream/releases/latest";
    private static final String REPO_URL = "https://github.com/xxjsynjd/CamStream";

    private Updater() {
    }

    public static String currentVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    public static void check(final Activity act) {
        final Handler ui = new Handler(Looper.getMainLooper());
        Toast.makeText(act, L.t("正在检查更新…", "Checking for updates…"), Toast.LENGTH_SHORT).show();

        new Thread(new Runnable() {
            public void run() {
                String tag = null, html = REPO_URL, apk = null, apkName = null, err = null, body = null;
                try {
                    Object[] r = viaApi();
                    if (r != null) {
                        tag = (String) r[0];
                        html = (String) r[1];
                        apk = (String) r[2];
                        apkName = (String) r[3];
                        body = (String) r[4];
                    } else {
                        Object[] w = viaWeb();
                        tag = (String) w[0];
                        apk = (String) w[1];
                        apkName = "CameraStreamingService.apk";
                        html = REPO_URL + "/releases/tag/" + tag;
                    }
                } catch (Exception e) {
                    try {
                        Object[] w = viaWeb();
                        tag = (String) w[0];
                        apk = (String) w[1];
                        apkName = "CameraStreamingService.apk";
                        html = REPO_URL + "/releases/tag/" + tag;
                    } catch (Exception e2) {
                        err = L.t("检查更新失败：" + msg(e2), "Update check failed: " + msg(e2));
                    }
                }
                if (tag == null || tag.length() == 0) {
                    if (err == null)
                        err = L.t("仓库里还没有发布版本（Release）",
                                "No release published in the repository yet");
                }

                final String ft = tag, fh = html, fa = apk, fn = apkName, fe = err, fb = body;
                ui.post(new Runnable() {
                    public void run() {
                        if (fe != null) {
                            Toast.makeText(act, fe, Toast.LENGTH_LONG).show();
                            return;
                        }
                        String cur = currentVersion(act);
                        if (cmp(cur, ft) >= 0) {
                            Toast.makeText(act, L.t("已是最新版本 v" + cur,
                                    "Already up to date: v" + cur), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        showNew(act, cur, ft, fh, fa, fn, fb);
                    }
                });
            }
        }).start();
    }

    /** GitHub API：拿 tag / 说明 / 资产。限流或失败返回 null，交给 viaWeb 兜底 */
    private static Object[] viaApi() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "CameraStreamingService");
        int code = c.getResponseCode();
        if (code != 200) return null;
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String ln;
        while ((ln = r.readLine()) != null) sb.append(ln);
        r.close();
        JSONObject o = new JSONObject(sb.toString());
        String tag = o.optString("tag_name", "");
        if (tag.length() == 0) return null;
        String html = o.optString("html_url", REPO_URL);
        String body = o.optString("body", "");
        String apk = null, apkName = null;
        JSONArray as = o.optJSONArray("assets");
        if (as != null) {
            for (int i = 0; i < as.length(); i++) {
                JSONObject a = as.getJSONObject(i);
                String n = a.optString("name", "");
                if (n.toLowerCase().endsWith(".apk")) {
                    apk = a.optString("browser_download_url", "");
                    apkName = n;
                    break;
                }
            }
        }
        return new Object[]{tag, html, apk, apkName, body};
    }

    /**
     * 不走 API 的兜底：跟 releases/latest 的 302 重定向拿到 tag，
     * 下载走固定资产名，不受 60 次/小时的未认证限流影响。
     */
    private static Object[] viaWeb() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(REPO_URL + "/releases/latest").openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "CameraStreamingService");
        c.getResponseCode();
        String u = c.getURL().toString();
        c.disconnect();
        String tag = "";
        int i = u.indexOf("/tag/");
        if (i > 0) tag = java.net.URLDecoder.decode(u.substring(i + 5), "UTF-8");
        if (tag.length() == 0) throw new Exception("no tag in " + u);
        return new Object[]{tag,
                REPO_URL + "/releases/latest/download/CameraStreamingService.apk"};
    }

    private static void showNew(final Activity act, String cur, String tag,
                                final String html, final String apk, final String apkName,
                                String notes) {
        StringBuilder m = new StringBuilder();
        m.append(L.t("当前版本：v" + cur, "Current: v" + cur)).append("\n");
        m.append(L.t("最新版本：v", "Latest: v")).append(tag).append("\n");
        if (notes != null && notes.length() > 0) {
            String t = notes.trim();
            if (t.length() > 400) t = t.substring(0, 400) + "…";
            m.append("\n").append(t).append("\n");
        }

        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle(L.t("发现新版本", "Update available"));
        b.setMessage(m.toString());
        if (apk != null && apkName != null) {
            b.setPositiveButton(L.t("下载安装", "Download"),
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            download(act, apk, apkName);
                        }
                    });
            b.setNeutralButton(L.t("打开发布页", "Release page"),
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(html)));
                            } catch (Exception ignored) {
                            }
                        }
                    });
        } else {
            b.setPositiveButton(L.t("打开发布页", "Release page"),
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(html)));
                            } catch (Exception ignored) {
                            }
                        }
                    });
        }
        b.setNegativeButton(L.t("以后再说", "Later"), null);
        b.show();
    }

    private static void download(Activity act, String url, String name) {
        try {
            DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setTitle(name);
            r.setDescription(L.t("新版本安装包", "New version package"));
            r.setMimeType("application/vnd.android.package-archive");
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            dm.enqueue(r);
            Toast.makeText(act, L.t("已开始下载，完成后在通知栏点安装",
                    "Downloading — tap the notification to install"), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(act, L.t("下载失败：" + msg(e), "Download failed: " + msg(e)),
                    Toast.LENGTH_LONG).show();
            try {
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {
            }
        }
    }

    private static String msg(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    /** 版本号比较：1.6.2 vs v1.7 → 后者大 */
    private static int cmp(String a, String b) {
        int[] x = num(a), y = num(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int p = i < x.length ? x[i] : 0;
            int q = i < y.length ? y[i] : 0;
            if (p != q) return p > q ? 1 : -1;
        }
        return 0;
    }

    private static int[] num(String s) {
        if (s == null) return new int[]{0};
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') d.append(c);
            else if (d.length() > 0) d.append('.');
        }
        String[] p = d.toString().split("\\.");
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            try {
                r[i] = Integer.parseInt(p[i]);
            } catch (Exception e) {
                r[i] = 0;
            }
        }
        return r;
    }
}
