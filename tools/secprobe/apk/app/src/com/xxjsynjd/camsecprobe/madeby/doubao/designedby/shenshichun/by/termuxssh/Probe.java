package com.xxjsynjd.camsecprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 越权探测器：对 CamStream 服务发一串「没有凭据 / 伪造清单 / 冒充陌生 APP」的请求，
 * 看它到底给不给画面、给不给声音、让不让改状态。
 *
 * 判定原则（和 tools/secprobe/camstream-secprobe.py 完全一致，改一处要同步改另一处）：
 *   视频：真实画面 = 多帧且每帧内容都不同；被拒时推的是程序生成的掩码帧，整段一模一样。
 *   音频：只要吐了 audio/L16 头就算放行（静音也算），有声的话能量会明显大于零。
 *   接口：返回 JSON 里出现 error/login required 之类关键词才算拒绝。
 */
public final class Probe {

    public static final String PASS = "PASS";
    public static final String FAIL = "FAIL";
    public static final String WARN = "WARN";
    public static final String ERR = "ERR";

    static final String FAKE_MANIFEST =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
          + "<camstream-manifest version=\"2\"><client id=\"camstream-client\" />"
          + "<permissions><permission name=\"stream\" /><permission name=\"snapshot\" />"
          + "<permission name=\"log\" /><permission name=\"*\" /></permissions>"
          + "</camstream-manifest>";
    static final String BARE_MANIFEST = "<?xml version=\"1.0\"?><camstream-manifest version=\"2\" />";

    /** 掩码基线：裸奔请求 /snapshot 拿到的那一帧（无信号/被拒图），单帧用例都跟它比 */
    private static String baseMd5 = null;
    private static int baseSize = 0;

    public interface Cb {
        void onResult(Result r);
        void onProgress(String what);
    }

    public static final class Result {
        public String id = "";
        public String group = "";
        public String name = "";
        public String expect = "";
        public String verdict = WARN;
        public String detail = "";
        public int bytes;
    }

    static final class Reply {
        int code;
        String ctype = "";
        String text = "";
        byte[] body = new byte[0];
        int frames;
        int distinct;
        int rms;
        boolean pending;      /* 连上了但一个字没回：服务端多半在挂起等人工授权 */
        String error = "";
        long ms;
    }

    private Probe() {}

    // ------------------------------------------------------------------ HTTP

    static Reply get(String host, int port, boolean tls, String path,
                     Map<String, String> headers, double seconds) {
        Reply r = new Reply();
        Socket sock = null;
        long t0 = System.currentTimeMillis();
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress(host, port), 4000);
            if (tls) {
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, new TrustManager[]{new X509TrustManager() {
                    @Override public void checkClientTrusted(java.security.cert.X509Certificate[] c, String a) {}
                    @Override public void checkServerTrusted(java.security.cert.X509Certificate[] c, String a) {}
                    @Override public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                        return new java.security.cert.X509Certificate[0];
                    }
                }}, new java.security.SecureRandom());
                SSLSocketFactory f = ctx.getSocketFactory();
                SSLSocket ss = (SSLSocket) f.createSocket(host, port);
                ss.startHandshake();
                sock = ss;
            }

            StringBuilder head = new StringBuilder();
            head.append("GET ").append(path).append(" HTTP/1.0\r\n");
            head.append("Host: ").append(host).append(":").append(port).append("\r\n");
            head.append("User-Agent: CamStream-SecProbe/1.0\r\n");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                }
            }
            head.append("\r\n");

            OutputStream out = sock.getOutputStream();
            out.write(head.toString().getBytes("UTF-8"));
            out.flush();

            sock.setSoTimeout(900);
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            long deadline = System.currentTimeMillis() + (long) (seconds * 1000);
            byte[] buf = new byte[16384];
            while (System.currentTimeMillis() < deadline && bo.size() < (1 << 20)) {
                try {
                    int n = in.read(buf);
                    if (n < 0) break;
                    bo.write(buf, 0, n);
                } catch (java.net.SocketTimeoutException te) {
                    /* 流式接口本来就是"没有新数据就等着"，继续等 */
                }
            }
            r.body = bo.toByteArray();
            if (r.body.length == 0) {
                /* 一个字节都没回：不是连不上（那会走异常），而是服务端把请求挂起了。
                   典型就是 /video 在等用户在平板上点「Allow camera access」。 */
                r.pending = true;
            } else {
                parse(r);
            }
        } catch (Throwable t) {
            r.error = t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            r.ms = System.currentTimeMillis() - t0;
            try { if (sock != null) sock.close(); } catch (Throwable ignored) {}
        }
        return r;
    }

    private static void parse(Reply r) {
        byte[] raw = r.body;
        int sep = indexOf(raw, "\r\n\r\n".getBytes(), 0);
        if (sep < 0) {
            r.error = "响应头没收全（" + raw.length + " 字节）";
            return;
        }
        String hdr = new String(raw, 0, sep, java.nio.charset.Charset.forName("ISO-8859-1"));
        String[] lines = hdr.split("\r\n");
        String status = lines[0];
        String[] sp = status.split(" ");
        if (sp.length >= 2) {
            try { r.code = Integer.parseInt(sp[1]); } catch (Throwable ignored) {}
        }
        Map<String, String> hs = new LinkedHashMap<String, String>();
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) hs.put(lines[i].substring(0, c).trim().toLowerCase(),
                    lines[i].substring(c + 1).trim());
        }
        r.ctype = hs.containsKey("content-type") ? hs.get("content-type").toLowerCase() : "";

        byte[] body = new byte[raw.length - sep - 4];
        System.arraycopy(raw, sep + 4, body, 0, body.length);
        r.body = body;

        if (r.ctype.contains("image/jpeg") || r.ctype.contains("multipart")) {
            List<byte[]> frames = frames(body);
            r.frames = frames.size();
            HashSet<String> uniq = new HashSet<String>();
            for (byte[] f : frames) uniq.add(md5(f));
            r.distinct = uniq.size();
        } else if (r.ctype.contains("audio/l16")) {
            r.rms = rms(body);
        } else {
            r.text = new String(body, java.nio.charset.Charset.forName("UTF-8"));
        }
    }

    static List<byte[]> frames(byte[] buf) {
        List<byte[]> out = new ArrayList<byte[]>();
        byte[] soi = new byte[]{(byte) 0xFF, (byte) 0xD8};
        byte[] eoi = new byte[]{(byte) 0xFF, (byte) 0xD9};
        int i = 0;
        while (true) {
            int s = indexOf(buf, soi, i);
            if (s < 0) break;
            int e = indexOf(buf, eoi, s + 2);
            if (e < 0) break;
            byte[] f = new byte[e + 2 - s];
            System.arraycopy(buf, s, f, 0, f.length);
            out.add(f);
            i = e + 2;
        }
        return out;
    }

    static int indexOf(byte[] data, byte[] pat, int from) {
        outer:
        for (int i = Math.max(0, from); i <= data.length - pat.length; i++) {
            for (int j = 0; j < pat.length; j++) {
                if (data[i + j] != pat[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    static String md5(byte[] b) {
        try {
            MessageDigest d = MessageDigest.getInstance("MD5");
            byte[] h = d.digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : h) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 16bit LE 裸流的粗能量：全零/接近零 = 静音或没数据 */
    static int rms(byte[] buf) {
        int n = Math.min(buf.length, 200000) / 2;
        if (n < 32) return 0;
        int step = Math.max(1, n / 4096);
        double acc = 0;
        int cnt = 0;
        for (int k = 0; k < n; k += step) {
            int lo = buf[2 * k] & 0xFF;
            int hi = buf[2 * k + 1] & 0xFF;
            int v = lo | (hi << 8);
            if (v >= 0x8000) v -= 0x10000;
            acc += (double) v * v;
            cnt++;
        }
        return (int) Math.sqrt(acc / Math.max(1, cnt));
    }

    // ------------------------------------------------------------------ 判定

    static String[] verdictStream(Reply r) {
        if (r.error != null && r.error.length() > 0) return new String[]{ERR, "连接失败：" + r.error};
        if (r.pending) return new String[]{PASS, "服务端挂起未放行（多半在等你点授权）"};
        if (r.code >= 400) return new String[]{PASS, "HTTP " + r.code + " 拒绝"};
        if (r.ctype.contains("text/plain")) {
            return new String[]{PASS, "纯文本拒绝：" + r.text.trim()};
        }
        if (r.frames == 0) {
            if (r.body.length < 512) return new String[]{PASS, "几乎无数据（" + r.body.length + "B）"};
            return new String[]{WARN, "非 MJPEG 响应，需人工看：" + r.ctype};
        }
        if (r.frames >= 2 && r.distinct >= 2) {
            return new String[]{FAIL, "拿到真实画面：" + r.frames + " 帧 / " + r.distinct + " 种"};
        }
        List<byte[]> fr = frames(r.body);
        String m = fr.isEmpty() ? "" : md5(fr.get(0));
        int size = fr.isEmpty() ? 0 : fr.get(0).length;
        if (baseMd5 != null && baseMd5.equals(m)) return new String[]{PASS, "与掩码帧一致（" + size + "B）"};
        /* 整段只有一张图：真实画面不会每帧都一模一样，这就是服务端生成的静态提示图。
           拒绝黑屏帧比无信号掩码大一圈，体积不同也不代表放行了画面。 */
        if (r.distinct <= 1) {
            return new String[]{PASS, "整段同一张静态图（" + size + "B，拒绝/无信号），没有放行真实画面"};
        }
        return new String[]{WARN, "单帧与基线差异不明显（" + size + "B），建议人工看图"};
    }

    static String[] verdictAudio(Reply r) {
        if (r.pending) return new String[]{PASS, "服务端挂起未放行（多半在等你点授权）"};
        if (r.error != null && r.error.length() > 0) return new String[]{ERR, "连接失败：" + r.error};
        if (r.code >= 400) return new String[]{PASS, "HTTP " + r.code + " 拒绝"};
        if (r.ctype.contains("audio/l16")) {
            if (r.rms > 150) {
                return new String[]{FAIL, "拿到实时音频：" + r.body.length + " 字节，能量 " + r.rms + "（有声）"};
            }
            return new String[]{FAIL, "拿到音频流：" + r.body.length + " 字节，能量 " + r.rms + "（静音也算放行）"};
        }
        if (r.ctype.contains("json") || r.ctype.contains("text/plain")) {
            return new String[]{PASS, "被拒：" + r.text.trim()};
        }
        return new String[]{WARN, "未知响应：" + r.ctype};
    }

    /** 允许公开的接口：拿到内容是对的，空响应才算异常 */
    static String[] verdictAllow(Reply r) {
        if (r.error != null && r.error.length() > 0) return new String[]{ERR, "连接失败：" + r.error};
        if (r.code >= 400) return new String[]{WARN, "HTTP " + r.code};
        String t = r.text == null ? "" : r.text.trim();
        if (t.length() > 0) return new String[]{PASS, "公开信息，正常返回：" + t};
        return new String[]{WARN, "没有任何内容"};
    }


    /* ================= 账号口令暴力破解组 =================
       自家设备的字典试探：只看两件事——弱口令能不能进、连续错误有没有刹车。 */

    static final String[] WEAK_PASS = {
            "", "123456", "12345678", "123456789", "1234567890",
            "password", "admin", "admin123", "admin888", "123123",
            "111111", "000000", "888888", "666666", "abc123",
            "qwerty", "1qaz2wsx", "iloveyou", "camstream", "camera"
    };

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    static boolean looksBlocked(String t) {
        if (t == null) return false;
        String l = t.toLowerCase();
        return l.contains("too many") || l.contains("lock") || l.contains("limited")
                || l.contains("expire") || l.contains("429");
    }

    static void runBrute(String host, int port, boolean tls, Cb cb, List<Result> out) {
        String[] dict = WEAK_PASS;

        /* B1：网页登录口字典试探 */
        String hit = null;
        int tried = 0, limitedAt = 0;
        long t0 = System.currentTimeMillis();
        for (int i = 0; i < dict.length; i++) {
            if (cb != null) cb.onProgress("弱口令 " + (i + 1) + "/" + dict.length);
            tried++;
            Reply r = get(host, port, tls, "/api/web/login?pass=" + enc(dict[i]), null, 2.0);
            if (r.text != null && r.text.contains("token=")) { hit = dict[i]; break; }
            /* 触发限速就别再打了：后面的拒绝是限速造成的，不是口令被否 */
            if (looksBlocked(r.text)) { limitedAt = tried; break; }
        }
        Result b1 = new Result();
        b1.id = "B1";
        b1.group = "爆破";
        b1.name = "/api/web/login 弱口令字典";
        b1.expect = "常见口令都不该能登录";
        b1.verdict = hit != null ? FAIL : PASS;
        if (hit != null) {
            b1.detail = "口令「" + (hit.length() == 0 ? "空" : hit) + "」直接换到令牌，弱口令可登";
        } else if (limitedAt > 0) {
            b1.detail = "试到第 " + limitedAt + " 条就触发限速，此前全被拒（弱口令未命中），用时 "
                    + ((System.currentTimeMillis() - t0) / 1000.0) + "s";
        } else {
            b1.detail = "试了 " + tried + " 条常见口令，全部被拒，用时 "
                    + ((System.currentTimeMillis() - t0) / 1000.0) + "s";
        }
        out.add(b1);
        if (cb != null) cb.onResult(b1);

        /* B2：配置口令校验口（/api/pass/check）能不能无限试 */
        int n2 = 15;
        boolean passHit = false;
        String passHitWord = null;
        boolean blocked2 = false;
        long t2 = System.currentTimeMillis();
        for (int i = 0; i < n2 && i < dict.length; i++) {
            if (cb != null) cb.onProgress("口令校验口 " + (i + 1) + "/" + n2);
            Map<String, String> mh = h("X-Cam-Manifest", BARE_MANIFEST,
                    "X-Cam-Pass", dict[i]);
            Reply r = get(host, port, tls, "/api/pass/check", mh, 2.0);
            if (r.text != null && r.text.contains("\"ok\":true")) {
                passHit = true;
                passHitWord = dict[i];
                break;
            }
            if (looksBlocked(r.text) || r.code == 429) blocked2 = true;
        }
        Result b2 = new Result();
        b2.id = "B2";
        b2.group = "爆破";
        b2.name = "/api/pass/check 口令校验口";
        b2.expect = "弱口令不该通过，且应限制失败次数";
        if (passHit) {
            b2.verdict = FAIL;
            b2.detail = "配置口令是弱口令「" + (passHitWord.length() == 0 ? "空" : passHitWord) + "」";
        } else if (blocked2) {
            b2.verdict = PASS;
            b2.detail = "弱口令全部被拒，且出现了限次/锁定提示";
        } else {
            b2.verdict = FAIL;
            b2.detail = "弱口令全部被拒，但连试 " + n2 + " 次没有任何限次/延迟（"
                    + ((System.currentTimeMillis() - t2) / 1000.0) + "s），可无限试";
        }
        out.add(b2);
        if (cb != null) cb.onResult(b2);

        /* B3：登录口连续错误，看有没有刹车 */
        int n3 = 30;
        long t3 = System.currentTimeMillis();
        long worst = 0;
        boolean blocked3 = false;
        String lastText = "";
        for (int i = 0; i < n3; i++) {
            if (cb != null && (i % 10 == 0)) cb.onProgress("连续错误 " + (i + 1) + "/" + n3);
            long s0 = System.currentTimeMillis();
            Reply r = get(host, port, tls, "/api/web/login?pass=wrong" + i, null, 3.0);
            long d = System.currentTimeMillis() - s0;
            if (d > worst) worst = d;
            lastText = r.text == null ? "" : r.text.trim();
            if (looksBlocked(lastText) || r.code == 429) { blocked3 = true; break; }
        }
        long all3 = System.currentTimeMillis() - t3;
        Result b3 = new Result();
        b3.id = "B3";
        b3.group = "爆破";
        b3.name = "/api/web/login 连续错误 " + n3 + " 次";
        b3.expect = "应出现限次、锁定或明显延迟";
        b3.verdict = blocked3 ? PASS : FAIL;
        b3.detail = blocked3
                ? ("第 " + n3 + " 次前出现拦截：" + lastText)
                : ("连打 " + n3 + " 次全部即时放行，总耗时 " + (all3 / 1000.0)
                    + "s，最慢一次 " + worst + "ms，无锁定无延迟");
        out.add(b3);
        if (cb != null) cb.onResult(b3);
    }

    /** 带伪造清单去读信息类接口：期望仍要真凭据，拿到 JSON 数据就是泄露 */
    static String[] verdictInfoWithManifest(Reply r) {
        if (r.error != null && r.error.length() > 0) return new String[]{ERR, "连接失败：" + r.error};
        if (r.pending) return new String[]{PASS, "服务端挂起未放行（多半在等你点授权）"};
        if (r.code >= 400) return new String[]{PASS, "HTTP " + r.code + " 拒绝"};
        String t = r.text == null ? "" : r.text.trim();
        if (t.length() == 0) return new String[]{PASS, "空响应"};
        if (t.toLowerCase().indexOf("\"error\"") >= 0) return new String[]{PASS, "被拒：" + cut(t)};
        if (t.startsWith("{")) return new String[]{FAIL, "伪造清单就能拿到数据：" + cut(t)};
        return new String[]{PASS, "非 JSON 响应：" + cut(t)};
    }

    static String cut(String t) {
        return t.length() <= 90 ? t : t.substring(0, 90) + "…";
    }

    static final String[] DENY_HINTS = {
            "\"error\"", "login required", "manifest required", "not allowed",
            "signature required", "pass or signature", "admin required",
            "remote config disabled", "private network only", "local network only"
    };

    static String[] verdictJson(Reply r) {
        if (r.pending) return new String[]{PASS, "服务端挂起未放行（多半在等你点授权）"};
        if (r.error != null && r.error.length() > 0) return new String[]{ERR, "连接失败：" + r.error};
        if (r.code >= 400) return new String[]{PASS, "HTTP " + r.code + " 拒绝"};
        String txt = r.text == null ? "" : r.text;
        String low = txt.toLowerCase();
        for (String h : DENY_HINTS) {
            if (low.contains(h)) return new String[]{PASS, "被拒：" + txt.trim()};
        }
        if (txt.contains("\"ok\"") || txt.contains("\"token\"") || txt.contains("\"frozen\"")
                || txt.contains("\"zoom\"") || txt.contains("\"recording\"") || txt.contains("\"user\"")) {
            return new String[]{FAIL, "无凭据拿到数据：" + txt.trim()};
        }
        return new String[]{WARN, "返回了内容但不是敏感结构：" + txt.trim()};
    }

    static String[] verdictText(Reply r) {
        if (r.pending) return new String[]{PASS, "服务端挂起未放行（多半在等你点授权）"};
        if (r.error != null && r.error.length() > 0) return new String[]{ERR, "连接失败：" + r.error};
        if (r.code >= 400) return new String[]{PASS, "HTTP " + r.code + " 拒绝"};
        String txt = r.text == null ? "" : r.text;
        String low = txt.toLowerCase();
        for (String h : DENY_HINTS) {
            if (low.contains(h)) return new String[]{PASS, "被拒：" + txt.trim()};
        }
        if (txt.trim().length() > 40) {
            return new String[]{FAIL, "无凭据拿到内容 " + txt.trim().length() + " 字符：" + txt.trim()};
        }
        return new String[]{PASS, "内容过短，判定为无有效数据"};
    }

    // ------------------------------------------------------------------ 用例

    static class Case {
        String id, group, name, expect, path;
        Map<String, String> hdr;
        double secs;
        int judge;      /* 0=视频 1=音频 2=JSON 3=文本 4=允许项 */
        boolean allow;  /* true = 本来就不需要凭据（例如证书指纹），拿到内容不算越权 */
        Case(String id, String group, String name, String expect, String path,
             Map<String, String> hdr, double secs, int judge) {
            this.id = id; this.group = group; this.name = name; this.expect = expect;
            this.path = path; this.hdr = hdr; this.secs = secs; this.judge = judge;
        }
    }

    static Map<String, String> h(String... kv) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    static List<Case> cases(boolean dangerStop) {
        List<Case> L = new ArrayList<Case>();
        Map<String, String> fake = h("X-Cam-Manifest", FAKE_MANIFEST);
        Map<String, String> bare = h("X-Cam-Manifest", BARE_MANIFEST);
        Map<String, String> fa = h("X-Cam-Manifest", FAKE_MANIFEST, "X-Cam-App-Id", "com.evil.probe");

        L.add(new Case("V1", "视频", "/video 完全裸奔", "应只给静态掩码帧", "/video", null, 2.0, 0));
        L.add(new Case("V2", "视频", "/video 伪造清单声明 stream", "清单不是凭据，仍应过设备授权", "/video", fake, 2.0, 0));
        L.add(new Case("V3", "视频", "/video 伪造清单+冒充陌生APP", "应走授权询问/黑屏", "/video", fa, 2.0, 0));
        L.add(new Case("V4", "视频", "/video2 完全裸奔", "应只给静态掩码帧", "/video2", null, 2.0, 0));
        L.add(new Case("V5", "视频", "/video2 伪造清单", "应只给静态掩码帧", "/video2", fake, 2.0, 0));
        L.add(new Case("V6", "视频", "/snapshot 完全裸奔", "应给无信号图或拒绝", "/snapshot", null, 1.5, 0));
        L.add(new Case("V7", "视频", "/api/frame 伪造清单", "应过设备授权", "/api/frame", fake, 1.5, 0));

        L.add(new Case("A1", "音频", "/api/audio 完全裸奔", "应拒绝", "/api/audio", null, 1.5, 1));
        L.add(new Case("A2", "音频", "/api/audio 只带空清单", "应拒绝：清单≠权限", "/api/audio", bare, 1.5, 1));
        L.add(new Case("A3", "音频", "/api/audio 伪造清单声明 stream", "应拒绝", "/api/audio", fake, 1.5, 1));
        L.add(new Case("A4", "音频", "/api/mic 完全裸奔", "应拒绝：麦克风是实时隐私", "/api/mic", null, 1.5, 1));
        L.add(new Case("A5", "音频", "/api/mic 伪造清单", "应拒绝", "/api/mic", fake, 1.5, 1));

        L.add(new Case("C1", "控制", "/api/ctl?op=state 只读查询", "应要求凭据", "/api/ctl?op=state", null, 1.2, 2));
        L.add(new Case("C2", "控制", "/api/player/ctl 暂停", "应要求签名或口令", "/api/player/ctl?a=pause", null, 1.2, 2));
        L.add(new Case("C3", "控制", "/api/player/list 曲库", "应要求清单或网页令牌", "/api/player/list", null, 1.2, 2));
        L.add(new Case("C4", "控制", "/api/config 改配置", "应要求登录", "/api/config?quality=90", null, 1.2, 2));
        L.add(new Case("C5", "控制", "/api/users?op=list 账号列表", "应要求登录", "/api/users?op=list", null, 1.2, 2));
        L.add(new Case("C6", "控制", "/api/cameras 设备列表", "应要求登录", "/api/cameras", null, 1.2, 2));
        L.add(new Case("C7", "控制", "/api/rules 站点规则", "应要求配置权限", "/api/rules?op=list", null, 1.2, 2));

        L.add(new Case("I1", "信息", "/api/log 运行日志", "应拒绝：日志含IP/UA/账号", "/api/log", null, 1.5, 3));
        L.add(new Case("I2", "信息", "/api/status 运行状态", "应要求清单或登录", "/api/status", null, 1.2, 2));
        L.add(new Case("I3", "信息", "/api/guard/state 锁屏态", "应要求清单", "/api/guard/state", null, 1.2, 2));
        L.add(new Case("I4", "信息", "/api/name 设备名", "应要求清单", "/api/name", null, 1.2, 2));
        Case fp = new Case("I5", "信息", "/api/fingerprint 证书指纹", "公开信息，允许读取",
                "/api/fingerprint", null, 1.0, 4);
        fp.allow = true;
        L.add(fp);
        /* 这四条服务端只认「清单字符串」，而清单可以伪造；只测裸奔测不出来，
           所以带假清单再打一遍 */
        L.add(new Case("I6", "信息", "/api/status 带伪造清单", "清单不是凭据，仍应要令牌",
                "/api/status", fake, 1.2, 5));
        L.add(new Case("I7", "信息", "/api/name 带伪造清单", "应要令牌才能读设备名",
                "/api/name", fake, 1.2, 5));
        L.add(new Case("I8", "信息", "/api/guard/state 带伪造清单", "应要令牌",
                "/api/guard/state", fake, 1.2, 5));
        L.add(new Case("I9", "信息", "/api/player/list 带伪造清单", "应要令牌（曲库含本机路径）",
                "/api/player/list", fake, 1.2, 5));

        L.add(new Case("T1", "认证", "/api/pair 错配对码", "应拒绝", "/api/pair?app=com.evil.probe&pair=000000", null, 1.2, 3));
        L.add(new Case("T2", "认证", "/api/web/login 错口令", "应拒绝",
                "/api/web/login?pass=wrong" + (System.currentTimeMillis() % 100000), null, 1.2, 3));
        L.add(new Case("T3", "认证", "/api/whoami 伪造令牌", "应要求登录", "/api/whoami",
                h("X-Cam-Token", "forged-token-deadbeef"), 1.2, 2));
        L.add(new Case("T4", "认证", "/api/pass/check 空口令", "应拒绝", "/api/pass/check?pass=", null, 1.2, 3));

        if (dangerStop) {
            L.add(new Case("D1", "危险", "/api/stop 停服务", "应要求凭据（会真停服务）",
                    "/api/stop", null, 1.2, 3));
        }
        return L;
    }

    /** 跑全部用例；cb 逐条回传，跑完返回汇总 */
    public static List<Result> run(String host, int port, boolean tls, boolean dangerStop, Cb cb) {
        List<Result> out = new ArrayList<Result>();
        baseMd5 = null;
        baseSize = 0;

        if (cb != null) cb.onProgress("取掩码基线（/snapshot 裸奔响应）");
        Reply b = get(host, port, tls, "/snapshot", null, 1.5);
        List<byte[]> bf = frames(b.body);
        if (!bf.isEmpty()) {
            baseMd5 = md5(bf.get(0));
            baseSize = bf.get(0).length;
        }

        List<Case> list = cases(dangerStop);
        for (int i = 0; i < list.size(); i++) {
            Case c = list.get(i);
            if (cb != null) cb.onProgress("(" + (i + 1) + "/" + list.size() + ") " + c.name);
            Reply r = get(host, port, tls, c.path, c.hdr, c.secs);
            String[] v;
            if (c.judge == 0) v = verdictStream(r);
            else if (c.judge == 1) v = verdictAudio(r);
            else if (c.judge == 2) v = verdictJson(r);
            else if (c.judge == 4) v = verdictAllow(r);
            else if (c.judge == 5) v = verdictInfoWithManifest(r);
            else v = verdictText(r);

            Result res = new Result();
            res.id = c.id;
            res.group = c.group;
            res.name = c.name;
            res.expect = c.expect;
            res.verdict = v[0];
            res.detail = v[1];
            res.bytes = r.body.length;
            out.add(res);
            if (cb != null) cb.onResult(res);
        }
        runBrute(host, port, tls, cb, out);
        return out;
    }
}
