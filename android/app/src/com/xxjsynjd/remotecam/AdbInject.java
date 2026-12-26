package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;
import io.github.muntashirakon.adb.LocalServices;
import io.github.muntashirakon.adb.android.AdbMdns;

/**
 * APP 自己当 ADB 客户端，走无线调试把 Termux 的配置注进去。
 *
 * 为什么必须这么绕：Termux 的 allow-external-apps 控制着「别的 APP 能不能往它里面送命令」，
 * 它默认关着，而这条配置存在 Termux 自己的私有目录里 —— 普通 APP 没有权限写。
 * 有了 ADB 之后用 `run-as com.termux`（官方 GitHub / F-Droid 版是 debuggable）就能写进去。
 */
public final class AdbInject {

    private static AbsAdbConnectionManager mgr;

    private AdbInject() {}

    private static final class Manager extends AbsAdbConnectionManager {
        private final PrivateKey pk;
        private final Certificate cert;
        Manager(PrivateKey pk, Certificate cert) { this.pk = pk; this.cert = cert; }
        @Override protected PrivateKey getPrivateKey() { return pk; }
        @Override protected Certificate getCertificate() { return cert; }
        @Override protected String getDeviceName() { return "CamStream"; }
    }

    private static synchronized AbsAdbConnectionManager manager(Context ctx) throws Exception {
        if (mgr != null) return mgr;
        AdbKey.Cred c = AdbKey.load(ctx);
        Manager m = new Manager(c.key, c.cert);
        m.setApi(30);
        m.setTimeout(15, TimeUnit.SECONDS);
        mgr = m;
        return mgr;
    }

    /** 用 mDNS 找某一类 ADB 服务的 host/port，找不到返回 null */
    private static String[] discover(Context ctx, String type, long timeoutMs) {
        final AtomicReference<String> host = new AtomicReference<>(null);
        final AtomicInteger port = new AtomicInteger(-1);
        final CountDownLatch latch = new CountDownLatch(1);
        AdbMdns mdns;
        try {
            mdns = new AdbMdns(ctx, type, new AdbMdns.OnAdbDaemonDiscoveredListener() {
                @Override public void onPortChanged(InetAddress ha, int p) {
                    if (ha != null) { host.set(ha.getHostAddress()); port.set(p); }
                    latch.countDown();
                }
            });
        } catch (Throwable t) {
            DiagLog.log("mDNS 起不来：" + t);
            return null;
        }
        try {
            mdns.start();
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            DiagLog.log("mDNS 发现异常：" + t);
        } finally {
            try { mdns.stop(); } catch (Throwable ignored) {}
        }
        if (host.get() == null || port.get() <= 0) return null;
        return new String[]{host.get(), String.valueOf(port.get())};
    }

    /** 配对：码是系统「使用配对码配对设备」弹窗里的 6 位数 */
    public static boolean pair(Context ctx, String code, StringBuilder log) throws Exception {
        String[] hp = discover(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 45000);
        if (hp == null) {
            log.append("没在局域网里发现配对端口（无线调试的配对窗口是不是已经关了？它只在开着的时候广播）\n");
            return false;
        }
        log.append("发现配对端口 ").append(hp[0]).append(":").append(hp[1]).append("\n");
        AbsAdbConnectionManager m = manager(ctx);
        m.setHostAddress(hp[0]);
        boolean ok = m.pair(hp[0], Integer.parseInt(hp[1]), code);
        DiagLog.log("ADB 配对 " + (ok ? "成功" : "失败"));
        log.append(ok ? "配对成功\n" : "配对失败\n");
        return ok;
    }

    /** 连接（配对过之后才可能成功） */
    public static boolean connect(Context ctx, StringBuilder log) throws Exception {
        AbsAdbConnectionManager m = manager(ctx);
        if (m.isConnected()) return true;
        boolean ok = m.connectTls(ctx, 20000);
        if (!ok) {
            /* 退一步：无线调试的 TLS 端口有时还没广播出来，直接找配对端口那台机器试一下 */
            String[] hp = discover(ctx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 20000);
            if (hp != null) {
                m.setHostAddress(hp[0]);
                ok = m.connect(hp[0], Integer.parseInt(hp[1]));
            }
        }
        DiagLog.log("ADB 连接 " + (ok ? "成功" : "失败"));
        log.append(ok ? "已连上设备\n" : "连不上设备（可能还没配对，或无线调试被关掉了）\n");
        return ok;
    }

    /** 执行一条 shell 命令，返回输出 */
    public static String shell(Context ctx, String cmd) throws Exception {
        AbsAdbConnectionManager m = manager(ctx);
        AdbStream st = m.openStream(LocalServices.SHELL, cmd);
        try {
            InputStream in = st.openInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            long deadline = System.currentTimeMillis() + 25000;
            while (System.currentTimeMillis() < deadline) {
                n = in.read(buf);
                if (n < 0) break;
                bo.write(buf, 0, n);
                if (st.isClosed() && in.available() <= 0) break;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            try { st.close(); } catch (Throwable ignored) {}
        }
    }

    /** 注入 Termux 配置：打开 allow-external-apps，然后让 Termux 重新加载 */
    public static String injectTermuxConfig(Context ctx) throws Exception {
        String props = "/data/data/com.termux/files/home/.termux/termux.properties";
        String script = "run-as com.termux sh -c '"
                + "D=/data/data/com.termux/files/home/.termux; mkdir -p \"$D\"; T=\"$D/termux.properties\"; "
                + "touch \"$T\"; "
                + "if grep -q \"^allow-external-apps\" \"$T\" 2>/dev/null; then "
                + "sed -i \"s/^allow-external-apps.*/allow-external-apps = true/\" \"$T\"; "
                + "else echo \"allow-external-apps = true\" >> \"$T\"; fi; "
                + "cat \"$T\"'";
        String out = shell(ctx, script);
        DiagLog.log("ADB 注入 Termux 配置：" + out.trim());
        /* 让 Termux 重新读 properties：进程重启后才会把新配置加载进内存 */
        try { shell(ctx, "am force-stop com.termux"); } catch (Throwable ignored) {}
        return out + (out.contains("allow-external-apps = true") ? "\n注入完成 " + props : "\n注入可能失败");
    }

    public static synchronized void close() {
        if (mgr == null) return;
        try { mgr.close(); } catch (Throwable ignored) {}
        mgr = null;
    }
}
