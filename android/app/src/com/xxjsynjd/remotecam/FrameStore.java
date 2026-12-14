package com.xxjsynjd.remotecam;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 抓帧落盘：一帧 JPEG 先由 APP 在内存里解出来，再写到
 * /sdcard/CamStream/tmp/frame.jpg（每次覆盖），读回来交给请求方。
 * 好处：共享存储上永远只有「最近一帧」的可执行产物，留不下原始编码流；
 * 服务退出时整目录清掉。
 */
public final class FrameStore {

    public static final String TMPDIR = CamManifest.DIR + "/tmp";
    public static final String FILE = TMPDIR + "/frame.jpg";

    private FrameStore() {}

    /** 传一帧原始 JPEG 进去，返回从磁盘读回的那一份（失败则原样返回） */
    public static synchronized byte[] stash(byte[] jpeg) {
        if (jpeg == null) return null;
        File dir = new File(TMPDIR);
        if (!dir.exists()) dir.mkdirs();
        File f = new File(FILE);
        FileOutputStream o = null;
        try {
            o = new FileOutputStream(f);
            o.write(jpeg);
            o.getFD().sync();
            o.close();
            o = null;
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[(int) f.length()];
                int off = 0;
                while (off < b.length) {
                    int n = in.read(b, off, b.length - off);
                    if (n <= 0) break;
                    off += n;
                }
                return b;
            } finally {
                in.close();
            }
        } catch (Exception e) {
            DiagLog.log("抓帧落盘失败：" + e);
            return jpeg;
        } finally {
            if (o != null) {
                try {
                    o.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 服务退出时清空临时帧 */
    public static synchronized void cleanup() {
        try {
            File dir = new File(TMPDIR);
            File[] fs = dir.listFiles();
            if (fs != null) {
                for (File x : fs) x.delete();
            }
            dir.delete();
            DiagLog.log("临时帧目录已清理：" + TMPDIR);
        } catch (Exception e) {
            DiagLog.log("临时帧清理失败：" + e);
        }
    }
}
