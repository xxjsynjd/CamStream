package com.xxjsynjd.remotecam;

import java.io.File;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 安装包完整性判定：不碰 Android 的类，主机上能直接跑测试。
 *
 * 判据是「能不能完整打开」，不是「字节够不够」——
 * 下载断在半路、中间缺一段、或者服务器给了个全长的坏包，
 * 文件大小都可能看着正常，只有真把每个条目读到尾才看得出来。
 */
public final class ApkCheck {

    private ApkCheck() {
    }

    /** APK 里必须有这个，没有就当不是包 */
    public static final String MANIFEST = "AndroidManifest.xml";

    /** 低于这个字节数直接不当包（半个包、占位文件） */
    public static final long MIN_BYTES = 64 * 1024;

    /**
     * 从下载用的文件名里抠出该是哪一版：
     * CameraStreamingService-1.7.184.apk → 1.7.184。抠不出来返回 null。
     * 只认「短横之后、.apk 之前」且纯数字点分，别的一律不当版本。
     */
    public static String versionOf(String fileName) {
        if (fileName == null) return null;
        int i = fileName.lastIndexOf('-');
        int j = fileName.lastIndexOf(".apk");
        if (i < 0 || j <= i) return null;
        String v = fileName.substring(i + 1, j).trim();
        return v.matches("[0-9]+(\\.[0-9]+)*") ? v : null;
    }


    public static boolean complete(File f) {
        if (f == null || !f.isFile() || f.length() < MIN_BYTES) return false;
        ZipFile z = null;
        try {
            z = new ZipFile(f);
            if (z.getEntry(MANIFEST) == null) return false;
            Enumeration<? extends ZipEntry> es = z.entries();
            byte[] buf = new byte[64 * 1024];
            while (es.hasMoreElements()) {
                ZipEntry e = es.nextElement();
                if (e.isDirectory()) continue;
                java.io.InputStream in = z.getInputStream(e);
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                long got = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    crc.update(buf, 0, n);
                    got += n;
                }
                in.close();
                if (e.getSize() >= 0 && got != e.getSize()) return false;
                /* ZipFile 只保证「读得动」，不保证「读出来的对」：
                   长度凑巧一样、中间坏一段，它照样返回数据。CRC 自己算一遍兜底。 */
                if (e.getCrc() >= 0 && crc.getValue() != e.getCrc()) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (z != null) try {
                z.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
