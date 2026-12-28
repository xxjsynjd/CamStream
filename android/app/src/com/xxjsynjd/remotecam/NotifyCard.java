package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 应用内通知卡片：照着系统通知面板那条通知的样子做——
 * 左边小图标、右边标题与明细、底下一根细进度条、右下角一个取消。
 * 贴在界面顶部，不挡操作，完成或取消自己滑走。
 * <p>
 * 用它是因为「通知面板里那条」用户认，但它要下拉才看得见；
 * 弹模态对话框又把人锁住——所以形状照搬，位置放到界面里。
 */
public final class NotifyCard {

    public interface Ctl {
        /** detail 是「45% · 6.8 MB / 15.3 MB · 4.2 MB/s」这类一行说明；pct<0 表示给不出百分比 */
        void update(String detail, int pct);

        /** 收掉卡片（成功、失败、取消都调） */
        void close();
    }

    private NotifyCard() {
    }

    public static Ctl show(final Activity act, String title, String detail, final Runnable onCancel) {
        final ViewGroup root = (ViewGroup) act.findViewById(android.R.id.content);
        if (root == null) return null;
        final float dp = act.getResources().getDisplayMetrics().density;

        /* ——— 卡片本体：圆角、1px 描边、深灰底，和通知面板那条一个观感 ——— */
        final FrameLayout card = new FrameLayout(act);
        card.setBackground(PanelKit.roundBg(PanelKit.GREY6, PanelKit.BORDER, dp, 10));
        try {
            card.setElevation(dp * 8);                 /* 浮在界面上，像通知压在内容上 */
        } catch (Throwable ignored) {
        }

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (dp * 12);
        col.setPadding(pad, pad, pad, (int) (dp * 10));

        /* ——— 第一行：图标 + 标题/明细 + 取消 ——— */
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(act);
        icon.setImageResource(android.R.drawable.stat_sys_download);
        try {
            icon.setColorFilter(PanelKit.PRIMARY_LIGHT);
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                (int) (dp * 22), (int) (dp * 22));
        ilp.rightMargin = (int) (dp * 10);
        row.addView(icon, ilp);

        LinearLayout texts = new LinearLayout(act);
        texts.setOrientation(LinearLayout.VERTICAL);
        final TextView tvTitle = new TextView(act);
        tvTitle.setText(title);
        tvTitle.setTextSize(13f);
        tvTitle.setTextColor(PanelKit.TEXT);
        final TextView tvDetail = new TextView(act);
        tvDetail.setText(detail);
        tvDetail.setTextSize(12f);
        tvDetail.setTextColor(PanelKit.TEXT_MUTED);
        texts.addView(tvTitle);
        texts.addView(tvDetail);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView btnCancel = new TextView(act);
        btnCancel.setText(L.t("cancel"));
        btnCancel.setTextSize(12f);
        btnCancel.setTextColor(PanelKit.PRIMARY_LIGHT);
        btnCancel.setPadding((int) (dp * 10), (int) (dp * 6), 0, (int) (dp * 6));
        row.addView(btnCancel);

        col.addView(row);

        /* ——— 第二行：一根细进度条，宽度铺满 ——— */
        final ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        try {
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(PanelKit.PRIMARY));
            bar.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(PanelKit.GREY4));
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (dp * 4));
        blp.topMargin = (int) (dp * 8);
        col.addView(bar, blp);

        card.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP;
        lp.leftMargin = (int) (dp * 10);
        lp.rightMargin = (int) (dp * 10);
        lp.topMargin = (int) (dp * 10);

        final boolean[] gone = {false};

        final Ctl ctl = new Ctl() {
            public void update(final String d, final int pct) {
                if (act.isFinishing()) return;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (gone[0]) return;
                        tvDetail.setText(d);
                        if (pct < 0) {
                            bar.setIndeterminate(true);
                        } else {
                            bar.setIndeterminate(false);
                            bar.setProgress(pct);
                        }
                    }
                });
            }

            public void close() {
                if (act.isFinishing()) return;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (gone[0]) return;
                        gone[0] = true;
                        card.animate().alpha(0f).translationY(-dp * 24).setDuration(160)
                                .withEndAction(new Runnable() {
                                    public void run() {
                                        try {
                                            root.removeView(card);
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }).start();
                    }
                });
            }
        };

        btnCancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ctl.close();
                if (onCancel != null) onCancel.run();
            }
        });

        /* 从顶部滑进来，别硬蹦出来 */
        card.setAlpha(0f);
        card.setTranslationY(-dp * 24);
        root.addView(card, lp);
        card.animate().alpha(1f).translationY(0f).setDuration(180).start();
        return ctl;
    }
}
