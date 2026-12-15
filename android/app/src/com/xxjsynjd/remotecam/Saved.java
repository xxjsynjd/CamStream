package com.xxjsynjd.remotecam;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 配置快照（对标交换机的「保存配置」）：
 * save config 把当前运行配置落到私有目录 saved.conf；
 * reload 时若存在快照就先按它恢复，再重启采集与服务。
 */
public final class Saved {

    public static final String FILE = CamManifest.DIR + "/saved.conf";

    private Saved() {}

    public static String save(Config c) {
        try {
            File dir = new File(CamManifest.DIR);
            if (!dir.exists()) dir.mkdirs();
            StringBuilder sb = new StringBuilder();
            sb.append("# camstream-saved v1\n");
            sb.append("camera=").append(c.cameraId()).append('\n');
            sb.append("preset=").append(c.preset()).append('\n');
            sb.append("quality=").append(c.quality()).append('\n');
            sb.append("mode=").append(c.mode()).append('\n');
            sb.append("rotation=").append(c.rotation()).append('\n');
            sb.append("maxfps=").append(c.maxFps()).append('\n');
            sb.append("port=").append(c.port()).append('\n');
            sb.append("remote=").append(c.remoteMode()).append('\n');
            sb.append("passhash=").append(c.passHash()).append('\n');
            FileOutputStream o = new FileOutputStream(FILE);
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
            new File(FILE).setReadable(false, false);
            new File(FILE).setReadable(true, true);
            return FILE;
        } catch (Exception e) {
            DiagLog.log("保存配置失败: " + e);
            return null;
        }
    }

    public static boolean load(Config c) {
        File f = new File(FILE);
        if (!f.exists()) return false;
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int got = in.read(b, off, b.length - off);
                if (got <= 0) break;
                off += got;
            }
            in.close();
            String txt = new String(b, 0, off, "UTF-8");
            for (String line : txt.split("\n")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if ("camera".equals(k)) c.setCameraId((int) num(v, c.cameraId()));
                else if ("preset".equals(k)) c.setPreset(v);
                else if ("quality".equals(k)) c.setQuality((int) num(v, c.quality()));
                else if ("mode".equals(k)) c.setMode(v);
                else if ("rotation".equals(k)) c.setRotation(v);
                else if ("maxfps".equals(k)) c.setMaxFps((int) num(v, c.maxFps()));
                else if ("port".equals(k)) c.setPort((int) num(v, c.port()));
                else if ("remote".equals(k)) c.setRemoteMode(v);
                else if ("passhash".equals(k)) c.setPassHash(v);
            }
            return true;
        } catch (Exception e) {
            DiagLog.log("读取保存配置失败: " + e);
            return false;
        }
    }

    private static long num(String v, long dflt) {
        try { return Long.parseLong(v.trim()); } catch (Exception e) { return dflt; }
    }
}
