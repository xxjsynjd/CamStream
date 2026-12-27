package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509ExtendedKeyManager;

/**
 * 服务端 TLS。
 *
 * 以前是「APK 里打包一张固定自签证书」，密码写死在代码里 —— APK 公开可下，
 * 等于把服务端私钥发给了所有人。拿到私钥就能用同一张证书冒充服务端，
 * 客户端再怎么 pinning 也认不出来。
 *
 * 现在改成：首次启动在本机生成唯一密钥对 + 自签证书，私钥落在 APP 私有目录
 * （/data/data/<pkg>/files/tls/srv.pk8，未 root 读不到）。中间人没有这把私钥，
 * 伪造不出指纹一致的证书，pinning 才真正成立。
 *
 * APK 内置的 server.p12 降级为「生成失败时的兜底」，正常路径不再使用。
 */
public final class Tls {

    /** 老兜底证书，仅在本机证书生成/读取失败时使用 */
    private static final String ASSET = "server.p12";
    private static final String PASS = "camstream";

    /** 指纹文件（APP 私有目录，供其它组件核对） */
    public static final String FINGERPRINT_NAME = "server.sha256";

    private static final String DIR = "tls";
    private static final String CERT_FILE = "srv.der";
    private static final String KEY_FILE = "srv.pk8";

    private static SSLContext ctx;
    private static String fp;

    private Tls() {}

    /* --------------------------------------------------------------- 对外 */

    public static synchronized SSLContext context(Context c) throws Exception {
        if (ctx != null) return ctx;

        CertGen.Cred cred;
        try {
            cred = ensure(c);
        } catch (Throwable t) {
            DiagLog.log("本机证书不可用，回退 APK 内置证书：" + t);
            cred = fromAsset(c);
            if (cred == null) throw new IllegalStateException("没有可用的服务端证书");
        }

        KeyManager[] km = new KeyManager[]{new KM("srv", cred.cert, cred.key)};
        SSLContext sc = SSLContext.getInstance("TLSv1.2");
        sc.init(km, null, null);
        ctx = sc;
        return sc;
    }

    /** 证书 SHA-256 指纹（去冒号、小写），配对时下发给客户端做 pinning */
    public static synchronized String fingerprint(Context c) {
        if (fp != null) return fp;
        try {
            X509Certificate cert;
            try {
                cert = ensure(c).cert;
            } catch (Throwable t) {
                DiagLog.log("本机证书不可用，指纹退回内置证书：" + t);
                CertGen.Cred a = fromAsset(c);
                cert = a == null ? null : a.cert;
            }
            if (cert == null) return null;

            String hex = hex(cert);
            fp = hex;
            try {
                File f = new File(c.getFilesDir(), FINGERPRINT_NAME);
                File legacy = new File(CamManifest.DIR + "/server.sha256");
                if (legacy.exists()) legacy.delete();
                f.getParentFile().mkdirs();
                FileOutputStream o = new FileOutputStream(f);
                o.write((hex + "\n").getBytes("UTF-8"));
                o.close();
            } catch (Exception ignored) {
            }
            DiagLog.log("TLS 证书指纹：" + hex);
            return hex;
        } catch (Exception e) {
            DiagLog.log("读取证书指纹失败：" + e);
            return null;
        }
    }

    /**
     * 公钥指纹（SPKI DER 的 SHA-256，base64）。
     * curl --pinnedpubkey 认的就是这个值，和「整证书 SHA-256」不是一回事，
     * 两个都要给客户端 —— 一个用来 pin，一个用来让人肉眼核对。
     */
    public static synchronized String spkiBase64(Context c) {
        try {
            X509Certificate cert;
            try {
                cert = ensure(c).cert;
            } catch (Throwable t) {
                CertGen.Cred a = fromAsset(c);
                cert = a == null ? null : a.cert;
            }
            if (cert == null) return null;
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(cert.getPublicKey().getEncoded());
            return android.util.Base64.encodeToString(d, android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            DiagLog.log("算公钥指纹失败：" + t);
            return null;
        }
    }

    /** 让设置界面能主动重建（换网后 SAN 变了、或用户要求重签） */
    public static synchronized void reset(Context c) {
        ctx = null;
        fp = null;
        File d = new File(c.getFilesDir(), DIR);
        File cf = new File(d, CERT_FILE);
        File kf = new File(d, KEY_FILE);
        if (cf.exists()) cf.delete();
        if (kf.exists()) kf.delete();
        DiagLog.log("服务端证书已清除，下次启动会重新生成");
    }

    /* --------------------------------------------------------- 本机证书 */

    private static CertGen.Cred ensure(Context c) throws Exception {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.exists() && !d.mkdirs() && !d.exists())
            throw new IllegalStateException("建不了目录 " + d);
        File cf = new File(d, CERT_FILE);
        File kf = new File(d, KEY_FILE);

        if (cf.length() > 0 && kf.length() > 0) {
            try {
                CertGen.Cred old = load(cf, kf);
                if (old != null) return old;
            } catch (Throwable t) {
                DiagLog.log("本机证书损坏，重新生成：" + t);
            }
        }

        CertGen.Cred n = CertGen.make("CamStream Lan Server");
        write(cf, n.cert.getEncoded());
        write(kf, n.key.getEncoded());
        DiagLog.log("已生成该设备唯一的 TLS 证书（私钥只留在本机）");
        return n;
    }

    private static CertGen.Cred load(File cf, File kf) throws Exception {
        byte[] cd = readAll(cf);
        byte[] kd = readAll(kf);
        if (cd.length == 0 || kd.length == 0) return null;

        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new java.io.ByteArrayInputStream(cd));
        PrivateKey key = KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(kd));

        // 私钥和证书必须配套，否则握手要到运行期才炸，不如现在重签
        if (!paired(cert, key)) {
            DiagLog.log("证书与私钥不配对，重新生成");
            return null;
        }
        cert.checkValidity();      // 过期就重签
        return mk(cert, key);
    }

    private static boolean paired(X509Certificate cert, PrivateKey key) {
        if (cert.getPublicKey() instanceof RSAPublicKey
                && key instanceof RSAPrivateCrtKey) {
            RSAPublicKey pub = (RSAPublicKey) cert.getPublicKey();
            RSAPrivateCrtKey pri = (RSAPrivateCrtKey) key;
            return pub.getModulus().equals(pri.getModulus());
        }
        return true;   // 非 RSA 不做这项检查
    }

    private static CertGen.Cred mk(X509Certificate cert, PrivateKey key) {
        CertGen.Cred c = new CertGen.Cred();
        c.cert = cert;
        c.key = key;
        return c;
    }

    /* ------------------------------------------------------- 兜底老证书 */

    private static CertGen.Cred fromAsset(Context c) {
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            InputStream in = c.getAssets().open(ASSET);
            try {
                ks.load(in, PASS.toCharArray());
            } finally {
                in.close();
            }
            String alias = ks.aliases().hasMoreElements() ? ks.aliases().nextElement() : null;
            if (alias == null) return null;
            X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
            PrivateKey key = (PrivateKey) ks.getKey(alias, PASS.toCharArray());
            if (cert == null || key == null) return null;
            return mk(cert, key);
        } catch (Throwable t) {
            DiagLog.log("读取内置证书失败：" + t);
            return null;
        }
    }

    /* ------------------------------------------------------------- 工具 */

    private static String hex(X509Certificate cert) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i++) sb.append(String.format("%02x", d[i] & 0xff));
        return sb.toString();
    }

    private static void write(File f, byte[] b) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        try {
            o.write(b);
            o.flush();
        } finally {
            o.close();
        }
        // 私钥只给本应用读
        try { f.setReadable(false, false); f.setReadable(true, true); } catch (Throwable ignored) {}
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        } finally {
            in.close();
        }
    }

    /* ------------------------------------------- 自带 KeyManager（不进 KeyStore） */

    /**
     * 各 ROM 的 PKCS12 provider 差异太大（有机器连 MAC 算法都不支持），
     * 直接把证书链和私钥塞进 KeyManager 最省事，全程不碰 KeyStore。
     */
    private static final class KM extends X509ExtendedKeyManager {
        private final String alias;
        private final X509Certificate[] chain;
        private final PrivateKey key;

        KM(String alias, X509Certificate cert, PrivateKey key) {
            this.alias = alias;
            this.chain = new X509Certificate[]{cert};
            this.key = key;
        }

        @Override public String[] getClientAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override public String[] getServerAliases(String keyType, Principal[] issuers) {
            return new String[]{alias};
        }

        @Override public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return alias;
        }

        @Override public X509Certificate[] getCertificateChain(String a) {
            return alias.equals(a) ? chain : null;
        }

        @Override public PrivateKey getPrivateKey(String a) {
            return alias.equals(a) ? key : null;
        }
    }
}
