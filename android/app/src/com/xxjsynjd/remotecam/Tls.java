package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * 服务端 TLS：用 assets/server.p12 里的自签证书起 SSLServerSocket。
 * 证书指纹（SHA-256）在配对时一起下发，插件做 pinning —— 自签也能防中间人，
 * 因为客户端不是"信任任何证书"，而是"只认这一张"。
 *
 * 私钥不进仓库（构建时生成、.gitignore 掉），所以每个构建的指纹可能不同，
 * 客户端在配对时拿到最新指纹写进 apppair.txt 即可。
 */
public final class Tls {

    public static final String PASS = "camstream";
    public static final String ASSET = "server.p12";
    /** 指纹只落在 APP 私有目录（/data/data/<pkg>/files/），公共目录不再留痕 */
    public static final String FINGERPRINT_NAME = "server.sha256";

    private static SSLContext ctx;
    private static String fp;

    private Tls() {}

    public static synchronized SSLContext context(Context c) throws Exception {
        if (ctx != null) return ctx;
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = c.getAssets().open(ASSET);
        try {
            ks.load(in, PASS.toCharArray());
        } finally {
            in.close();
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASS.toCharArray());
        SSLContext sc = SSLContext.getInstance("TLSv1.2");
        sc.init(kmf.getKeyManagers(), null, null);
        ctx = sc;
        return ctx;
    }

    /** 证书 SHA-256 指纹（去掉冒号、全小写），配对时下发给客户端做 pinning */
    public static synchronized String fingerprint(Context c) {
        if (fp != null) return fp;
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            InputStream in = c.getAssets().open(ASSET);
            String alias;
            try {
                ks.load(in, PASS.toCharArray());
            } finally {
                in.close();
            }
            alias = ks.aliases().hasMoreElements() ? ks.aliases().nextElement() : null;
            if (alias == null) return null;
            X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(cert.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            fp = sb.toString();
            try {
                File f = new File(c.getFilesDir(), FINGERPRINT_NAME);
                /* 老版本写在 /sdcard，顺手清掉 */
                File legacy = new File(CamManifest.DIR + "/server.sha256");
                if (legacy.exists()) legacy.delete();
                f.getParentFile().mkdirs();
                FileOutputStream o = new FileOutputStream(f);
                o.write((fp + "\n").getBytes("UTF-8"));
                o.close();
            } catch (Exception ignored) {
            }
            DiagLog.log("TLS 证书指纹：" + fp);
            return fp;
        } catch (Exception e) {
            DiagLog.log("读取证书指纹失败：" + e);
            return null;
        }
    }
}
