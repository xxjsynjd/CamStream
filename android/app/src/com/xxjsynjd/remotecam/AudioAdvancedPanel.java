package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 高级混音器设置（照 OBS「高级音频属性」那张表的意思做）：
 * 每一路音源给 音量(dB) / 静音 / 输出模式 / 监听模式 / 同步偏移(ms)。
 *
 * 控件全部按 Yami 主题的 QSS 走，不用系统那套：
 *   对话框底 #1D1F26、1px #3C404D 边框、圆角 6dp；
 *   复选框是自绘方框+勾（CheckRow/Mark），不是 Material 蓝底白勾；
 *   输入框常态 #3C404D、聚焦 #1D1F26+蓝框；
 *   底部按钮 #3C404D、按下 #1D1F26。
 */
public final class AudioAdvancedPanel {

    /** 当前场景实际挂着的通道（主界面每次刷新前灌进来），混音器只列这些 */
    public static int[] active = { AudioBus.MIC, AudioBus.PLAYER };


    private AudioAdvancedPanel() { }

    public static void show(final Activity act, final Runnable onChange) {
        final AudioBus bus = AudioBus.get();
        final float dp = act.getResources().getDisplayMetrics().density;
        int pad = (int) (dp * 16);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackground(PanelKit.roundBg(PanelKit.BG_WINDOW, PanelKit.BORDER, dp, 6));

        TextView title = new TextView(act);
        title.setText(L.t("mixerTitle"));
        title.setTextColor(PanelKit.TEXT);
        title.setTextSize(15);
        root.addView(title);

        TextView tip = new TextView(act);
        tip.setText(L.t("mixerTip"));
        tip.setTextColor(PanelKit.TEXT_MUTED);
        tip.setTextSize(12);
        tip.setPadding(0, (int) (dp * 4), 0, (int) (dp * 8));
        root.addView(tip);

        LinearLayout content = new LinearLayout(act);
        content.setOrientation(LinearLayout.VERTICAL);
        for (int s = 0; s < AudioBus.SRC_COUNT; s++) {
            if (s > 0) content.addView(divider(act, dp));   /* QMenu::separator 那种 1px 线 */
            content.addView(buildSourceBlock(act, bus, s, onChange, dp));
        }

        ScrollView sc = new ScrollView(act);
        sc.addView(content);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Dialog dlg = new Dialog(act);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        TextView close = new TextView(act);
        close.setText(L.t("close"));
        close.setTextColor(PanelKit.TEXT);
        close.setTextSize(13);
        close.setGravity(Gravity.CENTER);
        close.setPadding((int) (dp * 22), (int) (dp * 9), (int) (dp * 22), (int) (dp * 9));
        close.setBackground(PanelKit.buttonBg(dp));
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });

        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        btnRow.setPadding(0, (int) (dp * 12), 0, 0);
        btnRow.addView(close);
        root.addView(btnRow);

        dlg.setContentView(root);

        Window w = dlg.getWindow();
        if (w != null) {
            /* 圆角靠 root 自己的背景，窗口本身透明，不然四个角会被系统底填成方角 */
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = act.getResources().getDisplayMetrics();
            w.setLayout((int) (dm.widthPixels * 0.92f), (int) (dm.heightPixels * 0.82f));
        }
        dlg.show();
    }

    private static View divider(Activity a, float dp) {
        View v = new View(a);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(dp)));
        lp.topMargin = (int) (dp * 12);
        lp.bottomMargin = (int) (dp * 12);
        v.setLayoutParams(lp);
        v.setBackgroundColor(PanelKit.BORDER);
        return v;
    }

    private static View buildSourceBlock(final Activity act, final AudioBus bus,
                                         final int src, final Runnable onChange, float dp) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView name = new TextView(act);
        name.setText(bus.srcName(src));
        name.setTextColor(PanelKit.TEXT);
        name.setTextSize(14);
        box.addView(name);

        /* ---- 音量 ---- */
        final TextView gainVal = new TextView(act);
        gainVal.setTextColor(PanelKit.TEXT_MUTED);
        gainVal.setTextSize(12);
        gainVal.setText(dbText(bus.gainDb(src)));
        gainVal.setPadding(0, (int) (dp * 4), 0, 0);
        box.addView(gainVal);

        SliderBar gain = new SliderBar(act);      /* OBS 那种圆角槽 + 圆角矩形把手 */
        gain.setMax(132);       /* -60.0 … +6.0 dB，步进 0.5 */
        gain.setProgress(Math.round((bus.gainDb(src) - AudioBus.GAIN_MIN_DB) / 0.5f));
        gain.setEnabled(!bus.isLocked(src));   /* 锁定音量时面板里也不给动 */
        gain.setOnChange(new SliderBar.OnChange() {
            @Override public void onProgress(int p, boolean fromUser) {
                if (!fromUser) return;
                float db = AudioBus.GAIN_MIN_DB + p * 0.5f;
                bus.setGainDb(src, db);
                gainVal.setText(dbText(bus.gainDb(src)));
                if (onChange != null) onChange.run();
            }
            @Override public void onStart() { }
            @Override public void onStop() { }
        });
        box.addView(gain);

        /* ---- 三个开关（自绘复选框，竖着排，跟 OBS 属性表一样一行一项） ---- */
        CheckRow mute = new CheckRow(act, L.t("muteSrc"), bus.isMuted(src));
        mute.setOnToggle(new CheckRow.OnToggle() {
            @Override public void onToggle(CheckRow row, boolean on) {
                bus.setMuted(src, on);
                if (onChange != null) onChange.run();
            }
        });
        box.addView(mute);

        CheckRow out = new CheckRow(act, L.t("outMode"), bus.isOutput(src));
        out.setOnToggle(new CheckRow.OnToggle() {
            @Override public void onToggle(CheckRow row, boolean on) {
                bus.setOutput(src, on);
                if (onChange != null) onChange.run();
            }
        });
        box.addView(out);

        CheckRow mon = new CheckRow(act, L.t("monMode"), bus.isMonitor(src));
        mon.setOnToggle(new CheckRow.OnToggle() {
            @Override public void onToggle(CheckRow row, boolean on) {
                bus.setMonitor(src, on);
                if (onChange != null) onChange.run();
            }
        });
        box.addView(mon);

        /* ---- 同步偏移 ---- */
        LinearLayout syncRow = new LinearLayout(act);
        syncRow.setOrientation(LinearLayout.HORIZONTAL);
        syncRow.setGravity(Gravity.CENTER_VERTICAL);
        syncRow.setPadding(0, (int) (dp * 6), 0, 0);

        TextView syncLabel = new TextView(act);
        syncLabel.setText(L.t("syncOffset"));
        syncLabel.setTextColor(PanelKit.TEXT_MUTED);
        syncLabel.setTextSize(12);
        syncRow.addView(syncLabel);

        final EditText sync = new EditText(act);
        sync.setText(String.valueOf(bus.syncMs(src)));
        sync.setTextColor(PanelKit.TEXT);
        sync.setTextSize(13);
        sync.setInputType(InputType.TYPE_CLASS_NUMBER);
        sync.setBackground(PanelKit.inputBg(dp));
        sync.setPadding((int) (dp * 10), (int) (dp * 6), (int) (dp * 10), (int) (dp * 6));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = (int) (dp * 10);
        sync.setLayoutParams(slp);
        sync.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                if (has) return;
                try {
                    bus.setSyncMs(src, Integer.parseInt(sync.getText().toString().trim()));
                } catch (Throwable ignored) {
                    sync.setText(String.valueOf(bus.syncMs(src)));
                }
                if (onChange != null) onChange.run();
            }
        });
        syncRow.addView(sync);
        box.addView(syncRow);

        box.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private static String dbText(float db) {
        return (db > 0 ? "+" : "") + String.format(java.util.Locale.US, "%.1f dB", db);
    }
}
