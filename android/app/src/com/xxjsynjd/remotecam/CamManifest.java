package com.xxjsynjd.remotecam;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * CamManifest.xml：客户端在本地（浏览器沙箱 / 插件安装目录）持有的权限声明文件。
 * 请求必须携带它的内容（HTTP 头 X-Cam-Manifest，或 query ?m=，base64 或原文均可），
 * 且声明了对应权限，后端才输出真实画面；否则直接推 No Signal Input。
 */
public final class CamManifest {

    public static final String PATH = "/sdcard/CamStream/CamManifest.xml";

    public static final String DEFAULT_XML =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            + "<camstream-manifest version=\"1\">\n"
            + "  <client id=\"camstream-client\" />\n"
            + "  <permissions>\n"
            + "    <permission name=\"stream\" />\n"
            + "    <permission name=\"snapshot\" />\n"
            + "    <permission name=\"log\" />\n"
            + "  </permissions>\n"
            + "</camstream-manifest>\n";

    private CamManifest() {}

    /** 服务端自留一份，方便用户拷到浏览器/插件目录；缺失就生成 */
    public static synchronized String ensureLocal() {
        File f = new File(PATH);
        try {
            if (f.exists()) {
                FileInputStream in = new FileInputStream(f);
                byte[] b = new byte[(int) f.length()];
                int n = in.read(b);
                in.close();
                if (n > 0) return new String(b, 0, n, "UTF-8");
            }
            File dir = f.getParentFile();
            if (dir != null) dir.mkdirs();
            FileOutputStream o = new FileOutputStream(f);
            o.write(DEFAULT_XML.getBytes("UTF-8"));
            o.close();
            DiagLog.log("已生成 CamManifest.xml：" + PATH);
        } catch (Exception e) {
            DiagLog.log("CamManifest 读写失败：" + e);
        }
        return DEFAULT_XML;
    }

    /** payload 可以是 base64，也可以是 XML 原文；返回是否声明了 perm */
    public static boolean declared(String payload, String perm) {
        String xml = decode(payload);
        if (xml == null) return false;
        if (!xml.contains("camstream-manifest")) return false;
        if (perm == null || perm.length() == 0) return true;
        return xml.contains("name=\"" + perm + "\"")
                || xml.contains("name='" + perm + "'")
                || xml.contains("name=\"*\"")
                || xml.contains("name='*'");
    }

    private static String decode(String payload) {
        if (payload == null) return null;
        String raw = payload.trim();
        /* 直接是 XML 原文 */
        if (raw.indexOf('<') >= 0) return raw.substring(raw.indexOf('<'));
        /* 1) 标准 base64（HTTP 头里常见） */
        String s = tryB64(raw);
        /* 2) 百分号编码过的 base64（query ?m= 场景） */
        if (s == null) s = tryB64(urlDecode(raw));
        /* 3) 旧客户端把 '+' 当空格：先还原再解，兼容裸 base64 被表单解码的情况 */
        if (s == null) s = tryB64(raw.replace(' ', '+'));
        if (s == null) return null;
        int lt = s.indexOf('<');
        return lt >= 0 ? s.substring(lt) : s;
    }

    private static String tryB64(String s) {
        try {
            return new String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static String urlDecode(String s) {
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Throwable t) {
            return s;
        }
    }
}
