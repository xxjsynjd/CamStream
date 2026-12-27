package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.File;

/**
 * 装完就清：把「为了安装而下载」的那些包收掉，别在存储里越堆越多。
 *
 * 只认自己下过的东西，按文件名严格匹配，不碰用户自己放进来的文件：
 *   CameraStreamingService-*.apk（APP 更新包）
 *   termux-app_*.apk（Termux 安装包）
 *   camctl-aarch64.new（camctl 中转文件）
 */
public final class PkgClean {

    private PkgClean() {}

    private static boolean ours(String n) {
        if (n == null) return false;
        if (n.startsWith("CameraStreamingService")
                && (n.endsWith(".apk") || n.endsWith(".apk.part"))) return true;
        if (n.startsWith("termux-app_") && n.endsWith(".apk")) return true;
        if (n.equals("camctl-aarch64.new") || n.equals("camctl-aarch64.new.part")) return true;
        return false;
    }

    private static long[] wipe(File dir, boolean anyFile) {
        File[] fs = dir == null ? null : dir.listFiles();
        if (fs == null) return new long[]{0, 0};
        int n = 0;
        long b = 0;
        for (File f : fs) {
            if (f == null || !f.isFile()) continue;
            if (!anyFile && !ours(f.getName())) continue;
            long len = f.length();
            if (f.delete()) {
                n++;
                b += len;
            }
        }
        return new long[]{n, b};
    }

    /**
     * 扫一遍并删除。
     *
     * @return {删掉的文件数, 释放的字节数}
     */
    public static long[] sweep(Context c) {
        int n = 0;
        long b = 0;
        /* APP 自己的 apk 缓存目录里只放我们下载的安装包，可以整个清 */
        long[] a = wipe(ApkProvider.dir(c), true);
        n += (int) a[0];
        b += a[1];
        long[] s1 = wipe(new File("/sdcard/CamStream"), false);
        n += (int) s1[0];
        b += s1[1];
        long[] s2 = wipe(new File("/sdcard/Download"), false);
        n += (int) s2[0];
        b += s2[1];
        DiagLog.log("清理安装包：删 " + n + " 个，释放 " + b + " 字节");
        return new long[]{n, b};
    }

    /** 只清 Termux 安装包（装完之后紧接着调用） */
    public static void sweepTermux(Context c) {
        wipe(ApkProvider.dir(c), false);
    }
}
