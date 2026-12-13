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
        sub.setText(L.t(
                "手机摄像头 → 局域网 MJPEG 服务\nOBS 的「Camera Streaming Service」源直接拉这个地址\n\n作者：沈诗淳（xxjsynjd）",
                "Phone camera → LAN MJPEG service\nAdd the \"Camera Streaming Service\" source in OBS and pull this address\n\nAuthor: 沈诗淳 (xxjsynjd)"));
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
        toggle.setText(L.t("启动服务", "Start service"));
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
        open.setText(L.t("在浏览器打开管理界面", "Open console in browser"));
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String url = "http://127.0.0.1:" + cfg.port() + "/";
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            }
        });
        root.addView(open);

        Button update = new Button(this);
        update.setText(L.t("检查更新", "Check for updates"));
        update.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Updater.check(MainActivity.this);
            }
        });
        root.addView(update);

        final TextView sdSt = new TextView(this);
        sdSt.setTextColor(Color.parseColor("#F0B429"));
        sdSt.setTextSize(12);
        sdSt.setPadding(0, pad / 2, 0, pad / 2);
        sdStatusView = sdSt;
        root.addView(sdSt);

        Button sdBtn = new Button(this);
        sdBtn.setText(L.t("授权写入 SD 卡", "Grant SD card write"));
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
                    Toast.makeText(MainActivity.this, L.t(
                            "该版本系统不需要单独授权，日志已在 /sdcard/CamStream/",
                            "This Android version needs no extra grant; logs are in /sdcard/CamStream/"),
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(sdBtn);

        TextView hint = new TextView(this);
        hint.setText(L.t(
                "\n管理界面里可以改分辨率、切前后摄、看实时帧率和在线客户端；"
                        + "参数改完立刻生效，不用重启。"
                        + "\n日志与崩溃堆栈会写到 /sdcard/CamStream/camstream.log，"
                        + "没授权时退回应用目录。"
                        + "\n更新从本项目的 GitHub Release 拉取。",
                "\nThe console lets you change resolution, switch cameras, watch FPS and clients;"
                        + " changes take effect immediately."
                        + "\nLogs and crash traces go to /sdcard/CamStream/camstream.log,"
                        + " falling back to the app directory without the grant."
                        + "\nUpdates come from this project's GitHub Release."));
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
                Toast.makeText(this, L.t("没有相机权限没法干活",
                        "Camera permission is required"), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void updateUi() {
        boolean on = CameraServerService.running;
        toggle.setText(on ? L.t("停止服务", "Stop service") : L.t("启动服务", "Start service"));
        if (on) {
            String ip = HttpServer.localIp();
            status.setText(L.t("● 运行中", "● Running")
                    + "\n\n" + L.t("OBS 地址：", "OBS URL: ")
                    + "http://" + ip + ":" + cfg.port() + "/video"
                    + "\n" + L.t("管理界面：", "Console: ")
                    + "http://" + ip + ":" + cfg.port() + "/");
        } else {
            status.setText(L.t("○ 未启动", "○ Not running"));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        DiagLog.init(this);
        updateUi();
        if (sdStatusView != null) {
            boolean ok = DiagLog.canWriteSd();
            sdStatusView.setText((ok ? L.t("● SD 卡可写：", "● SD card writable: ")
                    : L.t("○ 未授权 SD 卡，日志现在写 ", "○ No SD grant, logs go to "))
                    + DiagLog.path());
            sdStatusView.setTextColor(Color.parseColor(ok ? "#6EE7A8" : "#F0B429"));
        }
    }
}
