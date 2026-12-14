package com.xxjsynjd.remotecam;

import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * 配对密钥库：一个 APP 一份 32 字节会话密钥，配对成功后下发，
 * 之后该 APP 每次请求都要用它对「app|path|ts|nonce」做 HMAC-SHA256。
 *
 * 存放：/sdcard/CamStream/pairs/<sha256(app)前16hex>.key（0600）
 * 这样 APP ID 不再是"自报"，而是"自证"——没有密钥就算不出签名。
 */
public final class PairStore {

    public static final String DIR = CamManifest.DIR + "/pairs";

    private PairStore() {}

    private static String name(String app) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(AppId.tag(app).getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i] & 0xff));
        return sb.toString() + ".key";
    }

    public static boolean paired(String app) {
        if (AppId.anonymous(app)) return false;
        try {
            return new File(DIR, name(app)).exists();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 生成并落盘，返回密钥（调用方负责下发给客户端） */
    public static byte[] issue(String app) throws Exception {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        File dir = new File(DIR);
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, name(app));
        FileOutputStream o = new FileOutputStream(f);
        o.write(k);
        o.close();
        f.setReadable(false, false);
        f.setReadable(true, true);
        DiagLog.log("已为 APP 配对：" + AppId.tag(app));
        return k;
    }

    public static byte[] find(String app) {
        try {
            File f = new File(DIR, name(app));
            if (!f.exists()) return null;
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[(int) f.length()];
                int off = 0;
                while (off < b.length) {
                    int n = in.read(b, off, b.length - off);
                    if (n <= 0) break;
                    off += n;
                }
                return b.length == 32 ? b : null;
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    public static String dump() {
        StringBuilder sb = new StringBuilder();
        File dir = new File(DIR);
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) sb.append(f.getName()).append("  ").append(f.length()).append("B\n");
        }
        return sb.length() == 0 ? "(空)" : sb.toString();
    }
}
