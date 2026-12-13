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
import android.widget.TextView;

/**
 * 访问授权对话框：新设备/新程序第一次取流时弹出。
 * 允许（永久）/ 仅本次使用 / 取消并加入黑名单。
 */
public class AuthActivity extends Activity {

    public static final String EXTRA_KEY = "acl_key";
    public static final String EXTRA_IP = "acl_ip";
    public static final String EXTRA_UA = "acl_ua";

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
        who.setText(L.t("aclDevice") + " " + ip + "\n" + L.t("aclProgram") + " " + ua);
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
            public void onClick(View v) { done(AuthPrompt.RESULT_ALLOW); }
        });
        root.addView(allow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button once = new Button(this);
        once.setText(L.t("aclOnce"));
        once.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { done(AuthPrompt.RESULT_ONCE); }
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

        setContentView(root);
        h.postDelayed(tick, 1000);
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
