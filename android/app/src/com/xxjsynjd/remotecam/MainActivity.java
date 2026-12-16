package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.SeekBar;
import android.widget.Toast;

public class MainActivity extends Activity {

    private TextView status;
    private TextView sdStatusView;
    private Button toggle;
    private Config cfg;
    private static final int REQ_PERM = 100;

    /* 媒体播放器卡片 */
    private Player player;
    private TextView nowPlaying;
    private TextView playTime;
    private SeekBar posBar;
    private SeekBar volBar;
    private Button playBtn;
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean tickOn;
    private boolean userSeeking;
    private long lastDur;
    private boolean playerPlaying;
    private boolean playerHasTrack;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cfg = new Config(this);
        DiagLog.init(this);
        DiagLog.log("界面打开 / ui open");

        int pad = (int) (getResources().getDisplayMetrics().density * 16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#111318"));

        TextView title = new TextView(this);
        title.setText(new Config(this).devName());
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText(L.t("sub"));
        sub.setTextColor(Color.parseColor("#9AA3B2"));
        sub.setTextSize(13);
        sub.setPadding(0, pad / 2, 0, pad);
        root.addView(sub);

        status = new TextView(this);
        status.setTextColor(Color.parseColor("#6EE7A8"));
        status.setTextSize(15);
        status.setLineSpacing(6, 1);
        status.setPadding(0, pad / 2, 0, pad);
        root.addView(status);

        toggle = new Button(this);
        toggle.setText(L.t("start"));
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (CameraServerService.running) {
                    Intent i = new Intent(MainActivity.this, CameraServerService.class);
                    i.setAction("stop");
                    startService(i);
                    updateUi();
                } else {
                    if (!CameraServerService.hasCameraPermission(MainActivity.this)) {
                        requestPermissions(new String[]{android.Manifest.permission.CAMERA},
                                REQ_PERM);
                        return;
                    }
                    startCamService();
                }
            }
        });
        root.addView(toggle);

        Button open = new Button(this);
        open.setText(L.t("openConsole"));
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                /* 跟着实际通道走：HTTPS 起得来就用 https，回落明文就用 http；
                 * 主机名用 127.0.0.1（本机浏览器访问自己），端口取当前真实端口 */
                String url = (HttpServer.tlsOn ? "https" : "http")
                        + "://127.0.0.1:" + cfg.port() + "/";
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            }
        });
        root.addView(open);

        Button update = new Button(this);
        update.setText(L.t("checkUpdate"));
        update.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Updater.check(MainActivity.this);
            }
        });
        root.addView(update);

        /* ---------------- 媒体播放器（主界面播放手机媒体） ---------------- */
        player = Player.get(this);

        final TextView plTitle = new TextView(this);
        plTitle.setText("媒体播放器（" + cfg.playerDir() + "）");
        plTitle.setTextColor(Color.parseColor("#9AA3B2"));
        plTitle.setTextSize(13);
        plTitle.setPadding(0, pad, 0, pad / 2);
        root.addView(plTitle);

        nowPlaying = new TextView(this);
        nowPlaying.setTextColor(Color.WHITE);
        nowPlaying.setTextSize(16);
        nowPlaying.setText("未在播放");
        root.addView(nowPlaying);

        playTime = new TextView(this);
        playTime.setTextColor(Color.parseColor("#9AA3B2"));
        playTime.setTextSize(12);
        playTime.setText("00:00 / 00:00");
        root.addView(playTime);

        posBar = new SeekBar(this);
        posBar.setMax(1000);
        posBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (!fromUser) return;
                int dur = (int) Math.max(0, lastDur);
                if (dur > 0) playTime.setText(mmss((long) p * dur / 1000) + " / " + mmss(dur));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                userSeeking = false;
                if (lastDur > 0) player.seek((long) bar.getProgress() * lastDur / 1000);
            }
        });
        root.addView(posBar);

        LinearLayout plRow = new LinearLayout(this);
        plRow.setOrientation(LinearLayout.HORIZONTAL);

        Button prevBtn = new Button(this);
        prevBtn.setText("◀ 上一曲");
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { player.prev(); }
        });
        plRow.addView(prevBtn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        playBtn = new Button(this);
        playBtn.setText("▶ 播放");
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (playerPlaying) player.pause();
                else if (playerHasTrack) player.resume();
                else player.play(-1);
            }
        });
        plRow.addView(playBtn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f));

        Button nextBtn = new Button(this);
        nextBtn.setText("下一曲 ▶");
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { player.next(); }
        });
        plRow.addView(nextBtn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(plRow);

        TextView volLabel = new TextView(this);
        volLabel.setTextColor(Color.parseColor("#9AA3B2"));
        volLabel.setTextSize(12);
        volLabel.setText("音量");
        root.addView(volLabel);

        volBar = new SeekBar(this);
        volBar.setMax(100);
        volBar.setProgress(player.volumeValue());
        volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (fromUser) player.volume(p);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        root.addView(volBar);

        Button rescanBtn = new Button(this);
        rescanBtn.setText("重新扫描曲库");
        rescanBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                player.scan();
                Toast.makeText(MainActivity.this, "曲库：" + player.count() + " 首", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(rescanBtn);

        Button dirBtn = new Button(this);
        dirBtn.setText("曲库文件夹");
        dirBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final android.widget.EditText ed = new android.widget.EditText(MainActivity.this);
                ed.setSingleLine(true);
                ed.setText(player.dirValue().length() > 0 ? player.dirValue() : cfg.playerDir());
                ed.setSelection(ed.getText().length());
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("曲库文件夹")
                        .setMessage("填目录绝对路径，例如 /sdcard/Music、/sdcard/Download、/storage/emulated/0/我的歌")
                        .setView(ed)
                        .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int w) {
                                final String path = ed.getText().toString().trim();
                                player.setDir(path);
                                new android.os.Handler(android.os.Looper.getMainLooper())
                                        .postDelayed(new Runnable() {
                                            @Override public void run() {
                                                plTitle.setText("媒体播放器（" + player.dirValue()
                                                        + "，共 " + player.count() + " 首）");
                                                Toast.makeText(MainActivity.this,
                                                        "曲库：" + player.count() + " 首", Toast.LENGTH_SHORT).show();
                                            }
                                        }, 300);
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });
        root.addView(dirBtn);

        Button aclBtn = new Button(this);
        aclBtn.setText(L.t("aclManage"));
        aclBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new android.content.Intent(MainActivity.this, AclActivity.class));
            }
        });
        root.addView(aclBtn);

        // 后台弹窗需要「显示在其他应用上层」，否则系统会把授权对话框静默丢掉
        if (Build.VERSION.SDK_INT >= 23) {
            Button popupBtn = new Button(this);
            refreshFgsBtn(popupBtn);
            popupBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        if (!android.provider.Settings.canDrawOverlays(MainActivity.this)) {
                            startActivity(new android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    android.net.Uri.parse("package:" + getPackageName())));
                            return;
                        }
                        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                            try {
                                startActivity(new android.content.Intent(
                                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        android.net.Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) {
                                startActivity(new android.content.Intent(
                                        android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                            }
                            return;
                        }
                        /* 悬浮窗 + 电池都给了，最后带他去 MIUI 自启动页 */
                        try {
                            startActivity(new android.content.Intent().setComponent(
                                    new android.content.ComponentName("com.miui.securitycenter",
                                            "com.miui.permcenter.autostart.AutoStartManagementActivity")));
                        } catch (Exception e) {
                            DiagLog.log("已就绪，自启动页打不开：" + e);
                        }
                    } catch (Exception e) {
                        DiagLog.log("打开授权设置失败：" + e);
                    }
                }
            });
            root.addView(popupBtn);

            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        }

        final TextView sdSt = new TextView(this);
        sdSt.setTextColor(Color.parseColor("#F0B429"));
        sdSt.setTextSize(12);
        sdSt.setPadding(0, pad / 2, 0, pad / 2);
        sdStatusView = sdSt;
        root.addView(sdSt);

        Button sdBtn = new Button(this);
        sdBtn.setText(L.t("grantSd"));
        sdBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        Intent i = new Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception e) {
                        startActivity(new Intent(
                                Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                } else {
                    Toast.makeText(MainActivity.this, L.t("sdNoNeed"),
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(sdBtn);

        Button pairBtn = new Button(this);
        pairBtn.setText("生成配对码（清单 / OBS 插件 / 网页通用）");
        pairBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String c = CamPair.gen();
                final TextView tv = new TextView(MainActivity.this);
                tv.setText(c);
                tv.setTextSize(44);
                tv.setGravity(android.view.Gravity.CENTER);
                tv.setTextColor(Color.parseColor("#F0B429"));
                tv.setPadding(0, pad, 0, pad);
                tv.setTextIsSelectable(true);
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle("配对码（10 分钟内有效 · 用一次作废）")
                        .setView(tv)
                        .setMessage("OBS 插件：源属性里填这个码 → 确定，插件会自动取回密钥和证书指纹\n"
                                + "浏览器控制台：http://手机IP:8080/api/web/pair?pair=" + c)
                        .setPositiveButton("复制", new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("pair", c));
                                Toast.makeText(MainActivity.this, "已复制 " + c, Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton("关闭", null)
                        .show();
            }
        });
        root.addView(pairBtn);

        Button exportBtn = new Button(this);
        exportBtn.setText("导出配置到文件");
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    android.content.Intent i = new android.content.Intent(
                            android.content.Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                    i.setType("text/plain");
                    i.putExtra(android.content.Intent.EXTRA_TITLE,
                            "camstream-" + cfg.port() + ".ini");
                    startActivityForResult(i, REQ_EXPORT);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "打不开保存界面：" + e,
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(exportBtn);

        Button importBtn = new Button(this);
        importBtn.setText("从文件导入配置");
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    android.content.Intent i = new android.content.Intent(
                            android.content.Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                    i.setType("text/*");
                    startActivityForResult(i, REQ_IMPORT);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "打不开选择界面：" + e,
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(importBtn);

        TextView hint = new TextView(this);
        hint.setText(L.t("hint"));
        hint.setTextColor(Color.parseColor("#6B7280"));
        hint.setTextSize(12);
        root.addView(hint);

        // 控件太多，一屏放不下：套一层滚动容器，否则后面的按钮（配对码/导出/导入）
        // 会被直接裁到屏幕外，看着就像"按钮不见了"
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#111318"));
        sv.setFillViewport(true);
        sv.addView(root);
        setContentView(sv);
    }

    private void startCamService() {
        Intent i = new Intent(this, CameraServerService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        status.postDelayed(new Runnable() {
            @Override
            public void run() {
                updateUi();
            }
        }, 1200);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_PERM) {
            if (res.length > 0 && res[0] == 0) {
                startCamService();
            } else {
                Toast.makeText(this, L.t("noPerm"), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void updateUi() {
        boolean on = CameraServerService.running;
        toggle.setText(on ? L.t("stop") : L.t("start"));
        if (on) {
            String ip = HttpServer.localIp();
            status.setText(L.t("running")
                    + "\n\n" + L.t("obsUrl")
                    + "http://" + ip + ":" + cfg.port() + "/video"
                    + "\n" + L.t("consoleUrl")
                    + "http://" + ip + ":" + cfg.port() + "/");
        } else {
            status.setText(L.t("notRunning"));
        }
    }

    private static String mmss(long ms) {
        if (ms < 0) ms = 0;
        long t = ms / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d", t / 60, t % 60);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                long pos = playerPos();
                long dur = playerDur();
                lastDur = dur;
                playerPlaying = playerRunning();
                playerHasTrack = dur > 0 || player.count() > 0;
                if (!userSeeking && dur > 0) posBar.setProgress((int) (pos * 1000 / dur));
                if (playTime != null) playTime.setText(mmss(pos) + " / " + mmss(dur));
                if (nowPlaying != null) {
                    String n = playerNowName();
                    nowPlaying.setText(n.isEmpty() ? "曲库为空（" + cfg.playerDir() + "）" : n);
                }
                if (playBtn != null) {
                    playBtn.setText(playerPlaying ? "⏸ 暂停" : (playerHasTrack ? "▶ 播放" : "▶ 播放"));
                }
                if (volBar != null && volBar.getProgress() != player.volumeValue()
                        && !volBar.isPressed()) volBar.setProgress(player.volumeValue());
            } catch (Throwable ignored) { }
            if (tickOn) ticker.postDelayed(this, 500);
        }
    };

    private long playerPos() { return player == null ? 0 : player.posMs(); }
    private long playerDur() { return player == null ? 0 : player.durMs(); }
    private boolean playerRunning() { return player != null && player.isPlayingNow(); }
    private String playerNowName() { return player == null ? "" : player.nowName(); }

    @Override
    protected void onPause() {
        super.onPause();
        tickOn = false;
        ticker.removeCallbacksAndMessages(null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        DiagLog.init(this);
        updateUi();
        if (!tickOn) { tickOn = true; ticker.post(tick); }
        if (sdStatusView != null) {
            boolean ok = DiagLog.canWriteSd();
            sdStatusView.setText((ok ? L.t("sdOk")
                    : L.t("sdNo"))
                    + DiagLog.path());
            sdStatusView.setTextColor(Color.parseColor(ok ? "#6EE7A8" : "#F0B429"));
        }
    }

    /** 后台启动服务的三项前提：悬浮窗、电池豁免（MIUI 还要自启动） */
    private void refreshFgsBtn(Button b) {
        boolean ov = android.provider.Settings.canDrawOverlays(this);
        boolean batt = false;
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) batt = pm.isIgnoringBatteryOptimizations(getPackageName());
        b.setText("后台启动授权：悬浮窗" + (ov ? " ✓" : " ✗") + " / 电池" + (batt ? " ✓" : " ✗"));
    }

    /* ---------------- 配置导出 / 导入 ---------------- */

    private static final int REQ_EXPORT = 21;
    private static final int REQ_IMPORT = 22;

    /** 与 camctl config export 同一个格式，两边可互换 */
    private String exportText() {
        StringBuilder sb = new StringBuilder();
        sb.append("# camstream-config v2\n");
        sb.append("# 导入：camctl config import <文件>  /  APP 的「从文件导入配置」\n");
        sb.append("camera=").append(cfg.cameraId()).append('\n');
        sb.append("preset=").append(cfg.preset()).append('\n');
        sb.append("quality=").append(cfg.quality()).append('\n');
        sb.append("mode=").append(cfg.mode()).append('\n');
        sb.append("fps=").append(cfg.maxFps()).append('\n');
        sb.append("rot=").append(cfg.rotation()).append('\n');
        sb.append("port=").append(cfg.port()).append('\n');
        return sb.toString();
    }

    private void doExport(android.net.Uri uri) {
        try {
            java.io.OutputStream o = getContentResolver().openOutputStream(uri);
            o.write(exportText().getBytes("UTF-8"));
            o.close();
            DiagLog.log("配置已导出到 " + uri);
            Toast.makeText(this, "已导出当前配置", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            DiagLog.log("导出失败：" + e);
            Toast.makeText(this, "导出失败：" + e, Toast.LENGTH_LONG).show();
        }
    }

    private void doImport(android.net.Uri uri) {
        try {
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            String text = bo.toString("UTF-8");

            StringBuilder q = new StringBuilder();
            int cnt = 0;
            for (String line : text.split("\n")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (k.isEmpty() || v.isEmpty()) continue;
                if (cnt++ > 0) q.append('&');
                q.append(k).append('=').append(v);
            }
            if (cnt == 0) {
                Toast.makeText(this, "文件里没有可用的 key=value", Toast.LENGTH_LONG).show();
                return;
            }
            askPassThen(q.toString(), cnt);
        } catch (Exception e) {
            DiagLog.log("导入失败：" + e);
            Toast.makeText(this, "导入失败：" + e, Toast.LENGTH_LONG).show();
        }
    }

    /** 设了口令就先要口令，再下发 */
    private void askPassThen(String query, int cnt) {
        if (!cfg.hasPass()) { doApply(query, null, cnt); return; }
        final EditText et = new EditText(this);
        et.setHint("配置口令");
        et.setSingleLine(true);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new android.app.AlertDialog.Builder(this)
                .setTitle("需要口令")
                .setMessage("这台设备设了配置口令，改设置前先输入（口令只在本地算成哈希，明文不出内存）")
                .setView(et)
                .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String p = et.getText().toString();
                        if (p.length() == 0) { Toast.makeText(MainActivity.this, "口令为空，已取消", Toast.LENGTH_SHORT).show(); return; }
                        String h = SigCheck.sha256Hex(Config.PREFIX_HASH + p);
                        doApply(query, h, cnt);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void doApply(String query, String passHash, int cnt) {
        String err = applyViaLocal(query, passHash);
        if (err == null)
            Toast.makeText(this, "已导入 " + cnt + " 项", Toast.LENGTH_SHORT).show();
        else
            Toast.makeText(this, "下发失败：" + err, Toast.LENGTH_LONG).show();
    }

    /** 走明文兼容口（主口-1）下发：清单头 + 自身签名 + 口令哈希 */
    private String applyViaLocal(String query, String passHash) {
        java.net.HttpURLConnection c = null;
        try {
            int port = cfg.port() - 1;
            String manif = android.util.Base64.encodeToString(
                    CamManifest.plain().getBytes("UTF-8"), android.util.Base64.NO_WRAP);
            String path = "/api/config?" + query;
            java.net.URL u = new java.net.URL("http://127.0.0.1:" + port + path);
            c = (java.net.HttpURLConnection) u.openConnection();
            c.setRequestProperty("X-Cam-Manifest", manif);
            // 配置端点要签名：APP 用自己固定身份，没有 key 时本地自建一份
            String selfApp = AppId.tag("android-ui");
            byte[] k = PairStore.find(selfApp);
            if (k == null) k = PairStore.issue(selfApp);
            c.setRequestProperty(AppId.HEADER, selfApp);
            c.setRequestProperty(SigCheck.HEADER, SigCheck.sign(k, selfApp, path));
            if (passHash != null) c.setRequestProperty("X-Cam-Pass", passHash);
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            int code = c.getResponseCode();
            DiagLog.log("导入下发 HTTP " + code + " → " + query);
            return code == 200 ? null : ("HTTP " + code);
        } catch (Exception e) {
            return String.valueOf(e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == REQ_EXPORT) doExport(data.getData());
        else if (req == REQ_IMPORT) doImport(data.getData());
    }
}
