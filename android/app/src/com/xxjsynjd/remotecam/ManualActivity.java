package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * 使用说明：直接读 assets/manual.html（离线单文件，图与演示视频都内嵌）。
 * 不联网也能看，图片不会因为断网变成空白。
 */
public class ManualActivity extends Activity {

    private WebView web;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(true);            /* 只读本地 asset */
        s.setDomStorageEnabled(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        /* 让 viewport meta 生效：手机按 device-width 排版，走单列与其自身的字号，
           不再由 WebView 拿 980px 的桌面宽度整体缩小（那样字会小得像在缩放网页） */
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(false);
        web.setBackgroundColor(0xFFF6F7F9);
        web.setWebViewClient(new WebViewClient());

        web.loadUrl("file:///android_asset/manual.html");

        ViewGroup rootBox = new android.widget.FrameLayout(this);
        ((android.widget.FrameLayout) rootBox).addView(web,
                new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootBox);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            try { web.destroy(); } catch (Throwable ignored) { }
            web = null;
        }
        super.onDestroy();
    }
}
