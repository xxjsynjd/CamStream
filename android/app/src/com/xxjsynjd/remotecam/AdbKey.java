package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;

/**
 * ADB 客户端身份：RSA 2048 私钥 + 自签 X.509 证书（CN=Android）。
 * 整套密钥只在自己 APP 私有目录里，配对成功后设备把这个公钥记进自己的 adb_keys。
 *
 * 证书是手工拼 DER 的 —— Android 上没有 sun.security.x509，引入 BouncyCastle 又会把包撑大
 * 近 7MB，而 adb 只关心「公钥是不是同一个」，证书字段只要合法即可。
 */
public final class AdbKey {

    public static final class Cred {
        public final PrivateKey key;
        public final Certificate cert;
        Cred(PrivateKey k, Certificate c) { key = k; cert = c; }
    }

    private static Cred cached;

    private AdbKey() {}

    public static synchronized Cred load(Context ctx) throws Exception {
        if (cached != null) return cached;
        File dir = ctx.getFilesDir();
        File kf = new File(dir, "adbkey.pk8");
        File cf = new File(dir, "adbkey.crt");
        if (kf.exists() && cf.exists()) {
            try {
                byte[] kd = readAll(kf);
                byte[] cd = readAll(cf);
                PrivateKey pk = KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(kd));
                Certificate cert = CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(cd));
                cached = new Cred(pk, cert);
                return cached;
            } catch (Throwable t) {
                DiagLog.log("旧 ADB 密钥读不出来，重新生成：" + t);
            }
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        java.security.KeyPair kp = g.generateKeyPair();
        byte[] certDer = selfSigned((RSAPublicKey) kp.getPublic(), (RSAPrivateCrtKey) kp.getPrivate());
        write(kf, kp.getPrivate().getEncoded());
        write(cf, certDer);
        PrivateKey pk = KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(kp.getPrivate().getEncoded()));
        Certificate cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));
        cached = new Cred(pk, cert);
        DiagLog.log("已生成 ADB 客户端密钥");
        return cached;
    }

    /** 公钥的 base64（写进 adb_keys 的那种格式，尾部带注释） */
    public static String pubkeyLine(Cred c, String name) {
        RSAPublicKey pk = (RSAPublicKey) c.cert.getPublicKey();
        String b64 = android.util.Base64.encodeToString(rsaPublicKeyDer(pk), android.util.Base64.NO_WRAP);
        return b64 + " " + (name == null ? "camstream" : name);
    }

    /* ---------------- 自签证书 ---------------- */

    private static byte[] selfSigned(RSAPublicKey pub, RSAPrivateCrtKey priv) throws Exception {
        byte[] algSig = seq(oid(new int[]{1, 2, 840, 113549, 1, 1, 11}), nul());   // sha256WithRSAEncryption
        byte[] name = seq(set(seq(oid(new int[]{2, 5, 4, 3}), utf8("Android"))));    // CN=Android
        byte[] validity = seq(utc("250101000000Z"), utc("350101000000Z"));
        byte[] spki = seq(seq(oid(new int[]{1, 2, 840, 113549, 1, 1, 1}), nul()),   // rsaEncryption
                bitStr(rsaPublicKeyDer(pub)));
        byte[] tbs = seq(
                ctx0(intVal(BigInteger.valueOf(2))),                                 // v3
                intVal(BigInteger.valueOf(System.currentTimeMillis())),
                algSig,
                name,
                validity,
                name,
                spki);
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(priv);
        s.update(tbs);
        byte[] sig = s.sign();
        return seq(tbs, algSig, bitStr(sig));
    }

    private static byte[] rsaPublicKeyDer(RSAPublicKey pub) {
        return seq(intVal(pub.getModulus()), intVal(pub.getPublicExponent()));
    }

    /* ---------------- 最小 DER 编码 ---------------- */

    private static byte[] len(int n) {
        if (n < 0x80) return new byte[]{(byte) n};
        if (n < 0x100) return new byte[]{(byte) 0x81, (byte) n};
        if (n < 0x10000) return new byte[]{(byte) 0x82, (byte) (n >> 8), (byte) n};
        return new byte[]{(byte) 0x83, (byte) (n >> 16), (byte) (n >> 8), (byte) n};
    }

    private static byte[] tlv(int tag, byte[] body) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        byte[] l = len(body.length);
        o.write(l, 0, l.length);
        o.write(body, 0, body.length);
        return o.toByteArray();
    }

    private static byte[] seq(byte[]... parts) { return tlv(0x30, cat(parts)); }
    private static byte[] set(byte[]... parts) { return tlv(0x31, cat(parts)); }
    private static byte[] ctx0(byte[] body) { return tlv(0xA0, body); }
    private static byte[] nul() { return new byte[]{0x05, 0x00}; }

    private static byte[] intVal(BigInteger v) {
        byte[] b = v.toByteArray();
        return tlv(0x02, b);
    }

    private static byte[] utf8(String s) {
        try { return tlv(0x0C, s.getBytes("UTF-8")); } catch (Exception e) { return tlv(0x0C, new byte[0]); }
    }

    private static byte[] utc(String s) {
        try { return tlv(0x17, s.getBytes("ASCII")); } catch (Exception e) { return tlv(0x17, new byte[0]); }
    }

    private static byte[] bitStr(byte[] b) {
        byte[] body = new byte[b.length + 1];
        body[0] = 0;
        System.arraycopy(b, 0, body, 1, b.length);
        return tlv(0x03, body);
    }

    private static byte[] oid(int[] arcs) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            int v = arcs[i];
            if (v < 0x80) { o.write(v); continue; }
            int[] buf = new int[5];
            int n = 0;
            while (v > 0) { buf[n++] = v & 0x7F; v >>= 7; }
            for (int j = n - 1; j >= 0; j--) o.write(j == 0 ? buf[j] : (buf[j] | 0x80));
        }
        return tlv(0x06, o.toByteArray());
    }

    private static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        return out;
    }

    private static byte[] readAll(File f) throws Exception {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        byte[] b = new byte[(int) f.length()];
        r.readFully(b);
        r.close();
        return b;
    }

    private static void write(File f, byte[] data) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        o.write(data);
        o.close();
        f.setReadable(true, true);
    }
}
