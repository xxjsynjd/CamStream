package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import android.content.Context;

import java.io.InputStream;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * 一键自检：用三种「客户端」去打同一个地址，答案自己就浮出来了。
 *
 *  A 跳过校验        —— 只证明这条路通不通（链路是否活着）
 *  B 只信我方 CA     —— 关键：带完整 CA 链校验 + 严格 hostname 校验，看伪造证书能不能骗过
 *  C 系统 CA         —— 对照组，正常应该被拒（说明伪造证书不在系统信任链里）
 *
 * 请求本身也会被自己的 tun 抓走，所以 B 能通就等于「中间人完整成立」。
 */
final class SelfTest {

    static final class Result {
        String code = "";
        String detail = "";
        boolean ok;
    }

    private SelfTest() {}

    /** 依次跑三种客户端，拼成给人看的一段话 */
    static String run(Context ctx, String host, int port, long tlsBefore) {
        String url = "https://" + host + ":" + port + "/";
        StringBuilder sb = new StringBuilder();
        sb.append("自检目标 ").append(url).append("\n");

        Result a = probe(ctx, url, 0);
        Result b = probe(ctx, url, 1);
        Result c = probe(ctx, url, 2);

        sb.append("\n[A] 跳过校验    : ").append(a.ok ? a.code + " 通过" : "失败 " + a.detail).append("\n");
        sb.append("[B] 只信我方 CA : ").append(b.ok ? b.code + " 通过" : "失败 " + b.detail).append("\n");
        sb.append("[C] 系统 CA     : ").append(c.ok ? c.code + " 通过" : "失败 " + c.detail).append("\n");

        long tlsAfter = MitmVpnService.TLS_OK;
        boolean viaMitm = tlsAfter > tlsBefore;

        sb.append("\n— 结论 —\n");
        if (!a.ok && !b.ok) {
            sb.append("连跳过校验都连不上：链路没通。先看日志里有没有「SYN 命中」和「上游已接通」。\n");
        } else if (b.ok) {
            sb.append("带完整 CA 校验 + 严格 hostname 的客户端也放行了。\n")
              .append("说明这张证书在它的信任链里，链路被完整解密——只靠 CA 校验防不住中间人。\n")
              .append("要扛住必须在客户端做证书指纹 pinning。\n");
        } else {
            sb.append("B 被拒但 A 通过：证书骗得过「不校验」，骗不过「有校验」。\n")
              .append("若 B 报 hostname 不匹配，说明这个地址不在证书 SAN 里，把地址告诉我重新签。\n");
        }
        if (!c.ok) {
            sb.append("[C] 被拒属正常：伪造证书本来就不在系统信任链里。\n");
        }
        sb.append(viaMitm ? "本次请求确实经过了 MITM（握手计数已增加）。\n"
                          : "注意：握手计数没增加，请求可能没进 tun，结论不可信。\n");
        return sb.toString();
    }

    /** mode 0=跳过校验 1=只信我方 CA 2=系统 CA */
    private static Result probe(Context ctx, String url, int mode) {
        Result r = new Result();
        HttpsURLConnection conn = null;
        try {
            if (mode == 1) {
                SSLSocketFactory f = caFactory(ctx);
                if (f == null) {
                    r.detail = "ca.pem 加载失败";
                    return r;
                }
                conn = (HttpsURLConnection) new URL(url).openConnection();
                conn.setSSLSocketFactory(f);
                conn.setHostnameVerifier(HttpsURLConnection.getDefaultHostnameVerifier());
            } else if (mode == 0) {
                conn = (HttpsURLConnection) new URL(url).openConnection();
                conn.setSSLSocketFactory(trustAll());
                conn.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                    @Override public boolean verify(String h, javax.net.ssl.SSLSession s) {
                        return true;
                    }
                });
            } else {
                conn = (HttpsURLConnection) new URL(url).openConnection();
                conn.setHostnameVerifier(HttpsURLConnection.getDefaultHostnameVerifier());
            }
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            r.code = String.valueOf(code);
            r.ok = code > 0;
            try {
                InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                if (in != null) {
                    byte[] buf = new byte[256];
                    int n = in.read(buf);
                    in.close();
                    if (n > 0) r.detail = new String(buf, 0, n, "UTF-8").replaceAll("\\s+", " ");
                }
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            r.ok = false;
            r.detail = shortMsg(t);
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
        }
        return r;
    }

    private static String shortMsg(Throwable t) {
        List<String> chain = new ArrayList<String>();
        Throwable c = t;
        int guard = 0;
        while (c != null && guard++ < 5) {
            String m = c.getMessage();
            chain.add(c.getClass().getSimpleName() + (m == null ? "" : ": " + m));
            c = c.getCause();
        }
        String all = join(chain, " ← ");
        if (all.length() > 260) all = all.substring(0, 260) + "…";
        return all;
    }

    private static String join(List<String> l, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(l.get(i));
        }
        return sb.toString();
    }

    /** 只信任 assets/ca.pem 这一个根 */
    private static SSLSocketFactory caFactory(Context ctx) {
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            InputStream in = ctx.getAssets().open("ca.pem");
            Certificate ca = cf.generateCertificate(in);
            in.close();
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            ks.setCertificateEntry("certprobe-ca", ca);
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, tmf.getTrustManagers(), null);
            return sc.getSocketFactory();
        } catch (Throwable t) {
            Logx.e("加载 ca.pem 失败：" + t);
            return null;
        }
    }

    private static SSLSocketFactory trustAll() {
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
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, new javax.net.ssl.TrustManager[]{tm}, null);
            return sc.getSocketFactory();
        } catch (Throwable t) {
            return null;
        }
    }
}
