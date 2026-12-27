package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import android.content.Intent;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;


/**
 * 最小 VPN + 用户态 TCP + TLS 中间人。
 *
 * 为什么非要有 TCP 栈：VpnService 只给一个 tun 设备，里面流的是 IP 包。
 * TLS 本身交给本地 SSLServerSocket，这里只做 IP/TCP 的拆解和字节搬运。
 * 这一版只实现够用的一条：目标 IP + 目标端口，不处理分片、不做拥塞控制，
 * 但会正确处理 SYN 重传、乱序丢弃、FIN 收尾——局域网里测 TLS 够了。
 */
public class MitmVpnService extends VpnService implements Runnable {

    public static volatile MitmVpnService inst;

    static final String EXTRA_IP = "ip";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_MODE = "mode";
    static final int MODE_RELAY = 1;    // 真转发：两头都接，客户端毫无察觉
    static final int MODE_FAKE = 2;     // 假响应：只证明它连了，不改内容
    private int mode = MODE_RELAY;

    private static final int MTU = 1500;
    private static final byte FIN = 0x01, SYN = 0x02, RST = 0x04, PSH = 0x08, ACK = 0x10;

    private ParcelFileDescriptor tun;
    private Thread worker;
    private volatile boolean running;
    private FileChannel in, out;

    private String targetIp = "192.168.0.100";
    private int targetPort = 12569;
    private int netIp, netMask = 0xffffffff, netPrefix = 32;

    // 收包统计：没结果时先看这里，能一眼分清「没包进来」和「包进来了没命中」
    static volatile long TLS_OK;
    private long cIn, cHit, cSyn, cData;
    private long lastStat;

    private final Map<Integer, Conn> conns = new HashMap<Integer, Conn>();
    private LocalTls localTls;
    private int localTlsPort = -1;

    // 双闸门：并发会话数 + 每秒新建数。任何回环/风暴都会在第一秒被掐住
    private static final int MAX_CONN = 24;
    private static final int MAX_NEW_PER_SEC = 4;
    private long winStart;
    private int winCount;

    private boolean gate() {
        long now = System.currentTimeMillis();
        if (now - winStart > 1000) {
            winStart = now;
            winCount = 0;
        }
        if (conns.size() >= MAX_CONN) {
            Logx.w("会话数已达上限 " + MAX_CONN + "，新 SYN 直接拒绝");
            return false;
        }
        if (winCount >= MAX_NEW_PER_SEC) {
            Logx.w("这一秒新建连接过多（疑似回环），拒绝新 SYN");
            return false;
        }
        winCount++;
        return true;
    }

    /* ------------------------------------------------------------------ 生命周期 */

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String ip = intent.getStringExtra(EXTRA_IP);
            int port = intent.getIntExtra(EXTRA_PORT, 12569);
            if (ip != null && ip.length() > 0) targetIp = ip;
            targetPort = port >= 0 ? port : 0;   // 0 = 任意端口
            mode = intent.getIntExtra(EXTRA_MODE, MODE_RELAY);
        }
        inst = this;
        Logx.init(getApplicationContext());
        startMitm();
        return START_STICKY;
    }

    private void startMitm() {
        if (running) return;
        try {
            parseRoute(targetIp);
            Logx.i("构造 VPN：目标 " + int2ip(netIp) + "/" + netPrefix
                    + "  端口 " + (targetPort == 0 ? "任意" : String.valueOf(targetPort))
                    + "  MTU " + MTU);

            Builder b = new Builder();
            b.setSession("CertProbe MITM");
            b.addAddress("10.111.0.2", 32);
            b.addRoute(int2ip(netIp), netPrefix);   // 支持 192.168.0.0/24 这种整段劫持
            b.setMtu(MTU);
            b.setBlocking(true);
            try {
                tun = b.establish();
            } catch (Throwable t) {
                Logx.e("establish() 抛异常：" + t);
                stopSelf();
                return;
            }
            if (tun == null) {
                Logx.e("establish() 返回 null：系统没给 tun，通常是别的 VPN 正占着，或没授权");
                stopSelf();
                return;
            }
            Logx.ok("tun 已建立 fd=" + tun.getFd());
            // TLS 交给标准 SSLServerSocket，手写 TCP 只搬字节
            localTls = new LocalTls(this, mode, int2ip(netIp), targetPort);
            try {
                localTlsPort = localTls.start();
            } catch (Throwable t) {
                Logx.e("本地 TLS 端点启动失败：" + t);
                stopSelf();
                return;
            }

            in = new FileInputStream(tun.getFileDescriptor()).getChannel();
            out = new FileOutputStream(tun.getFileDescriptor()).getChannel();
            running = true;
            worker = new Thread(this, "mitm-tun");
            worker.setDaemon(true);
            worker.start();

            Thread beat = new Thread(new Runnable() {
                @Override public void run() {
                    int tick = 0;
                    while (running) {
                        try { Thread.sleep(3000); } catch (Throwable ignored) {}
                        if (!running) break;
                        tick++;
                        Logx.i("运行中 " + (tick * 3) + "s  tun=" + (tun != null ? "开" : "关")
                                + "  收包=" + cIn + " 命中=" + cHit + " SYN=" + cSyn
                                + " 数据包=" + cData + " 握手成功=" + TLS_OK
                                + " 会话=" + conns.size());
                    }
                }
            }, "mitm-beat");
            beat.setDaemon(true);
            beat.start();
            Logx.i("MITM 已启动，劫持 " + targetIp
                    + (targetPort == 0 ? " 任意端口" : ":" + targetPort)
                    + "  模式=" + (mode == MODE_RELAY ? "真转发(relay)" : "假响应(fake)"));
        } catch (Throwable t) {
            Logx.e("启动失败：" + t);
            stopSelf();
        }
    }

    @Override
    public void onRevoke() {
        stopMitm();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopMitm();
        inst = null;
        super.onDestroy();
    }

    private void stopMitm() {
        running = false;
        if (localTls != null) { localTls.stop(); localTls = null; }
        try { if (tun != null) tun.close(); } catch (Throwable ignored) {}
        tun = null;
        for (Conn c : new java.util.ArrayList<Conn>(conns.values())) c.close();
        conns.clear();
        Logx.i("MITM 已停止");
    }

    /* ------------------------------------------------------------------ 主循环 */

    @Override
    public void run() {
        ByteBuffer pkt = ByteBuffer.allocate(MTU + 64);
        byte[] buf = new byte[MTU + 64];
        while (running) {
            try {
                pkt.clear();
                int n = in.read(pkt);
                if (n <= 0) continue;
                pkt.flip();
                pkt.get(buf, 0, n);
                onPacket(buf, n);
            } catch (Throwable t) {
                if (running) Logx.e("读 tun 出错：" + t);
                break;
            }
        }
    }

    private void onPacket(byte[] p, int n) {
        if (n < 20) return;
        int vihl = p[0] & 0xff;
        if ((vihl >> 4) != 4) return;                 // 只处理 IPv4
        int ihl = (vihl & 0x0f) * 4;
        if (n < ihl + 20) return;
        cIn++;
        if ((p[9] & 0xff) != 6) { stat(); return; }    // 只处理 TCP
        int totalLen = ((p[2] & 0xff) << 8) | (p[3] & 0xff);
        if (totalLen > n) totalLen = n;

        int srcIp = ip2int(p, 12);
        int dstIp = ip2int(p, 16);
        int off = ihl;
        int sport = ((p[off] & 0xff) << 8) | (p[off + 1] & 0xff);
        int dport = ((p[off + 2] & 0xff) << 8) | (p[off + 3] & 0xff);

        if ((dstIp & netMask) != netIp || (targetPort != 0 && dport != targetPort)) {
            // 进了 tun 但不是要测的：回 RST，别让客户端干等
            if ((p[off + 13] & SYN) != 0 || (p[off + 13] & 0xff) == 0) {
                Conn tmp = new Conn();
                tmp.clientIp = srcIp;
                tmp.clientPort = sport;
                tmp.dstIp = dstIp;
                tmp.dstPort = dport;
                sendTcp(tmp, RST | ACK, null);
            }
            stat();
            return;
        }
        cHit++;

        long seq = u32(p, off + 4);
        int flags = p[off + 13] & 0xff;
        int doff = ((p[off + 12] & 0xff) >> 4) * 4;
        int payloadLen = totalLen - ihl - doff;
        byte[] payload = null;
        if (payloadLen > 0) {
            payload = new byte[payloadLen];
            System.arraycopy(p, ihl + doff, payload, 0, payloadLen);
        }

        long key = ((long) dstIp << 20) ^ (sport & 0xffff);
        Conn c = conns.get((int) key);

        if ((flags & SYN) != 0 && c != null) {
            // 客户端重传 SYN：必须补一个 SYN-ACK，否则它会一直重传到超时
            sendTcp(c, SYN | ACK, null);
            stat();
            return;
        }

        if ((flags & SYN) != 0 && c == null) {
            if (!gate()) {
                Conn no = new Conn();
                no.clientIp = srcIp;
                no.clientPort = sport;
                no.dstIp = dstIp;
                no.dstPort = dport;
                sendTcp(no, RST | ACK, null);
                stat();
                return;
            }
            c = new Conn();
            c.clientIp = srcIp;
            c.clientPort = sport;
            c.dstIp = dstIp;
            c.dstPort = dport;
            c.key = (int) key;
            c.rcvNxt = (seq + 1) & 0xffffffffL;
            c.sndNxt = (int) (System.nanoTime() & 0x7fffffff);
            if (localTlsPort <= 0) {
                Logx.e("本地 TLS 端点没起来，直接 RST");
                sendTcp(c, RST | ACK, null);
                stat();
                return;
            }
            conns.put((int) key, c);
            cSyn++;
            Logx.i("SYN 命中 → " + int2ip(dstIp) + ":" + dport
                    + "（来自 " + int2ip(srcIp) + ":" + sport + "）");
            sendTcp(c, SYN | ACK, null);
            c.connectLocal(this);
            stat();
            return;
        }
        if (c == null) {
            Conn tmp = new Conn();
            tmp.clientIp = srcIp;
            tmp.clientPort = sport;
            tmp.dstIp = dstIp;
            tmp.dstPort = dport;
            tmp.sndNxt = (int) (System.nanoTime() & 0x7fffffff);
            sendTcp(tmp, RST | ACK, null);
            stat();
            return;
        }

        if ((flags & RST) != 0) {
            conns.remove((int) key);
            Logx.i("客户端 RST，会话结束 " + int2ip(dstIp) + ":" + dport);
            stat();
            return;
        }

        if (payloadLen > 0) {
            if (seq != c.rcvNxt) {
                sendTcp(c, ACK, null);        // 乱序/重传：催对端重发，不缓存
                stat();
                return;
            }
            c.rcvNxt = (c.rcvNxt + payloadLen) & 0xffffffffL;
            cData++;
            c.pushUp(payload);
        }

        if ((flags & FIN) != 0) {
            c.rcvNxt = (c.rcvNxt + 1) & 0xffffffffL;
            sendTcp(c, FIN | ACK, null);
            c.close();
            conns.remove((int) key);
            Logx.i("会话结束（FIN）" + int2ip(dstIp) + ":" + dport);
        }
        stat();
    }

    /** 每 3 秒把计数打一行，界面不刷屏但能看出有没有流量 */
    private void stat() {
        // 计数交给心跳线程统一输出，这里不刷屏
    }

    /* ------------------------------------------------------------------ 发包 */

    /** MSS 留余量：MTU 1500 - IP 20 - TCP 20，再给选项一点空间 */
    private static final int MSS = 1400;

    /**
     * 发一个 TCP 段。超过 MSS 自动拆包。
     *
     * 超过 MSS 必须拆：写进 tun 的包一旦超过 MTU 就会被内核丢弃，客户端只会看到
     * 数据缺一截，表现为握手或响应卡死。
     */
    void sendTcp(Conn c, int flags, byte[] payload) {
        int len = payload == null ? 0 : payload.length;
        if (len <= MSS) {
            sendOne(c, flags, payload, 0, len);
            return;
        }
        int off = 0;
        while (off < len) {
            int n = Math.min(MSS, len - off);
            boolean last = (off + n) >= len;
            int f = last ? flags : ((flags & ~PSH) | ACK);
            sendOne(c, f, payload, off, n);
            off += n;
        }
    }

    private void sendOne(Conn c, int flags, byte[] payload, int off, int len) {
        try {
            int total = 20 + 20 + len;
            byte[] p = new byte[total];

            p[0] = 0x45;
            p[2] = (byte) (total >> 8);
            p[3] = (byte) total;
            p[8] = 64;
            p[9] = 6;
            int2ip(p, 12, c.dstIp);
            int2ip(p, 16, c.clientIp);
            checksumIp(p, 20);

            int o = 20;
            p[o] = (byte) (c.dstPort >> 8);
            p[o + 1] = (byte) c.dstPort;
            p[o + 2] = (byte) (c.clientPort >> 8);
            p[o + 3] = (byte) c.clientPort;
            u32(p, o + 4, c.sndNxt);
            u32(p, o + 8, (int) (c.rcvNxt & 0xffffffffL));
            p[o + 12] = 0x50;
            p[o + 13] = (byte) flags;
            p[o + 14] = (byte) 0xff;
            p[o + 15] = (byte) 0xff;
            // 必须先把载荷拷进包体，再算校验和——顺序颠倒过，代价是整整八轮排查
            if (len > 0) {
                System.arraycopy(payload, off, p, 40, len);
                c.sndNxt = (c.sndNxt + len) & 0x7fffffff;
            }
            checksumTcp(p, o, total - 20, c.clientIp);

            if ((flags & (SYN | FIN)) != 0) c.sndNxt = (c.sndNxt + 1) & 0x7fffffff;

            synchronized (out) {
                ByteBuffer bb = ByteBuffer.wrap(p);
                while (bb.hasRemaining()) {
                    int w = out.write(bb);
                    if (w <= 0) {
                        Logx.e("tun 写入中断，剩余 " + bb.remaining() + " 字节");
                        break;
                    }
                }
            }
        } catch (Throwable t) {
            Logx.e("发包失败：" + t);
        }
    }

    /* ------------------------------------------------------------------ 会话 */

    /**
     * 一条被劫持的 TCP 连接。
     *
     * 它只做一件事：把客户端发出的字节原样送进本地 TLS 端点，再把端点吐出的字节
     * 封装成 TCP 段送回去。TLS 握手、分段、重传全部由标准实现和内核负责。
     */
    class Conn {
        int clientIp;
        int clientPort;
        int dstIp;
        int dstPort;
        int key;
        long rcvNxt;
        int sndNxt;

        private Socket up;
        private OutputStream upOut;
        private volatile boolean upReady, upDead;

        private final java.util.ArrayList<byte[]> upQ = new java.util.ArrayList<byte[]>();

        /** 连本机那个 TLS 端点（loopback 不进 tun，无需 protect） */
        void connectLocal(final MitmVpnService svc) {
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        Socket so = new Socket();
                        so.connect(new java.net.InetSocketAddress(
                                java.net.InetAddress.getByName("127.0.0.1"),
                                svc.localTlsPort), 3000);
                        so.setTcpNoDelay(true);
                        up = so;
                        upOut = so.getOutputStream();
                        Logx.i("本地端点已连上 " + dstPort + " → 127.0.0.1:" + svc.localTlsPort);
                        synchronized (upQ) {
                            for (int i = 0; i < upQ.size(); i++) upOut.write(upQ.get(i));
                            upQ.clear();
                            upReady = true;
                        }
                        upOut.flush();

                        InputStream in = so.getInputStream();
                        byte[] b = new byte[8192];
                        int n;
                        long total = 0;
                        while ((n = in.read(b)) > 0) {
                            total += n;
                            byte[] chunk = new byte[n];
                            System.arraycopy(b, 0, chunk, 0, n);
                            svc.sendTcp(Conn.this, ACK | PSH, chunk);
                        }
                        Logx.i("本地端点读回共 " + total + " 字节");
                    } catch (Throwable t) {
                        if (!upDead) Logx.e("本地端点转发失败：" + t);
                    } finally {
                        upDead = true;
                        try { if (up != null) up.close(); } catch (Throwable ignored) {}
                        try { Thread.sleep(1200); } catch (Throwable ignored) {}
                        svc.conns.remove(key);
                    }
                }
            }, "fwd-" + dstPort);
            t.setDaemon(true);
            t.start();
        }

        /** 客户端字节入队，绝不阻塞 tun 线程 */
        void pushUp(byte[] d) {
            synchronized (upQ) {
                if (upReady && upOut != null && !upDead) {
                    try {
                        upOut.write(d);
                        upOut.flush();
                    } catch (Throwable t) {
                        upDead = true;
                    }
                    return;
                }
                if (upQ.size() >= 128) upQ.remove(0);
                upQ.add(d);
                Logx.i("端点未就绪，暂存 " + d.length + " 字节（队列 " + upQ.size() + "）");
            }
        }

        void close() {
            upDead = true;
            try { if (up != null) up.close(); } catch (Throwable ignored) {}
        }
    }

    /** 让一个 socket 绕过自己的 tun：protect 不行就按网络绑定 */
    static boolean bypassTun(MitmVpnService svc, java.net.Socket raw) {
        try {
            if (svc.protect(raw)) return true;
        } catch (Throwable t) {
            Logx.w("protect 抛异常：" + t);
        }
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    svc.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                for (android.net.Network n : cm.getAllNetworks()) {
                    android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc == null) continue;
                    if (nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue;
                    if (!nc.hasCapability(
                            android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                    n.bindSocket(raw);
                    return true;
                }
            }
        } catch (Throwable t) {
            Logx.w("bindSocket 失败：" + t);
        }
        return false;
    }

    /* ------------------------------------------------------------------ 工具 */

    private void parseRoute(String spec) {
        try {
            if (spec.contains("/")) {
                String[] a = spec.split("/");
                netPrefix = Integer.parseInt(a[1].trim());
                if (netPrefix < 0 || netPrefix > 32) netPrefix = 32;
                netMask = netPrefix == 0 ? 0 : (0xffffffff << (32 - netPrefix));
                netIp = ip2int(a[0].trim()) & netMask;
            } else {
                netPrefix = 32;
                netMask = 0xffffffff;
                netIp = ip2int(spec);
            }
        } catch (Throwable t) {
            Logx.e("目标地址解析失败：" + t);
            netPrefix = 32;
            netMask = 0xffffffff;
            netIp = ip2int(spec);
        }
    }

    static int ip2int(String s) {
        try {
            byte[] b = InetAddress.getByName(s).getAddress();
            return ip2int(b, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    static int ip2int(byte[] b, int off) {
        return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16)
                | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
    }

    static void int2ip(byte[] b, int off, int v) {
        b[off] = (byte) (v >> 24);
        b[off + 1] = (byte) (v >> 16);
        b[off + 2] = (byte) (v >> 8);
        b[off + 3] = (byte) v;
    }

    static String int2ip(int v) {
        return ((v >> 24) & 0xff) + "." + ((v >> 16) & 0xff) + "."
                + ((v >> 8) & 0xff) + "." + (v & 0xff);
    }

    static long u32(byte[] p, int off) {
        return ((long) (p[off] & 0xff) << 24 | (p[off + 1] & 0xff) << 16
                | (p[off + 2] & 0xff) << 8 | (p[off + 3] & 0xff)) & 0xffffffffL;
    }

    static void u32(byte[] p, int off, int v) {
        p[off] = (byte) (v >> 24);
        p[off + 1] = (byte) (v >> 16);
        p[off + 2] = (byte) (v >> 8);
        p[off + 3] = (byte) v;
    }

    static void checksumIp(byte[] p, int len) {
        p[10] = 0;
        p[11] = 0;
        long sum = 0;
        for (int i = 0; i < len; i += 2) {
            sum += ((p[i] & 0xff) << 8) | (p[i + 1] & 0xff);
        }
        while ((sum >> 16) != 0) sum = (sum & 0xffff) + (sum >> 16);
        int c = (int) (~sum) & 0xffff;
        p[10] = (byte) (c >> 8);
        p[11] = (byte) c;
    }

    /** TCP 校验和要带伪头部：src/dst/proto/len */
    static void checksumTcp(byte[] p, int tcpOff, int tcpLen, int dstIp) {
        p[tcpOff + 16] = 0;
        p[tcpOff + 17] = 0;
        long sum = 0;
        // 伪头部
        sum += ((p[12] & 0xff) << 8) | (p[13] & 0xff);
        sum += ((p[14] & 0xff) << 8) | (p[15] & 0xff);
        sum += ((p[16] & 0xff) << 8) | (p[17] & 0xff);
        sum += ((p[18] & 0xff) << 8) | (p[19] & 0xff);
        sum += 6;
        sum += tcpLen;
        for (int i = 0; i < tcpLen; i += 2) {
            int hi = p[tcpOff + i] & 0xff;
            int lo = (i + 1 < tcpLen) ? (p[tcpOff + i + 1] & 0xff) : 0;
            sum += (hi << 8) | lo;
        }
        while ((sum >> 16) != 0) sum = (sum & 0xffff) + (sum >> 16);
        int c = (int) (~sum) & 0xffff;
        p[tcpOff + 16] = (byte) (c >> 8);
        p[tcpOff + 17] = (byte) c;
    }
}
