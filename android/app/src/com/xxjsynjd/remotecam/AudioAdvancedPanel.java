package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * 高级混音器设置（照 OBS「高级音频属性」那张表的意思做）：
 * 每一路音源给 音量(dB) / 静音 / 输出模式 / 监听模式 / 同步偏移(ms)。
 * 所有音源都排在这里，主界面那个推子图标按钮就是入口。
 */
public final class AudioAdvancedPanel {

    private AudioAdvancedPanel() { }

    public static void show(final Activity act, final Runnable onChange) {
        final AudioBus bus = AudioBus.get();
        float dp = act.getResources().getDisplayMetrics().density;
        int pad = (int) (dp * 16);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(Color.parseColor("#111318"));

        TextView tip = new TextView(act);
        tip.setText(L.t("mixerTip"));
        tip.setTextColor(Color.parseColor("#8A93A0"));
        tip.setTextSize(12);
        root.addView(tip);

        for (int s = 0; s < AudioBus.SRC_COUNT; s++) {
            root.addView(buildSourceBlock(act, bus, s, onChange, pad));
        }

        ScrollView sc = new ScrollView(act);
        sc.addView(root);

        new AlertDialog.Builder(act)
                .setTitle(L.t("mixerTitle"))
                .setView(sc)
                .setPositiveButton(L.t("close"), null)
                .show();
    }

    private static View buildSourceBlock(final Activity act, final AudioBus bus,
                                        final int src, final Runnable onChange, int pad) {
        float dp = act.getResources().getDisplayMetrics().density;

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, pad, 0, pad / 2);

        TextView name = new TextView(act);
        name.setText(src == AudioBus.MIC ? L.t("srcMic") : L.t("srcPlayer"));
        name.setTextColor(Color.WHITE);
        name.setTextSize(15);
        box.addView(name);

        /* ---- 音量 ---- */
        final TextView gainVal = new TextView(act);
        gainVal.setTextColor(Color.parseColor("#9AA3B2"));
        gainVal.setTextSize(12);
        gainVal.setText(dbText(bus.gainDb(src)));
        box.addView(gainVal);

        SeekBar gain = new SeekBar(act);
        gain.setMax(132);       /* -60.0 … +6.0 dB，步进 0.5 */
        gain.setProgress(Math.round((bus.gainDb(src) - AudioBus.GAIN_MIN_DB) / 0.5f));
        gain.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                if (!fromUser) return;
                float db = AudioBus.GAIN_MIN_DB + p * 0.5f;
                bus.setGainDb(src, db);
                gainVal.setText(dbText(bus.gainDb(src)));
                if (onChange != null) onChange.run();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        box.addView(gain);

        /* ---- 三个开关 ---- */
        LinearLayout flags = new LinearLayout(act);
        flags.setOrientation(LinearLayout.HORIZONTAL);

        final CheckBox mute = new CheckBox(act);
        mute.setText(L.t("muteSrc"));
        mute.setTextColor(Color.parseColor("#DDDDDD"));
        mute.setTextSize(13);
        mute.setChecked(bus.isMuted(src));
        mute.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                bus.setMuted(src, on);
                if (onChange != null) onChange.run();
            }
        });
        flags.addView(mute);

        final CheckBox out = new CheckBox(act);
        out.setText(L.t("outMode"));
        out.setTextColor(Color.parseColor("#DDDDDD"));
        out.setTextSize(13);
        out.setChecked(bus.isOutput(src));
        out.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                bus.setOutput(src, on);
                if (onChange != null) onChange.run();
            }
        });
        flags.addView(out);

        final CheckBox mon = new CheckBox(act);
        mon.setText(L.t("monMode"));
        mon.setTextColor(Color.parseColor("#DDDDDD"));
        mon.setTextSize(13);
        mon.setChecked(bus.isMonitor(src));
        mon.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                bus.setMonitor(src, on);
                if (onChange != null) onChange.run();
            }
        });
        flags.addView(mon);
        box.addView(flags);

        /* ---- 同步偏移 ---- */
        LinearLayout syncRow = new LinearLayout(act);
        syncRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView syncLabel = new TextView(act);
        syncLabel.setText(L.t("syncOffset"));
        syncLabel.setTextColor(Color.parseColor("#9AA3B2"));
        syncLabel.setTextSize(12);
        syncRow.addView(syncLabel);

        final EditText sync = new EditText(act);
        sync.setText(String.valueOf(bus.syncMs(src)));
        sync.setTextColor(Color.parseColor("#E5E7EB"));
        sync.setTextSize(13);
        sync.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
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
