package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * CertProbe —— CamStream 抗中间人自测端。
 *
 * 它做的事很单一：在本机起一个「假的 HTTPS 服务端」，用的是自签 CA 签出来的证书，
 * 然后看客户端会不会接受。
 *
 *   · 客户端把请求发过来了 → 它没校验服务端证书，pinning 形同虚设
 *   · 客户端握手阶段就断开（unknown_ca / bad certificate）→ 它校验了证书
 *
 * 证书里的 SAN 同时包含 127.0.0.1、192.168.0.100、localhost、camstream.local，
 * 所以不论客户端连回环、连局域网 IP、还是走域名，证书名都对得上，
 * 报错只可能来自「不信任这张 CA」或「指纹不匹配」，不会因为名字不符而误判。
 */
public class MainActivity extends Activity {

    private static final String PKCS12 = "server.p12";
    private static final String PKCS12_PASS = "certprobe";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder logBuf = new StringBuilder();

    private TextView status;
    private TextView logView;
    private EditText portBox;
    private Button toggle;

    private volatile boolean running;
    private ServerSocket server;
    private Thread acceptThread;
    private String certSha256 = "";
    private int accepted, rejected, requests;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(buildUi());
        certSha256 = computeCertFingerprint();
        append("证书指纹（SHA-256）\n" + certSha256);
        append("对照真服务的指纹（camctl fingerpoint 或 APP 里显示的那串），不一样才说明这台在冒充。");
        refreshStatus();
    }

    /* ------------------------------------------------------------------ UI */

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#12161c"));
        int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("CertProbe · 证书注入测试端");
        title.setTextColor(Color.parseColor("#e8eaed"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setGravity(Gravity.START);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("本机起一个用自签证书的假服务端。客户端若把请求发过来，说明它没校验服务端证书；"
                + "若在握手阶段就断开，说明它校验了。\n"
                + "测完把 CA（ca.pem）装进系统信任链，可以再测一遍「信任了 CA 之后 pinning 还挡不挡得住」。");
        hint.setTextColor(Color.parseColor("#9aa0a6"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setPadding(0, dp(6), 0, dp(10));
        root.addView(hint);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView lbl = new TextView(this);
        lbl.setText("端口");
        lbl.setTextColor(Color.parseColor("#e8eaed"));
        row.addView(lbl);

        portBox = new EditText(this);
        portBox.setText("12569");
        portBox.setTextColor(Color.parseColor("#e8eaed"));
        portBox.setHintTextColor(Color.parseColor("#5f6368"));
        portBox.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(8);
        row.addView(portBox, lp);

        toggle = new Button(this);
        toggle.setText("开始监听");
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (running) stopServer();
                else startServer();
            }
        });
        row.addView(toggle);
        root.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, dp(8));

        Button export = new Button(this);
        export.setText("导出 CA");
        export.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportCa(); }
        });
        row2.addView(export);

        Button clear = new Button(this);
        clear.setText("清空日志");
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                logBuf.setLength(0);
                logView.setText("");
                accepted = rejected = requests = 0;
                refreshStatus();
            }
        });
        row2.addView(clear);

        Button copy = new Button(this);
        copy.setText("复制日志");
        copy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("certprobe", logBuf.toString()));
                    Toast.makeText(MainActivity.this, "已复制 " + logBuf.length() + " 字符",
                            Toast.LENGTH_SHORT).show();
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "复制失败：" + t, Toast.LENGTH_SHORT).show();
                }
            }
        });
        row2.addView(copy);
        root.addView(row2);

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#c8d0da"));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setPadding(0, 0, 0, dp(8));
        root.addView(status);

        ScrollView sv = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#a8c7fa"));
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setMovementMethod(new ScrollingMovementMethod());
        sv.addView(logView);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    /* -------------------------------------------------------------- server */

    private void startServer() {
        int port;
        try {
            port = Integer.parseInt(portBox.getText().toString().trim());
        } catch (Throwable t) {
            Toast.makeText(this, "端口不对", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            SSLContext sc = buildSslContext();
            final SSLServerSocket ss = (SSLServerSocket)
                    sc.getServerSocketFactory().createServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(port), 16);
            server = ss;
            running = true;
            toggle.setText("停止监听");
            append("开始监听 " + port + "  （本机 " + localIp() + "）");
            refreshStatus();

            acceptThread = new Thread(new Runnable() {
                @Override public void run() {
                    while (running) {
                        Socket s = null;
                        try {
                            s = ss.accept();
                            final Socket client = s;
                            Thread t = new Thread(new Runnable() {
                                @Override public void run() { handle(client); }
                            });
                            t.setDaemon(true);
                            t.start();
                        } catch (Throwable e) {
                            if (running) append("accept 出错：" + e);
                            break;
                        }
                    }
                }
            });
            acceptThread.setDaemon(true);
            acceptThread.start();
        } catch (Throwable t) {
            append("启动失败：" + t);
            Toast.makeText(this, "启动失败：" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void stopServer() {
        running = false;
        try { if (server != null) server.close(); } catch (Throwable ignored) {}
        server = null;
        toggle.setText("开始监听");
        append("已停止监听");
        refreshStatus();
    }

    private SSLContext buildSslContext() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = getAssets().open(PKCS12);
        try {
            ks.load(in, PKCS12_PASS.toCharArray());
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PKCS12_PASS.toCharArray());
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(kmf.getKeyManagers(), null, null);
        return sc;
    }

    /** 一个连接的全过程：握手成功说明客户端信了这张证书 */
    private void handle(Socket raw) {
        String from = String.valueOf(raw.getInetAddress());
        String proto = "?";
        try {
            raw.setSoTimeout(6000);
            if (raw instanceof SSLSocket) {
                SSLSocket s = (SSLSocket) raw;
                s.startHandshake();          // 客户端拒绝证书时这里是会抛的
                proto = s.getSession().getProtocol();
                accepted++;
                append("[" + from + "] 握手成功（" + proto + "）→ 客户端接受了这张证书");
                refreshStatus();
                readAndReply(s, from, proto);
            } else {
                readAndReply(raw, from, proto);
            }
        } catch (Throwable e) {
            rejected++;
            String msg = String.valueOf(e.getMessage());
            String verdict = msg.toLowerCase(Locale.ROOT).contains("unknown_ca")
                    || msg.toLowerCase(Locale.ROOT).contains("bad_certificate")
                    || msg.toLowerCase(Locale.ROOT).contains("certificate")
                    ? "客户端拒绝了这张证书（校验生效）"
                    : "握手未完成";
            append("[" + from + "] 握手失败 → " + verdict + "\n    " + e.getClass().getSimpleName()
                    + ": " + msg);
            refreshStatus();
        } finally {
            try { raw.close(); } catch (Throwable ignored) {}
        }
    }

    private void readAndReply(Socket s, String from, String proto) {
        try {
            InputStream in = s.getInputStream();
            byte[] buf = new byte[4096];
            int n = in.read(buf);
            if (n <= 0) {
                append("[" + from + "] 握手通过但没发请求就断开（客户端可能只做了连通性探测）");
                return;
            }
            requests++;
            String head = new String(buf, 0, n, "UTF-8");
            String first = head.split("\r\n")[0];
            String ua = "";
            for (String line : head.split("\r\n")) {
                if (line.toLowerCase(Locale.ROOT).startsWith("user-agent:")) ua = line.trim();
            }
            append("[" + from + "] " + proto + " 收到请求 → " + first
                    + (ua.isEmpty() ? "" : "\n    " + ua));
            append("    判定：请求已经到达伪造服务端，这条链路上没有证书校验");
            refreshStatus();

            String json = "{\"ok\":true,\"name\":\"CertProbe-FORGED\",\"ip\":\"10.9.9.9\","
                    + "\"port\":12569,\"version\":\"forged\",\"probe\":true}";
            byte[] body = json.getBytes("UTF-8");
            OutputStream out = s.getOutputStream();
            String resp = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(resp.getBytes("UTF-8"));
            out.write(body);
            out.flush();
        } catch (Throwable e) {
            append("[" + from + "] 读请求出错：" + e);
        }
    }

    /* ------------------------------------------------------------- helpers */

    private void exportCa() {
        try {
            File dir = new File("/sdcard/CertProbe");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "ca.pem");
            InputStream in = getAssets().open("ca.pem");
            FileOutputStream fo = new FileOutputStream(out);
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) fo.write(b, 0, n);
            fo.close();
            in.close();
            append("CA 已导出：" + out.getAbsolutePath());
            Toast.makeText(this, "CA 已导出到 " + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            append("导出 CA 失败：" + t);
            Toast.makeText(this, "导出失败：" + t, Toast.LENGTH_LONG).show();
        }
    }

    private String computeCertFingerprint() {
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            InputStream in = getAssets().open(PKCS12);
            try { ks.load(in, PKCS12_PASS.toCharArray()); }
            finally { try { in.close(); } catch (Throwable ignored) {} }
            Certificate c = ks.getCertificate(ks.aliases().nextElement());
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(c.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Throwable t) {
            return "计算失败：" + t;
        }
    }

    private String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!a.isLoopbackAddress() && a.getHostAddress().indexOf(':') < 0)
                        return a.getHostAddress();
                }
            }
        } catch (Throwable ignored) {}
        return "未知";
    }

    private void refreshStatus() {
        ui.post(new Runnable() {
            @Override public void run() {
                status.setText("监听：" + (running ? "开" : "关")
                        + "   接受 " + accepted + "   拒绝 " + rejected + "   请求 " + requests);
            }
        });
    }

    private void append(final String line) {
        ui.post(new Runnable() {
            @Override public void run() {
                String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                logBuf.append(ts).append("  ").append(line).append('\n');
                if (logBuf.length() > 40000) logBuf.delete(0, logBuf.length() - 40000);
                logView.setText(logBuf);
            }
        });
    }

    @Override
    protected void onDestroy() {
        stopServer();
        super.onDestroy();
    }
}
