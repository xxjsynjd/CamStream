package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * 访问授权对话框：新设备/新程序第一次取流时弹出。
 * 允许（永久）/ 仅本次使用 / 取消并加入黑名单。
 */
public class AuthActivity extends Activity {

    public static final String EXTRA_KEY = "acl_key";
    public static final String EXTRA_IP = "acl_ip";
    public static final String EXTRA_UA = "acl_ua";
    public static final String EXTRA_APP = "acl_app";

    private String key;
    private int left = 25;
    private TextView tip;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            left--;
            if (left <= 0) {
                finish();   // 超时不落黑名单，交给 decide 判超时
                return;
            }
            if (tip != null) tip.setText(L.t("aclTimeoutPrefix") + left + L.t("aclTimeoutSuffix"));
            h.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        key = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_KEY);
        String ip = getIntent() == null ? "?" : getIntent().getStringExtra(EXTRA_IP);
        String ua = getIntent() == null ? "?" : getIntent().getStringExtra(EXTRA_UA);

        int pad = (int) (getResources().getDisplayMetrics().density * 20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(L.t("aclTitle"));
        title.setTextSize(20f);
        title.setGravity(Gravity.START);
        root.addView(title);

        TextView who = new TextView(this);
        String app = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_APP);
        who.setText(L.t("aclDevice") + " " + ip + "\n" + L.t("aclProgram") + " " + ua
                + (app == null || AppId.ANON.equals(app) ? "" : "\nAPP ID  " + app));
        who.setTextSize(14f);
        who.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(who);

        tip = new TextView(this);
        tip.setTextSize(12f);
        tip.setText(L.t("aclTimeoutPrefix") + left + L.t("aclTimeoutSuffix"));
        root.addView(tip);

        Button allow = new Button(this);
        allow.setText(L.t("aclAllow"));
        allow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { gateThen(AuthPrompt.RESULT_ALLOW); }
        });
        root.addView(allow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button once = new Button(this);
        once.setText(L.t("aclOnce"));
        once.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { gateThen(AuthPrompt.RESULT_ONCE); }
        });
        root.addView(once, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button deny = new Button(this);
        deny.setText(L.t("aclDeny"));
        deny.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { done(AuthPrompt.RESULT_DENY); }
        });
        root.addView(deny, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 底部：提醒时机（滑块）+ 为什么看到这条通知（超链接）
        TextView when = new TextView(this);
        when.setText(L.t("aclWhen"));
        when.setTextSize(13f);
        when.setTextColor(0xff1a73e8);
        when.setPadding(0, pad / 2, 0, pad / 2);
        when.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showLevelDialog(); }
        });
        root.addView(when);

        TextView why = new TextView(this);
        why.setText(L.t("aclWhy"));
        why.setTextSize(13f);
        why.setTextColor(0xff1a73e8);
        why.setPaintFlags(why.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        why.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new android.app.AlertDialog.Builder(AuthActivity.this)
                        .setTitle(L.t("aclWhy"))
                        .setMessage(L.t("aclWhyBody"))
                        .setPositiveButton(L.t("ok"), null)
                        .show();
            }
        });
        root.addView(why);

        setContentView(root);
        h.postDelayed(tick, 1000);
    }

    /** 放行前先过系统身份校验；取消就当作本次未处理（超时拒绝，不拉黑） */
    private void gateThen(final int result) {
        BiometricGate.verify(this, new BiometricGate.Cb() {
            @Override
            public void onResult(final boolean ok, boolean cancelled) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (ok) {
                            done(result);
                        } else {
                            DiagLog.log("身份校验未通过，按未处理结束");
                            h.removeCallbacks(tick);
                            finish();
                        }
                    }
                });
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        if (BiometricGate.onActivityResult(req, res)) return;
        super.onActivityResult(req, res, data);
    }

    private void showLevelDialog() {
        final int cur = getSharedPreferences("acl", MODE_PRIVATE).getInt("notify_level", 1);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (getResources().getDisplayMetrics().density * 16);
        box.setPadding(pad, pad, pad, pad);

        final TextView label = new TextView(this);
        label.setText(levelName(cur));
        box.addView(label);

        SeekBar sb = new SeekBar(this);
        sb.setMax(3);
        sb.setProgress(cur);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { label.setText(levelName(p)); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(sb);

        new android.app.AlertDialog.Builder(this)
                .setTitle(L.t("aclWhen"))
                .setView(box)
                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        getSharedPreferences("acl", MODE_PRIVATE).edit()
                                .putInt("notify_level", sb.getProgress()).apply();
                        DiagLog.log("授权提醒时机改为 " + sb.getProgress());
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private String levelName(int p) {
        if (p <= 0) return L.t("aclLevel0");
        if (p == 1) return L.t("aclLevel1");
        if (p == 2) return L.t("aclLevel2");
        return L.t("aclLevel3");
    }

    private void done(int r) {
        h.removeCallbacks(tick);
        if (key != null) AuthPrompt.submit(key, r);
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(key == null ? 0 : key.hashCode());
        } catch (Exception ignored) {
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        done(AuthPrompt.RESULT_DENY);   // 返回等同「取消并拉黑」
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacks(tick);
        super.onDestroy();
    }
}
