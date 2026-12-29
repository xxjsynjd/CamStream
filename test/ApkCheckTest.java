import com.xxjsynjd.remotecam.ApkCheck;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 安装包完整性判定的主机自测：不碰 Android。
 * 重点是「全长的坏包」——下载断在半路、中间缺一段、CDN 给个假长度，
 * 文件字节数看着都对，只有真把条目读到尾才能识破。
 */
public class ApkCheckTest {

    static int pass = 0, fail = 0;
    static File tmp;

    static void chk(String name, boolean cond) {
        if (cond) {
            pass++;
        } else {
            fail++;
            System.out.println("  失败: " + name);
        }
    }

    static File makeZip(String fname, int payloadKB, boolean withManifest) throws Exception {
        File f = new File(tmp, fname);
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f));
        if (withManifest) {
            z.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            byte[] m = new byte[2048];
            for (int i = 0; i < m.length; i++) m[i] = (byte) (i * 31);
            z.write(m);
            z.closeEntry();
        }
        z.putNextEntry(new ZipEntry("classes.dex"));
        byte[] b = new byte[64 * 1024];
        /* 用随机内容：deflate 压不动，包体积才和写入量基本一致，
           否则一堆重复字节会被压到几 KB，撞上 64KB 门槛 */
        Random r = new Random(9900L + payloadKB);
        for (int i = 0; i < payloadKB; i++) {
            r.nextBytes(b);
            z.write(b);
        }
        z.closeEntry();
        z.close();
        return f;
    }

    /** 只保留前一半：典型的半截包 */
    static File truncate(File src, String name) throws Exception {
        File d = new File(tmp, name);
        long half = src.length() / 2;
        FileInputStream fi = new FileInputStream(src);
        FileOutputStream fo = new FileOutputStream(d);
        byte[] b = new byte[8192];
        long left = half;
        int n;
        while (left > 0 && (n = fi.read(b, 0, (int) Math.min(b.length, left))) > 0) {
            fo.write(b, 0, n);
            left -= n;
        }
        fi.close();
        fo.close();
        return d;
    }

    /** 长度不变，但中间一段被写坏：字节数骗得过人，CRC 骗不过 */
    static File corruptMiddle(File src, String name) throws Exception {
        File d = new File(tmp, name);
        byte[] all = new byte[(int) src.length()];
        FileInputStream fi = new FileInputStream(src);
        int off = 0, n;
        while (off < all.length && (n = fi.read(all, off, all.length - off)) > 0) off += n;
        fi.close();
        Random r = new Random(20261230L);
        int from = all.length / 3;
        for (int i = from; i < from + 4096 && i < all.length; i++) all[i] = (byte) r.nextInt(256);
        FileOutputStream fo = new FileOutputStream(d);
        fo.write(all);
        fo.close();
        return d;
    }

    static File randomBytes(String name, int size) throws Exception {
        File f = new File(tmp, name);
        byte[] b = new byte[size];
        new Random(4321L).nextBytes(b);
        FileOutputStream fo = new FileOutputStream(f);
        fo.write(b);
        fo.close();
        return f;
    }

    public static void main(String[] args) throws Exception {
        tmp = new File(System.getProperty("java.io.tmpdir"), "apkcheck-" + System.nanoTime());
        tmp.mkdirs();
        try {
            File good = makeZip("good.apk", 2, true);
            chk("完整包应当通过（" + good.length() + " B）", ApkCheck.complete(good));

            File cut = truncate(good, "half.apk");
            chk("半截包应当判坏（" + cut.length() + " / " + good.length() + " B）",
                    !ApkCheck.complete(cut));

            File bad = corruptMiddle(good, "mid.apk");
            chk("全长但中间坏一段应当判坏（长度 " + bad.length() + " B 与原包一致）",
                    !ApkCheck.complete(bad));

            File noManifest = makeZip("nomani.apk", 2, false);
            chk("没有 AndroidManifest.xml 应当判坏", !ApkCheck.complete(noManifest));

            File junk = randomBytes("junk.apk", 200 * 1024);
            chk("随机字节应当判坏", !ApkCheck.complete(junk));

            File tiny = makeZip("tiny.apk", 0, true);
            chk("小于 64KB 的门槛包应当判坏（" + tiny.length() + " B）", !ApkCheck.complete(tiny));

            chk("不存在的文件应当判坏", !ApkCheck.complete(new File(tmp, "nope.apk")));
            chk("null 应当判坏", !ApkCheck.complete(null));
            chk("目录应当判坏", !ApkCheck.complete(tmp));

            /* 文件名里的版本：下载流程靠它判断「这一次要哪一版」 */
            chk("CameraStreamingService-1.7.184.apk → 1.7.184",
                    "1.7.184".equals(ApkCheck.versionOf("CameraStreamingService-1.7.184.apk")));
            chk("任意前缀 foo-1.0.apk → 1.0",
                    "1.0".equals(ApkCheck.versionOf("foo-1.0.apk")));
            chk("没有短横就不算版本",
                    ApkCheck.versionOf("CameraStreamingService1.7.184.apk") == null);
            chk("短横后面不是数字点分就不算版本",
                    ApkCheck.versionOf("CameraStreamingService-abc.apk") == null);
            chk("null 文件名不给版本", ApkCheck.versionOf(null) == null);
            chk("不是 .apk 结尾不给版本",
                    ApkCheck.versionOf("CameraStreamingService-1.7.184.zip") == null);
        } finally {
            File[] fs = tmp.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            tmp.delete();
        }
        System.out.println("通过 " + pass + "，失败 " + fail);
        if (fail > 0) System.exit(1);
    }
}
