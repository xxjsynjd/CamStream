package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.SocketChannel;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * 本地 TLS 端点。
 *
 * 之前让手写的 TCP 栈自己去驱动 SSLEngine，握手包发出去客户端一个字节都不回——
 * 这条路上变量太多（分段、序号、窗口、校验和），每修一处都只能靠猜。
 *
 * 现在改成：手写 TCP 只负责搬字节，TLS 全部交给标准的 SSLServerSocket 处理。
 * 内核的 TCP 栈负责重传、分段、窗口，我们只在中继层做一次字节搬运。
 */
final class LocalTls {

    interface Listener {
        void onHandshakeOk(String info);
    }

    private SSLServerSocket ss;
    private int port = -1;
    private volatile boolean run = true;
    private final int mode;
    private final String upHost;
    private final int upPort;
    private final MitmVpnService svc;

    LocalTls(MitmVpnService svc, int mode, String upHost, int upPort) {
        this.svc = svc;
        this.mode = mode;
        this.upHost = upHost;
        this.upPort = upPort;
    }

    int start() throws Exception {
        SSLContext sc = Ssl.factory();
        if (sc == null) throw new IllegalStateException("证书装配失败：" + Ssl.error());
        ss = (SSLServerSocket) sc.getServerSocketFactory().createServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 32);
        port = ss.getLocalPort();
        Thread t = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "local-tls");
        t.setDaemon(true);
        t.start();
        Logx.i("本地 TLS 端点在 127.0.0.1:" + port);
        return port;
    }

    int port() {
        return port;
    }

    void stop() {
        run = false;
        try { if (ss != null) ss.close(); } catch (Throwable ignored) {}
    }

    private void loop() {
        while (run) {
            try {
                Socket s = ss.accept();
                Thread t = new Thread(new Handler((SSLSocket) s), "tls-conn");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                if (run) Logx.e("accept 出错：" + t);
                if (!run) break;
            }
        }
    }

    /* ---------------------------------------------------------------- 单条连接 */

    private final class Handler implements Runnable {
        private final SSLSocket s;

        Handler(SSLSocket s) { this.s = s; }

        @Override public void run() {
            try {
                s.setSoTimeout(10000);
                Logx.i("TLS 端点已接受连接，开始握手");
                s.startHandshake();
                String info = s.getSession().getProtocol();
                MitmVpnService.TLS_OK++;
                Logx.ok("✔ TLS 握手完成（" + info + "）客户端接受了这张证书");

                InputStream in = s.getInputStream();
                byte[] buf = new byte[16384];
                int n = in.read(buf);
                Logx.i("TLS 端点收到 " + n + " 字节");
                if (n <= 0) return;
                String head = new String(buf, 0, n, "UTF-8");
                String first = head.split("\r\n")[0];
                Logx.ok("截获明文请求 → " + first);

                if (mode == MitmVpnService.MODE_FAKE) {
                    fake(s);
                    return;
                }
                relay(s, buf, n);
            } catch (Throwable t) {
                String m = String.valueOf(t.getMessage());
                if (t instanceof javax.net.ssl.SSLHandshakeException
                        && m != null && m.indexOf("CERTIFICATE_UNKNOWN") >= 0) {
                    Logx.w("✘ 客户端拒绝了这张证书（它不信任）—— 校验生效的正证");
                } else {
                    Logx.w("TLS 端处理失败：" + t.getClass().getSimpleName() + " " + m);
                }
            } finally {
                try { s.close(); } catch (Throwable ignored) {}
            }
        }

        private void fake(SSLSocket s) throws Exception {
            String json = "{\"ok\":true,\"name\":\"CertProbe-MITM\",\"mitm\":true}";
            byte[] body = json.getBytes("UTF-8");
            OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + body.length
                    + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            out.write(body);
            out.flush();
            Logx.i("已回假响应（" + body.length + " 字节）");
            try { Thread.sleep(60); } catch (Throwable ignored) {}
        }

        /** 真转发：再用一条真 TLS 连上真服务器，双向搬 */
        private void relay(SSLSocket s, byte[] first, int n) throws Exception {
            SSLContext sc = Ssl.client();
            if (sc == null) { fake(s); return; }

            SocketChannel ch = null;
            SSLSocket up = null;
            try {
                ch = SocketChannel.open();
                Socket raw = ch.socket();
                if (!MitmVpnService.bypassTun(svc, raw)) {
                    Logx.e("绕不开 tun，上游会回环，降级为假响应");
                    try { ch.close(); } catch (Throwable ignored) {}
                    fake(s);
                    return;
                }
                ch.configureBlocking(false);
                try {
                    ch.connect(new InetSocketAddress(upHost, upPort));
                } catch (Throwable ignored) {
                    // 非阻塞 connect 的连接失败在 finishConnect 里才抛，这里兜一次
                }
                long deadline = System.currentTimeMillis() + 4000;
                boolean connected = false;
                while (System.currentTimeMillis() <= deadline) {
                    if (ch.finishConnect()) { connected = true; break; }
                    if (!ch.isConnectionPending()) break;   // 已被对端 RST
                    Thread.sleep(40);
                }
                if (!connected) {
                    Logx.e("连不上上游 " + upHost + ":" + upPort + "，降级为假响应");
                    try { ch.close(); } catch (Throwable ignored) {}
                    fake(s);
                    return;
                }
                ch.configureBlocking(true);

                up = (SSLSocket) sc.getSocketFactory()
                        .createSocket(raw, upHost, upPort, true);
                up.startHandshake();
                Logx.ok("✔ 上游已接通 " + upHost + ":" + upPort + "（"
                        + up.getSession().getProtocol() + "）");
            } catch (Throwable t) {
                // 上游没开 / 端口不对 / 上游证书不对——都退回假响应，
                // 不能让异常冒到最外层，那样客户端只会收到一条空连接
                Logx.e("上游 " + upHost + ":" + upPort + " 不可用（"
                        + t.getClass().getSimpleName() + "），回假响应");
                try { if (up != null) up.close(); else if (ch != null) ch.close(); } catch (Throwable ignored) {}
                fake(s);
                return;
            }

            OutputStream upOut = up.getOutputStream();
            upOut.write(first, 0, n);       // 请求原样送过去
            upOut.flush();

            final Socket upRef = up;
            final SSLSocket downRef = s;
            Thread back = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        InputStream uin = upRef.getInputStream();
                        OutputStream dout = downRef.getOutputStream();
                        byte[] b = new byte[8192];
                        int m;
                        while ((m = uin.read(b)) > 0) {
                            dout.write(b, 0, m);
                            dout.flush();
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        try { downRef.close(); } catch (Throwable ignored) {}
                    }
                }
            }, "relay-back");
            back.setDaemon(true);
            back.start();

            // 客户端后续请求 → 上游
            try {
                InputStream din = s.getInputStream();
                byte[] b = new byte[8192];
                int m;
                while ((m = din.read(b)) > 0) {
                    upOut.write(b, 0, m);
                    upOut.flush();
                }
            } catch (Throwable ignored) {
            } finally {
                try { up.close(); } catch (Throwable ignored) {}
            }
        }
    }
}
