package com.xxjsynjd.remotecam;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 清理「已经装过的安装包」。
 *
 * 只动这一件事：某个 .apk 解析出来的包名，本机已经装着、且它的 versionCode 不大于已装版本，
 * 那这个文件就是装完就没用的残留。旧版本自己、随包下发的 Termux 安装包都归这一类。
 * 解析不出包名的、比已装版本新的、不是 APK 的，一律不碰。
 */
public final class ApkCleanup {

    private ApkCleanup() {}

    public static final class Item {
        public File file;
        public String pkg = "";
        public String verName = "";
        public long size;
    }

    /** 会扫的目录：自己下载过的、系统下载目录、APP 的缓存 APK 目录 */
    private static String[] dirs(Context c) {
        ArrayList<String> l = new ArrayList<String>();
        l.add("/sdcard/Download");
        l.add("/sdcard/Downloads");
        l.add("/sdcard/CamStream");
        try {
            File ext = c.getExternalFilesDir(null);
            if (ext != null) l.add(ext.getAbsolutePath());
        } catch (Throwable ignored) {}
        try {
            l.add(ApkProvider.dir(c).getAbsolutePath());
        } catch (Throwable ignored) {}
        return l.toArray(new String[0]);
    }

    /** 扫一遍，返回可以删的那些（不删任何东西） */
    public static List<Item> scan(Context c) {
        ArrayList<Item> out = new ArrayList<Item>();
        PackageManager pm = c.getPackageManager();
        for (String d : dirs(c)) {
            collect(pm, new File(d), 0, out);
        }
        return out;
    }

    private static void collect(PackageManager pm, File dir, int depth, List<Item> out) {
        if (depth > 2) return;
        File[] list;
        try { list = dir.listFiles(); } catch (Throwable t) { return; }
        if (list == null) return;
        for (File f : list) {
            if (f == null) continue;
            if (f.isDirectory()) { collect(pm, f, depth + 1, out); continue; }
            String n = f.getName().toLowerCase(java.util.Locale.US);
            if (!n.endsWith(".apk")) continue;
            long len = f.length();
            if (len <= 0) continue;
            String pkg = "";
            long code = -1;
            String vn = "";
            try {
                android.content.pm.PackageInfo pi =
                        pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
                if (pi != null) {
                    pkg = pi.packageName == null ? "" : pi.packageName;
                    code = pi.versionCode;
                    vn = pi.versionName == null ? "" : pi.versionName;
                }
            } catch (Throwable ignored) {}
            if (pkg.isEmpty()) continue;
            long installed = -1;
            try {
                PackageInfo ip = pm.getPackageInfo(pkg, 0);
                installed = ip.versionCode;
            } catch (Throwable ignored) {
                installed = -1;
            }
            if (installed < 0) continue;      /* 没装这个包：留着，人家还要用 */
            if (code > installed) continue;   /* 比装着的还新：留着，可能是待升级的包 */
            Item it = new Item();
            it.file = f;
            it.pkg = pkg;
            it.verName = vn;
            it.size = len;
            out.add(it);
        }
    }

    /** 进度回调：删每一条就报一次（在调用线程回调，UI 自己转主线程） */
    public interface Prog {
        void on(int done, int total);
    }

    /** 删掉 scan() 给出的那些，返回 {删掉的个数, 释放字节, 没删掉的个数} */
    public static long[] delete(List<Item> items) {
        return delete(items, null);
    }

    /** 同上，顺便按条回报进度。调用方负责放到子线程跑，别在主线程做文件 IO */
    public static long[] delete(List<Item> items, Prog p) {
        long n = 0, bytes = 0, fail = 0;
        int total = items == null ? 0 : items.size();
        for (int i = 0; i < total; i++) {
            Item it = items.get(i);
            try {
                long len = it.file.length();
                if (it.file.delete()) { n++; bytes += len; }
                else fail++;
            } catch (Throwable t) {
                fail++;
            }
            if (p != null) {
                try { p.on(i + 1, total); } catch (Throwable ignored) {}
            }
        }
        return new long[]{n, bytes, fail};
    }
}
