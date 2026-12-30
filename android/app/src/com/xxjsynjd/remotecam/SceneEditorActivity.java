package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 场景编辑器：把当前场景里的几路画面拖到想要的位置、改大小、调不透明度。
 *
 * 只管「摆」，不管「放什么」——哪一路在哪播、放哪几首，还是回到源面板和播放列表里管。
 * 摆出来的几何存进场景的 props（player.x/.y/.w/.h/.op/.vis），
 * 服务用 source=scene 跑的时候由 SceneMixer 按这套坐标合成一张画面推给 /video。
 */
public class SceneEditorActivity extends Activity implements SceneCanvas.OnEdit {

    private PlaylistStore ps;
    private String col = "";
    private String sceneName = "";

    private SceneCanvas canvas;
    private LinearLayout chipBar;
    private TextView head;
    private TextView hint;
    private TextView opLabel;
    private TextView eyeBtn;
    private TextView modeTip;
    private TextView freeBtn;
    private boolean freeMove = true;   /* 默认放开：源本来就能摆到画幅外，靠自动取景看得见 */

    private final List<SceneCanvas.Layer> layers = new ArrayList<SceneCanvas.Layer>();
    private int sel = 0;

    /* 摄像头底图跟着服务的最新帧走，编辑时看到的就是推出去的底 */
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private byte[] lastCam;
    private final Runnable camTick = new Runnable() {
        @Override public void run() {
            pullCamera();
            ui.postDelayed(this, 250);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ps = PlaylistStore.get(this);
        col = getIntent().getStringExtra("col");
        if (col == null || col.length() == 0) col = ps.currentName();
        sceneName = getIntent().getStringExtra("scene");
        if (sceneName == null || sceneName.length() == 0) sceneName = ps.curSceneName(col);
        setContentView(build());
        reload();
    }

    @Override protected void onResume() {
        super.onResume();
        reload();                       /* 源面板里改了顺序/增删，回来就是最新的 */
        ui.removeCallbacks(camTick);
        ui.post(camTick);
    }

    @Override protected void onPause() {
        ui.removeCallbacks(camTick);
        super.onPause();
    }

    /** 取服务里摄像头的最新帧当底图；服务没跑就保持 CAM 冷板 */
    private void pullCamera() {
        CameraServerService s = CameraServerService.inst();
        byte[] f = s == null ? null : s.lastCamFrame;
        if (f == null || f == lastCam) return;
        lastCam = f;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = 2;
            Bitmap b = android.graphics.BitmapFactory.decodeByteArray(f, 0, f.length, o);
            if (b != null) canvas.setCamera(b);
        } catch (Throwable t) {
            DiagLog.log("编辑器底图解码失败：" + t);
        }
    }

    /* ---------------- 音量键当修饰键 ---------------- */

    private boolean volUp, volDown;

    @Override public boolean onKeyDown(int code, android.view.KeyEvent e) {
        if (code == android.view.KeyEvent.KEYCODE_VOLUME_UP) { volUp = true; applyMod(); return true; }
        if (code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) { volDown = true; applyMod(); return true; }
        return super.onKeyDown(code, e);
    }

    @Override public boolean onKeyUp(int code, android.view.KeyEvent e) {
        if (code == android.view.KeyEvent.KEYCODE_VOLUME_UP) { volUp = false; applyMod(); return true; }
        if (code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) { volDown = false; applyMod(); return true; }
        return super.onKeyUp(code, e);
    }

    /** 三个音量组合：上=自由缩放，下=裁剪，上+下=可以拖到画面外（画布无限延伸） */
    private void applyMod() {
        int m;
        String tip;
        if (volUp && volDown) {
            m = SceneCanvas.MOD_OUTSIDE;
            tip = "拖：可拖到画面外（画布无限延伸）";
        } else if (volUp) {
            m = SceneCanvas.MOD_FREE;
            tip = "拖柄：自由缩放（不等比）";
        } else if (volDown) {
            m = SceneCanvas.MOD_CROP;
            tip = "拖柄：裁剪画面（内容不缩放，框变小=裁掉）";
        } else {
            m = SceneCanvas.MOD_ASPECT;
            tip = "拖柄：等比缩放　（音量+ 自由 / 音量− 裁剪 / 音量+− 拖出画外）";
        }
        canvas.setModifier(m);
        if (modeTip != null) modeTip.setText(tip);
        toastOnce(tip);
    }

    /** 不限定视频模式：开了就能把源拖出画幅，等同按住音量上+下 */
    private void toggleFree() {
        freeMove = !freeMove;
        canvas.setFreeMove(freeMove);
        new Config(this).setFreeMove(freeMove);
        canvas.invalidate();
        freeBtn.setText(freeMove ? "不限定视频模式：开" : "不限定视频模式：关");
        freeBtn.setTextColor(Color.parseColor(freeMove ? "#8FD8FF" : "#9AA3B2"));
        DiagLog.log("场景编辑器 不限定视频模式：" + (freeMove ? "开" : "关"));
    }

    private long lastTip;

    private void toastOnce(String t) {
        long now = System.currentTimeMillis();
        if (now - lastTip < 600) return;
        lastTip = now;
        Toast.makeText(this, t, Toast.LENGTH_SHORT).show();
    }

    /* ---------------- 界面 ---------------- */

    private View build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#12151B"));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextSize(20);
        close.setTextColor(Color.parseColor("#9AA3B2"));
        close.setPadding(dp(8), dp(2), dp(12), dp(2));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        bar.addView(close);

        head = new TextView(this);
        head.setTextSize(15);
        head.setTextColor(Color.WHITE);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(head, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView save = new TextView(this);
        save.setText("完成");
        save.setTextSize(14);
        save.setTextColor(Color.parseColor("#8FD8FF"));
        save.setPadding(dp(12), dp(4), dp(6), dp(4));
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        bar.addView(save);
        root.addView(bar);

        canvas = new SceneCanvas(this);
        canvas.setOnEdit(this);
        canvas.setFrameListener(new SceneCanvas.OnFrame() {
            @Override public void onFrame(float x0, float y0, float x1, float y1) {
                saveFrame(x0, y0, x1, y1);
            }
        });
        root.addView(canvas, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        chipBar = new LinearLayout(this);
        chipBar.setOrientation(LinearLayout.HORIZONTAL);
        chipBar.setPadding(dp(8), dp(6), dp(8), dp(6));
        hs.addView(chipBar);
        root.addView(hs);

        LinearLayout r0 = row();
        r0.addView(btn("适应", new View.OnClickListener() {
            @Override public void onClick(View v) { canvas.setAutoFit(true); canvas.fit(); }
        }), lp());
        r0.addView(btn("缩小", new View.OnClickListener() {
            @Override public void onClick(View v) { canvas.zoomBy(0.8f); }
        }), lp());
        r0.addView(btn("放大", new View.OnClickListener() {
            @Override public void onClick(View v) { canvas.zoomBy(1.25f); }
        }), lp());
        freeBtn = btn("不限定视频模式：开", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleFree(); }
        });
        root.addView(r0);

        LinearLayout r0b = row();
        freeBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        r0b.addView(freeBtn);
        root.addView(r0b);
        canvas.setFreeMove(freeMove);
        freeBtn.setTextColor(Color.parseColor("#8FD8FF"));

        modeTip = new TextView(this);
        modeTip.setText("拖柄：等比缩放　（音量+ 自由 / 音量− 裁剪 / 音量+− 拖出画外）");
        modeTip.setTextSize(11);
        modeTip.setTextColor(Color.parseColor("#7D8590"));
        modeTip.setPadding(dp(10), 0, dp(10), dp(4));
        root.addView(modeTip);

        LinearLayout r1 = row();
        eyeBtn = btn("眼睛", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleVisible(); }
        });
        r1.addView(eyeBtn, lp());
        r1.addView(btn("上移", new View.OnClickListener() {
            @Override public void onClick(View v) { move(-1); }
        }), lp());
        r1.addView(btn("下移", new View.OnClickListener() {
            @Override public void onClick(View v) { move(1); }
        }), lp());
        r1.addView(btn("删除", new View.OnClickListener() {
            @Override public void onClick(View v) { remove(); }
        }), lp());
        root.addView(r1);

        LinearLayout r2 = row();
        r2.addView(btn("透明 −", new View.OnClickListener() {
            @Override public void onClick(View v) { bumpOpacity(-10); }
        }), lp());
        opLabel = new TextView(this);
        opLabel.setTextColor(Color.parseColor("#9AA3B2"));
        opLabel.setTextSize(13);
        opLabel.setGravity(Gravity.CENTER);
        r2.addView(opLabel, lp());
        r2.addView(btn("透明 ＋", new View.OnClickListener() {
            @Override public void onClick(View v) { bumpOpacity(10); }
        }), lp());
        root.addView(r2);

        LinearLayout r3 = row();
        r3.addView(btn("铺满", new View.OnClickListener() {
            @Override public void onClick(View v) { fillFrame(); }
        }), lp());
        r3.addView(btn("还原裁剪", new View.OnClickListener() {
            @Override public void onClick(View v) { resetCrop(); }
        }), lp());

        TextView camNote = new TextView(this);
        camNote.setText("摄像头：固定底层，铺满整幅");
        camNote.setTextSize(12);
        camNote.setTextColor(Color.parseColor("#9AA3B2"));
        camNote.setGravity(Gravity.CENTER);
        r3.addView(camNote, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        root.addView(r3);

        hint = new TextView(this);
        hint.setTextSize(12);
        hint.setTextColor(Color.parseColor("#6B7280"));
        hint.setPadding(dp(12), dp(4), dp(12), dp(10));
        hint.setText("按住框拖动位置，拖右下角小方块改大小。列表越靠前的源越在上层。"
                + "要加画面先去「源」面板加一路播放器。");
        root.addView(hint);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(root);
        return sv;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setPadding(dp(8), dp(2), dp(8), dp(2));
        return l;
    }

    private LinearLayout.LayoutParams lp() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.setMargins(dp(3), dp(2), dp(3), dp(2));
        return p;
    }

    private TextView btn(String label, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(9), dp(6), dp(9));
        t.setBackgroundColor(Color.parseColor("#2A2E38"));
        t.setOnClickListener(l);
        return t;
    }

    /** 画幅存在场景属性里的伪源名 */
    private static final String FRAME = "@frame";
    /** 画幅数据的版本号：老值一律不认，避免把旧的包围盒读成画幅 */
    private static final String FRAME_VER = "4";

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /* ---------------- 数据 ---------------- */

    private void reload() {
        layers.clear();
        java.util.List<String> srcs = ps.sourcesOf(col, sceneName);
        for (String inst : srcs) {
            if (!PlaylistStore.isMedia(inst)) continue;
            SceneCanvas.Layer ly = new SceneCanvas.Layer();
            ly.inst = inst;
            ly.label = PlaylistStore.instLabel(inst, "播放器");
            ly.x = pf(ps.srcProp(col, sceneName, inst, "x", "0"));
            ly.y = pf(ps.srcProp(col, sceneName, inst, "y", "0"));
            ly.w = pf(ps.srcProp(col, sceneName, inst, "w", "1"));
            ly.h = pf(ps.srcProp(col, sceneName, inst, "h", "1"));
            ly.op = (int) pf(ps.srcProp(col, sceneName, inst, "op", "100"));
            ly.cx = pf(ps.srcProp(col, sceneName, inst, "cx", "0"));
            ly.cy = pf(ps.srcProp(col, sceneName, inst, "cy", "0"));
            ly.cw = pf(ps.srcProp(col, sceneName, inst, "cw", "1"));
            ly.ch = pf(ps.srcProp(col, sceneName, inst, "ch", "1"));
            if (ly.cw <= 0.01f) ly.cw = 1f;
            if (ly.ch <= 0.01f) ly.ch = 1f;
            ly.crop = (ly.cw < 0.999f || ly.ch < 0.999f);
            if (ly.w <= 0.01f) ly.w = 1f;
            if (ly.h <= 0.01f) ly.h = 1f;
            layers.add(ly);
        }
        head.setText(sceneName + " · 画面布局");
        hint.setVisibility(layers.isEmpty() ? View.VISIBLE : View.GONE);
        if (sel >= layers.size()) sel = layers.size() - 1;
        if (sel < 0) sel = 0;
        rebuildChips();
        pushToCanvas();
        loadFrame();
        freeMove = new Config(this).freeMove();
        canvas.setFreeMove(freeMove);
        if (freeBtn != null) {
            freeBtn.setText(freeMove ? "不限定视频模式：开" : "不限定视频模式：关");
            freeBtn.setTextColor(Color.parseColor(freeMove ? "#8FD8FF" : "#9AA3B2"));
        }
        canvas.post(new Runnable() {
            @Override public void run() { canvas.recomputeFrame(); canvas.fit(); }
        });
        loadStills();
    }

    private void rebuildChips() {
        chipBar.removeAllViews();
        /* 摄像头固定在最底层，先放一个锁定的 chip 让人一眼看见它在 */
        TextView camChip = new TextView(this);
        camChip.setText("🎥 " + L.t("camSrc") + " · 底");
        camChip.setTextSize(12);
        camChip.setTextColor(Color.parseColor("#8A9099"));
        camChip.setPadding(dp(10), dp(6), dp(10), dp(6));
        camChip.setBackgroundColor(Color.parseColor("#191A1F"));
        camChip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Toast.makeText(SceneEditorActivity.this, L.t("camSrcTip"),
                        Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.setMargins(0, 0, dp(6), 0);
        chipBar.addView(camChip, cp);

        for (int i = 0; i < layers.size(); i++) {
            final int idx = i;
            SceneCanvas.Layer ly = layers.get(i);
            TextView c = new TextView(this);
            c.setText((i + 1) + ((ly.cw < 0.999f || ly.ch < 0.999f) ? "✂ " : "  ") + ly.label + "  "
                    + Math.round(ly.w * 100) + "%×" + Math.round(ly.h * 100) + "%");
            c.setTextSize(12);
            c.setPadding(dp(10), dp(6), dp(10), dp(6));
            boolean on = i == sel;
            c.setTextColor(on ? Color.WHITE : Color.parseColor("#9AA3B2"));
            c.setBackgroundColor(Color.parseColor(on ? "#284CB8" : "#1D1F26"));
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    sel = idx;
                    rebuildChips();
                    pushToCanvas();
                    refreshSel();
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.setMargins(0, 0, dp(6), 0);
            chipBar.addView(c, p);
        }
    }

    /** 画布跟输出对齐：edge 档把真正推出去的范围框出来，框外压暗 */

    private void pushToCanvas() {
        canvas.setLayers(layers, sel);
        refreshSel();
    }

    private void refreshSel() {
        if (layers.isEmpty()) {
            opLabel.setText("—");
            eyeBtn.setText("眼睛");
            return;
        }
        SceneCanvas.Layer ly = layers.get(sel);
        opLabel.setText("不透明 " + ly.op + "%");
        boolean vis = !"0".equals(ps.srcProp(col, sceneName, ly.inst, "vis", "1"));
        eyeBtn.setText(vis ? "眼睛：亮" : "眼睛：灭");
    }

    /** 每层的静帧：拿这一路第一个视频文件的第一帧，纯粹给人看位置用 */
    private void loadStills() {
        for (final SceneCanvas.Layer ly : layers) {
            final String inst = ly.inst;
            new Thread(new Runnable() {
                @Override public void run() {
                    Bitmap bmp = stillOf(inst);
                    if (bmp == null) return;
                    final Bitmap fb = bmp;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            for (SceneCanvas.Layer x : layers) if (x.inst.equals(inst)) x.still = fb;
                            canvas.setLayers(layers, sel);
                        }
                    });
                }
            }, "still").start();
        }
    }

    private Bitmap stillOf(String inst) {
        try {
            List<String> tr = ps.tracksOf(col, sceneName, inst);
            for (String p : tr) {
                File f = new File(p);
                if (!(f.isFile() && f.length() > 0)) {
                    File alt = new File(new Config(this).playerDir(), f.getName());
                    if (alt.isFile() && alt.length() > 0) f = alt;
                }
                if (!f.isFile() || f.length() <= 0) continue;
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(f.getAbsolutePath());
                    Bitmap b = r.getFrameAtTime(0);
                    if (b == null) continue;
                    int maxW = 640;
                    if (b.getWidth() > maxW) {
                        int h = Math.max(1, b.getHeight() * maxW / b.getWidth());
                        Bitmap s = Bitmap.createScaledBitmap(b, maxW, h, true);
                        if (s != b) b.recycle();
                        b = s;
                    }
                    return b;
                } finally {
                    try { r.release(); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable t) {
            DiagLog.log("场景编辑器取静帧失败 " + inst + "：" + t);
        }
        return null;
    }

    /* ---------------- 画幅（关闭「不限定视频模式」时的输出框） ---------------- */

    private void loadFrame() {
        float x0 = pf(ps.srcProp(col, sceneName, FRAME, "x0", "0"));
        float y0 = pf(ps.srcProp(col, sceneName, FRAME, "y0", "0"));
        float x1 = pf(ps.srcProp(col, sceneName, FRAME, "x1", "1"));
        float y1 = pf(ps.srcProp(col, sceneName, FRAME, "y1", "1"));
        boolean ok = FRAME_VER.equals(ps.srcProp(col, sceneName, FRAME, "v", ""))
                && x1 > x0 && y1 > y0;
        /* 框跟内容挨不挨着都无所谓：源整块待在框外是正常态（开着的时候就这样），不许把框拽回去 */
        if (!ok) {
            float l = 0f, t = 0f, r = 1f, b = 1f;
            if (!layers.isEmpty()) {
                l = Float.MAX_VALUE; t = Float.MAX_VALUE; r = -Float.MAX_VALUE; b = -Float.MAX_VALUE;
                for (SceneCanvas.Layer ly : layers) {
                    l = Math.min(l, ly.x); t = Math.min(t, ly.y);
                    r = Math.max(r, ly.x + ly.w); b = Math.max(b, ly.y + ly.h);
                }
                if (r - l < 0.02f) r = l + 0.02f;
                if (b - t < 0.02f) b = t + 0.02f;
            }
            saveFrame(l, t, r, b);
            x0 = l; y0 = t; x1 = r; y1 = b;
        }
        /* 基准框要单独读回来：它是判断"在不在框里"的尺子，跟显示框可能不一样 */
        float bx0 = pf(ps.srcProp(col, sceneName, FRAME, "bx0", ""));
        float by0 = pf(ps.srcProp(col, sceneName, FRAME, "by0", ""));
        float bx1 = pf(ps.srcProp(col, sceneName, FRAME, "bx1", ""));
        float by1 = pf(ps.srcProp(col, sceneName, FRAME, "by1", ""));
        if (bx1 > bx0 && by1 > by0) canvas.setBase(bx0, by0, bx1, by1);
        canvas.setFrame(x0, y0, x1, y1);
        float mx0 = pf(ps.srcProp(col, sceneName, FRAME, "mx0", ""));
        float my0 = pf(ps.srcProp(col, sceneName, FRAME, "my0", ""));
        float mx1 = pf(ps.srcProp(col, sceneName, FRAME, "mx1", ""));
        float my1 = pf(ps.srcProp(col, sceneName, FRAME, "my1", ""));
        if (mx1 > mx0 && my1 > my0) canvas.setFrameRel(mx0, my0, mx1, my1);
    }

    private void saveFrame(float x0, float y0, float x1, float y1) {
        ps.setSrcProp(col, sceneName, FRAME, "v", FRAME_VER);
        ps.setSrcProp(col, sceneName, FRAME, "x0", fmt(x0));
        ps.setSrcProp(col, sceneName, FRAME, "y0", fmt(y0));
        ps.setSrcProp(col, sceneName, FRAME, "x1", fmt(x1));
        ps.setSrcProp(col, sceneName, FRAME, "y1", fmt(y1));
        float[] bs = canvas.baseArr();
        ps.setSrcProp(col, sceneName, FRAME, "bx0", fmt(bs[0]));
        ps.setSrcProp(col, sceneName, FRAME, "by0", fmt(bs[1]));
        ps.setSrcProp(col, sceneName, FRAME, "bx1", fmt(bs[2]));
        ps.setSrcProp(col, sceneName, FRAME, "by1", fmt(bs[3]));
        float[] rel = canvas.frameRelArr();
        ps.setSrcProp(col, sceneName, FRAME, "mx0", fmt(rel[0]));
        ps.setSrcProp(col, sceneName, FRAME, "my0", fmt(rel[1]));
        ps.setSrcProp(col, sceneName, FRAME, "mx1", fmt(rel[2]));
        ps.setSrcProp(col, sceneName, FRAME, "my1", fmt(rel[3]));
    }

    private static float pf(String s) {
        try { return Float.parseFloat(s); } catch (Throwable t) { return 0f; }
    }

    /* ---------------- 编辑动作 ---------------- */

    @Override public void onRect(int i, SceneCanvas.Layer ly) {
        ps.setSrcProp(col, sceneName, ly.inst, "x", fmt(ly.x));
        ps.setSrcProp(col, sceneName, ly.inst, "y", fmt(ly.y));
        ps.setSrcProp(col, sceneName, ly.inst, "w", fmt(ly.w));
        ps.setSrcProp(col, sceneName, ly.inst, "h", fmt(ly.h));
    }

    @Override public void onCrop(int i, SceneCanvas.Layer ly) {
        ps.setSrcProp(col, sceneName, ly.inst, "cx", fmt(ly.cx));
        ps.setSrcProp(col, sceneName, ly.inst, "cy", fmt(ly.cy));
        ps.setSrcProp(col, sceneName, ly.inst, "cw", fmt(ly.cw));
        ps.setSrcProp(col, sceneName, ly.inst, "ch", fmt(ly.ch));
        rebuildChips();
    }

    @Override public void onSelect(int i) {
        sel = i;
        rebuildChips();
        refreshSel();
    }

    private void toggleVisible() {
        if (layers.isEmpty()) return;
        SceneCanvas.Layer ly = layers.get(sel);
        boolean vis = !"0".equals(ps.srcProp(col, sceneName, ly.inst, "vis", "1"));
        ps.setSrcProp(col, sceneName, ly.inst, "vis", vis ? "0" : "1");
        refreshSel();
        Toast.makeText(this, vis ? "这一路不再进画面（声音照旧）" : "这一路重新进画面",
                Toast.LENGTH_SHORT).show();
    }

    private void bumpOpacity(int d) {
        if (layers.isEmpty()) return;
        SceneCanvas.Layer ly = layers.get(sel);
        ly.op = Math.max(0, Math.min(100, ly.op + d));
        ps.setSrcProp(col, sceneName, ly.inst, "op", String.valueOf(ly.op));
        canvas.setLayers(layers, sel);
        rebuildChips();
        refreshSel();
    }

    private void fillFrame() {
        if (layers.isEmpty()) return;
        SceneCanvas.Layer ly = layers.get(sel);
        ly.x = 0; ly.y = 0; ly.w = 1; ly.h = 1; ly.op = 100;
        ps.setSrcProp(col, sceneName, ly.inst, "x", "0");
        ps.setSrcProp(col, sceneName, ly.inst, "y", "0");
        ps.setSrcProp(col, sceneName, ly.inst, "w", "1");
        ps.setSrcProp(col, sceneName, ly.inst, "h", "1");
        ps.setSrcProp(col, sceneName, ly.inst, "op", "100");
        canvas.setLayers(layers, sel);
        rebuildChips();
        refreshSel();
    }

    /** 把裁剪窗口还原成整幅源图，框和位置都不动 */
    private void resetCrop() {
        if (layers.isEmpty()) return;
        SceneCanvas.Layer ly = layers.get(sel);
        ly.cx = 0; ly.cy = 0; ly.cw = 1; ly.ch = 1; ly.crop = false;
        onCrop(sel, ly);
        canvas.setLayers(layers, sel);
        Toast.makeText(this, "裁剪已还原", Toast.LENGTH_SHORT).show();
    }

    private void move(int delta) {
        if (layers.isEmpty()) return;
        List<String> srcs = ps.sourcesOf(col, sceneName);
        List<String> media = new ArrayList<String>();
        for (String s : srcs) if (PlaylistStore.isMedia(s)) media.add(s);
        int from = media.indexOf(layers.get(sel).inst);
        int to = from + delta;
        if (from < 0 || to < 0 || to >= media.size()) return;
        String a = media.get(from);
        media.set(from, media.get(to));
        media.set(to, a);
        /* 写回时保持麦克风那类非媒体源的位置不变：按原顺序替换媒体源 */
        List<String> out = new ArrayList<String>();
        int k = 0;
        for (String s : srcs) {
            if (PlaylistStore.isMedia(s)) out.add(media.get(k++));
            else out.add(s);
        }
        ps.setSources(col, sceneName, out);
        sel = to;
        reload();
    }

    private void remove() {
        if (layers.isEmpty()) return;
        final SceneCanvas.Layer ly = layers.get(sel);
        if (layers.size() <= 1) {
            Toast.makeText(this, "至少要留一路画面，删别的场景去吧", Toast.LENGTH_SHORT).show();
            return;
        }
        ps.removeSource(col, sceneName, ly.inst);
        sel = Math.max(0, sel - 1);
        reload();
    }

    private static String fmt(float v) {
        return String.format(java.util.Locale.US, "%.4f", v);
    }
}
