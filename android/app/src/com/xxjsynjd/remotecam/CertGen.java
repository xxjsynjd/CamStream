package com.xxjsynjd.remotecam;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 本机自签证书生成器（纯 Java，手写 DER，不依赖 BouncyCastle）。
 *
 * 为什么必须每台设备各生成一张：
 * 以前证书是打包在 APK 里的固定 server.p12，密码就写在代码里。APK 是公开
 * 下载的，任何人解包就能拿到服务端私钥，然后用「同一张证书」冒充服务端——
 * 客户端做的指纹 pinning 会一字不差地通过，等于没有。
 *
 * 现在私钥在首次启动时于本机生成、只落在 APP 私有目录（未 root 读不到），
 * 中间人再也没法伪造出指纹一致的服务端。
 */
final class CertGen {

    static final class Cred {
        X509Certificate cert;
        PrivateKey key;
    }

    /** 证书里的组织名：不写死成项目名，换成设备标识更利于排障 */
    private static final String ORG = "xxjsynjd CamStream";

    private CertGen() {}

    static Cred make(String cn) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        Cred out = new Cred();
        out.key = kp.getPrivate();
        byte[] der = build(kp, cn);
        out.cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
        return out;
    }

    /* ------------------------------------------------------------ 组证书 */

    private static byte[] build(KeyPair kp, String cn) throws Exception {
        byte[] algId = seq(OID_SHA256_RSA, NULL);
        byte[] name = name(cn, ORG);
        BigInteger serial = new BigInteger(64, new SecureRandom()).abs();

        Date nb = new Date(System.currentTimeMillis() - 86400000L);          // 往前一天，扛时钟偏差
        Date na = new Date(System.currentTimeMillis() + 3650L * 86400000L);  // 十年

        byte[] ext = seq(
                // BasicConstraints CA:TRUE —— 自签证书自己充当根，同时直接做服务端证书
                ext(OID_BASIC_CONSTRAINTS, true, seq(tlv(0x01, new byte[]{(byte) 0xFF}))),
                // KeyUsage: digitalSignature + keyEncipherment
                ext(OID_KEY_USAGE, true, tlv(0x03, new byte[]{0x05, (byte) 0xA0})),
                // SubjectAltName：浏览器/严格客户端看的是这里，不是 CN
                ext(OID_SAN, false, san())
        );

        byte[] tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))),   // [0] version = v3
                integer(serial),
                algId,
                name,                                        // issuer（自签，同 subject）
                seq(utc(nb), utc(na)),
                name,
                kp.getPublic().getEncoded(),                 // SubjectPublicKeyInfo，已是 DER
                tlv(0xA3, ext)                               // [3] EXPLICIT Extensions
        );

        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] sig = s.sign();

        return seq(tbs, algId, tlv(0x03, cat(new byte[]{0x00}, sig)));  // BIT STRING
    }

    /** SAN 覆盖本机所有 IPv4 + 常见本地名，换网络不用重签 */
    private static byte[] san() throws Exception {
        List<byte[]> items = new ArrayList<byte[]>();
        items.add(tlv(0x82, "localhost".getBytes("US-ASCII")));
        items.add(tlv(0x82, "camstream.local".getBytes("US-ASCII")));
        items.add(tlv(0x82, "camstream".getBytes("US-ASCII")));

        List<String> ips = localIPv4();
        if (!ips.contains("127.0.0.1")) ips.add("127.0.0.1");
        Collections.sort(ips);
        for (int i = 0; i < ips.size(); i++) {
            byte[] raw = InetAddress.getByName(ips.get(i)).getAddress();
            if (raw.length == 4) items.add(tlv(0x87, raw));
        }
        return seq(items.toArray(new byte[0][]));
    }

    private static List<String> localIPv4() {
        List<String> out = new ArrayList<String>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni.isLoopback() || !ni.isUp()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) out.add(a.getHostAddress());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /* ------------------------------------------------------------ DER 原语 */

    private static final byte[] OID_SHA256_RSA = {0x06, 0x09, 0x2A, (byte) 0x86, 0x48,
            (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B};
    private static final byte[] OID_CN = {0x06, 0x03, 0x55, 0x04, 0x03};
    private static final byte[] OID_O = {0x06, 0x03, 0x55, 0x04, 0x0A};
    private static final byte[] OID_SAN = {0x06, 0x03, 0x55, 0x1D, 0x11};
    private static final byte[] OID_BASIC_CONSTRAINTS = {0x06, 0x03, 0x55, 0x1D, 0x13};
    private static final byte[] OID_KEY_USAGE = {0x06, 0x03, 0x55, 0x1D, 0x0F};
    /** 空值 DER（AlgorithmIdentifier 里 RSA 的参数） */
    private static final byte[] NULL = {0x05, 0x00};

    private static byte[] name(String cn, String org) throws Exception {
        return seq(
                set(seq(OID_CN, tlv(0x0C, cn.getBytes("UTF-8")))),
                set(seq(OID_O, tlv(0x0C, org.getBytes("UTF-8"))))
        );
    }

    private static byte[] ext(byte[] oid, boolean critical, byte[] value) {
        if (critical) {
            return seq(oid, tlv(0x01, new byte[]{(byte) 0xFF}), tlv(0x04, value));
        }
        return seq(oid, tlv(0x04, value));
    }

    private static byte[] utc(Date d) throws Exception {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(d).getBytes("US-ASCII"));
    }

    private static byte[] integer(BigInteger v) {
        return tlv(0x02, v.toByteArray());
    }

    private static byte[] seq(byte[]... parts) {
        return tlv(0x30, cat(parts));
    }

    private static byte[] set(byte[]... parts) {
        return tlv(0x31, cat(parts));
    }

    private static byte[] cat(byte[]... parts) {
        int n = 0;
        for (int i = 0; i < parts.length; i++) n += parts[i].length;
        byte[] out = new byte[n];
        int p = 0;
        for (int i = 0; i < parts.length; i++) {
            System.arraycopy(parts[i], 0, out, p, parts[i].length);
            p += parts[i].length;
        }
        return out;
    }

    private static byte[] tlv(int tag, byte[] body) {
        byte[] len = lenBytes(body.length);
        byte[] out = new byte[1 + len.length + body.length];
        out[0] = (byte) tag;
        System.arraycopy(len, 0, out, 1, len.length);
        System.arraycopy(body, 0, out, 1 + len.length, body.length);
        return out;
    }

    private static byte[] lenBytes(int n) {
        if (n < 0x80) return new byte[]{(byte) n};
        if (n < 0x100) return new byte[]{(byte) 0x81, (byte) n};
        if (n < 0x10000) return new byte[]{(byte) 0x82, (byte) (n >> 8), (byte) n};
        return new byte[]{(byte) 0x83, (byte) (n >> 16), (byte) (n >> 8), (byte) n};
    }
}
