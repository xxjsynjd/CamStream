package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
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
    private static final int REQ_STORE = 0x7A02;

    private TextView logView;
    private EditText ipBox, portBox;
    private Button btnLocal, btnVpn, btnStop, btnMode;
    private int mode = MitmVpnService.MODE_RELAY;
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
        askStorage(false);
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
                + "真转发：中间人两头都接——客户端收到我的证书，我再用真 TLS 连服务器，\n"
                + "        请求响应原样搬过去，客户端察觉不到。\n"
                + "假响应：不回真服务器，只回一段假的 JSON，用来证明它确实连了。\n"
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

        btnMode = new Button(this);
        btnMode.setText("真转发");
        btnMode.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                mode = (mode == MitmVpnService.MODE_RELAY)
                        ? MitmVpnService.MODE_FAKE : MitmVpnService.MODE_RELAY;
                btnMode.setText(mode == MitmVpnService.MODE_RELAY ? "真转发" : "假响应");
                Logx.i("模式切换为：" + (mode == MitmVpnService.MODE_RELAY
                        ? "真转发（两头都接，客户端无感）"
                        : "假响应（只证明它连了）"));
            }
        });
        row.addView(btnMode);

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

        Button perm = new Button(this);
        perm.setText("授权文件");
        perm.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askStorage(true); }
        });
        row2.addView(perm);

        Button clr = new Button(this);
        clr.setText("清日志");
        clr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { logView.setText(""); }
        });
        row2.addView(clr);

        Button self = new Button(this);
        self.setText("一键自检");
        self.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selfTest(); }
        });
        row2.addView(self);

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
        Logx.i("点击「VPN 劫持」，目标输入=" + ip + " 端口输入=" + portBox.getText());
        if (ip.length() == 0) {
            Toast.makeText(this, "先填目标 IP", Toast.LENGTH_SHORT).show();
            return;
        }
        int port = port();
        if (port <= 0) return;

        Intent prep = null;
        try {
            prep = VpnService.prepare(this);
        } catch (Throwable t) {
            Logx.e("prepare() 出错：" + t);
        }
        Logx.i(prep == null ? "已有 VPN 授权，直接建立" : "系统要求授权，正在弹框");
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
            Logx.i("VPN 授权返回：" + (res == RESULT_OK ? "同意" : "拒绝"));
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
        i.putExtra(MitmVpnService.EXTRA_MODE, mode);
        startService(i);
        Logx.i("已请求 VPN 劫持 " + ip + ":" + port + "，日志在下面继续");
    }

    /* ------------------------------------------------------------- 杂项 */

    /**
     * 导出 CA。
     * Android 10+ 走 MediaStore 直接进「下载/CertProbe」，这条路不需要任何存储权限；
     * Android 9 及以下才用 File 写 /sdcard，需要运行时申请 WRITE_EXTERNAL_STORAGE。
     * 同时落 .pem 和 .crt 两份，系统「从存储安装证书」只认 .crt/.cer。
     */
    /* --------------------------------------------------------- 存储权限/导出 */

    /** 当前是否真能往 /sdcard 写（不是看声明，是实测写一个探针） */
    private boolean canWritePublic() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                if (!Environment.isExternalStorageManager()) return false;
            } catch (Throwable t) {
                return false;
            }
        }
        return probeWrite(new File("/sdcard/CertProbe/.probe"));
    }

    private boolean probeWrite(File f) {
        try {
            File d = f.getParentFile();
            if (d != null && !d.exists()) d.mkdirs();
            FileOutputStream fo = new FileOutputStream(f);
            fo.write('x');
            fo.close();
            f.delete();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void askStorage(boolean manual) {
        if (Build.VERSION.SDK_INT >= 30) {
            boolean ok;
            try { ok = Environment.isExternalStorageManager(); } catch (Throwable t) { ok = false; }
            if (ok) {
                if (manual) {
                    Logx.ok("所有文件访问权限已授予");
                    Toast.makeText(this, "已经有权限了", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            new AlertDialog.Builder(this)
                .setTitle("需要「所有文件访问」权限")
                .setMessage("导出 CA 要写 /sdcard/CertProbe。\n"
                        + "Android 11 起没有「存储」这个普通权限了，得单独开「所有文件访问」。\n\n"
                        + "点「去开启」会跳到本应用的权限页，把「允许管理所有文件」打开。\n"
                        + "不给也能用，CA 会改存到手机的 下载/CertProbe/ 里，不用权限。")
                .setPositiveButton("去开启", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        openAllFiles();
                    }
                })
                .setNegativeButton("先不管", null)
                .show();
        } else if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED) {
                if (manual) {
                    Logx.ok("存储权限已授予");
                    Toast.makeText(this, "已经有权限了", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            requestPermissions(new String[]{
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 0x7A02);
        } else if (manual) {
            Logx.ok("Android 6 以下安装即授权，直接可用");
        }
    }

    private void openAllFiles() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Throwable t2) {
                Logx.e("跳权限页失败，请手动去 设置→应用→本应用→所有文件访问：" + t2);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        super.onRequestPermissionsResult(req, p, r);
        if (req == 0x7A02) {
            boolean ok = r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED;
            Logx.i(ok ? "存储权限已授予" : "存储权限被拒，CA 会改存到 下载/CertProbe/");
        }
    }

    private volatile boolean testing;

    /** 一键自检：先确保 VPN 在跑，再让 APP 自己用三种客户端各打一次 */
    private void selfTest() {
        if (testing) {
            Toast.makeText(this, "正在跑，等它出结果", Toast.LENGTH_SHORT).show();
            return;
        }
        final String host = ipBox.getText().toString().trim();
        final int port = port();
        if (host.length() == 0 || port <= 0) {
            Toast.makeText(this, "先填目标 IP 和端口", Toast.LENGTH_SHORT).show();
            return;
        }
        testing = true;
        Logx.i("=== 一键自检开始 " + host + ":" + port + " ===");

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    // VPN 没起来就先拉起，等它 establishment
                    if (MitmVpnService.inst == null) {
                        Logx.i("VPN 未运行，先自动启动");
                        final Object lock = new Object();
                        runOnUiThread(new Runnable() {
                            @Override public void run() { startVpn(); }
                        });
                        for (int i = 0; i < 60 && MitmVpnService.inst == null; i++) {
                            try { Thread.sleep(250); } catch (Throwable ignored) {}
                        }
                        if (MitmVpnService.inst == null) {
                            Logx.e("VPN 没能起来，自检没法做（先在界面点一次「VPN 劫持」授权）");
                            testing = false;
                            return;
                        }
                        try { Thread.sleep(800); } catch (Throwable ignored) {}
                    }

                    long before = MitmVpnService.TLS_OK;
                    String report = SelfTest.run(MainActivity.this, host, port, before);
                    Logx.i("=== 自检结果 ===\n" + report);
                    final String toast = report.replaceAll("(?s).*— 结论 —\n", "");
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(MainActivity.this, toast, Toast.LENGTH_LONG).show();
                        }
                    });
                } catch (Throwable t) {
                    Logx.e("自检异常：" + t);
                } finally {
                    testing = false;
                }
            }
        }, "selftest").start();
    }

    private void exportCa() {
        byte[] pem;
        try {
            InputStream in = getAssets().open("ca.pem");
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            pem = bo.toByteArray();
        } catch (Throwable t) {
            Logx.e("读 assets/ca.pem 失败：" + t);
            return;
        }

        // 一、直写 /sdcard/CertProbe（有权限时最直观）
        if (canWritePublic()) {
            File out = new File("/sdcard/CertProbe/ca.pem");
            try {
                FileOutputStream fo = new FileOutputStream(out);
                fo.write(pem);
                fo.close();
                Logx.ok("CA 已导出：" + out.getAbsolutePath());
                Toast.makeText(this, "已导出 " + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
                return;
            } catch (Throwable t) {
                Logx.w("直写 /sdcard 失败，换 MediaStore：" + t.getMessage());
            }
        }

        // 二、Android 10+ 走 MediaStore，不需要任何权限
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "ca.pem");
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/x-pem-file");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/CertProbe");
                Uri uri = getContentResolver()
                        .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    OutputStream os = getContentResolver().openOutputStream(uri);
                    os.write(pem);
                    os.close();
                    String path = "下载/CertProbe/ca.pem";
                    Logx.ok("CA 已导出：" + path + "（MediaStore，免权限）");
                    Toast.makeText(this, "已导出到 " + path, Toast.LENGTH_LONG).show();
                    return;
                }
            } catch (Throwable t) {
                Logx.w("MediaStore 写入失败：" + t.getMessage());
            }
        }

        // 三、兜底：应用私有目录
        try {
            File dir = getExternalFilesDir("CertProbe");
            if (dir == null) dir = new File(getFilesDir(), "CertProbe");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "ca.pem");
            FileOutputStream fo = new FileOutputStream(out);
            fo.write(pem);
            fo.close();
            Logx.w("CA 存到私有目录：" + out.getAbsolutePath());
            Toast.makeText(this, "存到私有目录：" + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Logx.e("导出 CA 全失败：" + t);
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

    private final android.os.Handler tick = new android.os.Handler(
            android.os.Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refreshStatus();
            tick.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        tick.removeCallbacks(ticker);
        tick.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        tick.removeCallbacks(ticker);
    }

    private void refreshStatus() {
        String store;
        if (Build.VERSION.SDK_INT >= 30) {
            boolean ok;
            try { ok = Environment.isExternalStorageManager(); } catch (Throwable t) { ok = false; }
            store = ok ? "所有文件访问 已开" : "所有文件访问 未开";
        } else {
            store = canWritePublic() ? "存储 可写" : "存储 不可写";
        }
        status.setText("本机 " + localIp() + "\n" + store + "   VPN "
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
