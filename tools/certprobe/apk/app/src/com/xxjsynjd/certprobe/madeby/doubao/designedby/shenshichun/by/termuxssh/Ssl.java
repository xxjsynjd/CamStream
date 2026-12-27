package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import java.io.InputStream;
import java.security.KeyStore;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** 全局一把 SSLContext：装配 assets 里的自签证书，给假服务端和 MITM 共用 */
final class Ssl {

    private static SSLContext ctx;
    private static SSLContext cli;
    private static String err = "";

    private Ssl() {}

    static synchronized SSLContext factory() {
        if (ctx != null) return ctx;
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            InputStream in = Logx.app().getAssets().open("server.p12");
            try {
                ks.load(in, "certprobe".toCharArray());
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, "certprobe".toCharArray());
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(kmf.getKeyManagers(), null, null);
            ctx = c;
            return ctx;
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
                @Override public void checkClientTrusted(
                        java.security.cert.X509Certificate[] c, String a) {}
                @Override public void checkServerTrusted(
                        java.security.cert.X509Certificate[] c, String a) {}
                @Override public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                    return new java.security.cert.X509Certificate[0];
                }
            };
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, new javax.net.ssl.TrustManager[]{tm}, null);
            cli = c;
            return cli;
        } catch (Throwable t) {
            Logx.e("建上游 SSLContext 失败：" + t);
            return null;
        }
    }

    static String error() {
        return err;
    }
}
