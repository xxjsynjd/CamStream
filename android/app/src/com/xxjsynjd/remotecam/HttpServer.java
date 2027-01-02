package com.xxjsynjd.remotecam;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.net.ssl.SSLContext;

/**
 * 管理面 + 数据面合一的 HTTP 服务。
 *
 *   GET /             管理界面（assets/index.html）
 *   GET /licenses     开放源代码许可（assets/licenses.html）
 *   GET /video        MJPEG 流（OBS 的「远端摄像头」源就拉这个）
 *   GET /snapshot     单张 JPEG
 *   GET /api/status   运行状态 JSON
 *   GET /api/config   改参数（cam / preset / quality / port）
 */
public class HttpServer {

    private static final String TAG = "CamStream";

    public interface Host {
        byte[] latestFrame();

        /** 一帧写完后的实际耗时，供动态码率调画质 */
        void noteSend(boolean second, int bytes, long ms);
        long frameSeq();
        /** 双采集第二路的帧（没有第二路时为 null） */
        byte[] latestFrame2();
        long frameSeq2();
        String statusJson();
        boolean checkCamPass(String given);
        boolean hasConsolePass();
        String deviceName();
        String setDeviceName(String n);
        boolean checkConsolePass(String given);
        String setConsolePass(String pass, boolean clear);
        String setCamPass(String pass, boolean clear);
        String remoteMode();
        String setRemoteMode(String mode);
        String saveConfig();
        String reloadService();
        /** 拉起系统原生锁屏验证，返回 {"state":"pending"} */
        String guardRequest();
        /** 当前验证状态：pending / ok / deny + 一次性令牌 */
        String guardState();
        /** 核销一次性令牌（重置口令用） */
        boolean guardConsume(String token);
        String applyConfig(String cam, String preset, String quality, String port,
                          String mode, String fps, String rot, String source, String dvdDir,
                          String dual, String cam2, String rot2);

        void pickFolder();

        String applyConfig(String cam, String preset, String quality, String port,
                          String mode, String fps, String rot);
        String logTail(int maxChars);
        boolean requestStop();
        /** 摄像头列表 JSON（含 USB/外接相机），供网页与 OBS 插件做设备下拉 */
        String camerasJson();
        /** 单信号：场景里某一路源的原始帧（cam = 摄像头） */
        byte[] sceneSourceFrame(String inst);
        /** 当前曲目元数据（歌名/歌手/专辑/有没有封面） */
        String nowJson();
        /** 按设置决定要不要把当前曲目信息烧进这一帧；关着就原样返回 */
        byte[] npFrame(byte[] frame);
        /** 当前曲目封面原始字节；没有返回 null */
        byte[] nowCover();
        /** 控制命令：freeze/unfreeze/zoom/zoomin/zoomout/shot/record_start/record_stop/state */
        String control(String op, String arg);
        /** 手机媒体播放器（APP / 网页 / CLI 共用） */
        Player player();
        Context context();
        /** 账号库：登录、建号、每账号摄像头配置 */
        Users users();
        /** 登录成功后把该账号的摄像头配置应用到设备 */
        void applyUserProfile(String name);
        /** 把设备当前生效的摄像头参数写回该账号 */
        void captureUserProfile(String name);
    }

    private final Host host;
    private final AtomicInteger clients = new AtomicInteger();
    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public HttpServer(Host host) {
        this.host = host;
    }

    public int clientCount() { return clients.get(); }

    private ServerSocket plainSocket;

    /** 主端口最终是不是 HTTPS（老 ROM 上 PKCS12 可能让 TLS 起不来，回落明文） */
    public static volatile boolean tlsOn = false;

    public void start(int port) {
        stop();
        running = true;
        boolean tls = false;

        /* 主端口：优先 HTTPS（自签证书 + 客户端 pinning） */
        try {
            SSLContext sc = Tls.context(host.context());
            serverSocket = (ServerSocket) sc.getServerSocketFactory().createServerSocket(port);
            serverSocket.setReuseAddress(true);
            tls = true;
            tlsOn = true;
            DiagLog.log("HTTPS 已监听 :" + port + "（证书指纹 " + Tls.fingerprint(host.context()) + "）");
        } catch (Exception e) {
            tlsOn = false;
            Log.e(TAG, "HTTPS 起不来，回落明文: " + e);
            DiagLog.log("HTTPS 起不来，回落明文: " + e);
            try {
                serverSocket = new ServerSocket(port);
                serverSocket.setReuseAddress(true);
            } catch (Exception e2) {
                Log.e(TAG, "监听 " + port + " 失败: " + e2);
                running = false;
                return;
            }
        }
        acceptThread = spawnAccept(serverSocket, "https-accept");

        /* 兼容明文端口 port-1：还没升级 TLS 的老客户端不至于断掉 */
        if (tls && port > 1024) {
            try {
                plainSocket = new ServerSocket(port - 1);
                plainSocket.setReuseAddress(true);
                spawnAccept(plainSocket, "http-accept");
                DiagLog.log("兼容明文端口已监听 :" + (port - 1));
            } catch (Exception e) {
                Log.w(TAG, "明文兼容端口没起来: " + e);
            }
        }
    }

    private Thread spawnAccept(final ServerSocket ss, String name) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running && ss != null && !ss.isClosed()) {
                    try {
                        final Socket s = ss.accept();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                handle(s);
                            }
                        }, name + "-client").start();
                    } catch (Exception e) {
                        if (running) Log.w(TAG, name + " accept 异常: " + e);
                    }
                }
            }
        }, name);
        t.start();
        return t;
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {
        }
        try {
            if (plainSocket != null) plainSocket.close();
        } catch (Exception ignored) {
        }
        serverSocket = null;
        plainSocket = null;
    }

    /**
     * 取流 / 取声共用的设备授权闸门（和 /video 同一套判据）：
     * 站点规则 ALLOW 直接放、DENY 直接拒，其余交给 AuthPrompt 问用户（弹授权框）。
     * 关键点：清单（X-Cam-Manifest）是客户端自己写的一段 XML，谁都能造，绝不能单独当凭据。
     */
    private boolean deviceAllowed(Socket s, String ip, String ua, String appId) {
        if (isLoopback(ip)) return true;
        int rule = Rules.evaluate(Rules.IN, ip, s.getLocalPort(), ua);
        if (rule == Rules.DENY) return false;
        if (rule == Rules.ALLOW) return true;
        return AuthPrompt.decide(host.context(), ip, ua, appId) == Acl.ALLOW;
    }

    private boolean isLoopback(String ip) {
        return "127.0.0.1".equals(ip) || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip)
                || (ip != null && ip.startsWith("127."));
    }

    /**
     * 写操作与敏感信息的门槛：本机回环、网页令牌、配置口令、已配对客户端的签名，四选一。
     * 以前这些接口有的裸奔（/api/ctl、/api/stop、/api/log），有的只看可伪造的清单，现在统一收口。
     */
    private boolean operatorAuthorized(String ip, String webTok, String camPass,
                                       String appId, String path, String sig) {
        if (isLoopback(ip)) return true;
        if (WebAuth.check(webTok)) return true;
        if (host.checkCamPass(camPass)) return true;
        String tag = AppId.tag(appId);
        return PairStore.paired(tag) && SigCheck.verify(tag, path, sig) == SigCheck.OK;
    }

    /** 402 不用，用 401：网页控制台见到 401 会自动弹登录框重试 */
    private void deny401(Socket s, String why) throws Exception {
        byte[] b = ("{\"error\":\"" + why + "\"}").getBytes("UTF-8");
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.0 401 Unauthorized\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Connection: close\r\n\r\n").getBytes("UTF-8"));
        out.write(b);
        out.flush();
    }

    private void denyJson(Socket s, String why) throws Exception {
        send(s, "application/json; charset=utf-8",
                ("{\"error\":\"" + why + "\"}").getBytes("UTF-8"), true);
    }

    private void handle(Socket s) {
        clients.incrementAndGet();
        try {
            s.setTcpNoDelay(true);
            InputStream in = s.getInputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line = r.readLine();
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String path = parts[1];

            // 收请求头：需要 User-Agent 来区分「哪个设备上的哪个程序」
            String ua = "";
            String manifHeader = null;
            String camPass = null;
            String webTok = null;
            String appId = null;
            String sigHeader = null;
            String token = null;
            String h;
            while ((h = r.readLine()) != null && h.length() > 0) {
                int ci = h.indexOf(':');
                if (ci <= 0) continue;
                String name = h.substring(0, ci).trim();
                String value = h.substring(ci + 1).trim();
                if ("user-agent".equalsIgnoreCase(name)) ua = value;
                else if ("x-cam-manifest".equalsIgnoreCase(name)) manifHeader = value;
                else if (AppId.HEADER.equalsIgnoreCase(name)) appId = value;
                else if (SigCheck.HEADER.equalsIgnoreCase(name)) sigHeader = value;
                else if ("x-cam-pass".equalsIgnoreCase(name)) camPass = value;
                else if (WebAuth.HEADER.equalsIgnoreCase(name)) webTok = value;
                else if ("x-cam-token".equalsIgnoreCase(name)) token = value;
            }
            String ip = "?";
            try {
                if (s.getInetAddress() != null) ip = s.getInetAddress().getHostAddress();
            } catch (Exception ignored) {
            }

            String route = path;
            String query = "";
            int q = path.indexOf('?');
            if (q >= 0) {
                route = path.substring(0, q);
                query = path.substring(q + 1);
            }
            String manif = manifHeader;
            if (manif == null) manif = pctDecode(queryValue(query, "m"));
            if (token == null) token = queryValue(query, "tk");

            /* 账号令牌：这次请求是谁 */
            Users users = host.users();
            String cfgUser = users == null ? null : users.userOf(token);
            boolean loopback = "127.0.0.1".equals(ip) || "::1".equals(ip)
                    || "0:0:0:0:0:0:0:1".equals(ip);

            // 远程配置模式闸门：只拦 /api/*，不碰 /video /snapshot（OBS 本机拉流照旧）
            // /api/audio 是只读音频流、跟 /video 同性质（仍要清单），私网直连时放行，
            // 免得为了听手机上播的歌还得把整台机的远程配置打开
            boolean audioStreamRoute = "/api/audio".equals(route)
                    || "/api/mic".equals(route)
                    || "/api/now".equals(route)      /* 当前曲目元数据：只读，给 OBS 浏览器源用 */
                    || "/api/cover".equals(route);   /* 当前曲目封面：只读 */
            if (route.startsWith("/api/") && !(audioStreamRoute && isPrivateIp(ip))) {
                boolean loop = "127.0.0.1".equals(ip) || "::1".equals(ip)
                        || "0:0:0:0:0:0:0:1".equals(ip);
                String rmode = host.remoteMode();
                if (!loop) {
                    if ("https".equals(rmode)) {
                        if (!isPrivateIp(ip)) {
                            DiagLog.log("远程配置拒绝（非私网）：" + ip);
                            send(s, "text/plain; charset=utf-8",
                                    "private network only".getBytes("UTF-8"), true);
                            return;
                        }
                    } else if (!"ssh".equals(rmode) || true) {
                        DiagLog.log("远程配置已关闭（" + rmode + "）：" + ip);
                        send(s, "text/plain; charset=utf-8",
                                ("remote config disabled (" + rmode
                                        + "); use ssh -L or enable https mode").getBytes("UTF-8"), true);
                        return;
                    }
                }
            }

            if ("/".equals(route) || "/index.html".equals(route)) {
                byte[] html = readAsset("index.html");
                send(s, "text/html; charset=utf-8", html, false);
            } else if ("/console".equals(route) || "/console.html".equals(route)) {
                /* 已合并进主页面，统一入口 */
                byte[] html = readAsset("index.html");
                send(s, "text/html; charset=utf-8", html, false);
            } else if ("/manual".equals(route) || "/manual.html".equals(route)) {
                /* 使用说明：正文与资源分开（图 27 张、演示视频 2 段各自成文件），
                   浏览器按需加载，不会再因为一次性解码几十张大图把进程拖死；
                   网页控制台顶部有入口 */
                send(s, "text/html; charset=utf-8", readAsset("manual.html"), false);
            } else if (route.startsWith("/manual-img/") || route.startsWith("/manual-media/")) {
                /* 说明书附带资源：只允许读这个前缀，别的一律不放行 */
                String rel = route.substring(1);
                if (rel.contains("..") || rel.contains("\\")) {
                    send(s, "text/plain; charset=utf-8", "bad path".getBytes("UTF-8"), true);
                    return;
                }
                byte[] b;
                try {
                    b = readAsset(rel);
                } catch (Exception e) {
                    b = null;
                }
                if (b == null || b.length == 0) {
                    send(s, "text/plain; charset=utf-8", "not found".getBytes("UTF-8"), true);
                    return;
                }
                String mime = rel.endsWith(".mp4") ? "video/mp4"
                        : (rel.endsWith(".png") ? "image/png" : "image/jpeg");
                send(s, mime, b, false);
            } else if ("/nowplaying".equals(route) || "/nowplaying.html".equals(route)) {
                /* 给 OBS 的「浏览器源」用：透明背景，只显示当前曲目的封面与文字 */
                byte[] html = readAsset("nowplaying.html");
                send(s, "text/html; charset=utf-8", html, false);
            } else if ("/api/now".equals(route)) {
                send(s, "application/json; charset=utf-8",
                        host.nowJson().getBytes("UTF-8"), true);
            } else if ("/api/cover".equals(route)) {
                byte[] cov = host.nowCover();
                if (cov == null || cov.length == 0) {
                    send(s, "text/plain; charset=utf-8", "no cover".getBytes("UTF-8"), false);
                } else {
                    /* 封面可能是 PNG（FLAC 常见），按头两字节认一下 */
                    boolean png = cov.length > 2 && (cov[0] & 0xff) == 0x89
                            && cov[1] == 0x50 && cov[2] == 0x4e;
                    send(s, png ? "image/png" : "image/jpeg", cov, true);
                }
            } else if ("/privacy".equals(route) || "/privacy.html".equals(route)) {
                /* 隐私政策：给商店审核与用户随时查，不需要任何凭据 */
                byte[] html = readAsset("privacy.html");
                send(s, "text/html; charset=utf-8", html, false);
            } else if ("/licenses".equals(route) || "/licenses.html".equals(route)) {
                /* 开放源代码许可：同样不设门槛，商店合规与用户随时可查 */
                byte[] html = readAsset("licenses.html");
                send(s, "text/html; charset=utf-8", html, false);
            } else if ("/video".equals(route) || "/stream".equals(route)) {
                /* src=<源实例名>：单信号模式下只看这一路（cam = 摄像头）。
                   只改这一条连接出什么，不改服务端全局输出源 */
                String srcSel = param(query, "src");
                if (srcSel != null && srcSel.trim().length() == 0) srcSel = null;
                // 第一层：CamManifest.xml 权限声明；没带或没声明就只给 No Signal Input
                boolean webOk = WebAuth.check(webTok) || WebAuth.check(queryValue(query, "wt"));
                if (!CamManifest.declared(manif, "stream") && !webOk) {
                    DiagLog.log("未带 manifest/未声明 stream：" + ip);
                    streamNoSignal(s, ip, ua, manifestReason(manif));
                    return;
                }
                // 已配对的 APP：必须带合法签名，不允许退化成人工授权
                String aTag = AppId.tag(appId);
                if (PairStore.paired(aTag)) {
                    int sc = SigCheck.verify(aTag, path, sigHeader);
                    if (sc != SigCheck.OK) {
                        DiagLog.log("签名校验失败（" + SigCheck.reason(sc) + "）：" + ip + " app=" + aTag);
                        streamNoSignal(s, ip, ua, "signature required");
                        return;
                    }
                }
                // 第二层：站点规则（Windows 防火墙式前置拦截）
                int rule = Rules.evaluate(Rules.IN, ip, s.getLocalPort(), ua);
                if (rule == Rules.DENY) {
                    DiagLog.log("入站规则拒绝：" + ip + (AppId.anonymous(appId) ? "" : " app=" + AppId.tag(appId)));
                    if (streamDenied(s, ip, ua)) streamMjpeg(s, false, srcSel);
                    return;
                }
                if (rule == Rules.ALLOW) {
                    streamMjpeg(s, false, srcSel);
                    return;
                }
                // 第二层：设备授权；被拒就推黑屏字幕帧，用户后来放行自动接回真实流
                if (AuthPrompt.decide(host.context(), ip, ua, appId) != Acl.ALLOW) {
                    if (streamDenied(s, ip, ua)) streamMjpeg(s, false, srcSel);
                } else {
                    streamMjpeg(s, false, srcSel);
                }
            } else if ("/video2".equals(route) || "/stream2".equals(route)) {
                /* 双采集第二路：鉴权与主路完全一致，别开旁门 */
                boolean webOk2 = WebAuth.check(webTok) || WebAuth.check(queryValue(query, "wt"));
                if (!CamManifest.declared(manif, "stream") && !webOk2) {
                    DiagLog.log("未带 manifest/未声明 stream（第二路）：" + ip);
                    streamNoSignal(s, ip, ua, manifestReason(manif));
                    return;
                }
                String aTag2 = AppId.tag(appId);
                if (PairStore.paired(aTag2)) {
                    int sc3 = SigCheck.verify(aTag2, path, sigHeader);
                    if (sc3 != SigCheck.OK) {
                        DiagLog.log("签名校验失败（第二路）：" + ip + " app=" + aTag2);
                        streamNoSignal(s, ip, ua, "signature required");
                        return;
                    }
                }
                int rule3 = Rules.evaluate(Rules.IN, ip, s.getLocalPort(), ua);
                if (rule3 == Rules.DENY) {
                    if (streamDenied(s, ip, ua)) streamMjpeg(s, true);
                    return;
                }
                if (rule3 == Rules.ALLOW) {
                    streamMjpeg(s, true);
                    return;
                }
                if (AuthPrompt.decide(host.context(), ip, ua, appId) != Acl.ALLOW) {
                    if (streamDenied(s, ip, ua)) streamMjpeg(s, true);
                } else {
                    streamMjpeg(s, true);
                }
            } else if ("/snapshot2".equals(route)) {
                /* 与主路快照同一条闸门：manifest 声明 snapshot 或网页令牌 */
                if (!CamManifest.declared(manif, "snapshot")
                        && !WebAuth.check(webTok) && !WebAuth.check(queryValue(query, "wt"))) {
                    send(s, "image/jpeg", NoSignalFrame.jpeg(ip, ua, manifestReason(manif)), true);
                    return;
                }
                byte[] f2 = host.latestFrame2();
                if (f2 == null) {
                    send(s, "text/plain", "no second camera".getBytes("UTF-8"), false);
                } else {
                    send(s, "image/jpeg", f2, true);
                }
            } else if ("/snapshot".equals(route) || "/shot.jpg".equals(route)) {
                if (!CamManifest.declared(manif, "snapshot")
                        && !WebAuth.check(webTok) && !WebAuth.check(queryValue(query, "wt"))) {
                    DiagLog.log("未带 manifest/未声明 snapshot：" + ip);
                    send(s, "image/jpeg", NoSignalFrame.jpeg(ip, ua, manifestReason(manif)), true);
                    return;
                }
                String sTag = AppId.tag(appId);
                if (PairStore.paired(sTag)) {
                    int sc2 = SigCheck.verify(sTag, path, sigHeader);
                    if (sc2 != SigCheck.OK) {
                        DiagLog.log("签名校验失败（" + SigCheck.reason(sc2) + "）：" + ip + " app=" + sTag);
                        send(s, "image/jpeg", NoSignalFrame.jpeg(ip, ua, "signature required"), true);
                        return;
                    }
                }
                int rule2 = Rules.evaluate(Rules.IN, ip, s.getLocalPort(), ua);
                if (rule2 == Rules.DENY || (rule2 != Rules.ALLOW
                        && AuthPrompt.decide(host.context(), ip, ua, appId) != Acl.ALLOW)) {
                    send(s, "image/jpeg", DenyFrame.jpeg(ip, ua), true);
                    return;
                }
                byte[] f = FrameStore.stash(host.latestFrame());
                if (f == null) {
                    send(s, "text/plain", "no frame yet".getBytes("UTF-8"), false);
                } else {
                    /* 快照跟视频同一套：歌曲信息该在就在 */
                    try { f = host.npFrame(f); } catch (Throwable ignored) { }
                    send(s, "image/jpeg", f, true);
                }
            } else if ("/api/manifest".equals(route)) {
                // 清单下发：只在私有网段 + 必须带配对码；明文只在内存里解码，回一次
                if (!isPrivateIp(ip)) {
                    DiagLog.log("清单请求来自非私有网段，直接拒：" + ip);
                    send(s, "text/plain", "local network only".getBytes("UTF-8"), true);
                    return;
                }
                String pair = param(query, "pair");
                if (!CamPair.verify(pair)) {
                    DiagLog.log("清单请求被拒（配对码错误/失效/尝试过多）：" + ip);
                    send(s, "text/plain", "pair code required or expired".getBytes("UTF-8"), true);
                    return;
                }
                String xml = CamManifest.plain();
                DiagLog.log("清单已下发：" + ip);
                send(s, "text/xml; charset=utf-8", xml.getBytes("UTF-8"), true);
            } else if ("/api/pair".equals(route)) {
                // 配对发密钥：私有网段 + 配对码；成功后该 APP 之后必须带签名
                if (!isPrivateIp(ip)) {
                    send(s, "text/plain", "local network only".getBytes("UTF-8"), true);
                    return;
                }
                String app = param(query, "app");
                if (AppId.anonymous(app)) {
                    send(s, "text/plain", "app id required".getBytes("UTF-8"), true);
                    return;
                }
                String prk = "pair|" + ip;
                long prWait = Throttle.blockedMs(prk);
                if (prWait > 0) {
                    DiagLog.log("配对被限速：" + ip + " 还需 " + (prWait / 1000) + "s");
                    send(s, "text/plain", ("too many attempts, retry in "
                            + (prWait / 1000 + 1) + "s").getBytes("UTF-8"), true);
                    return;
                }
                if (!CamPair.verify(param(query, "pair"))) {
                    Throttle.fail(prk);
                    DiagLog.log("配对被拒（配对码错误/失效）：" + ip);
                    send(s, "text/plain", "pair code required or expired".getBytes("UTF-8"), true);
                    return;
                }
                Throttle.ok(prk);
                try {
                    byte[] k = PairStore.issue(app);
                    String body = "app=" + esc(AppId.tag(app)) + "\nkey="
                            + Base64.encodeToString(k, Base64.NO_WRAP)
                            + "\ncert=" + Tls.fingerprint(host.context()) + "\n";
                    DiagLog.log("已下发配对密钥：" + ip + " app=" + AppId.tag(app));
                    send(s, "text/plain; charset=utf-8", body.getBytes("UTF-8"), true);
                } catch (Exception e) {
                    DiagLog.log("配对失败：" + e);
                    send(s, "text/plain", "pair failed".getBytes("UTF-8"), true);
                }
            } else if ("/api/web/pair".equals(route)) {
                // 浏览器进控制台的口子：私网 + 配对码 → 换一个 8 小时 token
                if (!isPrivateIp(ip)) {
                    send(s, "text/plain", "local network only".getBytes("UTF-8"), true);
                    return;
                }
                if (!CamPair.verify(param(query, "pair"))) {
                    DiagLog.log("网页配对失败（码错/过期）：" + ip);
                    send(s, "text/plain", "pair code required or expired".getBytes("UTF-8"), true);
                    return;
                }
                String wTok = WebAuth.issue();
                DiagLog.log("网页已配对：" + ip);
                send(s, "text/plain; charset=utf-8",
                        ("token=" + wTok + "\ncert=" + Tls.fingerprint(host.context()) + "\n")
                                .getBytes("UTF-8"), true);
            } else if ("/api/audio".equals(route)) {
                /* PCM 音频流：给 OBS 插件当音频源。48k/双声道/16bit LE，裸流无封装 */
                boolean aRead = CamManifest.declared(manif, null) || WebAuth.check(webTok)
                        || "127.0.0.1".equals(ip) || "::1".equals(ip);
                Player apl = host.player();
                if (apl == null || !aRead) {
                    DiagLog.log("音频流被拒（" + (apl == null ? "player null" : "没清单") + "）：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"manifest required\"}".getBytes("UTF-8"), true);
                    return;
                }
                /* 清单可以伪造，所以音频必须再过一遍设备授权：和 /video 同一条线 */
                if (!deviceAllowed(s, ip, ua, appId)) {
                    DiagLog.log("音频流被拒（设备未授权）：" + ip + " " + ua);
                    denyJson(s, "device not authorized");
                    return;
                }
                OutputStream aout = s.getOutputStream();
                Config acfg = new Config(host.context());
                if (!acfg.audioOn()) {
                    DiagLog.log("音频流被拒（播放器音频已在设置里禁用）：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"audio disabled\"}".getBytes("UTF-8"), true);
                    return;
                }
                int aRate = acfg.audioRate(), aCh = acfg.audioCh();
                aout.write(("HTTP/1.0 200 OK\r\n"
                        + "Content-Type: audio/L16;rate=" + aRate + ";channels=" + aCh + "\r\n"
                        + "Cache-Control: no-store\r\n"
                        + "Connection: close\r\n\r\n").getBytes("UTF-8"));
                aout.flush();
                DiagLog.log("音频流开始 -> " + ip + " " + ua + " " + aRate + "Hz/" + aCh + "ch");
                apl.audioStream(aout, aRate, aCh);
                DiagLog.log("音频流结束 -> " + ip);
                return;
            } else if ("/api/mic".equals(route)) {
                /* 手机麦克风：实时隐私，和 /video 同级——要清单/令牌，还要过设备授权。
                   以前这里一条凭据都不查，局域网里谁都能听，现已收口 */
                Mic m = Mic.get();
                if (!m.running()) {
                    DiagLog.log("麦克风流被拒（开关未开）：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"mic off\"}".getBytes("UTF-8"), true);
                    return;
                }
                boolean mRead = CamManifest.declared(manif, null) || WebAuth.check(webTok)
                        || isLoopback(ip);
                if (!mRead) {
                    DiagLog.log("麦克风流被拒（没清单/令牌）：" + ip + " " + ua);
                    denyJson(s, "manifest required");
                    return;
                }
                if (!deviceAllowed(s, ip, ua, appId)) {
                    DiagLog.log("麦克风流被拒（设备未授权）：" + ip + " " + ua);
                    denyJson(s, "device not authorized");
                    return;
                }
                OutputStream mout = s.getOutputStream();
                Config mcfg = new Config(host.context());
                int mRate = mcfg.audioRate(), mCh = mcfg.audioCh();
                mout.write(("HTTP/1.0 200 OK\r\n"
                        + "Content-Type: audio/L16;rate=" + mRate + ";channels=" + mCh + "\r\n"
                        + "Cache-Control: no-store\r\n"
                        + "Connection: close\r\n\r\n").getBytes("UTF-8"));
                mout.flush();
                DiagLog.log("麦克风流开始 -> " + ip + " " + ua);
                m.stream(mout, mRate, mCh);
                DiagLog.log("麦克风流结束 -> " + ip);
                return;
            } else if ("/api/player/status".equals(route)
                    || "/api/player/list".equals(route)
                    || "/api/player/ctl".equals(route)) {
                /* 播放器：读要清单/网页 token；写还要配对签名或配置口令 */
                /* 清单是请求方自己写的一段 XML，假的也能带，不能当凭据。
                   读播放器信息要真凭据：回环 / 网页令牌 / 口令 / 已配对签名 / 已登录账号 */
                boolean pRead = cfgUser != null
                        || operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader);
                Player pl = host.player();
                if (pl == null) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"player not ready\"}".getBytes("UTF-8"), true);
                    return;
                }
                if ("/api/player/list".equals(route)) {
                    if (!pRead) {
                        deny401(s, "token or signature required");
                        return;
                    }
                    send(s, "application/json; charset=utf-8",
                            pl.listJson().getBytes("UTF-8"), false);
                    return;
                }
                if ("/api/player/status".equals(route)) {
                    if (!pRead) {
                        deny401(s, "token or signature required");
                        return;
                    }
                    send(s, "application/json; charset=utf-8",
                            pl.statusJson().getBytes("UTF-8"), true);
                    return;
                }
                /* ctl：写操作 */
                String pTag = AppId.tag(appId);
                int pSc = SigCheck.verify(pTag, path, sigHeader);
                boolean pPassOk = host.checkCamPass(camPass);
                if ((!PairStore.paired(pTag) || pSc != SigCheck.OK)
                        && !WebAuth.check(webTok) && !pPassOk) {
                    DiagLog.log("播放控制被拒（" + SigCheck.reason(pSc) + " 且口令不对）：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"pass or signature required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String a = param(query, "a");
                if (a == null) a = "status";
                int pi = -1;
                try { pi = Integer.parseInt(param(query, "i")); } catch (Throwable ignored) { }
                long pms = -1;
                try { pms = Long.parseLong(param(query, "ms")); } catch (Throwable ignored) { }
                int pv = Integer.MIN_VALUE;
                try { pv = Integer.parseInt(param(query, "v")); } catch (Throwable ignored) { }
                if ("play".equals(a)) pl.play(pi);
                else if ("pause".equals(a)) pl.pause();
                else if ("resume".equals(a)) pl.resume();
                else if ("stop".equals(a)) pl.stop();
                else if ("next".equals(a)) pl.next();
                else if ("prev".equals(a)) pl.prev();
                else if ("seek".equals(a) && pms >= 0) pl.seek(pms);
                else if ("vol".equals(a) && pv != Integer.MIN_VALUE) pl.volume(pv);
                else if ("scan".equals(a)) pl.scan();
                else if ("dir".equals(a)) pl.setDir(param(query, "d"));
                DiagLog.log("播放控制 " + a + " <- " + ip);
                send(s, "application/json; charset=utf-8",
                        pl.statusJson().getBytes("UTF-8"), true);
                return;
            } else if ("/api/scene".equals(route)) {
                /* 场景与媒体源：camctl 要知道现在挂的是哪一套（集合 / 场景 / 播放器 2 这种实例），
                   也要能远程切场景、选当前编辑的实例。读回环即放行，写同读（回环 / 令牌 / 口令 / 签名） */
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    deny401(s, "token or signature required");
                    return;
                }
                PlaylistStore ps = PlaylistStore.get(host.context());
                String col = param(query, "col");
                if (col == null || col.length() == 0) col = ps.currentName();
                String a = param(query, "a");
                String want = param(query, "name");
                String instArg = param(query, "inst");
                if ("set".equals(a) && want != null && want.length() > 0) {
                    if (ps.setCurScene(col, want)) {
                        MainActivity.uiSwitchScene(col, want);
                        DiagLog.log("远程切场景 -> " + col + " / " + want);
                    }
                }
                String scene = ps.curSceneName(col);
                if (instArg != null && instArg.length() > 0) {
                    ps.setEditInst(col, scene, instArg);
                    MainActivity.uiSelectInst(instArg);
                    DiagLog.log("远程选实例 -> " + instArg);
                }
                String inst = ps.editInst(col, scene);
                if (inst == null || inst.length() == 0) inst = "player";
                StringBuilder sb = new StringBuilder(280);
                sb.append("{\"ok\":true,\"col\":\"").append(jesc(col))
                  .append("\",\"scene\":\"").append(jesc(scene))
                  .append("\",\"inst\":\"").append(jesc(inst))
                  .append("\",\"count\":").append(ps.tracksOf(col, scene, inst).size())
                  .append(",\"cols\":[");
                java.util.List<String> cn = ps.names();
                for (int k = 0; k < cn.size(); k++) {
                    if (k > 0) sb.append(',');
                    sb.append('"').append(jesc(cn.get(k))).append('"');
                }
                sb.append("],\"scenes\":[");
                java.util.List<String> sn = ps.sceneNames(col);
                for (int k = 0; k < sn.size(); k++) {
                    if (k > 0) sb.append(',');
                    sb.append('"').append(jesc(sn.get(k))).append('"');
                }
                sb.append("],\"insts\":[");
                java.util.List<String> is = ps.sourcesOf(col, scene);
                int put = 0;
                for (String one : is) {
                    if ("mic".equals(one)) continue;
                    if (put++ > 0) sb.append(',');
                    sb.append('"').append(jesc(one)).append('"');
                }
                sb.append("],\"labels\":{");
                int lp = 0;
                for (String one : is) {
                    String ln = ps.srcName(col, scene, one);
                    if (ln == null || ln.length() == 0) continue;
                    if (lp++ > 0) sb.append(',');
                    sb.append('"').append(jesc(one)).append("\":\"").append(jesc(ln)).append('"');
                }
                sb.append("}}");
                send(s, "application/json; charset=utf-8", sb.toString().getBytes("UTF-8"), true);
                return;
            } else if ("/api/create".equals(route) || "/api/delete".equals(route)) {
                /* 集合 / 场景 / 源实例的增删 —— camctl 的
                   `create track player 01 --bind-scene test --bind-scenes-collection 019`
                   这一族走这里；改的是界面同一份库，改完让界面跟着走 */
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    deny401(s, "token or signature required");
                    return;
                }
                boolean del = "/api/delete".equals(route);
                PlaylistStore ps = PlaylistStore.get(host.context());
                String kind = param(query, "kind");
                if (kind == null || kind.length() == 0) kind = "track";
                String colArg = param(query, "col");
                String nameArg = param(query, "name");
                String sceneArg = param(query, "scene");
                String typeArg = param(query, "type");
                String slotArg = param(query, "slot");
                /* slot 只有显式点名才算；track 的 name 是「这一路源叫什么」，位置没点名就挑空位 */
                boolean hasSlot = slotArg != null && slotArg.length() > 0;
                String col = (colArg != null && colArg.length() > 0) ? colArg : ps.currentName();
                if (sceneArg == null || sceneArg.length() == 0) sceneArg = ps.curSceneName(col);
                if (typeArg == null || typeArg.length() == 0) typeArg = "player";
                int slot = 1;
                try { if (slotArg != null && slotArg.length() > 0) slot = Integer.parseInt(slotArg.trim()); }
                catch (Throwable ignored) { slot = 1; }
                boolean ok = false;
                boolean created = false;
                boolean renamed = false;
                String inst = "";
                String why = "";
                String goneName = "";
                if ("collection".equals(kind)) {
                    String n = (nameArg != null && nameArg.length() > 0) ? nameArg : col;
                    col = n;                    /* 回显一律用点名的那个集合，别拿当前集合糊过去 */
                    if (del) {
                        ok = ps.remove(n);
                        if (!ok) why = "至少留一套集合，或者这个名字不存在";
                    } else {
                        created = !ps.hasSet(n);
                        ok = ps.ensureSet(n);
                        if (!ok) why = "集合名不能用（空名或重名）";
                    }
                } else if ("scene".equals(kind)) {
                    String n = (nameArg != null && nameArg.length() > 0) ? nameArg : sceneArg;
                    sceneArg = n;               /* 同上：回显用点名的场景 */
                    if (del) {
                        ok = ps.removeScene(col, n);
                        if (!ok) why = "这个集合里没有这个场景";
                    } else {
                        /* 集合没建也一起建出来，跟 track 那条一个规矩 */
                        if (!ps.hasSet(col)) {
                            if (ps.ensureSet(col)) created = true;
                        }
                        if (!ps.hasSet(col)) { ok = false; why = "集合建不出来：" + col; }
                        else {
                            if (!ps.hasScene(col, n)) created = true;
                            ok = ps.ensureScene(col, n);
                            if (!ok) why = "场景建不出来（名字空或重名）";
                        }
                    }
                } else if ("track".equals(kind)) {
                    /* track 的 name 是「这一路源叫什么」（就是 APP 里重命名那个语义），不是编号：
                       位置没点名就挑第一个空位；要指定物理位置才用 #n 或 --slot */
                    String srcName = (nameArg != null && nameArg.length() > 0) ? nameArg.trim() : "";
                    if (del) {
                        if (srcName.length() > 0) {
                            inst = ps.instByName(col, sceneArg, srcName);
                            goneName = inst.length() > 0 ? ps.srcName(col, sceneArg, inst) : srcName;
                            ok = inst.length() > 0 && ps.removeSource(col, sceneArg, inst);
                            if (!ok) { why = "这一场没有叫「" + srcName + "」的源"; inst = srcName; }
                        } else {
                            inst = "mic".equals(typeArg) ? "mic" : (slot <= 1 ? "player" : "player#" + slot);
                            goneName = ps.srcName(col, sceneArg, inst);
                            ok = ps.removeSource(col, sceneArg, inst);
                            if (!ok) why = "这一场没有这路源：" + inst;
                        }
                    } else {
                        /* 集合没建就一起建出来：--bind-scenes-collection 得能真正兜底，
                           否则「点名一个还没建的集合」这条命令就白跑 */
                        if (!ps.hasSet(col)) {
                            if (ps.ensureSet(col)) created = true;
                        }
                        if (!ps.hasSet(col)) { ok = false; why = "集合建不出来：" + col; }
                        else {
                            /* 场景没有就一起建出来：一条命令把「集合 → 场景 → 源」都摆好 */
                            if (!ps.hasScene(col, sceneArg)) {
                                ps.ensureScene(col, sceneArg);
                                created = true;
                            }
                            if (srcName.length() > 0) {
                                /* 已经有叫这个名字的源 → 按成功算，不重复塞 */
                                String same = ps.instByName(col, sceneArg, srcName);
                                if (same.length() > 0) { ok = true; inst = same; }
                            }
                            if (!ok) {
                                int useSlot = hasSlot ? slot : ps.freeSlot(col, sceneArg, typeArg);
                                inst = "mic".equals(typeArg) ? "mic"
                                        : (useSlot <= 1 ? "player" : "player#" + useSlot);
                                boolean had = useSlot > 0 && ps.sourcesOf(col, sceneArg).contains(inst);
                                String got = ps.addSourceSlot(col, sceneArg, typeArg, useSlot);
                                ok = got != null && got.length() > 0;
                                if (ok) {
                                    inst = got;
                                    if (!had) created = true;
                                    /* 只给还没名字的那一路命名：位置上是别人的源时，别把人家的名字顶掉 */
                                    if (srcName.length() > 0 && ps.srcName(col, sceneArg, inst).length() == 0) {
                                        ps.setSrcName(col, sceneArg, inst, srcName);
                                        /* 这一路本来就在、只是这次才挂上名字：这是实打实的改动，
                                           回显不能报「没重复加」，否则看着像「说加了其实没加」 */
                                        renamed = true;
                                    }
                                    String cur = ps.editInst(col, sceneArg);
                                    if (cur == null || cur.length() == 0) ps.setEditInst(col, sceneArg, inst);
                                } else if (useSlot < 0) {
                                    why = "这一场放不下更多源了：音频总线一共 " + AudioBus.SRC_COUNT
                                            + " 路，0 号留给麦克风，播放器最多到 " + (AudioBus.SRC_COUNT - 1) + " 路";
                                } else if (useSlot >= AudioBus.SRC_COUNT) {
                                    why = "第 " + useSlot + " 路放不下：0 号留给麦克风，播放器最多到 "
                                            + (AudioBus.SRC_COUNT - 1) + " 路";
                                } else {
                                    why = "场景不存在，先用 create scene 建一下";
                                }
                            }
                        }
                    }
                } else {
                    why = "kind 只认 collection / scene / track";
                }
                if (ok && !del) {
                    try {
                        if ("track".equals(kind)) MainActivity.uiSelectInst(inst);
                        else if ("scene".equals(kind)) MainActivity.uiSwitchScene(col, sceneArg);
                        MainActivity.uiReloadPlaylist();
                    } catch (Throwable ignored) { }
                }
                StringBuilder sb = new StringBuilder(200);
                sb.append("{\"ok\":").append(ok)
                  .append(",\"kind\":\"").append(jesc(kind))
                  .append("\",\"col\":\"").append(jesc(col))
                  .append("\",\"scene\":\"").append(jesc(sceneArg))
                  .append("\",\"inst\":\"").append(jesc(inst))
                  .append(",\"name\":\"").append(jesc("track".equals(kind)
                          ? (del ? goneName : ps.srcName(col, sceneArg, inst)) : ""))
                  .append("\",\"created\":").append(created)
                  .append(",\"renamed\":").append(renamed)
                  .append(",\"sources\":[");
                /* 这一场现在到底挂着哪几路源：让 CLI 当场自证「加没加」，
                   不用再靠界面回看（APP 在后台时界面本来就不刷新） */
                boolean firstSrc = true;
                try {
                    for (String one : ps.sourcesOf(col, sceneArg)) {
                        if (!firstSrc) sb.append(',');
                        sb.append('"').append(jesc(one)).append('"');
                        firstSrc = false;
                    }
                } catch (Throwable ignored) { }
                sb.append(']');
                sb.append(",\"why\":\"").append(jesc(why)).append("\"}");
                send(s, "application/json; charset=utf-8", sb.toString().getBytes("UTF-8"), true);
                return;
            } else if ("/api/player/add".equals(route)) {
                /* 按后缀递归扫一个目录，把命中的音视频追加进当前场景当前实例的播放列表 ——
                   camctl 的 `camctl add mp3 /sdcard/Music` 就走这里，跟 APP 命令弹窗同一套扫描规则 */
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    deny401(s, "token or signature required");
                    return;
                }
                String ad = param(query, "d");
                if (ad == null || ad.length() == 0) { denyJson(s, "d required"); return; }
                java.io.File d = new java.io.File(ad);
                if (!d.isDirectory()) { denyJson(s, "not a directory"); return; }
                String ext = param(query, "ext");
                int depth = 8;
                try { depth = Integer.parseInt(param(query, "depth")); } catch (Throwable ig) { }
                if (depth < 0 || depth > 32) depth = 8;
                CmdBar.Cmd c = new CmdBar.Cmd();
                c.name = "add";
                c.depth = depth;
                if (ext == null || ext.length() == 0 || "all".equalsIgnoreCase(ext)) {
                    for (String e : CmdBar.AUDIO_EXT) c.exts.add(e);
                    for (String e : CmdBar.VIDEO_EXT) c.exts.add(e);
                } else if ("audio".equalsIgnoreCase(ext)) {
                    for (String e : CmdBar.AUDIO_EXT) c.exts.add(e);
                } else if ("video".equalsIgnoreCase(ext)) {
                    for (String e : CmdBar.VIDEO_EXT) c.exts.add(e);
                } else {
                    for (String e : ext.split("[,\\s]+")) {
                        if (e.length() == 0) continue;
                        c.exts.add(e.startsWith(".") ? e.toLowerCase() : "." + e.toLowerCase());
                    }
                }
                java.util.List<String> got = new java.util.ArrayList<String>();
                CmdBar.scan(c, d, got);
                PlaylistStore ps = PlaylistStore.get(host.context());
                String col = ps.currentName();
                String scene = ps.curSceneName(col);
                String inst = param(query, "i");
                if (inst == null || inst.length() == 0) {
                    inst = ps.editInst(col, scene);
                    if (inst == null || inst.length() == 0) inst = "player";
                }
                int before = ps.tracksOf(col, scene, inst).size();
                int added = ps.appendTracks(col, scene, inst, got, false);
                ps.setEditInst(col, scene, inst);
                if (added > 0 && "player".equals(inst)) {
                    /* 主实例：队列还活着就顺手接到尾巴上，不打断正在放的那首 */
                    try {
                        Player pl = host.player();
                        if (pl != null) {
                            java.util.List<java.io.File> newly = new java.util.ArrayList<java.io.File>();
                            java.util.List<String> after = ps.tracksOf(col, scene, inst);
                            for (int k = before; k < after.size(); k++) newly.add(new java.io.File(after.get(k)));
                            if (!newly.isEmpty()) pl.appendQueue(newly, true);
                        }
                    } catch (Throwable ignored) { }
                }
                MainActivity.uiReloadPlaylist();
                DiagLog.log("远程加曲 ext=" + ext + " 扫到 " + got.size() + " 首，进库 " + added
                        + " 首 -> " + col + " / " + scene + " / " + inst);
                send(s, "application/json; charset=utf-8",
                        ("{\"ok\":true,\"scanned\":" + got.size() + ",\"added\":" + added
                                + ",\"col\":\"" + jesc(col) + "\",\"scene\":\"" + jesc(scene)
                                + "\",\"inst\":\"" + jesc(inst)
                                + "\",\"count\":" + ps.tracksOf(col, scene, inst).size() + "}")
                                .getBytes("UTF-8"), true);
                return;
            } else if ("/api/cwd".equals(route)) {
                /* 命令弹窗的当前目录（跟「追加本地音频」页面共用一份）：camctl 的 cwd/cd/ls 走这里，
                   读写的是同一份 acl/cmd_cwd，APP 那边立刻能看到 */
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    deny401(s, "token or signature required");
                    return;
                }
                android.content.SharedPreferences acl =
                        host.context().getSharedPreferences("acl", android.content.Context.MODE_PRIVATE);
                String cwd = acl.getString("cmd_cwd", "");
                if (cwd.length() == 0 || !new java.io.File(cwd).isDirectory()) {
                    Player pl0 = host.player();
                    cwd = (pl0 != null && pl0.dirValue().length() > 0) ? pl0.dirValue() : "/sdcard";
                    if (!new java.io.File(cwd).isDirectory()) cwd = "/sdcard";
                }
                String ca = param(query, "a");
                String cd = param(query, "d");
                if ("set".equals(ca)) {
                    java.io.File t = CmdBar.resolve(cd == null ? "" : cd, cwd);
                    if (t == null || !t.isDirectory()) { denyJson(s, "not a directory"); return; }
                    String np = CmdBar.norm(t);
                    acl.edit().putString("cmd_cwd", np).apply();
                    DiagLog.log("远程 cd -> " + np);
                    send(s, "application/json; charset=utf-8",
                            ("{\"ok\":true,\"cwd\":\"" + jesc(np) + "\"}").getBytes("UTF-8"), true);
                    return;
                }
                if ("ls".equals(ca)) {
                    java.io.File t = CmdBar.resolve(cd == null ? "" : cd, cwd);
                    java.util.List<String> items = CmdBar.lsList(t);
                    if (items == null) { denyJson(s, "not a directory"); return; }
                    StringBuilder sb = new StringBuilder(400);
                    sb.append("{\"ok\":true,\"dir\":\"").append(jesc(CmdBar.norm(t)))
                      .append("\",\"cwd\":\"").append(jesc(cwd)).append("\",\"items\":[");
                    for (int k = 0; k < items.size() && k < 500; k++) {
                        if (k > 0) sb.append(',');
                        sb.append('"').append(jesc(items.get(k))).append('"');
                    }
                    sb.append("],\"total\":").append(items.size()).append('}');
                    send(s, "application/json; charset=utf-8", sb.toString().getBytes("UTF-8"), true);
                    return;
                }
                send(s, "application/json; charset=utf-8",
                        ("{\"ok\":true,\"cwd\":\"" + jesc(cwd) + "\"}").getBytes("UTF-8"), true);
                return;
            } else if ("/api/name".equals(route)) {
                /* 设备标识：读要真凭据（回环/令牌/口令/配对签名/登录账号）；写另加一套关卡 */
                if (cfgUser == null && !operatorAuthorized(ip, webTok, camPass, appId,
                        path, sigHeader)) {
                    DiagLog.log("读设备名被拒（无令牌/口令/签名）：" + ip);
                    deny401(s, "token or signature required");
                    return;
                }
                String nn = param(query, "n");
                if (nn == null) {
                    send(s, "application/json; charset=utf-8",
                            ("{\"name\":\"" + host.deviceName().replace("\"", "") + "\"}")
                                    .getBytes("UTF-8"), true);
                    return;
                }
                String nTag = AppId.tag(appId);
                int nSc = SigCheck.verify(nTag, path, sigHeader);
                boolean nPassOk = host.checkCamPass(camPass);
                if ((!PairStore.paired(nTag) || nSc != SigCheck.OK) && !WebAuth.check(webTok) && !nPassOk) {
                    DiagLog.log("改设备名被拒（" + SigCheck.reason(nSc) + " 且口令不对）：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"pass or signature required\"}".getBytes("UTF-8"), true);
                    return;
                }
                if (!nPassOk) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"pass required\"}".getBytes("UTF-8"), true);
                    return;
                }
                send(s, "application/json; charset=utf-8",
                        host.setDeviceName(nn).getBytes("UTF-8"), true);
            } else if ("/api/web/needs".equals(route)) {
                /* 给 camctl 进门探路：这台设没设控制台登录密码（不泄露别的） */
                send(s, "application/json; charset=utf-8",
                        ("{\"console\":" + host.hasConsolePass() + "}").getBytes("UTF-8"), true);
            } else if ("/api/web/login".equals(route)) {
                /* 控制台登录：用「控制台登录密码」换网页 token。
                 * 没设控制台密码时退回配置口令；两把都没设则直接发 token（这台本来就没锁）。 */
                boolean loop2 = "127.0.0.1".equals(ip) || "::1".equals(ip);
                if (!loop2 && !isPrivateIp(ip)) {
                    DiagLog.log("控制台登录来自非私网，拒：" + ip);
                    send(s, "text/plain; charset=utf-8",
                            "local network only\n".getBytes("UTF-8"), true);
                    return;
                }
                String lk = "login|" + ip;
                long lWait = Throttle.blockedMs(lk);
                if (lWait > 0) {
                    DiagLog.log("控制台登录被限速：" + ip + " 还需 " + (lWait / 1000) + "s");
                    send(s, "text/plain; charset=utf-8",
                            ("too many attempts, retry in " + (lWait / 1000 + 1) + "s\n")
                                    .getBytes("UTF-8"), true);
                    return;
                }
                String lp = param(query, "pass");
                if (!host.checkConsolePass(lp)) {
                    Throttle.fail(lk);
                    DiagLog.log("控制台登录失败（密码不对）：" + ip);
                    send(s, "text/plain; charset=utf-8", "bad pass\n".getBytes("UTF-8"), true);
                    return;
                }
                Throttle.ok(lk);
                String ltok = WebAuth.issue();
                DiagLog.log("控制台登录成功：" + ip);
                send(s, "text/plain; charset=utf-8",
                        ("token=" + ltok + "\n").getBytes("UTF-8"), true);
            } else if ("/api/web/setpass".equals(route)) {
                /* 设置/清除控制台登录密码：清单是请求方自己写的，伪造即可，不能算授权。
                   首次设置（还没设过）免验，免得新装设备没法进门；一旦设过，改/清都要令牌或口令 */
                boolean spOk = WebAuth.check(webTok) || host.checkCamPass(camPass)
                        || !host.hasConsolePass();
                if (!spOk) {
                    DiagLog.log("设置控制台密码被拒（未授权）：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"unauthorized\"}".getBytes("UTF-8"), true);
                    return;
                }
                String np = param(query, "new");
                boolean clr = "1".equals(param(query, "clear"));
                send(s, "application/json; charset=utf-8",
                        host.setConsolePass(np, clr).getBytes("UTF-8"), true);
            } else if ("/api/pass/check".equals(route)) {
                // 口令校验：给控制台进门用，成功/失败都回 JSON
                if (!CamManifest.declared(manif, null) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"manifest required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String pk = "pass|" + ip;
                long pWait = Throttle.blockedMs(pk);
                if (pWait > 0) {
                    DiagLog.log("口令校验被限速：" + ip + " 还需 " + (pWait / 1000) + "s");
                    send(s, "application/json; charset=utf-8",
                            ("{\"error\":\"too many attempts\",\"retry\":"
                                    + (pWait / 1000 + 1) + "}").getBytes("UTF-8"), true);
                    return;
                }
                boolean pok = host.checkCamPass(camPass);
                if (pok) Throttle.ok(pk); else Throttle.fail(pk);
                send(s, "application/json; charset=utf-8",
                        ("{\"ok\":" + pok + "}").getBytes("UTF-8"), true);
            } else if ("/api/save".equals(route) || "/api/reload".equals(route)) {
                // 保存配置 / 重启服务：与改配置同一套关卡
                if (!CamManifest.declared(manif, null) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"manifest required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String sTag = AppId.tag(appId);
                int sSc = SigCheck.verify(sTag, path, sigHeader);
                boolean sPassOk = host.checkCamPass(camPass);
                if ((!PairStore.paired(sTag) || sSc != SigCheck.OK) && !WebAuth.check(webTok) && !sPassOk) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"pass or signature required\"}".getBytes("UTF-8"), true);
                    return;
                }
                if (!sPassOk) {
                    DiagLog.log("save/reload 口令错误：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"pass required\"}".getBytes("UTF-8"), true);
                    return;
                }
                if ("/api/save".equals(route)) {
                    String res = host.saveConfig();
                    send(s, "application/json; charset=utf-8", res.getBytes("UTF-8"), true);
                } else {
                    String res = host.reloadService();
                    send(s, "application/json; charset=utf-8", res.getBytes("UTF-8"), true);
                }
            } else if ("/api/remote".equals(route)) {
                if (!CamManifest.declared(manif, null) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"manifest required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String mTag = AppId.tag(appId);
                int mSc = SigCheck.verify(mTag, path, sigHeader);
                if ((!PairStore.paired(mTag) || mSc != SigCheck.OK) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"signature required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String mode = param(query, "mode");
                if (mode == null) {
                    send(s, "application/json; charset=utf-8",
                            ("{\"ok\":true,\"mode\":\"" + host.remoteMode() + "\"}").getBytes("UTF-8"), true);
                    return;
                }
                if (!host.checkCamPass(camPass)) {
                    DiagLog.log("改远程模式口令错误：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"pass required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String res = host.setRemoteMode(mode);
                DiagLog.log("远程配置模式设为 " + mode + "（来自 " + ip + "）");
                send(s, "application/json; charset=utf-8", res.getBytes("UTF-8"), true);
            } else if ("/api/rules".equals(route)) {
                // 网络设置（入站/出站规则）：读要清单，写还要签名 + 口令
                if (!CamManifest.declared(manif, null) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"manifest required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String rTag = AppId.tag(appId);
                int rSc = SigCheck.verify(rTag, path, sigHeader);
                if ((!PairStore.paired(rTag) || rSc != SigCheck.OK) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"signature required\"}".getBytes("UTF-8"), true);
                    return;
                }
                Rules.init(host.context());
                String op = param(query, "op");
                if (op == null) op = "list";
                String dirS = param(query, "dir");
                int dir = ("out".equals(dirS) || "1".equals(dirS)) ? Rules.OUT : Rules.IN;

                if ("list".equals(op)) {
                    String fmt = param(query, "fmt");
                    JSONArray arr = new JSONArray(Rules.export());
                    if ("text".equals(fmt)) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.getJSONObject(i);
                            sb.append(i).append('\t')
                              .append(o.optInt("dir", 0) == Rules.OUT ? "out" : "in").append('\t')
                              .append(actionName(o.optInt("action", Rules.ASK))).append('\t')
                              .append(o.optBoolean("enabled", true) ? "on" : "off").append('\t')
                              .append(o.optString("addr", "*")).append('\t')
                              .append(o.optString("ports", "*")).append('\t')
                              .append(o.optString("name", "")).append('\n');
                        }
                        send(s, "text/plain; charset=utf-8", sb.toString().getBytes("UTF-8"), true);
                        return;
                    }
                    send(s, "application/json; charset=utf-8",
                            ("{\"ok\":true,\"rules\":" + arr.toString() + "}").getBytes("UTF-8"), true);
                    return;
                }
                if (!host.checkCamPass(camPass)) {
                    DiagLog.log("改网络设置口令错误：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"pass required\"}".getBytes("UTF-8"), true);
                    return;
                }
                if ("add".equals(op)) {
                    Rules.Rule nr = new Rules.Rule();
                    nr.dir = dir;
                    nr.action = actionOf(param(query, "action"));
                    nr.enabled = !"0".equals(param(query, "enabled"));
                    nr.name = nvl(param(query, "name"));
                    nr.addr = nvl(param(query, "addr")).isEmpty() ? "*" : param(query, "addr");
                    nr.ports = nvl(param(query, "ports")).isEmpty() ? "*" : param(query, "ports");
                    nr.kind = "1".equals(param(query, "kind")) ? Rules.KIND_PROGRAM : Rules.KIND_WEB;
                    int idx = Rules.add(nr);
                    DiagLog.log("新增" + (dir == Rules.OUT ? "出站" : "入站") + "规则 #" + idx
                            + " " + actionName(nr.action) + " " + nr.addr + ":" + nr.ports);
                    send(s, "application/json; charset=utf-8",
                            ("{\"ok\":true,\"index\":" + idx + "}").getBytes("UTF-8"), true);
                    return;
                }
                if ("del".equals(op)) {
                    Integer i = intOrNull(param(query, "i"));
                    if (i == null) {
                        send(s, "application/json; charset=utf-8",
                                "{\"error\":\"bad index\"}".getBytes("UTF-8"), true);
                        return;
                    }
                    int n = Rules.remove(java.util.Collections.singletonList(i));
                    DiagLog.log("删除规则 #" + i + "（" + n + " 条）");
                    send(s, "application/json; charset=utf-8",
                            ("{\"ok\":true,\"removed\":" + n + "}").getBytes("UTF-8"), true);
                    return;
                }
                if ("enable".equals(op) || "disable".equals(op)) {
                    Integer i = intOrNull(param(query, "i"));
                    Rules.Rule rr = i == null ? null : Rules.get(i);
                    if (rr == null) {
                        send(s, "application/json; charset=utf-8",
                                "{\"error\":\"bad index\"}".getBytes("UTF-8"), true);
                        return;
                    }
                    rr.enabled = "enable".equals(op);
                    Rules.set(i, rr);
                    send(s, "application/json; charset=utf-8",
                            ("{\"ok\":true,\"enabled\":" + rr.enabled + "}").getBytes("UTF-8"), true);
                    return;
                }
                if ("clear".equals(op)) {
                    int n = "all".equals(dirS) ? Rules.remove(java.util.Collections.singletonList(-1)) : Rules.clearDir(dir);
                    DiagLog.log("清空" + ("all".equals(dirS) ? "全部" : dir == Rules.OUT ? "出站" : "入站")
                            + "规则：" + n + " 条");
                    send(s, "application/json; charset=utf-8",
                            ("{\"ok\":true,\"removed\":" + n + "}").getBytes("UTF-8"), true);
                    return;
                }
                send(s, "application/json; charset=utf-8",
                        "{\"error\":\"unknown op\"}".getBytes("UTF-8"), true);
            } else if ("/api/frame".equals(route)) {
                // 单帧：内存解码 → 落临时文件 → 回给请求方，不起长连接，拿去也留不下流
                if (!CamManifest.declared(manif, "stream")) {
                    DiagLog.log("未带 manifest/未声明 stream：" + ip);
                    send(s, "image/jpeg", NoSignalFrame.jpeg(ip, ua, manifestReason(manif)), true);
                    return;
                }
                String fTag = AppId.tag(appId);
                if (PairStore.paired(fTag)) {
                    int sc3 = SigCheck.verify(fTag, path, sigHeader);
                    if (sc3 != SigCheck.OK) {
                        DiagLog.log("签名校验失败（" + SigCheck.reason(sc3) + "）：" + ip + " app=" + fTag);
                        send(s, "image/jpeg", NoSignalFrame.jpeg(ip, ua, "signature required"), true);
                        return;
                    }
                }
                int rf = Rules.evaluate(Rules.IN, ip, s.getLocalPort(), ua);
                if (rf == Rules.DENY || (rf != Rules.ALLOW
                        && AuthPrompt.decide(host.context(), ip, ua, appId) != Acl.ALLOW)) {
                    send(s, "image/jpeg", DenyFrame.jpeg(ip, ua), true);
                    return;
                }
                byte[] fj = FrameStore.stash(host.latestFrame());
                if (fj == null) {
                    send(s, "text/plain", "no frame yet".getBytes("UTF-8"), false);
                } else {
                    send(s, "image/jpeg", fj, true);
                }
            } else if ("/api/ctl".equals(route)) {
                /* 相机控制是写操作：冻结、缩放、拍照、起停录像。以前完全裸奔，现在要凭据 */
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    DiagLog.log("相机控制被拒（无凭据）：" + ip + " " + ua);
                    denyJson(s, "pass or signature required");
                    return;
                }
                String op = param(query, "op");
                String arg = param(query, "v");
                if (arg == null) arg = param(query, "value");
                send(s, "application/json; charset=utf-8",
                        host.control(op, arg).getBytes("UTF-8"), true);
            } else if ("/api/login".equals(route)) {
                /* 账号登录：账号+密码换令牌。只有 APP 能建号，这里只认已存在的账号。 */
                String lu = param(query, "user");
                if (lu == null) lu = param(query, "u");
                if (lu == null) lu = param(query, "account");
                String lp = param(query, "pass");
                if (lp == null) lp = param(query, "p");
                if (lp == null) lp = param(query, "pw");
                if (lu == null || lp == null) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"user and pass required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String ak = "acct|" + ip;
                long aWait = Throttle.blockedMs(ak);
                if (aWait > 0) {
                    DiagLog.log("账号登录被限速：" + lu + " 来自 " + ip
                            + " 还需 " + (aWait / 1000) + "s");
                    send(s, "application/json; charset=utf-8",
                            ("{\"error\":\"too many attempts\",\"retry\":"
                                    + (aWait / 1000 + 1) + "}").getBytes("UTF-8"), true);
                    return;
                }
                String tk = users == null ? null : users.login(lu.trim(), lp);
                if (tk == null) {
                    Throttle.fail(ak);
                    DiagLog.log("登录失败：" + lu + " 来自 " + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"bad user or password\"}".getBytes("UTF-8"), true);
                    return;
                }
                Throttle.ok(ak);
                /* 登录即切换到该账号自己的摄像头配置（有差异才重启采集） */
                try {
                    host.applyUserProfile(lu.trim());
                } catch (Throwable t) {
                    DiagLog.log("应用账号配置异常：" + t);
                }
                String role = users.isAdmin(lu.trim()) ? "admin" : "user";
                send(s, "application/json; charset=utf-8",
                        ("{\"ok\":true,\"token\":\"" + tk + "\",\"user\":\"" + lu.trim()
                                + "\",\"role\":\"" + role + "\"}").getBytes("UTF-8"), true);
            } else if ("/api/logout".equals(route)) {
                if (users != null) users.logout(token);
                send(s, "application/json; charset=utf-8",
                        "{\"ok\":true}".getBytes("UTF-8"), true);
            } else if ("/api/whoami".equals(route)) {
                if (cfgUser == null) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"login required\"}".getBytes("UTF-8"), true);
                    return;
                }
                send(s, "application/json; charset=utf-8",
                        ("{\"ok\":true,\"user\":\"" + cfgUser + "\",\"role\":\""
                                + (users.isAdmin(cfgUser) ? "admin" : "user")
                                + "\",\"profile\":" + users.profile(cfgUser).toString() + "}")
                                .getBytes("UTF-8"), true);
            } else if ("/api/users".equals(route)) {
                /* 账号管理：建号只允许本机（APP 自己）或管理员；远端普通账号只能看自己 */
                if (users == null) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"unavailable\"}".getBytes("UTF-8"), true);
                    return;
                }
                String op = param(query, "op");
                String nm = param(query, "name");
                String np = param(query, "pass");
                boolean adm = loopback || (cfgUser != null && users.isAdmin(cfgUser));
                if (op == null || op.length() == 0 || "list".equals(op)) {
                    if (!adm && cfgUser == null) {
                        send(s, "application/json; charset=utf-8",
                                "{\"error\":\"login required\"}".getBytes("UTF-8"), true);
                        return;
                    }
                    send(s, "application/json; charset=utf-8",
                            users.list().toString().getBytes("UTF-8"), true);
                    return;
                }
                if (!adm) {
                    DiagLog.log("账号管理被拒（非管理员/非本机）：" + ip + " user=" + cfgUser);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"admin required\"}".getBytes("UTF-8"), true);
                    return;
                }
                /* 建号 / 删号 / 改别人的密码：只认 APP 本机（回环）。
                   远端就算管理员也只能看列表、改自己的密码——注册权限不出设备。 */
                boolean manage = "add".equals(op) || "del".equals(op)
                        || "delete".equals(op) || "rm".equals(op)
                        || "passwd".equals(op) || "reset".equals(op);
                if (manage && !loopback) {
                    DiagLog.log("远端试图管账号（已拒）：" + ip + " op=" + op + " user=" + cfgUser);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"only the app on this device can create or delete accounts\"}"
                                    .getBytes("UTF-8"), true);
                    return;
                }
                String ures;
                if ("add".equals(op)) {
                    boolean asAdmin = "1".equals(param(query, "admin"));
                    ures = users.add(nm, np, asAdmin);
                } else if ("del".equals(op) || "delete".equals(op) || "rm".equals(op)) {
                    ures = users.remove(nm);
                } else if ("passwd".equals(op) || "reset".equals(op)) {
                    ures = users.passwd(nm, np);
                } else if ("selfpass".equals(op)) {
                    String who = cfgUser != null ? cfgUser : nm;
                    ures = users.passwd(who, np);
                } else {
                    ures = "{\"ok\":false,\"error\":\"unknown op\"}";
                }
                DiagLog.log("账号管理 op=" + op + " name=" + nm + " → " + ures);
                send(s, "application/json; charset=utf-8", ures.getBytes("UTF-8"), true);
            } else if ("/api/fingerprint".equals(route)
                    || "/api/cert".equals(route)) {
                /* 只回证书 SHA-256：证书本身是公开信息，这不降低安全性；
                 * 给 camctl fingerpoint / 网页做 pinning 核对用。 */
                String fpTxt = Tls.fingerprint(host.context());
                String spkiTxt = Tls.spkiBase64(host.context());
                /* 第一行仍是整证书 SHA-256（老客户端只读第一行，保持兼容）；
                 * 再补 spki= 一行，camctl trust 拿它做 curl --pinnedpubkey */
                StringBuilder fb = new StringBuilder();
                fb.append(fpTxt == null ? "unavailable" : fpTxt).append("\n");
                if (spkiTxt != null) fb.append("spki=").append(spkiTxt).append("\n");
                send(s, "text/plain; charset=utf-8", fb.toString().getBytes("UTF-8"), true);
            } else if ("/api/status".equals(route)) {
                // 通道关：状态也是信息（设备名、分辨率、是否设口令），要真凭据才给
                if (cfgUser == null && !operatorAuthorized(ip, webTok, camPass, appId,
                        path, sigHeader)) {
                    DiagLog.log("读状态被拒（无令牌/口令/签名）：" + ip);
                    deny401(s, "token or signature required");
                    return;
                }
                send(s, "application/json; charset=utf-8",
                        host.statusJson().getBytes("UTF-8"), true);
            } else if ("/cameras".equals(route) || "/api/cameras".equals(route)) {
                // 设备下拉：内置前后摄 + USB 外接（LENS_FACING_EXTERNAL）+ 场景里的各路轨道。
                // 这是纯元数据（名字、朝向、最大分辨率），不含任何画面，与 /api/camcaps 同档，
                // 不做鉴权：插件拿不到它就只能退回内置的前后摄，"选哪一路轨道"永远无从谈起。
                // 真正的画面与写操作（/video、/api/config）各有关口，不受影响。
                send(s, "application/json; charset=utf-8",
                        host.camerasJson().getBytes("UTF-8"), true);
            } else if ("/api/camcaps".equals(route)) {
                /* 这台机器到底能不能前后同开：给 getConcurrentCameraIds 的结果 */
                send(s, "application/json; charset=utf-8",
                        CameraDevices.concurrentJson(host.context()).getBytes("UTF-8"), true);
            } else if ("/api/stop".equals(route)) {
                // 供 camctl stopservice 用：让服务自己走 stopEverything + stopSelf
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    DiagLog.log("停服务被拒（无凭据）：" + ip + " " + ua);
                    denyJson(s, "pass or signature required");
                    return;
                }
                boolean want = host.requestStop();
                send(s, "text/plain; charset=utf-8",
                        (want ? "stopping" : "not running").getBytes("UTF-8"), true);
            } else if ("/api/log".equals(route)
                    || "/api/log/stream".equals(route)
                    || "/api/log/sse".equals(route)) {
                /* 日志里有 IP、UA、账号名、口令尝试记录、文件路径：属于敏感信息，要凭据 */
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    DiagLog.log("读日志被拒（无凭据）：" + ip + " " + ua);
                    denyJson(s, "pass or signature required");
                    return;
                }
                if ("/api/log".equals(route)) {
                    send(s, "text/plain; charset=utf-8",
                            host.logTail(24000).getBytes("UTF-8"), true);
                } else {
                    streamLog(s, "/api/log/sse".equals(route));
                }
            } else if ("/api/guard/request".equals(route)) {
                /* 重置前的系统锁屏验证：要清单 + 已配对签名 / 网页 token */
                if (!CamManifest.declared(manif, null) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"manifest required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String gTag = AppId.tag(appId);
                int gSc = SigCheck.verify(gTag, path, sigHeader);
                if ((!PairStore.paired(gTag) || gSc != SigCheck.OK) && !WebAuth.check(webTok)) {
                    DiagLog.log("锁屏验证被拒（" + SigCheck.reason(gSc) + "）：" + ip + " app=" + gTag);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"signature required\"}".getBytes("UTF-8"), true);
                    return;
                }
                send(s, "application/json; charset=utf-8",
                        host.guardRequest().getBytes("UTF-8"), true);
            } else if ("/api/guard/state".equals(route)) {
                if (cfgUser == null && !operatorAuthorized(ip, webTok, camPass, appId,
                        path, sigHeader)) {
                    DiagLog.log("读锁屏态被拒（无令牌/口令/签名）：" + ip);
                    deny401(s, "token or signature required");
                    return;
                }
                send(s, "application/json; charset=utf-8",
                        host.guardState().getBytes("UTF-8"), true);
            } else if ("/api/passwd".equals(route)) {
                // 设/清配置口令：必须清单 + 已配对签名，防止有人直接把口令改掉
                if (!CamManifest.declared(manif, null) && !WebAuth.check(webTok)) {
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"manifest required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String pTag = AppId.tag(appId);
                int pSc = SigCheck.verify(pTag, path, sigHeader);
                if ((!PairStore.paired(pTag) || pSc != SigCheck.OK) && !WebAuth.check(webTok)) {
                    DiagLog.log("设口令被拒（" + SigCheck.reason(pSc) + "）：" + ip + " app=" + pTag);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"signature required\"}".getBytes("UTF-8"), true);
                    return;
                }
                /* reset password：必须先过锁屏验证（当前口令），再写新口令 */
                String rst = param(query, "reset");
                if ("1".equals(rst) || "true".equals(rst)) {
                    String rt = param(query, "rtoken");
                    String cur = param(query, "verify");
                    if (cur == null || cur.length() == 0) cur = param(query, "current");
                    boolean ok = host.guardConsume(rt) || host.checkCamPass(cur);
                    if (!ok) {
                        DiagLog.log("重置口令被拒（系统锁屏验证未通过）：" + ip);
                        send(s, "application/json; charset=utf-8",
                                "{\"error\":\"verify failed\"}".getBytes("UTF-8"), true);
                        return;
                    }
                }
                String res = host.setCamPass(param(query, "new"),
                        "1".equals(param(query, "clear")));
                send(s, "application/json; charset=utf-8", res.getBytes("UTF-8"), true);
            } else if ("/api/pickfolder".equals(route)) {
                /* 让 APP 弹系统文件夹选择器（选完自己写进 Config，网页点「应用」生效） */
                if (!operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    DiagLog.log("弹文件夹选择器被拒（无令牌/口令/签名）：" + ip);
                    deny401(s, "token or signature required");
                    return;
                }
                host.pickFolder();
                send(s, "text/plain; charset=utf-8",
                        "已把文件夹选择器调到平板上，请在设备上选目录".getBytes("UTF-8"), true);
            } else if ("/api/config".equals(route)) {
                /* 改配置的凭据：账号令牌 / 本机回环 / 已配对且签名有效的客户端（OBS 插件这类）。
                   最后一档必须有：账号令牌存在内存里，APP 进程一被系统杀掉就全失效，而插件只会
                   揣着旧令牌继续重试，客服端看到的就是"控制完全失灵"。配对是手动扫码建立的信任，
                   签名又覆盖 path，够得上改配置这一档权限。 */
                if (cfgUser == null && !loopback
                        && !operatorAuthorized(ip, webTok, camPass, appId, path, sigHeader)) {
                    DiagLog.log("改配置被拒（未登录）：" + ip);
                    send(s, "application/json; charset=utf-8",
                            "{\"error\":\"login required\"}".getBytes("UTF-8"), true);
                    return;
                }
                String cam = param(query, "cam");
                String preset = param(query, "preset");
                String quality = param(query, "quality");
                String port = param(query, "port");
                String mode = param(query, "mode");
                String fps = param(query, "fps");
                String rot = param(query, "rot");
                String source = param(query, "source");
                String dvdDir = param(query, "dvddir");
                String dual = param(query, "dual");
                String cam2 = param(query, "cam2");
                String rot2 = param(query, "rot2");
                String res = host.applyConfig(cam, preset, quality, port, mode, fps, rot,
                        source, dvdDir, dual, cam2, rot2);
                /* 谁的登录态改的，就记到谁头上（管理员可以带 ?user= 改别人的） */
                String owner = cfgUser;
                if (owner == null) owner = Users.ADMIN;   // 本机 APP 的改动记到管理员
                String want = param(query, "user");
                if (want != null && want.length() > 0 && users != null
                        && cfgUser != null && users.isAdmin(cfgUser)
                        && users.has(want)) {
                    owner = want;
                }
                try {
                    host.captureUserProfile(owner);
                } catch (Throwable t) {
                    DiagLog.log("回写账号配置异常：" + t);
                }
                send(s, "application/json; charset=utf-8", res.getBytes("UTF-8"), true);
            } else {
                send(s, "text/plain; charset=utf-8",
                        "404".getBytes("UTF-8"), false);
            }
        } catch (Exception e) {
            Log.w(TAG, "处理请求异常: " + e);
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
            clients.decrementAndGet();
        }
    }

    /**
     * 只还原 %XX，绝不动 '+'。
     *
     * 清单 base64 里的 '+' 是本体：网页端用 encodeURIComponent() 拼 ?m= 时会把它改成
     * "%2B"，这里不还原就整份清单解废，客户端被误判成"没声明权限"，只拿到 No Signal
     * Input 占位图。反过来，有些客户端（Termux curl / 插件调试）直接发裸 '+'，用
     * java.net.URLDecoder 会把 '+' 当空格吃掉，同样解废 —— 所以两样都不能用，
     * 只做百分号还原。
     */
    private static String pctDecode(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    sb.append((char) (hi * 16 + lo));
                    i += 2;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String queryValue(String query, String key) {
        if (query == null || query.length() == 0) return null;
        String[] kv = query.split("&");
        for (String p : kv) {
            int e = p.indexOf('=');
            if (e <= 0) continue;
            if (key.equals(p.substring(0, e))) return p.substring(e + 1);
        }
        return null;
    }

    /** 10/172.16-31/192.168/127 才算私有网段；公网地址一律不给清单 */
    private static boolean isPrivateIp(String ip) {
        if (ip == null || ip.length() == 0 || "?".equals(ip)) return false;
        if (ip.startsWith("127.") || ip.startsWith("10.") || ip.startsWith("192.168.")) return true;
        if (ip.startsWith("172.")) {
            try {
                String[] p = ip.split("\\.");
                int o = Integer.parseInt(p[1]);
                return p.length == 4 && o >= 16 && o <= 31;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static String manifestReason(String manif) {
        if (manif == null || manif.trim().length() == 0) {
            return "CamManifest.xml missing";
        }
        return "CamManifest.xml declares no permission";
    }

    /** 没资格时的 No Signal 流：一直推，直到连接断开 */
    private void streamNoSignal(Socket s, String ip, String ua, String reason) throws Exception {
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.0 200 OK\r\n"
                + "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n").getBytes("UTF-8"));
        out.flush();
        while (running && !s.isClosed()) {
            byte[] f = NoSignalFrame.jpeg(ip, ua, reason);
            out.write("--frame\r\n".getBytes("UTF-8"));
            out.write("Content-Type: image/jpeg\r\n".getBytes("UTF-8"));
            out.write(("Content-Length: " + f.length + "\r\n\r\n").getBytes("UTF-8"));
            out.write(f);
            out.write("\r\n".getBytes("UTF-8"));
            out.flush();
            Thread.sleep(1000);
        }
    }

    /** 被拒时的黑屏字幕流；返回 true 表示中途用户放行了，调用方应接回真实流 */
    private boolean streamDenied(Socket s, String ip, String ua) throws Exception {
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.0 200 OK\r\n"
                + "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n").getBytes("UTF-8"));
        out.flush();
        while (running && !s.isClosed()) {
            int st = Acl.lookup(ip, ua);
            if (st == Acl.ALLOW || st == Acl.ONCE) return true;
            byte[] f = DenyFrame.jpeg(ip, ua);
            out.write("--frame\r\n".getBytes("UTF-8"));
            out.write("Content-Type: image/jpeg\r\n".getBytes("UTF-8"));
            out.write(("Content-Length: " + f.length + "\r\n\r\n").getBytes("UTF-8"));
            out.write(f);
            out.write("\r\n".getBytes("UTF-8"));
            out.flush();
            Thread.sleep(1000);
        }
        return false;
    }

    private void streamMjpeg(Socket s) throws Exception {
        streamMjpeg(s, false);
    }

    /** second=true 时推双采集的第二路；两路各自独立的连接与序号 */
    private void streamMjpeg(Socket s, boolean second) throws Exception {
        streamMjpeg(s, second, null);
    }

    /** src 非空：这条连接只出这一路源的画面（单信号），不套场景布局 */
    private void streamMjpeg(Socket s, boolean second, String src) throws Exception {
        OutputStream out = s.getOutputStream();
        out.write(("HTTP/1.0 200 OK\r\n"
                + "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n").getBytes("UTF-8"));
        out.flush();

        long lastSeq = -1;
        byte[] lastSrc = null;
        while (running && !s.isClosed()) {
            byte[] frame;
            long seq;
            if (src != null) {
                /* 单信号：直接转发该源的原始帧，帧变了才发 */
                frame = host.sceneSourceFrame(src);
                seq = (frame == null) ? -1 : System.identityHashCode(frame);
                if (frame == null || frame == lastSrc) { Thread.sleep(8); continue; }
                lastSrc = frame;
            } else {
                frame = second ? host.latestFrame2() : host.latestFrame();
                seq = second ? host.frameSeq2() : host.frameSeq();
                if (frame == null || seq == lastSeq) {
                    Thread.sleep(5);
                    continue;
                }
                lastSeq = seq;
            }
            /* 歌曲信息直接烧进画面：客户端那边不用再加浏览器源 */
            try { frame = host.npFrame(frame); } catch (Throwable ignored) { }
            long t0 = System.currentTimeMillis();
            out.write("--frame\r\n".getBytes("UTF-8"));
            out.write("Content-Type: image/jpeg\r\n".getBytes("UTF-8"));
            out.write(("Content-Length: " + frame.length + "\r\n\r\n").getBytes("UTF-8"));
            out.write(frame);
            out.write("\r\n".getBytes("UTF-8"));
            out.flush();
            try { host.noteSend(second, frame.length, System.currentTimeMillis() - t0); } catch (Throwable ignored) { }
        }
    }

    /**
     * 日志实时推送：连上来先补最近 30 行，然后每新增一行立刻发出去。
     * 纯文本模式给终端 curl 用，SSE 模式给浏览器用。
     */
    private void streamLog(Socket s, boolean sse) throws Exception {
        OutputStream out = s.getOutputStream();
        String hdr = sse
                ? "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\nX-Accel-Buffering: no\r\nConnection: close\r\n\r\n"
                : "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(hdr.getBytes("UTF-8"));
        out.flush();

        String p = DiagLog.path();
        java.io.File f = (p == null || p.startsWith("未")) ? null : new java.io.File(p);
        if (f == null || !f.exists()) {
            out.write("(日志尚未就绪，先在手机上打开 CamStream)\n".getBytes("UTF-8"));
            out.flush();
            return;
        }

        String tail = host.logTail(6000);
        String[] hist = tail.split("\n");
        int from = Math.max(0, hist.length - 30);
        for (int i = from; i < hist.length; i++) {
            String ln = hist[i].trim();
            if (ln.isEmpty())
                continue;
            out.write((sse ? "data: " + ln + "\n\n" : ln + "\n").getBytes("UTF-8"));
        }
        if (sse)
            out.write(": connected\n\n".getBytes("UTF-8"));
        out.flush();

        long pos = f.length();
        long lastPing = System.currentTimeMillis();
        while (running && !s.isClosed()) {
            long len = f.length();
            if (len < pos)
                pos = 0; /* 日志轮转，从头再来 */
            if (len > pos) {
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                byte[] buf = new byte[(int) (len - pos)];
                raf.seek(pos);
                raf.readFully(buf);
                raf.close();
                pos = len;
                String txt = new String(buf, "UTF-8");
                for (String ln : txt.split("\n")) {
                    String t = ln.trim();
                    if (t.isEmpty())
                        continue;
                    out.write((sse ? "data: " + t + "\n\n" : t + "\n").getBytes("UTF-8"));
                }
                out.flush();
            }
            if (sse && System.currentTimeMillis() - lastPing > 15000) {
                out.write(": ping\n\n".getBytes("UTF-8"));
                out.flush();
                lastPing = System.currentTimeMillis();
            }
            Thread.sleep(150);
        }
    }

    private void send(Socket s, String type, byte[] body, boolean noCache)
            throws Exception {
        OutputStream out = s.getOutputStream();
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.0 200 OK\r\n");
        sb.append("Content-Type: ").append(type).append("\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        if (noCache) sb.append("Cache-Control: no-store\r\n");
        // 安全头：不让浏览器嗅探 MIME、不让别的站嵌进来点
        sb.append("X-Content-Type-Options: nosniff\r\n");
        sb.append("X-Frame-Options: SAMEORIGIN\r\n");
        // 只对 HTML 下 CSP：脚本和样式仍是内联的（页面自带 <style> 与大量 style="" 属性），
        // 所以 script-src / style-src 都要放 unsafe-inline——漏掉 style-src 会让它回落到
        // default-src 'self'，整页 CSS 被拦掉（1.6.81~1.6.90 的「白纸黑字」就是这么来的）；
        // 但 object/base 全禁掉，避免被塞 base 或外部对象改写解析基准
        if (type != null && type.startsWith("text/html")) {
            sb.append("Content-Security-Policy: default-src 'self'; img-src 'self' data: blob:; "
                    + "style-src 'self' 'unsafe-inline'; "
                    + "script-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'\r\n");
        }
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private byte[] readAsset(String name) throws Exception {
        InputStream is = host.context().getAssets().open(name);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return bos.toByteArray();
    }

    /** HTML 实体转义：任何来自请求的字符串要拼进响应正文之前都先过这一层。
     *  APP 现在只用它来挡 text/html 的回显；即便将来有人把某个接口改成
     *  text/html，也不会因为自报的 X-App-Id 里带标签而变成反射型 */
    /** JSON 字符串转义（esc 是 HTML 那套，接口里的歌名/路径不能直接用它） */
    static String jesc(String v) {
        if (v == null) return "";
        StringBuilder b = new StringBuilder(v.length() + 8);
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.toString();
    }

    static String esc(String v) {
        if (v == null) return "";
        StringBuilder b = new StringBuilder(v.length() + 8);
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private static String nvl(String v) { return v == null ? "" : v; }

    private static Integer intOrNull(String v) {
        try { return v == null ? null : Integer.valueOf(v.trim()); }
        catch (Exception e) { return null; }
    }

    private static int actionOf(String v) {
        if (v == null) return Rules.ASK;
        if ("allow".equalsIgnoreCase(v) || "1".equals(v)) return Rules.ALLOW;
        if ("deny".equalsIgnoreCase(v) || "2".equals(v)) return Rules.DENY;
        return Rules.ASK;
    }

    private static String actionName(int a) {
        if (a == Rules.ALLOW) return "allow";
        if (a == Rules.DENY) return "deny";
        return "ask";
    }

    private static String param(String query, String key) {
        if (query == null || query.isEmpty()) return null;
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0 && kv.substring(0, eq).equals(key)) {
                try {
                    return java.net.URLDecoder.decode(kv.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return kv.substring(eq + 1);
                }
            }
        }
        return null;
    }

    /** 取本机局域网 IP，给用户看直播地址用 */
    public static String localIp() {
        try {
            List<NetworkInterface> nifs = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface nif : nifs) {
                if (nif.isLoopback() || !nif.isUp()) continue;
                for (InetAddress a : Collections.list(nif.getInetAddresses())) {
                    if (!a.isLoopbackAddress() && a.getHostAddress().indexOf(':') < 0) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }
}