package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 首次启动的隐私政策闸门。
 *
 * 华为应用市场的硬性要求：首次启动、任何权限申请与数据采集之前弹出；
 * 必须同时给出「同意」与「不同意」，不同意时应用要能退出；
 * 弹窗里要有隐私政策全文的入口。
 *
 * 同意后才继续初始化界面（MainActivity 里 return 掉，记住版本后 recreate 一次走正常流程）。
 * 政策条款有实质变化时把 VER 加一，老用户会重新看到一次。
 */
public final class Privacy {

    private static final String SP = "camstream.privacy";
    private static final String KEY = "agreed_ver";
    private static final int VER = 1;

    /** 发布在公网的隐私政策页（渠道审核与用户都要能直接打开） */
    public static final String URL = "https://dcn5c0o5j38w.doubao.link/app/app_17mp5tb2ujx";

    private Privacy() { }

    /** 是否已同意当前版本的政策 */
    public static boolean agreed(Context c) {
        SharedPreferences sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        return sp.getInt(KEY, 0) >= VER;
    }

    /** 未同意时调用：弹窗 → 同意则重建界面，不同意则退出应用。
     *  万一自绘弹窗本身出错，退回系统 AlertDialog，绝不至于「打都打不开」。 */
    public static void gate(final Activity act) {
        try {
            gateStyled(act);
        } catch (Throwable t) {
            fallback(act);
        }
    }

    private static void fallback(final Activity act) {
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(act);
        b.setTitle(L.t("privacyTitle"));
        b.setMessage(L.t("privacyBody"));
        b.setCancelable(false);
        b.setPositiveButton(L.t("privacyAgree"), new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int w) {
                act.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                        .putInt(KEY, VER).apply();
                act.recreate();
            }
        });
        b.setNegativeButton(L.t("privacyDeny"), new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int w) { act.finishAffinity(); }
        });
        b.show();
    }

    private static void gateStyled(final Activity act) {
        final float dp = act.getResources().getDisplayMetrics().density;

        TextView body = new TextView(act);
        body.setText(L.t("privacyBody"));
        body.setTextColor(Color.parseColor("#B4B4B4"));      /* --white4 */
        body.setTextSize(13);
        body.setLineSpacing(dp * 3f, 1f);

        TextView more = new TextView(act);
        more.setText(L.t("privacyMore") + "  \u203A");
        more.setTextColor(Color.parseColor("#718CDC"));      /* --blue1 */
        more.setTextSize(13);
        more.setPadding(0, (int) (dp * 10), 0, 0);
        more.setClickable(true);
        more.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openUrl(act); }
        });

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(body);
        box.addView(more);

        new ObsDialog(act)
                .setTitle(L.t("privacyTitle"))
                .setView(box)
                .setCancelable(false)
                .setCanceledOnTouchOutside(false)
                .setNegativeButton(L.t("privacyDeny"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        act.finishAffinity();       /* 不同意就退出，不留在后台 */
                    }
                })
                .setPositiveButton(L.t("privacyAgree"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        act.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
                                .putInt(KEY, VER).apply();
                        act.recreate();              /* 重建一次，走正常的初始化流程 */
                    }
                })
                .show();
    }

    /**
     * 打开隐私政策：直接在应用内弹全文（WebView 读 APK 内 assets/privacy.html）。
     * 正文是完整打包进 APK 的 assets/privacy.html，离线可读，不联网、不依赖任何外部链接；
     * 想看线上网页版的，只有全文弹窗里那个「在浏览器打开」按钮才会跳出去。
     */
    public static void openUrl(final Activity act) {
        try {
            if (act == null || act.isFinishing()) return;
            showFullText(act);
        } catch (Throwable t) {
            DiagLog.log("隐私政策：应用内展示失败，退回浏览器 " + t);
            try {
                Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(URL));
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(it);
            } catch (Throwable ignored) { }
        }
    }

    /** 直接跳浏览器打开公网隐私政策页（渠道允许跳转；打不开就退回应用内全文） */
    public static void openInBrowser(final Activity act) {
        try {
            Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(URL));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(it);
        } catch (Throwable t) {
            DiagLog.log("隐私政策：打不开浏览器，改用内置正文 " + t);
            showFullText(act);
        }
    }

    /** 隐私政策全文：读 APK 内 assets/privacy.html，离线也能看 */
    public static void showFullText(final Activity act) {
        final float dp = act.getResources().getDisplayMetrics().density;
        int pad = (int) (dp * 12);

        WebView wv = new WebView(act);
        WebSettings ws = wv.getSettings();
        /* targetSdk 30 起 WebView 的 file 访问默认是关的，不显式打开的话
           file:///android_asset/privacy.html 会白屏 —— 这条必须留着 */
        ws.setAllowFileAccess(true);
        ws.setAllowContentAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setJavaScriptEnabled(true);      /* 页面内带着自己的水印屏蔽脚本 */
        ws.setDomStorageEnabled(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        wv.setBackgroundColor(PanelKit.BG_WINDOW);
        wv.loadUrl("file:///android_asset/privacy.html");

        final android.app.Dialog dlg = new android.app.Dialog(act);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(pad, pad, pad, pad);
        panel.setBackground(PanelKit.roundBg(PanelKit.BG_WINDOW, PanelKit.BORDER, dp, 6));

        TextView title = new TextView(act);
        title.setText(L.t("privacyTitle"));
        title.setTextColor(PanelKit.TEXT);
        title.setTextSize(15);
        title.setPadding(0, 0, 0, (int) (dp * 8));
        panel.addView(title);

        panel.addView(wv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView close = new TextView(act);
        close.setText(L.t("close"));
        close.setTextColor(PanelKit.TEXT);
        close.setTextSize(13);
        close.setGravity(Gravity.CENTER);
        close.setPadding((int) (dp * 22), (int) (dp * 9), (int) (dp * 22), (int) (dp * 9));
        close.setBackground(PanelKit.buttonBg(dp));
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                try { wv.destroy(); } catch (Throwable ignored) { }
            }
        });

        TextView web = new TextView(act);
        web.setText(L.t("privacyOpenWeb"));
        web.setTextColor(PanelKit.TEXT_MUTED);
        web.setTextSize(13);
        web.setGravity(Gravity.CENTER);
        web.setPadding((int) (dp * 22), (int) (dp * 9), (int) (dp * 22), (int) (dp * 9));
        web.setBackground(PanelKit.buttonBg(dp));
        web.setClickable(true);
        web.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                openInBrowser(act);
            }
        });

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, (int) (dp * 10), 0, 0);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.rightMargin = (int) (dp * 8);
        row.addView(web, wlp);
        row.addView(close);
        panel.addView(row);

        dlg.setContentView(panel);
        Window w = dlg.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dlg.show();
        if (dlg.getWindow() != null) {
            DisplayMetrics dm = act.getResources().getDisplayMetrics();
            dlg.getWindow().setLayout((int) (dm.widthPixels * 0.94f),
                    (int) (dm.heightPixels * 0.85f));
        }
    }
}
