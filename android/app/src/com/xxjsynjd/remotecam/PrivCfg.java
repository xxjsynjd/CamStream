package com.xxjsynjd.remotecam;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 把旧版落在 /sdcard/CamStream 的“设置类文件”迁进 APP 私有目录。
 *
 * 哪些搬：清单密文、配对密钥库、规则 rules.json、白名单、端口提示、单帧缓存。
 * 哪些不搬：camstream.log（要暴露给 Termux / OBS 看）、shot/、rec/（用户产物）。
 *
 * 搬完立刻删掉共享存储里的原文件——留一份等于没搬。
 */
public final class PrivCfg {

    public static final String[] FILES = {
            "cammanifest.enc", "rules.json", "bin-list.txt", "appid.allow", "port.txt", "frame.jpg"
    };

    private PrivCfg() {}

    public static void migrate() {
        File dst = new File(CamManifest.DIR);
        if (!dst.exists() && !dst.mkdirs()) {
            DiagLog.log("私有配置目录创建失败：" + CamManifest.DIR);
            return;
        }
        new File(dst, "pairs").mkdirs();
        new File(dst, "tmp").mkdirs();

        for (String n : FILES) moveOne(new File(CamManifest.LEGACY_DIR, n), new File(dst, n));
        // 旧 pairs 目录整体搬
        File sp = new File(CamManifest.LEGACY_DIR, "pairs");
        if (sp.isDirectory()) {
            File[] fs = sp.listFiles();
            if (fs != null)
                for (File f : fs) moveOne(f, new File(new File(dst, "pairs"), f.getName()));
            sp.delete();
        }
        // 旧 tmp（单帧缓存）直接清掉，不必搬
        File st = new File(CamManifest.LEGACY_DIR, "tmp");
        if (st.isDirectory()) {
            File[] fs = st.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            st.delete();
        }
    }

    private static void moveOne(File src, File dst) {
        try {
            if (!src.isFile()) return;
            if (!dst.exists()) {
                FileInputStream in = new FileInputStream(src);
                FileOutputStream out = new FileOutputStream(dst);
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                out.close();
                in.close();
                DiagLog.log("已迁入私有目录：" + dst.getName());
            }
            src.delete();
        } catch (Exception e) {
            DiagLog.log("迁移失败 " + src.getName() + "：" + e);
        }
    }
}
