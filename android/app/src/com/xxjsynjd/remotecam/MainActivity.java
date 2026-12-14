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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private TextView status;
    private TextView sdStatusView;
    private Button toggle;
    private Config cfg;
    private static final int REQ_PERM = 100;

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
        title.setText("Camera Streaming Service");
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
                String url = "http://127.0.0.1:" + cfg.port() + "/";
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
        pairBtn.setText("生成权限清单配对码");
        pairBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String c = CamPair.gen();
                Toast.makeText(MainActivity.this,
                        "配对码 " + c + "\n10 分钟内有效，用一次作废\n客户端取清单：GET /api/manifest?pair=" + c,
                        Toast.LENGTH_LONG).show();
            }
        });
        root.addView(pairBtn);

        TextView hint = new TextView(this);
        hint.setText(L.t("hint"));
        hint.setTextColor(Color.parseColor("#6B7280"));
        hint.setTextSize(12);
        root.addView(hint);

        setContentView(root);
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

    @Override
    protected void onResume() {
        super.onResume();
        DiagLog.init(this);
        updateUi();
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
}
