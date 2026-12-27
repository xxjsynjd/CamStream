package com.xxjsynjd.camsecprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * CamStream 越权自检：跑一套「没有凭据 / 伪造清单 / 冒充陌生 APP」的请求，
 * 看自家服务会不会把画面、声音、控制权交出去。
 *
 * 注意：目标必须填这台设备的局域网 IP，不能填 127.0.0.1——服务端对回环一律放行，
 * 用回环测出来的"全通过"是假的。界面默认就填好本机局域网 IP。
 */
public class MainActivity extends Activity {

    private static final int BG = 0xFF1D1F26;
    private static final int PANEL = 0xFF23262F;
    private static final int BORDER = 0xFF3C404D;
    private static final int TEXT = 0xFFEAEAEA;
    private static final int DIM = 0xFF9AA0AC;
    private static final int RED = 0xFFE05A5A;
    private static final int GREEN = 0xFF6FCF97;
    private static final int AMBER = 0xFFE0B15A;

    private EditText etHost, etPort, etPass, etToken;
    private CheckBox cbTls, cbDanger;
    private TextView tvProgress, tvOut;
    private Button btnRun, btnSave, btnCopy;

    private final StringBuilder log = new StringBuilder();
    private List<Probe.Result> lastResults;
    private boolean running;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
    }

    private void buildUi() {
        float d = getResources().getDisplayMetrics().density;
        int pad = (int) (d * 14);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(pad, pad, pad, pad);
        root.setFitsSystemWindows(true);

        TextView title = new TextView(this);
        title.setText("CamStream 越权自检");
        title.setTextColor(TEXT);
        title.setTextSize(17);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("对自家 CamStream 服务发无凭据请求，检查画面 / 声音 / 控制权有没有漏出去。"
                + "只做只读探测，不改你的配置。");
        sub.setTextColor(DIM);
        sub.setTextSize(11);
        sub.setPadding(0, (int) (d * 4), 0, (int) (d * 10));
        root.addView(sub);

        etHost = field(root, "目标 IP（本机局域网地址，别用 127.0.0.1）", guessIp(), false);
        etPort = field(root, "端口", "12568", true);
        etPass = field(root, "配置口令（可选，用来对比有凭据时的差异）", "", false);
        etToken = field(root, "网页/登录令牌（可选）", "", false);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, (int) (d * 6), 0, (int) (d * 6));
        cbTls = check(row, "HTTPS");
        cbDanger = check(row, "连 /api/stop 也测（会真停服务）");
        root.addView(row);

        btnRun = button("开始检测");
        btnRun.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { start(); }
        });
        root.addView(btnRun);

        tvProgress = new TextView(this);
        tvProgress.setTextColor(DIM);
        tvProgress.setTextSize(11);
        tvProgress.setPadding(0, (int) (d * 6), 0, (int) (d * 4));
        root.addView(tvProgress);

        tvOut = new TextView(this);
        tvOut.setTextColor(TEXT);
        tvOut.setTextSize(10.5f);
        tvOut.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvOut.setTextIsSelectable(true);
        tvOut.setPadding((int) (d * 10), (int) (d * 8), (int) (d * 10), (int) (d * 8));

        ScrollView sc = new ScrollView(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(PANEL);
        bg.setCornerRadius(d * 6);
        bg.setStroke(1, BORDER);
        sc.setBackground(bg);
        sc.addView(tvOut);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scLp.topMargin = (int) (d * 4);
        root.addView(sc, scLp);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, (int) (d * 8), 0, 0);
        btnSave = button("导出报告");
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveReport(); }
        });
        btnCopy = button("复制结论");
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { copyReport(); }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        blp.rightMargin = (int) (d * 8);
        bar.addView(btnSave, blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(btnCopy, blp2);
        root.addView(bar);

        setContentView(root);
        tvOut.setText("还没开始。点上面的「开始检测」。\n\n"
                + "提示：被拒时服务端推的是固定掩码帧，工具靠「整段帧是否完全一致」"
                + "区分静帧和真实画面，所以需要让它跑满 2 秒。");
    }

    private EditText field(LinearLayout parent, String hint, String value, boolean number) {
        float d = getResources().getDisplayMetrics().density;
        TextView lab = new TextView(this);
        lab.setText(hint);
        lab.setTextColor(DIM);
        lab.setTextSize(10.5f);
        lab.setPadding(0, (int) (d * 6), 0, (int) (d * 2));
        parent.addView(lab);

        EditText et = new EditText(this);
        et.setText(value);
        et.setTextColor(TEXT);
        et.setTextSize(13);
        et.setSingleLine(true);
        if (number) et.setInputType(InputType.TYPE_CLASS_NUMBER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(PANEL);
        bg.setCornerRadius(d * 5);
        bg.setStroke(1, BORDER);
        et.setBackground(bg);
        et.setPadding((int) (d * 10), (int) (d * 7), (int) (d * 10), (int) (d * 7));
        parent.addView(et);
        return et;
    }

    private CheckBox check(LinearLayout parent, String label) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(TEXT);
        cb.setTextSize(11);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = (int) (getResources().getDisplayMetrics().density * 12);
        parent.addView(cb, lp);
        return cb;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(TEXT);
        b.setTextSize(13);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(BORDER);
        bg.setCornerRadius(getResources().getDisplayMetrics().density * 5);
        b.setBackground(bg);
        return b;
    }

    // ------------------------------------------------------------ 本机 IP

    private String guessIp() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            String fallback = null;
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip.startsWith("192.168.") || ip.startsWith("10.") || is172(ip)) return ip;
                    if (fallback == null) fallback = ip;
                }
            }
            return fallback == null ? "192.168.1.2" : fallback;
        } catch (Throwable t) {
            return "192.168.1.2";
        }
    }

    private boolean is172(String ip) {
        if (!ip.startsWith("172.")) return false;
        try {
            int second = Integer.parseInt(ip.split("\\.")[1]);
            return second >= 16 && second <= 31;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ 跑测试

    private void start() {
        if (running) { Toast.makeText(this, "正在跑，等这一轮结束", Toast.LENGTH_SHORT).show(); return; }

        final String host = etHost.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
        } catch (Throwable t) {
            Toast.makeText(this, "端口不是数字", Toast.LENGTH_SHORT).show();
            return;
        }
        if (host.length() == 0) { Toast.makeText(this, "先填目标 IP", Toast.LENGTH_SHORT).show(); return; }
        if (host.startsWith("127.") || "localhost".equals(host) || "::1".equals(host)) {
            Toast.makeText(this, "别用回环地址：服务端对 127.0.0.1 一律放行，测出来是假通过",
                    Toast.LENGTH_LONG).show();
            return;
        }

        final boolean tls = cbTls.isChecked();
        final boolean danger = cbDanger.isChecked();

        running = true;
        btnRun.setEnabled(false);
        log.setLength(0);
        lastResults = null;
        tvOut.setText("");
        append("目标 " + host + ":" + port + (tls ? " (TLS)" : "") + "\n\n");

        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    List<Probe.Result> rs = Probe.run(host, port, tls, danger, new Probe.Cb() {
                        @Override public void onResult(final Probe.Result r) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() { appendLine(r); }
                            });
                        }
                        @Override public void onProgress(final String what) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() { tvProgress.setText(what); }
                            });
                        }
                    });
                    final List<Probe.Result> fr = rs;
                    runOnUiThread(new Runnable() {
                        @Override public void run() { finish(fr); }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            append("\n跑挂了：" + t + "\n");
                            tvProgress.setText("异常结束");
                            running = false;
                            btnRun.setEnabled(true);
                        }
                    });
                }
            }
        }, "secprobe").start();
    }

    private void append(String s) {
        log.append(s);
        tvOut.append(s);
    }

    private void appendLine(Probe.Result r) {
        String color = Probe.PASS.equals(r.verdict) ? "○"
                : Probe.FAIL.equals(r.verdict) ? "●"
                : Probe.ERR.equals(r.verdict) ? "×" : "△";
        append(color + " [" + r.id + "] " + r.verdict + "  " + r.name + "\n      " + r.detail + "\n");
    }

    private void finish(List<Probe.Result> rs) {
        lastResults = rs;
        int fails = 0, errs = 0;
        for (Probe.Result r : rs) {
            if (Probe.FAIL.equals(r.verdict)) fails++;
            if (Probe.ERR.equals(r.verdict)) errs++;
        }
        String head = "\n──────────────\n共 " + rs.size() + " 项：越权 " + fails
                + " 项，连接异常 " + errs + " 项\n";
        append(head);

        if (fails > 0) {
            append("存在越权的接口：\n");
            for (Probe.Result r : rs) {
                if (Probe.FAIL.equals(r.verdict)) {
                    append("  · " + r.id + " " + r.name + " —— " + r.detail + "\n");
                }
            }
        } else if (errs == rs.size()) {
            append("全部连不上：确认 CamStream 服务在跑、IP/端口对、两机在同一网段。\n");
        } else {
            append("没有测出越权。\n");
        }

        tvProgress.setText("完成：越权 " + fails + " 项 / 异常 " + errs + " 项");
        running = false;
        btnRun.setEnabled(true);
    }

    // ------------------------------------------------------------ 导出

    private String reportText() {
        StringBuilder sb = new StringBuilder();
        sb.append("# CamStream 越权自测报告\n\n");
        sb.append("- 时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                .format(new Date())).append("\n");
        sb.append("- 目标：").append(etHost.getText().toString().trim())
                .append(":").append(etPort.getText().toString().trim())
                .append(cbTls.isChecked() ? "（HTTPS）" : "（明文）").append("\n");
        sb.append("- 设备：").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append(" / Android ").append(Build.VERSION.RELEASE).append("\n\n");
        sb.append("| 编号 | 组 | 用例 | 期望 | 实测 | 证据 |\n|---|---|---|---|---|---|\n");
        if (lastResults != null) {
            for (Probe.Result r : lastResults) {
                sb.append("| ").append(r.id).append(" | ").append(r.group).append(" | ")
                        .append(r.name).append(" | ").append(r.expect).append(" | **")
                        .append(r.verdict).append("** | ")
                        .append(r.detail.replace("|", "/").replace("\n", " "))
                        .append(" |\n");
            }
        }
        sb.append("\n```\n").append(log).append("```\n");
        return sb.toString();
    }

    private void saveReport() {
        if (lastResults == null) {
            Toast.makeText(this, "先跑一轮再导出", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = "secprobe-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA)
                .format(new Date()) + ".md";
        String body = reportText();

        File pub = new File("/sdcard/CamStream", name);
        try {
            File dir = pub.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            FileOutputStream fo = new FileOutputStream(pub);
            fo.write(body.getBytes("UTF-8"));
            fo.close();
            Toast.makeText(this, "已写入 " + pub.getAbsolutePath(), Toast.LENGTH_LONG).show();
            return;
        } catch (Throwable ignored) {
            /* 没给「所有文件访问」权限时必然失败，退到应用外部目录 */
        }

        try {
            File dir = getExternalFilesDir(null);
            File f = new File(dir, name);
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(body.getBytes("UTF-8"));
            fo.close();
            Toast.makeText(this, "已写入 " + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "写不进去：" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void copyReport() {
        if (lastResults == null) {
            Toast.makeText(this, "先跑一轮再复制", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("CamStream 越权自测", reportText()));
        Toast.makeText(this, "报告已复制", Toast.LENGTH_SHORT).show();
    }
}
