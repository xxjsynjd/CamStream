package com.xxjsynjd.remotecam;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * CamManifest 权限清单：不再以明文躺在共享存储里。
 *
 * 磁盘：/sdcard/CamStream/cammanifest.enc（AES/CTR 密文，格式 "CM1:<iv>:<ct>"）
 * 密钥：APP 私有目录 /data/data/<pkg>/files/.cmkey（32 字节随机，别的 APP 读不到）
 * 明文：只在内存里解码后存在 cached 字段，从不写盘。
 *
 * 客户端拿清单必须走 GET /api/manifest?pair=<配对码>：
 * 配对码在 APP 界面「生成配对码」里出，10 分钟有效、用一次作废。
 * 即便有人把 /sdcard/CamStream 整个拷走，拿到的也只是密文。
 */
public final class CamManifest {

    /* 设置类文件整体搬进 APP 私有目录：/data/data/<pkg>/files/cfg。
     * 共享存储上只留“给人看”的东西（日志、截图、录像），
     * 清单密文、配对密钥、规则、白名单、单帧缓存都不再出现在 /sdcard。 */
    public static final String DIR =
            "/data/data/com.xxjsynjd.remotecam/files/cfg";
    public static final String LEGACY_DIR = "/sdcard/CamStream";
    public static final String LEGACY_XML = LEGACY_DIR + "/CamManifest.xml"; // 旧明文，迁移后删除
    public static final String ENC = DIR + "/cammanifest.enc";
    private static final String MAGIC = "CM1:";

    public static final String DEFAULT_XML =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            + "<camstream-manifest version=\"2\">\n"
            + "  <client id=\"camstream-client\" />\n"
            + "  <permissions>\n"
            + "    <permission name=\"stream\" />\n"
            + "    <permission name=\"snapshot\" />\n"
            + "    <permission name=\"log\" />\n"
            + "  </permissions>\n"
            + "</camstream-manifest>\n";

    private static Context ctx;
    private static String cached;

    private CamManifest() {}

    public static synchronized void init(Context c) {
        if (c != null) ctx = c.getApplicationContext();
    }

    /** 明文清单（内存那一份）；顺带把旧的明文文件加密后删掉 */
    public static synchronized String plain() {
        if (cached != null) return cached;
        try {
            File enc = new File(ENC);
            if (enc.exists()) {
                String s = decrypt(new String(readAll(enc), "UTF-8"));
                if (s != null && s.contains("camstream-manifest")) {
                    cached = s;
                    DiagLog.log("清单已在内存解码（磁盘为密文）");
                    return cached;
                }
            }
            String src = DEFAULT_XML;
            File old = new File(LEGACY_XML);
            if (old.exists()) {
                String s = new String(readAll(old), "UTF-8");
                if (s.contains("camstream-manifest")) src = s;
                cached = src;
                encryptTo(src);
                if (old.delete()) DiagLog.log("旧明文清单已加密落盘并删除：" + LEGACY_XML);
            } else {
                cached = src;
                encryptTo(src);
                DiagLog.log("已生成加密清单：" + ENC);
            }
            return cached;
        } catch (Exception e) {
            DiagLog.log("CamManifest 读写失败：" + e);
            cached = DEFAULT_XML;
            return cached;
        }
    }

    /** 兼容旧调用点：返回内存明文，不写明文文件 */
    public static synchronized String ensureLocal() {
        return plain();
    }

    /** 换一份清单：明文只进内存，磁盘写密文 */
    public static synchronized void replace(String xml) {
        if (xml == null || !xml.contains("camstream-manifest")) return;
        cached = xml;
        try {
            encryptTo(xml);
        } catch (Exception e) {
            DiagLog.log("清单加密失败：" + e);
        }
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

    /* ---------------- 加密层 ---------------- */

    private static File keyFile() throws Exception {
        if (ctx == null) throw new Exception("CamManifest.init 未调用");
        return new File(ctx.getFilesDir(), ".cmkey");
    }

    private static byte[] key() throws Exception {
        File k = keyFile();
        if (k.exists()) {
            byte[] b = readAll(k);
            if (b != null && b.length == 32) return b;
        }
        byte[] nk = new byte[32];
        new SecureRandom().nextBytes(nk);
        FileOutputStream o = new FileOutputStream(k);
        o.write(nk);
        o.close();
        k.setReadable(false, false);
        k.setReadable(true, true);
        k.setWritable(false, false);
        k.setWritable(true, true);
        DiagLog.log("已生成清单密钥（APP 私有目录）");
        return nk;
    }

    private static void encryptTo(String xml) throws Exception {
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(), "AES"), new IvParameterSpec(iv));
        byte[] ct = c.doFinal(xml.getBytes("UTF-8"));
        String body = MAGIC + Base64.encodeToString(iv, Base64.NO_WRAP)
                + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
        File dir = new File(DIR);
        if (!dir.exists()) dir.mkdirs();
        FileOutputStream o = new FileOutputStream(ENC);
        o.write(body.getBytes("UTF-8"));
        o.close();
    }

    private static String decrypt(String body) {
        try {
            if (body == null || !body.startsWith(MAGIC)) return null;
            String rest = body.substring(MAGIC.length()).trim();
            int p = rest.indexOf(':');
            if (p <= 0) return null;
            byte[] iv = Base64.decode(rest.substring(0, p), Base64.DEFAULT);
            byte[] ct = Base64.decode(rest.substring(p + 1), Base64.DEFAULT);
            Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"), new IvParameterSpec(iv));
            return new String(c.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            DiagLog.log("清单解密失败：" + e);
            return null;
        }
    }

    private static byte[] readAll(File f) throws Exception {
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
    }

    /* ---------------- 客户端 payload 解码 ---------------- */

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
            return new String(Base64.decode(s, Base64.DEFAULT), "UTF-8");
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
