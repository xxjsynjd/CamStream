package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 离线源码包导出。
 *
 * 包里装的是一个 git bundle：整个版本库（提交历史 + 全部 tag + 所有源码对象）压成单文件。
 * 对方拿到后 `git clone 该文件` 就是一个完整仓库——不用联网、不用再找下载源，等于把这个
 * 项目的 GitHub 塞进安装包。构建时由 android/build.sh 生成（剔除 dist/、tools/ 等二进制，
 * 否则历史有 800 MB 级），导出时原样流式写出，中间不做任何转换。
 */
public final class SourceExport {

    /** assets 里的三个文件，构建时由 build.sh 写入 */
    public static final String A_BUNDLE = "camstream-history.bundle";
    public static final String A_MAP = "camstream-sha-map.txt";
    public static final String A_INFO = "camstream-build-info.txt";

    private SourceExport() { }

    /** 这个安装包有没有带源码包（本地构建没跑生成步骤时为 false） */
    public static boolean has(Context c) {
        InputStream in = null;
        try {
            in = c.getAssets().open(A_BUNDLE);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            close(in);
        }
    }

    /** bundle 的字节数；读不到返回 0 */
    public static long bundleSize(Context c) {
        InputStream in = null;
        try {
            in = c.getAssets().open(A_BUNDLE);
            return copy(in, null);
        } catch (Throwable t) {
            return 0;
        } finally {
            close(in);
        }
    }

    /** bundle 的字节数：优先读构建信息里记的值，别在界面上现读 6 MB 文件 */
    public static long bundleBytes(Context c) {
        String s = infoField(c, "bundle_bytes");
        if (s.length() > 0) {
            try { return Long.parseLong(s); } catch (Throwable ignored) { }
        }
        return bundleSize(c);
    }

    /** 构建信息原文（key=value 行），给设置页显示用 */
    public static String infoText(Context c) {
        InputStream in = null;
        try {
            in = c.getAssets().open(A_INFO);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8").trim();
        } catch (Throwable t) {
            return "";
        } finally {
            close(in);
        }
    }

    /** 从构建信息里取一个字段，取不到返回空串 */
    public static String infoField(Context c, String key) {
        String text = infoText(c);
        if (text.length() == 0) return "";
        String want = key + "=";
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.startsWith(want)) return line.substring(want.length()).trim();
        }
        return "";
    }

    /** 起 SAF 保存对话框：导出成一个 zip（bundle + 对照表 + 构建信息 + 还原说明） */
    public static void start(Activity a, int req) {
        String ver = "1.0";
        try {
            android.content.pm.PackageInfo pi =
                    a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            if (pi.versionName != null) ver = pi.versionName;
        } catch (Throwable ignored) { }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_TITLE, "CamStream-source-" + Ver.safe(ver) + ".zip");
        a.startActivityForResult(i, req);
    }

    /** 写 zip，返回写出的总字节数 */
    public static long write(Context c, Uri uri) throws Exception {
        OutputStream raw = c.getContentResolver().openOutputStream(uri);
        if (raw == null) throw new java.io.IOException("无法写入所选位置");
        CountingOutputStream cnt = new CountingOutputStream(
                new BufferedOutputStream(raw, 1 << 16));
        ZipOutputStream z = new ZipOutputStream(cnt);
        z.setLevel(1);                    /* bundle 本身已是压缩包，这里只求快 */

        putText(z, "README.txt", readme(c));
        putAsset(z, c, A_MAP, "SHA-MAP.txt");
        putAsset(z, c, A_INFO, "BUILD_INFO.txt");
        putAsset(z, c, A_BUNDLE, A_BUNDLE);

        z.finish();
        z.flush();
        cnt.flush();
        z.close();
        return cnt.count;
    }

    /** 还原说明：三行命令，照抄就能跑 */
    private static String readme(Context c) {
        String head = infoField(c, "head");
        String tags = infoField(c, "tags");
        if (tags.length() == 0) tags = "?";
        StringBuilder s = new StringBuilder();
        s.append("CamStream 离线源码包\n");
        s.append("====================\n\n");
        s.append("内含 ").append(A_BUNDLE).append("：整个版本库（提交历史 + 全部 tag + 源码对象）\n");
        s.append("最新提交：").append(head.length() == 0 ? "(未知)" : head)
                .append("    tag 数：").append(tags).append("\n\n");
        s.append("还原成仓库（不需要联网）：\n\n");
        String tag = infoField(c, "tag");
        if (tag.length() == 0 || tag.equals("-")) tag = "v1.0";
        s.append("    git clone ").append(A_BUNDLE).append(" camstream\n");
        s.append("    cd camstream        # 默认检出 main，就是本安装包对应的源码\n\n");
        s.append("回到某个历史版本：\n\n");
        s.append("    git checkout ").append(tag)
                .append("        # 最近的 tag，换成别的 tag 也行\n\n");
        s.append("看看历史：\n\n");
        s.append("    git log --oneline | head\n");
        s.append("    git tag | wc -l\n\n");
        s.append("说明：打包时为控制体积，剔除了历史里的安装包产物（dist/）、ffmpeg 二进制（tools/）\n");
        s.append("和鸿蒙签名材料（harmonyos/sign/*.p12）。因为重写了历史，本包内的 commit 号与线上\n");
        s.append("GitHub/Gitee 仓库不同号——SHA-MAP.txt 是逐条对照表（左边是本包，右边是线上）。\n\n");
        s.append("CamStream — 沈诗淳（xxjsynjd）\n");
        return s.toString();
    }

    private static void putText(ZipOutputStream z, String name, String text) throws Exception {
        z.putNextEntry(new ZipEntry(name));
        z.write(text.getBytes("UTF-8"));
        z.closeEntry();
    }

    private static void putAsset(ZipOutputStream z, Context c, String asset,
                                String entryName) throws Exception {
        InputStream in = c.getAssets().open(asset);
        try {
            z.putNextEntry(new ZipEntry(entryName));
            copy(in, z);
            z.closeEntry();
        } finally {
            close(in);
        }
    }

    private static long copy(InputStream in, OutputStream out) throws Exception {
        byte[] b = new byte[1 << 16];
        long n = 0;
        int r;
        while ((r = in.read(b)) > 0) {
            if (out != null) out.write(b, 0, r);
            n += r;
        }
        return n;
    }

    private static void close(InputStream in) {
        if (in != null) try { in.close(); } catch (Throwable ignored) { }
    }

    /** 数写出多少字节，用于回报体积 */
    private static final class CountingOutputStream extends FilterOutputStream {
        long count;
        CountingOutputStream(OutputStream o) { super(o); }
        @Override public void write(int b) throws java.io.IOException {
            out.write(b);
            count++;
        }
        @Override public void write(byte[] b, int off, int len) throws java.io.IOException {
            out.write(b, off, len);
            count += len;
        }
    }
}
