package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;

/**
 * 装配自签证书。
 *
 * 这里刻意不碰 KeyStore / PKCS12：某些 ROM 的加密 provider 不支持 PKCS12 的 MAC
 * 算法，load() 会直接抛 "error constructing MAC ... No installed provider supports
 * this key: com.android.org.bouncycastle.jcajce.PKCS12Key"。
 * 所以改成 assets 里放 PKCS#8 私钥 + PEM 证书，自己实现一个 X509ExtendedKeyManager
 * 把两者直接交出去，全程不进密钥库。
 */
final class Ssl {

    private static SSLContext ctx;
    private static SSLContext cli;
    private static X509Certificate cert;
    private static String err = "";

    private Ssl() {}

    static synchronized SSLContext factory() {
        if (ctx != null) return ctx;
        try {
            PrivateKey key = KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(read("server.key")));
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            final X509Certificate leaf = (X509Certificate)
                    cf.generateCertificate(new ByteArrayInputStream(read("srv.pem")));
            cert = leaf;
            final X509Certificate[] chain = new X509Certificate[]{leaf};
            final PrivateKey pk = key;

            X509ExtendedKeyManager km = new X509ExtendedKeyManager() {
                @Override public String[] getClientAliases(String t, Principal[] i) {
                    return null;
                }
                @Override public String chooseClientAlias(String[] t, Principal[] i, Socket s) {
                    return null;
                }
                @Override public String[] getServerAliases(String t, Principal[] i) {
                    return new String[]{"srv"};
                }
                @Override public String chooseServerAlias(String t, Principal[] i, Socket s) {
                    return "srv";
                }
                @Override public X509Certificate[] getCertificateChain(String a) {
                    return chain;
                }
                @Override public PrivateKey getPrivateKey(String a) {
                    return pk;
                }
                @Override public String chooseEngineServerAlias(String t, Principal[] i,
                        SSLEngine e) {
                    return "srv";
                }
                @Override public String chooseEngineClientAlias(String[] t, Principal[] i,
                        SSLEngine e) {
                    return null;
                }
            };

            SSLContext c = SSLContext.getInstance("TLS");
            c.init(new KeyManager[]{km}, null, new SecureRandom());
            ctx = c;
            return c;
        } catch (Throwable t) {
            err = String.valueOf(t);
            Logx.e("装配证书失败：" + t);
            return null;
        }
    }

    /** 连上游用：真服务器多半也是自签，这里不校验，只做搬运 */
    static synchronized SSLContext client() {
        if (cli != null) return cli;
        try {
            javax.net.ssl.TrustManager tm = new javax.net.ssl.X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
                @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
                @Override public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            };
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new javax.net.ssl.TrustManager[]{tm}, null);
            cli = c;
            return c;
        } catch (Throwable t) {
            Logx.e("建上游 SSLContext 失败：" + t);
            return null;
        }
    }

    /** 证书直接读 srv.pem，同样不依赖密钥库 */
    static synchronized X509Certificate cert() {
        if (cert != null) return cert;
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            cert = (X509Certificate) cf.generateCertificate(
                    new ByteArrayInputStream(read("srv.pem")));
            return cert;
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] read(String name) throws Exception {
        InputStream in = Logx.app().getAssets().open(name);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toByteArray();
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    static String error() {
        return err;
    }
}
