package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import android.app.Activity;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.VpnService;
import android.os.Bundle;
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
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.KeyStore;
import java.util.Collections;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * 两种测法：
 *
 *  1. 假服务端（不用 VPN）：本机起一个自签证书的 HTTPS 服务，看客户端敢不敢连。
 *     适合客户端就在本机跑（camctl、浏览器）。
 *
 *  2. VPN 劫持：把去往「目标 IP:端口」的流量拉进 tun，自己当服务端跟客户端握手。
 *     适合客户端在别的设备上——本机只是被冒充的服务端。
 */
public class MainActivity extends Activity implements Logx.Sink {

    private static final int REQ_VPN = 0x7A01;

    private TextView logView;
    private EditText ipBox, portBox;
    private Button btnLocal, btnVpn, btnStop;
    private TextView status;

    private ServerThread local;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Logx.init(this);
        setContentView(buildUi());
        Logx.addSink(this);
        Logx.dump();
        Logx.i("证书指纹（SHA-256）\n" + fingerprint());
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        Logx.removeSink(this);
        if (local != null) local.halt();
        super.onDestroy();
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
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("假服务端：本机起自签 HTTPS，看客户端敢不敢连。\n"
                + "VPN 劫持：把去目标 IP 的流量拉进 tun，自己当服务端握手。\n"
                + "客户端把请求发过来 = 没校验证书；握手就断 = 校验生效。");
        hint.setTextColor(Color.parseColor("#9aa0a6"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setPadding(0, dp(6), 0, dp(10));
        root.addView(hint);

        ipBox = addRow(root, "目标 IP", "192.168.0.100");
        portBox = addRow(root, "端口", "12569");

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(6));

        btnLocal = new Button(this);
        btnLocal.setText("假服务端");
        btnLocal.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (local != null) { local.halt(); local = null; btnLocal.setText("假服务端"); }
                else startLocal();
            }
        });
        row.addView(btnLocal);

        btnVpn = new Button(this);
        btnVpn.setText("VPN 劫持");
        btnVpn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startVpn(); }
        });
        row.addView(btnVpn);

        btnStop = new Button(this);
        btnStop.setText("全部停止");
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (local != null) { local.halt(); local = null; btnLocal.setText("假服务端"); }
                stopService(new Intent(MainActivity.this, MitmVpnService.class));
                Logx.i("已全部停止");
                refreshStatus();
            }
        });
        row.addView(btnStop);
        root.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);

        Button ca = new Button(this);
        ca.setText("导出 CA");
        ca.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportCa(); }
        });
        row2.addView(ca);

        Button clr = new Button(this);
        clr.setText("清日志");
        clr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { logView.setText(""); }
        });
        row2.addView(clr);

        Button cp = new Button(this);
        cp.setText("复制");
        cp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("certprobe",
                            logView.getText().toString()));
                    Toast.makeText(MainActivity.this, "已复制", Toast.LENGTH_SHORT).show();
                } catch (Throwable t) {
                    Toast.makeText(MainActivity.this, "复制失败", Toast.LENGTH_SHORT).show();
                }
            }
        });
        row2.addView(cp);
        root.addView(row2);

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#c8d0da"));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        root.addView(status);

        ScrollView sv = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#a8c7fa"));
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setMovementMethod(new ScrollingMovementMethod());
        logView.setPadding(0, dp(6), 0, 0);
        sv.addView(logView);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private EditText addRow(LinearLayout root, String label, String def) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(Color.parseColor("#e8eaed"));
        t.setWidth(dp(70));
        r.addView(t);
        EditText e = new EditText(this);
        e.setText(def);
        e.setTextColor(Color.parseColor("#e8eaed"));
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        r.addView(e, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(r);
        return e;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    /* ------------------------------------------------------------- 假服务端 */

    private void startLocal() {
        int port = port();
        if (port <= 0) return;
        local = new ServerThread(port);
        local.start();
        btnLocal.setText("停止假服务端");
    }

    private int port() {
        try {
            return Integer.parseInt(portBox.getText().toString().trim());
        } catch (Throwable t) {
            Toast.makeText(this, "端口不对", Toast.LENGTH_SHORT).show();
            return -1;
        }
    }

    private class ServerThread extends Thread {
        private final int port;
        private SSLServerSocket ss;
        private volatile boolean run = true;

        ServerThread(int port) { this.port = port; }

        @Override public void run() {
            try {
                SSLContext sc = Ssl.factory();
                if (sc == null) { Logx.e("证书装配失败：" + Ssl.error()); return; }
                ss = (SSLServerSocket) sc.getServerSocketFactory().createServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(port), 16);
                Logx.i("假服务端监听 " + port);
                while (run) {
                    final SSLSocket s = (SSLSocket) ss.accept();
                    Thread t = new Thread(new Runnable() {
                        @Override public void run() { serve(s); }
                    });
                    t.setDaemon(true);
                    t.start();
                }
            } catch (Throwable t) {
                if (run) Logx.e("假服务端出错：" + t);
            }
        }

        private void serve(SSLSocket s) {
            String from = String.valueOf(s.getInetAddress());
            try {
                s.setSoTimeout(6000);
                s.startHandshake();
                Logx.ok("[" + from + "] 握手成功（" + s.getSession().getProtocol()
                        + "）→ 接受了这张证书");
                InputStream in = s.getInputStream();
                byte[] buf = new byte[4096];
                int n = in.read(buf);
                if (n > 0) {
                    String head = new String(buf, 0, n, "UTF-8");
                    Logx.ok("[" + from + "] 收到：" + head.split("\r\n")[0]);
                    String json = "{\"ok\":true,\"name\":\"CertProbe-LOCAL\",\"probe\":true}";
                    byte[] body = json.getBytes("UTF-8");
                    OutputStream out = s.getOutputStream();
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
                            + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes("UTF-8"));
                    out.write(body);
                    out.flush();
                }
            } catch (Throwable t) {
                String m = String.valueOf(t.getMessage());
                String low = m.toLowerCase(Locale.ROOT);
                String verdict = (low.contains("unknown_ca") || low.contains("certificate")
                        || low.contains("alert")) ? "客户端拒绝了这张证书（校验生效）" : "握手未完成";
                Logx.w("[" + from + "] 握手失败 → " + verdict + "\n    "
                        + t.getClass().getSimpleName() + ": " + m);
            } finally {
                try { s.close(); } catch (Throwable ignored) {}
            }
        }

        void halt() {
            run = false;
            try { if (ss != null) ss.close(); } catch (Throwable ignored) {}
            Logx.i("假服务端已停");
        }
    }

    /* --------------------------------------------------------------- VPN */

    private void startVpn() {
        String ip = ipBox.getText().toString().trim();
        if (ip.length() == 0) {
            Toast.makeText(this, "先填目标 IP", Toast.LENGTH_SHORT).show();
            return;
        }
        int port = port();
        if (port <= 0) return;

        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN);
            return;
        }
        launchVpn(ip, port);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_VPN) {
            if (res == RESULT_OK) {
                launchVpn(ipBox.getText().toString().trim(), port());
            } else {
                Logx.e("用户拒绝了 VPN 授权");
            }
        }
    }

    private void launchVpn(String ip, int port) {
        Intent i = new Intent(this, MitmVpnService.class);
        i.putExtra(MitmVpnService.EXTRA_IP, ip);
        i.putExtra(MitmVpnService.EXTRA_PORT, port);
        startService(i);
        Logx.i("已请求 VPN 劫持 " + ip + ":" + port + "，日志在下面继续");
    }

    /* ------------------------------------------------------------- 杂项 */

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
            Logx.ok("CA 已导出：" + out.getAbsolutePath());
            Toast.makeText(this, "已导出到 " + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Logx.e("导出 CA 失败：" + t);
        }
    }

    private String fingerprint() {
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            InputStream in = getAssets().open("server.p12");
            try { ks.load(in, "certprobe".toCharArray()); }
            finally { try { in.close(); } catch (Throwable ignored) {} }
            Certificate c = ks.getCertificate(ks.aliases().nextElement());
            byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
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
        status.setText("本机 " + localIp() + "   VPN "
                + (MitmVpnService.inst != null ? "运行中" : "未启动"));
    }

    @Override
    public void onLine(final String line) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                logView.append(line + "\n");
                int cut = logView.getText().length() - 20000;
                if (cut > 0) logView.setText(logView.getText().subSequence(cut,
                        logView.getText().length()));
            }
        });
    }
}
