package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_TERMUX = 0x7E01;
    /* 依赖初始化这条路以前不请求 RUN_COMMAND，Termux 一律拒，用户却只看到「去开 allow-external-apps」 */
    private static final int REQ_TERMUX_RUN = 0x7E02;
    /* 四个 Termux 按钮共用的前置链：没 RUN_COMMAND 权限就当场要，拿到接着干 */
    private static final int REQ_TERMUX_CHAIN = 0x7E03;
    static final String EXTRA_TERMUX_READY = "termux_ready";

    private TextView status;
    private TextView sdStatusView;
    private Button toggle;
    private Config cfg;
    /* withTermux() 等授权回来之后要继续执行的动作（切到别的事情就清空） */
    private Runnable termuxPending;
    private static final int REQ_PERM = 100;

    /* 媒体播放器卡片 */
    private Player player;
    private TextView nowPlaying;
    private TextView playTime;
    private SliderBar posBar;
    /* 音频区按「场景里实际挂了几路源」动态渲染，所以轨道控件一律按总线通道号存 */
    private final java.util.Map<Integer, Fader> faders =
            new java.util.HashMap<Integer, Fader>();
    /* 长按弹菜单用：记下手指按在哪，菜单左上角就钉在那一点 */
    private float lpX, lpY;
    /* 「显示隐藏轨道」只是临时把它们摆出来，不改它们被隐藏的状态（OBS 的 Show Hidden 同理） */
    private boolean showHiddenTracks;
    private final java.util.Map<Integer, TextView> gainLabs =
            new java.util.HashMap<Integer, TextView>();
    private android.widget.ImageView playBtn;
    private android.widget.ImageView loopBtn;   /* 循环模式：点一下换一档，图标跟当前档位走 */
    private android.widget.ImageView abBtn;     /* A-B 区间循环：点三下定 A / 定 B / 取消 */
    private int abIconState = -1;               /* 已画过的 A-B 状态，避免 tick 里重复设图 */
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean tickOn;
    private boolean userSeeking;
    private android.widget.ListView playList;
    private PlaylistAdapter playAdapter;
    /** 播放列表里被勾上的曲目（真实队列下标；过滤不影响它） */
    private final java.util.TreeSet<Integer> plChecked = new java.util.TreeSet<Integer>();
    /** 外接键盘按着 Ctrl：这时点行是「多选」，不是「播放」 */
    private boolean ctrlDown;
    /** 元数据补齐了，等列表空闲（没在滚、没按着）再刷一次，别打断滑动和点击 */
    private boolean plMetaDirty;
    /** 手指/鼠标正按在播放列表上：这期间绝对不能 invalidateViews，否则点击会被吞 */
    private boolean plTouchDown;
    /** 列表正在滚动（滚动中不刷新） */
    private boolean plScrolling;
    /** 正在拖行换顺序（拖动中刷表会把行重建，拖影直接断掉） */
    private boolean plDragging;
    /** 拖动排序的落点白线；plDropInsert 是它当前指示的插位（界面行下标，0..行数） */
    private View plDropLine;
    private int plDropInsert = -1;
    /** 当前显示模式缓存（getView 每行都读一遍 SharedPreferences 太浪费） */
    /** 播放列表每行显示什么（Config.PL_* 位掩码） */
    private int plFlags;
    /** 上次提交预取的签名：列表没变就别重复扫 400 个 File */
    private String plPrefetchSig;
    /** 上一次点行切歌的下标与时刻：onItemClick 与文字区点击双通道去重 */
    private int plLastClickReal = -1;
    private long plLastClickAt;
    private TextView listTitle;
    private LinearLayout setsPage;                   /* 选项卡第二页：场景 */
    private LinearLayout sourcesPage;                /* 选项卡第三页：播放源 */
    private Combo setSpin;
    private android.widget.CheckBox micChk;           /* 录音设备开关，切换场景时要跟着场景走 */
    private boolean applyingScene;                    /* 正在应用场景：此时麦克风变化不再回写场景 */
    private boolean m3uImportAsNewSet;               /* M3U8 导入目标：新集合 / 直接换队列 */
    private long lastRotateAt;                       /* 上次自动轮换时刻 */
    private int lastCycleIdx = -1;                   /* 整轮模式：上一拍的曲目序号 */
    private long seekHoldMs = -1;      /* 松手后先用目标位置顶着显示，等服务端真跳过去 */
    private long seekHoldAt;
    private long lastDur;
    private boolean playerPlaying;
    /** 冷启动是否已经把当前场景的播放列表装回队列（静态：转屏重建不重装、不掐歌） */
    private static boolean bootLoaded;
    private boolean playerHasTrack;

    /* 音频总线（输出/监听/电平表） */
    private final java.util.Map<Integer, LevelMeter> meters =
            new java.util.HashMap<Integer, LevelMeter>();
    private final java.util.Map<Integer, TextView> dbLabs =
            new java.util.HashMap<Integer, TextView>();
    private final java.util.Map<Integer, MixIcon> outIcs =
            new java.util.HashMap<Integer, MixIcon>();
    private final java.util.Map<Integer, MixIcon> monIcs =
            new java.util.HashMap<Integer, MixIcon>();
    private final android.os.Handler audioTicker = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean audioTickOn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Secure.apply(this);

        /* 首次启动先过隐私政策：同意前不做任何初始化、不碰权限 */
        if (!Privacy.agreed(this)) {
            View blank = new View(this);
            blank.setBackgroundColor(PanelKit.BG_ROOT);
            setContentView(blank);
            Privacy.gate(this);
            return;
        }

        ObsQss.applySaved(this);       /* 上次加载过的 OBS 样式表，先套上再建界面 */

        cfg = new Config(this);
        L.setLang(cfg.lang());          /* 设置页里手动选过的语言，界面重建时套上 */
        DiagLog.init(this);
        DiagLog.log("界面打开 / ui open");
        /* 界面被重建（切完设置页回来、系统回收内存）时，「当前编辑/控制的是哪一路」
           得接着上次：字段默认值 "player" 在本场景里可能根本没挂，控制条就绑到一路
           空实例上——时间 00:00 / 00:00、播放键 ▶，可声音在 player#2 上响；
           这时点播放就是在另一路上从头另起一路。 */
        try {
            PlaylistStore psR = PlaylistStore.get(this);
            String colR0 = psR.currentName();
            String e0 = psR.editInst(colR0, psR.curSceneName(colR0));
            if (e0 != null && e0.length() > 0) curInst = e0;
            DiagLog.log("界面重建，编辑源恢复为：" + curInst);
        } catch (Throwable ignored) { }

        /* 首次使用必须设配置口令：没有口令时同网段任何设备都能读能控（equals 无锁）。
           没过这一关就不建主界面，服务也不让它跑，从源头消掉「无口令态」 */
        if (!cfg.hasPass()) {
            try { stopService(new Intent(this, CameraServerService.class)); } catch (Throwable ignored) {}
            firstRunSetPass();
            return;
        }

        int pad = (int) (getResources().getDisplayMetrics().density * 16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(PanelKit.BG_ROOT);

        float dp0 = getResources().getDisplayMetrics().density;

        /* 标题行：左边设备名，右边 OBS 那种右上角菜单（三个竖点） */
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(new Config(this).devName());
        titleView = title;
        title.setTextColor(PanelKit.TEXT);
        title.setTextSize(26);
        headRow.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView menuBtn = new TextView(this);
        menuBtn.setText("\u22ee");                     /* ⋮ */
        menuBtn.setTextSize(22);
        menuBtn.setGravity(android.view.Gravity.CENTER);
        menuBtn.setTextColor(PanelKit.TEXT);
        menuBtn.setBackground(PanelKit.buttonBg(dp0));
        menuBtn.setClickable(true);
        menuBtn.setLayoutParams(new LinearLayout.LayoutParams(
                (int) (dp0 * 40), (int) (dp0 * 42)));
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMainMenu(v); }
        });
        headRow.addView(menuBtn);
        root.addView(headRow);

        TextView sub = new TextView(this);
        sub.setText(L.t("sub"));
        sub.setTextColor(Color.parseColor("#9AA3B2"));
        sub.setTextSize(13);
        sub.setPadding(0, pad / 2, 0, pad);
        root.addView(sub);

        /* 隐私政策 + 使用说明并排放在最上面一行：渠道检查的是「APP 界面里有没有、能不能点」，
           放在页面最底部要滚半天，审核和用户都可能翻不到。
           说明是离线单文件（assets/manual.html），图与演示视频都内嵌，断网也能看 */
        LinearLayout linkRow = new LinearLayout(this);
        linkRow.setOrientation(LinearLayout.HORIZONTAL);
        linkRow.setPadding(0, 0, 0, pad / 2);

        TextView privTop = new TextView(this);
        privTop.setText(L.t("privacyPolicy") + "  \u203A");
        privTop.setTextSize(12);
        privTop.setTextColor(Color.parseColor("#8FD8FF"));
        privTop.setClickable(true);
        privTop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Privacy.openUrl(MainActivity.this); }
        });
        linkRow.addView(privTop);

        TextView helpTop = new TextView(this);
        helpTop.setText(L.t("manual") + "  \u203A");
        helpTop.setTextSize(12);
        helpTop.setTextColor(Color.parseColor("#8FD8FF"));
        helpTop.setPadding((int) (getResources().getDisplayMetrics().density * 16), 0, 0, 0);
        helpTop.setClickable(true);
        helpTop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, ManualActivity.class));
            }
        });
        linkRow.addView(helpTop);
        root.addView(linkRow);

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
                    if (cfg.confirmStop()) {
                        new ObsDialog(MainActivity.this)
                                .setTitle(L.t("stopAskTitle"))
                                .setMessage(L.t("stopAskBody"))
                                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int w) {
                                        stopCamService();
                                    }
                                })
                                .setNegativeButton(L.t("cancel"), null)
                                .show();
                        return;
                    }
                    stopCamService();
                } else {
                    if (!CameraServerService.hasCameraPermission(MainActivity.this)) {
                        /* 先 Toast 说明用途，紧接着弹系统权限框（渠道要求申请前同步告知目的） */
                        PermAsk.ask(MainActivity.this,
                                android.Manifest.permission.CAMERA,
                                L.t("permCamBody"), REQ_PERM);
                        return;
                    }
                    if (cfg.confirmStart()) {
                        new ObsDialog(MainActivity.this)
                                .setTitle(L.t("startAskTitle"))
                                .setMessage(L.t("startAskBody"))
                                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int w) {
                                        startCamService();
                                    }
                                })
                                .setNegativeButton(L.t("cancel"), null)
                                .show();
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
                /* 跟着实际通道走：HTTPS 起得来就用 https，回落明文就用 http；
                 * 主机名用 127.0.0.1（本机浏览器访问自己），端口取当前真实端口 */
                String url = (HttpServer.tlsOn ? "https" : "http")
                        + "://127.0.0.1:" + cfg.port() + "/";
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

        /* ---------------- 媒体播放器（主界面播放手机媒体） ---------------- */
        player = Player.get(this);

        final TextView plTitle = new TextView(this);
        plTitle.setText(String.format(L.t("plTitle"), cfg.playerDir()));
        plTitle.setTextColor(Color.parseColor("#9AA3B2"));
        plTitle.setTextSize(13);
        plTitle.setPadding(0, pad, 0, pad / 2);
        root.addView(plTitle);

        nowPlaying = new TextView(this);
        nowPlaying.setTextColor(Color.WHITE);
        nowPlaying.setTextSize(16);
        nowPlaying.setText(L.t("notPlaying"));
        root.addView(nowPlaying);

        /* 播放列表：直接列出当前队列（曲库目录或导入的 M3U8），点一行就放那一首 */
        /* ---- 播放列表集合（照 OBS 场景集合那套：多套命名列表，切一套即生效） ---- */
        LinearLayout setRow = new LinearLayout(this);
        setRow.setOrientation(LinearLayout.HORIZONTAL);

        /* OBS 的 QComboBox：自绘圆角框 + 自绘下拉菜单，不用系统 Spinner */
        setSpin = new Combo(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.rightMargin = (int) (getResources().getDisplayMetrics().density * 8);
        setSpin.setLayoutParams(slp);
        setSpin.setOnPick(new Combo.OnPick() {
            @Override public void onPick(int pos) {
                String name = setSpin.nameAt(pos);
                if (name == null || name.equals(PlaylistStore.get(MainActivity.this).currentName())) return;
                applySet(name);
            }
        });
        setRow.addView(setSpin);

        Button setBtn = new Button(this);
        setBtn.setText(L.t("setManage"));
        setBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { manageSets(); }
        });
        setRow.addView(setBtn);
        root.addView(setRow);

        /* ---- 自动化切换器 ---- */
        LinearLayout rotRow = new LinearLayout(this);
        rotRow.setOrientation(LinearLayout.HORIZONTAL);
        final android.widget.CheckBox rotChk = new android.widget.CheckBox(this);
        rotChk.setText(L.t("autoRotate"));
        rotChk.setTextColor(Color.parseColor("#DDDDDD"));
        rotChk.setChecked(cfg.autoRotate());
        rotRow.addView(rotChk);

        final android.widget.EditText rotMin = new android.widget.EditText(this);
        rotMin.setText(String.valueOf(cfg.rotateMinutes()));
        rotMin.setTextColor(Color.parseColor("#E5E7EB"));
        rotMin.setTextSize(13);
        rotMin.setHint(L.t("minutesHint"));
        rotMin.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        rotMin.setLayoutParams(new LinearLayout.LayoutParams(
                (int) (getResources().getDisplayMetrics().density * 96),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        rotRow.addView(rotMin);

        rotChk.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                cfg.setAutoRotate(on);
                lastRotateAt = android.os.SystemClock.uptimeMillis();
                lastCycleIdx = -1;
                DiagLog.log("自动切换集合：" + (on ? "开" : "关"));
            }
        });
        rotMin.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                if (has) return;
                try { cfg.setRotateMinutes(Integer.parseInt(rotMin.getText().toString().trim())); }
                catch (Throwable ignored) { rotMin.setText(String.valueOf(cfg.rotateMinutes())); }
            }
        });
        root.addView(rotRow);

        /* ---- 选项卡（照 OBS Yami 的 QTabBar）：①播放列表 ②播放列表场景集合 ---- */
        final float tdp = getResources().getDisplayMetrics().density;

        final LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tabRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tabRowLp.topMargin = (int) (tdp * 4);
        tabRow.setLayoutParams(tabRowLp);

        final String[] tabLabels = { L.t("playlist"), L.t("plTabSets"), L.t("plTabSources") };
        final LinearLayout[] tabBoxes = new LinearLayout[3];
        final TextView[] tabTvs = new TextView[3];
        for (int ti = 0; ti < 3; ti++) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setTag(Integer.valueOf(ti));
            TextView tv = new TextView(this);
            tv.setText(tabLabels[ti]);
            tv.setTextSize(12);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setGravity(android.view.Gravity.CENTER);
            tv.setPadding((int) (tdp * 10), (int) (tdp * 7), (int) (tdp * 10), (int) (tdp * 7));
            box.addView(tv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            /* OBS 的 tab 是左对齐、宽度随文字（QTabWidget::tab-bar alignment: left） */
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = (int) (tdp * 2);
            tabRow.addView(box, blp);
            tabBoxes[ti] = box;
            tabTvs[ti] = tv;
        }
        root.addView(tabRow);

        View tabLine = new View(this);
        tabLine.setBackgroundColor(PanelKit.GREY6);      /* QTabWidget::pane 的顶边 */
        root.addView(tabLine, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, (int) (tdp * 2))));

        final android.widget.FrameLayout tabBody = new android.widget.FrameLayout(this);
        tabBody.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (tdp * 300)));

        /* —— 第一页：播放列表 —— */
        final LinearLayout listPage = new LinearLayout(this);
        listPage.setOrientation(LinearLayout.VERTICAL);

        listTitle = new TextView(this);
        listTitle.setText(L.t("playlist"));
        listTitle.setTextColor(Color.parseColor("#9CA3AF"));
        listTitle.setTextSize(13);
        listTitle.setPadding(0, pad, 0, pad / 2);
        listTitle.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_obs_media, 0, 0, 0);
        listTitle.setCompoundDrawablePadding((int) (tdp * 6));
        listPage.addView(listTitle);

        /* 搜索框：四百多首靠上下翻太费手，这里打几个字直接筛。
           手机输入法能直接打中文，所以只做子串匹配，不折腾拼音索引 */
        final android.widget.EditText plSearch = new android.widget.EditText(this);
        plSearch.setSingleLine(true);
        plSearch.setTextSize(14);
        plSearch.setHint(L.t("plSearchHint"));
        plSearch.setTextColor(PanelKit.TEXT);
        plSearch.setHintTextColor(Color.parseColor("#6B7280"));
        android.graphics.drawable.GradientDrawable sBg =
                new android.graphics.drawable.GradientDrawable();
        sBg.setColor(Color.parseColor("#22262E"));
        sBg.setCornerRadius(tdp * 4);
        sBg.setStroke(Math.max(1, (int) (tdp * 1)), PanelKit.GREY6);
        plSearch.setBackground(sBg);
        int sph = (int) (tdp * 10);
        plSearch.setPadding(sph, sph / 2, sph, sph / 2);
        plSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                playAdapter.setFilter(s == null ? "" : s.toString());
            }
        });
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        searchLp.bottomMargin = (int) (tdp * 6);
        listPage.addView(plSearch, searchLp);

        playList = new android.widget.ListView(this);
        playList.setBackgroundColor(PanelKit.GREY6);
        playList.setDividerHeight(0);
        playAdapter = new PlaylistAdapter();
        playList.setAdapter(playAdapter);
        playList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> av, android.view.View v, int i, long id) {
                /* 过滤之后界面上第 i 行不一定是队列里的第 i 首，得换算回真实下标 */
                playRealAt(playAdapter.realIndex(i));
            }
        });
        /* 只记「手指按在列表上」这个状态：元数据补齐要刷表时靠它避让，
           手势去留由 ListAwareScrollView 统一判 */
        playList.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        plTouchDown = true;
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        plTouchDown = false;
                        /* 按完松手：该触发点击的已经触发了，这时补刷元数据不会吞事件 */
                        v.post(new Runnable() {
                            @Override public void run() { flushMetaIfIdle(); }
                        });
                        break;
                    default:
                        break;
                }
                return false;   /* 不吃事件，照常交给 ListView 自己滚 */
            }
        });
        /* 鼠标/手指把行拖到别的行上松手 = 换位置（长按行开始拖，拖影跟着走） */
        playList.setOnDragListener(new View.OnDragListener() {
            @Override public boolean onDrag(View v, android.view.DragEvent e) {
                switch (e.getAction()) {
                    case android.view.DragEvent.ACTION_DRAG_STARTED:
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_LOCATION:
                        /* 手指走到哪就把白线摆到哪个边界上，落点和看到的一致 */
                        aimDropLine(e.getY());
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_ENTERED:
                        playList.setBackgroundColor(android.graphics.Color.parseColor("#1E2733"));
                        return true;
                    case android.view.DragEvent.ACTION_DRAG_EXITED:
                        playList.setBackgroundColor(PanelKit.GREY6);
                        hideDropLine();
                        return true;
                    case android.view.DragEvent.ACTION_DROP: {
                        playList.setBackgroundColor(PanelKit.GREY6);
                        Object ls = e.getLocalState();
                        if (!(ls instanceof Integer)) {
                            hideDropLine();
                            return false;
                        }
                        int fromReal = ((Integer) ls).intValue();
                        /* 只用白线最后指示的那一位，绝不按 DROP 自带坐标重算。
                           DROP 的坐标在抬手瞬间不可靠，ListView 带滚动时还可能相对内容区，
                           重算会让落点比白线偏一到两行——白线准、松手不准就是这一处。
                           必须在 hideDropLine() 之前取，它会把 plDropInsert 置回 -1。 */
                        int insert = plDropInsert;
                        if (insert < 0) {
                            /* 中途滑出列表再进来，白线被收掉了：退回按坐标算一次兜底 */
                            insert = aimDropLine(e.getY());
                        }
                        hideDropLine();
                        int toReal = insertReal(insert);
                        if (toReal < 0) {
                            Toast.makeText(MainActivity.this, L.t("plDragMiss"),
                                    Toast.LENGTH_SHORT).show();
                            return false;
                        }
                        /* 插到第 toReal 首之前；被拖的那首自己先摘走了，所以往后挪一格 */
                        int adj = toReal > fromReal ? toReal - 1 : toReal;
                        if (adj == fromReal) return false;
                        moveTrackAt(fromReal, adj);
                        return true;
                    }
                    case android.view.DragEvent.ACTION_DRAG_ENDED:
                        plDragging = false;
                        playList.setBackgroundColor(PanelKit.GREY6);
                        hideDropLine();
                        /* 拖影取消后把行恢复不透明（adapter 会给每行重画背景，这里补一刀） */
                        playList.invalidateViews();
                        return true;
                    default:
                        return true;
                }
            }
        });
        /* 按住一会儿（系统的长按阈值，约 500ms）就把这一行拎起来换顺序；
           短按还是切歌。放在 ListView 上而不是行上，这样行里有没有可点控件都不影响 */
        playList.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(android.widget.AdapterView<?> av,
                                                      android.view.View v, int pos, long id) {
                int real = playAdapter.realIndex(pos);
                if (real < 0) return false;
                return startDragRow(v, real);
            }
        });
        /* 滚动一停再补刷元数据：滚动中途刷新会抖 */
        playList.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(android.widget.AbsListView v, int st) {
                plScrolling = (st != android.widget.AbsListView.OnScrollListener.SCROLL_STATE_IDLE);
                if (!plScrolling) flushMetaIfIdle();
            }
            @Override public void onScroll(android.widget.AbsListView v, int a, int b, int c) { }
        });
        /* 拖动的落点白线叠在列表上：外框套一层 FrameLayout，白线是一条 2dp 的横条，
           指到哪就落到哪（线在行上沿 = 插到这一行前面，在行下沿 = 插到后面） */
        android.widget.FrameLayout plBox = new android.widget.FrameLayout(this);
        plBox.addView(playList, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        plDropLine = new View(this);
        plDropLine.setBackgroundColor(0xFFFFFFFF);
        plDropLine.setVisibility(View.GONE);
        plBox.addView(plDropLine, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                Math.max(2, (int) (tdp * 2f))));
        /* 只在创建时提到最上层一次；拖动过程中不再动它，免得每帧重排整个列表 */
        plDropLine.bringToFront();
        listPage.addView(plBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        /* —— 底部这一排：只留图标，文字全部去掉（图标含义放在长按提示里） —— */
        android.widget.ImageView rescanBtn = libIconBtn(R.drawable.ic_obs_refresh, L.t("rescanLib"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Player sp = cur();
                        sp.scan();
                        PlaylistStore ps = PlaylistStore.get(MainActivity.this);
                        String col = ps.currentName();
                        ps.replaceTracks(col, ps.curSceneName(col), curInst, sp.queue());
                        Toast.makeText(MainActivity.this,
                                String.format(L.t("libCount"), sp.count()),
                                Toast.LENGTH_SHORT).show();
                        syncViews();
                        /* 重扫之后目录顺序可能整体挪了位：把列表滚到当前光标那一行，
                           别让人自己去几百首里翻「刚才是哪首」 */
                        scrollPlayToCurrent();
                    }
                }, tdp);
        android.widget.ImageView dirBtn = libIconBtn(R.drawable.ic_obs_folder, L.t("libDir"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        final android.widget.EditText ed = new android.widget.EditText(MainActivity.this);
                        ed.setSingleLine(true);
                        ed.setText(player.dirValue().length() > 0 ? player.dirValue() : cfg.playerDir());
                        ed.setSelection(ed.getText().length());
                        new ObsDialog(MainActivity.this)
                                .setTitle(L.t("libDir"))
                                .setMessage(L.t("dirHint"))
                                .setView(ed)
                                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int w) {
                                        final String path = ed.getText().toString().trim();
                                        player.setDir(path);
                                        new android.os.Handler(android.os.Looper.getMainLooper())
                                                .postDelayed(new Runnable() {
                                                    @Override public void run() {
                                                        plTitle.setText(String.format(L.t("plTitleCount"),
                                                                player.dirValue(), player.count()));
                                                        Toast.makeText(MainActivity.this,
                                                                "曲库：" + player.count() + " 首",
                                                                Toast.LENGTH_SHORT).show();
                                                    }
                                                }, 300);
                                    }
                                })
                                .setNeutralButton(L.t("browseEllipsis"), new android.content.DialogInterface.OnClickListener() {
                                    @Override public void onClick(android.content.DialogInterface d, int w) {
                                        Intent it = new Intent(MainActivity.this, PickFolderActivity.class);
                                        it.putExtra("target", "player");
                                        startActivity(it);
                                        new android.os.Handler(android.os.Looper.getMainLooper())
                                                .postDelayed(new Runnable() {
                                                    @Override public void run() {
                                                        plTitle.setText(String.format(L.t("plTitleCount"),
                                                                player.dirValue(), player.count()));
                                                    }
                                                }, 1500);
                                    }
                                })
                                .setNegativeButton(L.t("cancel"), null)
                                .show();
                    }
                }, tdp);
        android.widget.ImageView plImport = libIconBtn(R.drawable.ic_obs_import, L.t("plImport"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        try {
                            android.content.Intent i = new android.content.Intent(
                                    android.content.Intent.ACTION_OPEN_DOCUMENT);
                            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                            /* m3u8 的 MIME 各家不一，索性放开成全类型 */
                            i.setType("*/*");
                            startActivityForResult(i, REQ_M3U_IN);
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this, L.t("pickUiFail") + e,
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                }, tdp);
        android.widget.ImageView plExport = libIconBtn(R.drawable.ic_obs_export, L.t("plExport"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        try {
                            android.content.Intent i = new android.content.Intent(
                                    android.content.Intent.ACTION_CREATE_DOCUMENT);
                            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                            i.setType("audio/x-mpegurl");
                            i.putExtra(android.content.Intent.EXTRA_TITLE, "camstream-playlist.m3u8");
                            startActivityForResult(i, REQ_M3U_OUT);
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this, L.t("saveUiFail") + e,
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                }, tdp);
        /* 往当前场景的播放列表里「加单曲」「追加文件夹」 */
        android.widget.ImageView plAddSong = libIconBtn(R.drawable.ic_obs_plus, L.t("plAddSong"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickMediaIn(true); }
                }, tdp);
        android.widget.ImageView plAddDir = libIconBtn(R.drawable.ic_obs_folder, L.t("plAddDir"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { pickMediaIn(false); }
                }, tdp);
        /* 命令：敲一行就按类型递归拉进当前场景（命令行版的「加壳」） */
        android.widget.ImageView plCmd = libIconBtn(R.drawable.ic_obs_cmd, L.t("cmdTip"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showCmdBar(); }
                }, tdp);

        /* 底栏改成横向滚动：按钮多了不挤，竖屏滑一下就够到后面几个 */
        int iconH = (int) (tdp * 42);
        LinearLayout libRow = new LinearLayout(this);
        libRow.setOrientation(LinearLayout.HORIZONTAL);
        libRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.HorizontalScrollView libScroll =
                new android.widget.HorizontalScrollView(this);
        libScroll.setHorizontalScrollBarEnabled(false);
        libScroll.setVerticalScrollBarEnabled(false);
        libScroll.setFillViewport(false);
        LinearLayout.LayoutParams lrlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lrlp.topMargin = (int) (tdp * 6);
        libScroll.setLayoutParams(lrlp);
        libScroll.addView(libRow, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, iconH));
        /* 删除勾上的：勾了哪几首就删哪几首（外接键盘 Ctrl+点也能勾） */
        android.widget.ImageView plDel = libIconBtn(R.drawable.ic_obs_trash, L.t("plDelTip"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { deleteChecked(); }
                }, tdp);
        /* 显示编辑器：每行只显示文件名，还是带上 FFprobe 的元数据 */
        android.widget.ImageView plShow = libIconBtn(R.drawable.ic_obs_text, L.t("plShowTip"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showPlEditor(); }
                }, tdp);
        /* 勾选三连：全选(框+勾) / 反选(半框) / 清除(空框) —— 图标，长按出提示 */
        android.widget.ImageView plSelAllBtn = libIconBtn(R.drawable.ic_obs_sel_all, L.t("plSelAllTip"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { selectAllTracks(); }
                }, tdp);
        android.widget.ImageView plSelInvBtn = libIconBtn(R.drawable.ic_obs_sel_inv, L.t("plSelInvTip"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { invertChecked(); }
                }, tdp);
        android.widget.ImageView plSelNoneBtn = libIconBtn(R.drawable.ic_obs_sel_none, L.t("plSelNoneTip"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { clearChecked(); }
                }, tdp);
        View[] libs = { plSelAllBtn, plSelInvBtn, plSelNoneBtn,
                rescanBtn, dirBtn, plImport, plExport,
                plAddSong, plAddDir, plCmd, plShow, plDel };
        for (int k = 0; k < libs.length; k++) {
            /* 图标是方形定宽，文字按钮按内容宽度；不再 weight 均分，否则滑不到后面 */
            boolean wide = libs[k] instanceof TextView;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    wide ? LinearLayout.LayoutParams.WRAP_CONTENT : iconH, iconH);
            lp.leftMargin = (int) (tdp * 3);
            lp.rightMargin = (int) (tdp * 3);
            libRow.addView(libs[k], lp);
        }
        listPage.addView(libScroll);

        tabBody.addView(listPage);

        /* —— 第二页：播放列表场景集合（所有已加入的播放列表 + 录音设备） —— */
        final android.widget.ScrollView setsScroll = new android.widget.ScrollView(this);
        setsPage = new LinearLayout(this);
        setsPage.setOrientation(LinearLayout.VERTICAL);
        setsPage.setPadding(0, (int) (tdp * 6), 0, (int) (tdp * 6));
        setsScroll.addView(setsPage);
        setsScroll.setVisibility(View.GONE);
        tabBody.addView(setsScroll, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));

        /* —— 第三页：播放源（当前场景里挂了哪些源） —— */
        final android.widget.ScrollView sourcesScroll = new android.widget.ScrollView(this);
        sourcesPage = new LinearLayout(this);
        sourcesPage.setOrientation(LinearLayout.VERTICAL);
        sourcesPage.setPadding(0, (int) (tdp * 6), 0, (int) (tdp * 6));
        sourcesScroll.addView(sourcesPage);
        sourcesScroll.setVisibility(View.GONE);
        tabBody.addView(sourcesScroll, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));

        root.addView(tabBody);

        final int[] curTab = { 0 };
        final Runnable paintTabs = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < 3; i++) {
                    boolean on = (i == curTab[0]);
                    tabBoxes[i].setBackground(tabBg(
                            on ? PanelKit.PRIMARY : PanelKit.GREY6,
                            on ? Color.parseColor("#476BD7") : PanelKit.GREY6, tdp));
                    tabTvs[i].setTextColor(on ? PanelKit.TEXT : PanelKit.TEXT_MUTED);
                }
            }
        };

        final View.OnClickListener tabClick = new View.OnClickListener() {
            @Override public void onClick(View v) {
                int idx = (v.getTag() instanceof Integer) ? (Integer) v.getTag() : 0;
                curTab[0] = idx;
                paintTabs.run();
                listPage.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
                setsScroll.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
                sourcesScroll.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
                if (idx == 1) refreshSetsPage();
                if (idx == 2) refreshSourcesPage();
            }
        };
        for (int ti = 0; ti < 3; ti++) tabBoxes[ti].setOnClickListener(tabClick);
        paintTabs.run();

        playTime = new TextView(this);
        playTime.setTextColor(Color.parseColor("#9AA3B2"));
        playTime.setTextSize(12);
        playTime.setText("00:00 / 00:00");
        root.addView(playTime);

        posBar = new SliderBar(this);
        posBar.setMax(1000);
        posBar.setOnChange(new SliderBar.OnChange() {
            @Override public void onProgress(int p, boolean fromUser) {
                if (!fromUser) return;
                int dur = (int) Math.max(0, lastDur);
                if (dur > 0) playTime.setText(mmss((long) p * dur / 1000) + " / " + mmss(dur));
            }
            @Override public void onStart() { userSeeking = true; }
            @Override public void onStop() {
                userSeeking = false;
                if (lastDur > 0) {
                    long t = (long) posBar.getProgress() * lastDur / 1000;
                    /* seek 是异步的（解码线程下一轮才真正跳），这段空窗里别让
                       tick 拿旧位置把进度条拽回原点 */
                    seekHoldMs = t;
                    seekHoldAt = android.os.SystemClock.uptimeMillis();
                    cur().seek(t);
                }
            }
        });
        root.addView(posBar);

        LinearLayout plRow = new LinearLayout(this);
        plRow.setOrientation(LinearLayout.HORIZONTAL);

        /* 三个控制键只要图标、不要文字：形状照 OBS 媒体控制条（三角 / 双竖条 / 三角+竖条），
           和下面播放列表底栏那排一样走 libIconBtn，长按才出文字提示 */
        android.widget.ImageView prevBtn = libIconBtn(R.drawable.ic_obs_prev, L.t("prev"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { cur().prev(); }
                }, tdp);
        plRow.addView(prevBtn, new LinearLayout.LayoutParams(0, (int) (tdp * 44), 1f));

        playBtn = libIconBtn(R.drawable.ic_obs_play, L.t("play"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                Player cp = cur();
                if (playerPlaying) cp.pause();
                else if (playerHasTrack) cp.resume();
                else cp.play(-1);
                /* 立刻回显，别等 tick 那 250 ms —— 不然就是「点了没反应」 */
                playerPlaying = !playerPlaying;
                applyPlayIcon();
                ticker.removeCallbacks(tick);
                ticker.post(tick);
            }
        }, tdp);
        plRow.addView(playBtn, new LinearLayout.LayoutParams(0, (int) (tdp * 44), 1.2f));

        android.widget.ImageView nextBtn = libIconBtn(R.drawable.ic_obs_next, L.t("next"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) { cur().next(); }
                }, tdp);
        plRow.addView(nextBtn, new LinearLayout.LayoutParams(0, (int) (tdp * 44), 1f));

        /* 循环模式：顺序 → 列表循环 → 单曲循环 → 随机，点一下换一档。
           以前只有「循环」一个勾，切一次要进两层菜单，放着听着正好的歌去改设置有打断感 */
        loopBtn = libIconBtn(R.drawable.ic_obs_loop_list, L.t("loopList"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        int m = cur().cycleMode();
                        applyLoopIcon();
                        Toast.makeText(MainActivity.this, L.t(Player.modeKey(m)),
                                Toast.LENGTH_SHORT).show();
                    }
                }, tdp);
        plRow.addView(loopBtn, new LinearLayout.LayoutParams(0, (int) (tdp * 44), 1f));

        /* A-B 区间循环：听一段练一段用。点一下记 A，再点记 B 并立刻从 A 重放，
           第三次点取消。两端各有一道竖杠，定了哪一对一眼能看出来 */
        abBtn = libIconBtn(R.drawable.ic_obs_loop_ab, L.t("loopAB"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Player p = cur();
                        long a = p.abA();
                        long b = p.abB();
                        if (a < 0) {
                            if (p.durMs() <= 0) {
                                Toast.makeText(MainActivity.this, L.t("abNoTrack"),
                                        Toast.LENGTH_SHORT).show();
                                return;
                            }
                            long pos = p.posMs();
                            p.setAB(pos, -1);
                            Toast.makeText(MainActivity.this,
                                    String.format(L.t("abSetA"), mmss(pos)),
                                    Toast.LENGTH_SHORT).show();
                        } else if (b <= a) {
                            long pos = p.posMs();
                            /* 至少隔半秒，否则 A、B 几乎重合，循环起来就是一声闷响 */
                            if (pos <= a + 500) {
                                Toast.makeText(MainActivity.this, L.t("abBTooEarly"),
                                        Toast.LENGTH_SHORT).show();
                                return;
                            }
                            p.setAB(a, pos);
                            Toast.makeText(MainActivity.this,
                                    String.format(L.t("abSetAB"), mmss(a), mmss(pos)),
                                    Toast.LENGTH_SHORT).show();
                            /* 定完 B 立刻回到 A，马上开始循环这一段 */
                            p.seek(a);
                        } else {
                            p.clearAB();
                            Toast.makeText(MainActivity.this, L.t("abCleared"),
                                    Toast.LENGTH_SHORT).show();
                        }
                        applyAbIcon();
                    }
                }, tdp);
        plRow.addView(abBtn, new LinearLayout.LayoutParams(0, (int) (tdp * 44), 1f));
        root.addView(plRow);

        /* 第二行：停止 / 从头。
           「停止」是真停（释放解码器，回到未播放），跟「暂停」不是一回事——
           暂停是为了待会儿接着听，停止是这首歌我不听了，得让位给下一件事。 */
        LinearLayout plRow2 = new LinearLayout(this);
        plRow2.setOrientation(LinearLayout.HORIZONTAL);

        android.widget.ImageView stopBtn = libIconBtn(R.drawable.ic_obs_stop, L.t("stopPlay"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Player cp = cur();
                        cp.stop();
                        playerPlaying = false;
                        playerHasTrack = false;
                        seekHoldMs = -1;
                        if (posBar != null) posBar.setProgress(0);
                        applyPlayIcon();
                        ticker.removeCallbacks(tick);
                        ticker.post(tick);
                    }
                }, tdp);
        plRow2.addView(stopBtn, new LinearLayout.LayoutParams(0, (int) (tdp * 44), 1f));

        android.widget.ImageView restartBtn = libIconBtn(R.drawable.ic_obs_restart, L.t("restart"),
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Player cp = cur();
                        if (cp.durMs() > 0 || cp.isPlayingNow()) {
                            /* 有载入的曲目：跳回 0；要是刚才按了暂停，顺手续播 */
                            cp.seek(0);
                            seekHoldMs = 0;
                            seekHoldAt = android.os.SystemClock.uptimeMillis();
                            if (!cp.isPlayingNow()) cp.resume();
                        } else {
                            /* 已经停止过、解码器也放掉了：把当前这首重新起一遍 */
                            cp.play(-1);
                        }
                        playerPlaying = true;
                        playerHasTrack = true;
                        applyPlayIcon();
                        ticker.removeCallbacks(tick);
                        ticker.post(tick);
                    }
                }, tdp);
        plRow2.addView(restartBtn, new LinearLayout.LayoutParams(0, (int) (tdp * 44), 1f));
        root.addView(plRow2);

        /* 顶部那根全局音量滑块已经拿掉了：音量现在归每个音源自己的推子（见 audioColumn），
           推子和「高级混音器」里那个增益滑块写的是同一个 AudioBus.gainDb，天然联动。
           播放器内核音量固定满档，音量只由 AudioBus 那一路增益决定，避免两个旋钮叠着调。 */

        /* ---------------- 音频总线：每路音源的输出 / 监听 + OBS 同款电平表 ---------------- */
        AudioBus.init(this);
        buildAudioSection(root, pad);



        Button aclBtn = new Button(this);
        aclBtn.setText(L.t("aclManage"));
        aclBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new android.content.Intent(MainActivity.this, AclActivity.class));
            }
        });
        root.addView(aclBtn);

        /* 清理安装包：更新包、Termux 安装包、camctl 中转文件，装完就收掉 */
        Button cleanBtn = new Button(this);
        cleanBtn.setText(L.t("cleanPkgs"));
        cleanBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                /* 删文件是纯 IO：一次能刷几十个包，同步跑在主线程会让界面卡住、还容易被判 ANR。
                   所以挪到子线程，前台只留一个圆圈进度框 */
                doSweepPkgs();
            }
        });
        root.addView(cleanBtn);

        /* 隐私政策入口：渠道要求「除了首次启动的弹窗，进入应用后还必须随时能打开隐私政策」，
           点一下用浏览器打开发布在公网的隐私政策页（等同「设置/我的」板块里的那一项） */
        Button privBtn = new Button(this);
        privBtn.setText(L.t("privacyPolicy"));
        privBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Privacy.openUrl(MainActivity.this);
            }
        });
        root.addView(privBtn);

        /* 光有按钮不够：渠道审核要看到「可点击的隐私政策链接」本身，
           所以把公网地址原样摆一行出来，点这条字也是打开同一个页面 */
        TextView privUrl = new TextView(this);
        privUrl.setText(Privacy.URL);
        privUrl.setTextSize(10);
        privUrl.setTextColor(Color.parseColor("#8FD8FF"));
        privUrl.setPadding((int) (getResources().getDisplayMetrics().density * 4),
                (int) (getResources().getDisplayMetrics().density * 2),
                (int) (getResources().getDisplayMetrics().density * 4), pad);
        privUrl.setClickable(true);
        /* 这行只是把备案用的公网地址展示出来给人抄，点它仍然是打开 APK 内置的那份正文，
           不跳浏览器 —— 隐私政策在应用内完整可读，不依赖任何外部链接 */
        privUrl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Privacy.openUrl(MainActivity.this); }
        });
        root.addView(privUrl);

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
                PermAsk.ask(MainActivity.this, android.Manifest.permission.POST_NOTIFICATIONS,
                        L.t("permNotiBody"), 1);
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


        micChk = new android.widget.CheckBox(this);
        micChk.setText(L.t("micEnable"));
        micChk.setTextColor(Color.parseColor("#DDDDDD"));
        micChk.setChecked(new Config(this).micOn());
        micChk.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                new Config(MainActivity.this).setMicOn(on);
                /* 手动开关录音设备 = 改当前场景的配置；切场景时的联动不回写，免得互相覆盖 */
                if (!applyingScene) {
                    try {
                        PlaylistStore.get(MainActivity.this)
                                .setMic(PlaylistStore.get(MainActivity.this).currentName(), on);
                    } catch (Throwable ignored) { }
                }
                if (on) {
                    if (Build.VERSION.SDK_INT >= 23
                            && checkSelfPermission("android.permission.RECORD_AUDIO")
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        /* 同样先 Toast 说明用途，再让系统弹权限框 */
                        PermAsk.ask(MainActivity.this, "android.permission.RECORD_AUDIO",
                                L.t("permMicBody"), 4);
                        return;
                    }
                    Mic.get().start(MainActivity.this);
                } else {
                    Mic.stopAll();
                }
                DiagLog.log("麦克风输入：" + (on ? "已启用" : "已关闭"));
            }
        });
        root.addView(micChk);

        Button pairBtn = new Button(this);
        pairBtn.setText(L.t("pairGen"));
        pairBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String c = CamPair.gen();
                final TextView tv = new TextView(MainActivity.this);
                tv.setText(c);
                tv.setTextSize(44);
                tv.setGravity(android.view.Gravity.CENTER);
                tv.setTextColor(Color.parseColor("#F0B429"));
                tv.setPadding(0, pad, 0, pad);
                tv.setTextIsSelectable(true);
                new ObsDialog(MainActivity.this)
                        .setTitle(L.t("pairTitle"))
                        .setView(tv)
                        .setMessage(L.t("pairMsg") + c)
                        .setPositiveButton(L.t("copy"), new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("pair", c));
                                Toast.makeText(MainActivity.this, String.format(L.t("copied"), c), Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton(L.t("close"), null)
                        .show();
            }
        });
        root.addView(pairBtn);

        Button exportBtn = new Button(this);
        exportBtn.setText(L.t("exportCfg"));
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    android.content.Intent i = new android.content.Intent(
                            android.content.Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                    i.setType("text/plain");
                    i.putExtra(android.content.Intent.EXTRA_TITLE,
                            "camstream-" + cfg.port() + ".ini");
                    startActivityForResult(i, REQ_EXPORT);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, L.t("saveUiFail") + e,
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(exportBtn);

        Button importBtn = new Button(this);
        importBtn.setText(L.t("importCfg"));
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    android.content.Intent i = new android.content.Intent(
                            android.content.Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                    i.setType("text/*");
                    startActivityForResult(i, REQ_IMPORT);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "打不开选择界面：" + e,
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(importBtn);

        TextView hint = new TextView(this);
        hint.setText(L.t("hint"));
        hint.setTextColor(Color.parseColor("#6B7280"));
        hint.setTextSize(12);
        root.addView(hint);

        // 控件太多，一屏放不下：套一层滚动容器，否则后面的按钮（配对码/导出/导入）
        // 会被直接裁到屏幕外，看着就像"按钮不见了"
        ListAwareScrollView sv = new ListAwareScrollView(this);
        sv.setBackgroundColor(Color.parseColor("#111318"));
        sv.setFillViewport(true);
        sv.addView(root);
        /* 列表区域内的手势不给外层 ScrollView 拦：列表自己滚、点击不被当成滑动 */
        sv.setBlockArea(playList);
        /* 剩下的系统控件（按钮 / 勾选框 / 输入框）一次性换成 OBS 的样式 */
        PanelKit.themeAll(root, getResources().getDisplayMetrics().density);
        setContentView(sv);
        if (cfg.keepAwake()) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        if (cfg.hideFromCapture()) {
            /* OBS 的 Hide windows from screen capture：安卓这边等价物是 FLAG_SECURE，
               别的应用抓不到这块画面；副作用是自己也截不了图，所以默认关 */
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        }
        autoCheckOnStart();
        autoStartIfNeeded();
        statsOnStartIfNeeded();
    }

    private void stopCamService() {
        Intent i = new Intent(this, CameraServerService.class);
        i.setAction("stop");
        startService(i);
        updateUi();
    }

    /** 启动时自动检查更新（静默：没新版就不吭声，只有真有新版才弹） */
    private static long lastAutoCheckAt;

    private static boolean autoCheckedOnce;

    private void autoCheckOnStart() {
        if (autoCheckedOnce) return;
        if (!cfg.autoCheck()) return;
        autoCheckedOnce = true;
        long now = android.os.SystemClock.elapsedRealtime();
        if (lastAutoCheckAt != 0 && now - lastAutoCheckAt < 600000L) return;
        lastAutoCheckAt = now;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                new Runnable() {
                    @Override public void run() {
                        try { Updater.check(MainActivity.this, true); } catch (Throwable ignored) { }
                    }
                }, 4000);
    }

    /* 启动弹状态框也是每个进程只弹一次：界面重建时 onCreate 会再跑一遍，
       不锁的话每次从设置页退回主界面都会再弹一个框 */
    private static boolean statsShownOnce;

    /** 启动时弹一次状态（OBS 的 Open stats dialog on startup） */
    private void statsOnStartIfNeeded() {
        if (statsShownOnce) return;
        if (!cfg.statsOnStart()) return;
        statsShownOnce = true;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                new Runnable() {
                    @Override public void run() {
                        try {
                            String s = (CameraServerService.running ? L.t("running") : L.t("notRunning"))
                                    + "\n" + L.t("consoleUrl") + (HttpServer.tlsOn ? "https" : "http")
                                    + "://127.0.0.1:" + cfg.port() + "/"
                                    + "\nTCP " + cfg.port();
                            new ObsDialog(MainActivity.this)
                                    .setTitle(L.t("statsTitle"))
                                    .setMessage(s)
                                    .setPositiveButton(L.t("ok"), null)
                                    .show();
                        } catch (Throwable ignored) { }
                    }
                }, 1200);
    }

    /* 自动推流每个进程只做一次。整块界面是在 onCreate 里搭的，从设置页返回、或界面被系统
       销毁重建时 onCreate 会再跑一遍——没有这层锁，就表现成"每回一次主界面就自己开始推流" */
    private static boolean autoStartedOnce;

    /** 打开 APP 就自动开始推流（相机权限没给就不硬来，等用户自己点） */
    private void autoStartIfNeeded() {
        if (autoStartedOnce) return;
        if (!cfg.autoStart() || CameraServerService.running) return;
        if (!CameraServerService.hasCameraPermission(this)) return;
        autoStartedOnce = true;
        DiagLog.log("按设置自动开始推流");
        startCamService();
        /* OBS 的 Minimize to system tray when started：起来之后直接把界面退到后台 */
        if (cfg.bgOnStart()) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                        @Override public void run() { moveTaskToBack(true); }
                    }, 900);
        }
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
        } else if (code == REQ_TERMUX_RUN) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                DiagLog.log("Termux 权限授予回调：" + TermuxSetup.permState(this));
                doTermuxInit();
            } else {
                /* 没授予：可能是用户点了拒绝，也可能是系统压根没弹框
                   （Termux 这个权限没声明权限组，Android 13 之类归不了类就静默拒绝）。
                   两种都先试无线调试自己授权，成功直接接着部署 */
                DiagLog.log("Termux 权限未授予，转无线调试授权：" + TermuxSetup.permState(this));
                grantTermuxViaAdb();
            }
        } else if (code == REQ_TERMUX_CHAIN) {
            final Runnable then = termuxPending;
            termuxPending = null;
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                DiagLog.log("Termux 按钮权限授予：" + TermuxSetup.permState(this));
                if (then != null) then.run();
            } else {
                /* 被拒或者系统压根没弹框：这不是「要装 Termux」，就是权限没给 */
                DiagLog.log("Termux 按钮权限未授予：" + TermuxSetup.permState(this));
                Toast.makeText(this, L.t("termuxNoPerm"), Toast.LENGTH_LONG).show();
            }
        } else if (code == REQ_TERMUX) {
            if (res.length > 0 && res[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                String err = TermuxFs.openConsole(this);
                if (err != null) termuxFallback(L.t("termuxConsoleCopy"), true);
            } else {
                termuxFallback(L.t("termuxNoPerm"), true);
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

    private static String mmss(long ms) {
        if (ms < 0) ms = 0;
        long t = ms / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d", t / 60, t % 60);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try {
                /* 控制条得对着真正在出声的那一路：切监听设备、重进设置页之后，
                   编辑源可能落回另一路播放器，界面上就成了「00:00 / 00:00、播放键 ▶，
                   可歌明明还在响」，这时点播放就会在另一路上从头另起一路 */
                if (followPlayingSource()) postSyncViews();
                /* 先看一眼「用户还想不想放」：切监听设备、重建 AudioTrack 之后
                   解码链路可能有一下没接上，这里当场从原位置续回来，
                   不让播放键退回 ▶、也不让进度条归零 */
                Player gd = cur();
                if (gd != null) gd.guard();
                long pos = playerPos();
                if (seekHoldMs >= 0) {
                    if (android.os.SystemClock.uptimeMillis() - seekHoldAt < 900)
                        pos = seekHoldMs;
                    else
                        seekHoldMs = -1;
                }
                long dur = playerDur();
                lastDur = dur;
                playerPlaying = playerRunning();
                Player cpl = cur();
                playerHasTrack = dur > 0 || (cpl != null && cpl.count() > 0);
                if (!userSeeking && dur > 0) posBar.setProgress((int) (pos * 1000 / dur));
                if (playTime != null) playTime.setText(mmss(pos) + " / " + mmss(dur));
                if (nowPlaying != null) {
                    String n = playerNowName();
                    nowPlaying.setText(n.isEmpty()
                            ? String.format(L.t("libEmptyFmt"), cfg.playerDir()) : n);
                }
                if (playBtn != null) {
                    applyPlayIcon();
                }
                /* 切歌会把 A-B 清掉，图标得跟着退回去（状态没变时这行是空转） */
                applyAbIcon();
                if (playList != null && playAdapter != null) {
                    Player cpl2 = cur();
                    if (cpl2 != null && playAdapter.getCount() != cpl2.count()) refreshPlayList();
                    if (cpl2 != null) playAdapter.setCurrent(cpl2.index());
                }
                /* 自动化切换器：按分钟轮换，或当前集合整轮播完再换 */
                if (cfg.autoRotate()) {
                    int mins = cfg.rotateMinutes();
                    if (mins > 0) {
                        long nowMs = android.os.SystemClock.uptimeMillis();
                        if (lastRotateAt == 0) lastRotateAt = nowMs;
                        else if (nowMs - lastRotateAt >= mins * 60000L) {
                            lastRotateAt = nowMs;
                            rotateNext();
                        }
                    } else {
                        int pi2 = player.index();
                        if (lastCycleIdx > 0 && pi2 == 0) rotateNext();
                        lastCycleIdx = pi2;
                    }
                }
                for (Integer sk : gainLabs.keySet()) {
                    TextView gv = gainLabs.get(sk);
                    if (gv != null) gv.setText(gainLabel(sk));
                }
            } catch (Throwable ignored) { }
            if (tickOn) ticker.postDelayed(this, 250);
        }
    };

    /** 当前正在编辑/跟随控制条的媒体源实例（播放列表页顶部可以切） */
    private Player cur() {
        Player p = playerFor(curInst);
        return p == null ? player : p;
    }

    /**
     * 控制条跟随真正在出声的那一路。场景里能同时挂两路播放器（Media player、
     * Media player 2），编辑源一旦落回没在放的那一路，界面就是
     * 「时长 00:00、进度 0、播放键 ▶，可声音还在响」，再点播放就在另一路上从头另起一路。
     * 只在当前这一路既没声也没进度时才跟，用户手动选定的那一路不抢。
     */
    private boolean followPlayingSource() {
        /* 用户自己选定了要编辑的那一路（哪怕它是空的、还没加歌），就别再抢：
           他要编辑的就是这一路，tick 每 250ms 把他拽回正在出声的那一路，
           表现就是「播放中去编辑空轨道，光标自己跳回去」 */
        if (followPinned) return false;
        Player now = cur();
        if (now != null && (now.isPlayingNow() || now.posMs() > 0 || now.durMs() > 0)) return false;
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String sce = ps.curSceneName(col);
        String here = curInst == null ? "player" : curInst;
        for (String id : ps.sourcesOf(col, sce)) {
            if (!PlaylistStore.isMedia(id) || id.equals(here)) continue;
            Player p;
            try { p = Player.byBus(PlaylistStore.busOf(id)); } catch (Throwable t) { continue; }
            if (p != null && p.isPlayingNow()) {
                curInst = id;
                try { ps.setEditInst(col, sce, id); } catch (Throwable ignored) { }
                DiagLog.log("控制条跟到正在播的那一路：" + id + "（原 " + here + " 空着）");
                return true;
            }
        }
        return false;
    }

    private long playerPos() { Player p = cur(); return p == null ? 0 : p.posMs(); }
    private long playerDur() { Player p = cur(); return p == null ? 0 : p.durMs(); }
    private boolean playerRunning() { Player p = cur(); return p != null && p.isPlayingNow(); }
    private String playerNowName() { Player p = cur(); return p == null ? "" : p.nowName(); }

    /* ---------------- 音频区：每路音源的输出 / 监听 + OBS 同款电平表 ---------------- */

    private void buildAudioSection(LinearLayout root, int pad) {
        TextView title = new TextView(this);
        title.setText(L.t("audioBus"));
        title.setTextColor(Color.parseColor("#9AA3B2"));
        title.setTextSize(13);
        title.setPadding(0, pad, 0, pad / 2);
        root.addView(title);

        /* 竖表：每个音源一列、左右并排（OBS 混音器那样），放不下就左右滑；
           横表：一条本来就宽，两个源上下叠，别硬塞成一排 */
        audioWrap = new LinearLayout(this);
        audioWrap.setOrientation(LinearLayout.VERTICAL);
        audioWrap.addView(buildMeterArea());
        root.addView(audioWrap);

        root.addView(mixerRow());        /* 所有音源最后面才是高级混音器入口 */
    }

    private LinearLayout audioWrap;

    /** 场景里追加的播放器实例：player#2 起，各自一个 Player、各自一路音频总线 */
    private final java.util.Map<String, Player> players =
            new java.util.HashMap<String, Player>();

    /** 取某个媒体源实例对应的 Player（player = 主实例，跟网页/CLI 共用同一个） */
    private Player playerFor(String inst) {
        if (inst == null || "player".equals(inst) || !PlaylistStore.isMedia(inst)) {
            if (player == null) player = Player.get(this);
            return player;
        }
        Player p = players.get(inst);
        if (p == null) {
            p = Player.create(this, PlaylistStore.busOf(inst));
            players.put(inst, p);
            AudioBus b = AudioBus.get();
            b.setSrcName(p.busSrc(), sourceName(inst));
            /* 新加的实例跟着主播放器走：主的那路开着监听/输出，新加的也开，
               否则加完听不见，会以为是没生效 */
            /* 加进来就能听见：新实例一路默认开输出，第一次建出来时监听也默认开；
               但这一路要是存过监听开关（用户上次手动关掉过），就照存的来，
               别一重启/一重建就把他的选择又掰回「开」 */
            b.setOutput(p.busSrc(), true);
            if (!b.hasSavedMonitor(p.busSrc())) b.setMonitor(p.busSrc(), true);
        }
        return p;
    }

    /** 某实例的曲目 → 真实文件（文件没了就按文件名回曲库目录再找一遍） */
    private java.util.List<java.io.File> sceneFiles(String col, String scene, String inst) {
        PlaylistStore ps = PlaylistStore.get(this);
        java.util.List<java.io.File> files = new java.util.ArrayList<java.io.File>();
        for (String p2 : ps.tracksOf(col, scene, inst)) {
            java.io.File f = new java.io.File(p2);
            if (!(f.isFile() && f.length() > 0)) {
                java.io.File alt = new java.io.File(cfg.playerDir(), f.getName());
                if (alt.isFile() && alt.length() > 0) f = alt;
            }
            if (f.isFile() && f.length() > 0) files.add(f);
        }
        return files;
    }

    /** 当前场景实际挂着的音频通道（麦克风 0、各媒体源实例按编号排），混音器按这个顺序画轨道 */
    private java.util.List<Integer> activeSrcs() {
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String scene = ps.curSceneName(col);
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        for (String id : ps.sourcesOf(col, scene)) {
            int b = PlaylistStore.busOf(id);
            if (!out.contains(b)) out.add(b);
        }
        if (out.isEmpty()) { out.add(AudioBus.MIC); out.add(AudioBus.PLAYER); }
        return out;
    }

    /** 总线通道反查源实例 id（麦克风 / player / player#2…） */
    private String busInst(int busSrc) {
        if (busSrc == AudioBus.MIC) return "mic";
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String scene = ps.curSceneName(col);
        for (String id : ps.sourcesOf(col, scene))
            if (PlaylistStore.busOf(id) == busSrc) return id;
        return "player";
    }

    private View buildMeterArea() {
        AudioBus bus = AudioBus.get();
        boolean v = bus.meterVertical();
        java.util.List<Integer> show = new java.util.ArrayList<Integer>();
        for (Integer sk : activeSrcs()) {
            if (bus.isHidden(sk) && !showHiddenTracks) continue;
            show.add(sk);
        }

        if (show.isEmpty()) {
            /* 两轨都被隐藏：留一句提示，恢复入口在下面那行「选项」里 */
            TextView tip = new TextView(this);
            tip.setText(L.t("allHidden"));
            tip.setTextColor(Color.parseColor("#8A93A0"));
            tip.setTextSize(12);
            int pad = (int) (getResources().getDisplayMetrics().density * 8);
            tip.setPadding(0, pad, 0, pad);
            return tip;
        }

        LinearLayout host = new LinearLayout(this);
        host.setOrientation(v ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        host.setGravity(android.view.Gravity.TOP);
        for (Integer sk : show) {
            View c = audioColumn(sk);
            if (!v) c.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            host.addView(c);
        }
        if (!v) return host;
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setFillViewport(true);
        hsv.setClipToPadding(false);
        hsv.addView(host);
        return hsv;
    }

    private View audioColumn(final int src) {
        final AudioBus bus = AudioBus.get();
        float dp = getResources().getDisplayMetrics().density;

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        col.setPadding((int) (dp * 4), (int) (dp * 3), (int) (dp * 8), (int) (dp * 3));
        col.setClipChildren(false);          /* 按钮别被容器边界切掉 */
        col.setClipToPadding(false);

        TextView name = new TextView(this);
        name.setText(PlaylistStore.instLabel(busInst(src), 
                src == AudioBus.MIC ? L.t("srcMic") : L.t("srcPlayer")));
        name.setTextColor(Color.parseColor("#DDDDDD"));
        name.setTextSize(12);
        col.addView(name);

        final boolean vert = bus.meterVertical();
        LevelMeter meter = new LevelMeter(this, src);
        meter.setVertical(vert);

        /* 每源一根音量推子：跟「高级混音器」里那个 dB 滑块是同一个 AudioBus.gainDb */
        final Fader fader = new Fader(this, vert);
        fader.syncDb(bus.gainDb(src));
        fader.setEnabled(!bus.isLocked(src));     /* 锁了音量：推子不接手势、把手变灰 */
        fader.setOnDb(new Fader.OnDb() {
            @Override public void onDb(float db) {
                bus.setGainDb(src, db);
                TextView g = gainLabs.get(src);
                if (g != null) g.setText(gainLabel(src));
            }
        });

        final TextView gainTxt = new TextView(this);
        gainTxt.setText(gainLabel(src));
        gainTxt.setTextColor(Color.parseColor("#8A93A0"));
        gainTxt.setTextSize(11);
    gainTxt.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        glp.topMargin = (int) (dp * 1);
        gainTxt.setLayoutParams(glp);
        col.addView(gainTxt);

        TextView db = new TextView(this);
        db.setTextColor(Color.parseColor("#8A93A0"));
        db.setTextSize(10);
        db.setText("PK -∞\nVU -∞");
        db.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = (int) (dp * 2);
        db.setLayoutParams(dlp);
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(android.view.Gravity.CENTER);
        btnRow.setPadding(0, (int) (dp * 3), 0, 0);
        btnRow.setClipChildren(false);
        btnRow.setClipToPadding(false);

        final MixIcon outIc = new MixIcon(this, MixIcon.OUT);
        outIc.setOn(bus.isOutput(src));
        outIc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                bus.setOutput(src, !bus.isOutput(src));
                outIc.setOn(bus.isOutput(src));
            }
        });
        btnRow.addView(outIc);

        final MixIcon monIc = new MixIcon(this, MixIcon.MON);
        monIc.setOn(bus.isMonitor(src));
        monIc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !bus.isMonitor(src);
                bus.setMonitor(src, on);
                monIc.setOn(on);
                if (on && src == AudioBus.MIC) {
                    /* 真话实说：麦克风直接出声必然啸叫 */
                    Toast.makeText(MainActivity.this, L.t("micMonitorWarn"),
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        btnRow.addView(monIc);

        if (vert) {
            /* 竖表：推子在表左侧并排（OBS 混音器就是槽在表旁边、同高），按钮放表最低那一侧 */
            LinearLayout mrow = new LinearLayout(this);
            mrow.setOrientation(LinearLayout.HORIZONTAL);
            mrow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            mrow.setClipChildren(false);
            mrow.setClipToPadding(false);

            mrow.addView(fader, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mlp.leftMargin = (int) (dp * 4);
            meter.setLayoutParams(mlp);
            mrow.addView(meter);

            /* 这里必须是 WRAP_CONTENT：MATCH_PARENT 会让列宽先被「表 42 dp」定死，
               两个 46 dp 的按钮就被压进 42 dp 里、溢出到相邻列，看起来像少了一个。
               WRAP 之后列宽由按钮行撑到 92 dp。 */
            LinearLayout.LayoutParams brp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            btnRow.setLayoutParams(brp);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = (int) (dp * 2);
            mrow.setLayoutParams(rlp);

            col.addView(mrow);
            col.addView(btnRow);
            col.addView(db);
        } else {
            /* 横表：最低的一侧是左边（0 dB 在右、-60 dB 在左），按钮就摆表左边一排 */
            LinearLayout mid = new LinearLayout(this);
            mid.setOrientation(LinearLayout.HORIZONTAL);
            mid.setGravity(android.view.Gravity.CENTER_VERTICAL);

            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    (int) (dp * 96), LinearLayout.LayoutParams.WRAP_CONTENT);
            btnRow.setLayoutParams(blp);
            mid.addView(btnRow);

            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            mlp.leftMargin = (int) (dp * 6);
            meter.setLayoutParams(mlp);
            mid.addView(meter);

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = (int) (dp * 4);
            mid.setLayoutParams(rlp);
            col.addView(mid);

            /* 横表时推子横过来，摆在表下面一条，值域与步进不变 */
            LinearLayout.LayoutParams f2 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            f2.topMargin = (int) (dp * 6);
            col.addView(fader, f2);

            col.addView(db);
        }

        col.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
                    lpX = e.getRawX();
                    lpY = e.getRawY();
                }
                return false;
            }
        });

        /* 被隐藏的轨道只是被临时摆出来：淡化，表示它仍然是隐藏状态 */
        if (bus.isHidden(src) && showHiddenTracks) col.setAlpha(0.45f);

        final int srcF = src;
        col.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                showTrackMenu(v, srcF);
                return true;
            }
        });

        outIcs.put(src, outIc);
        monIcs.put(src, monIc);
        meters.put(src, meter);
        dbLabs.put(src, db);
        faders.put(src, fader);
        gainLabs.put(src, gainTxt);
        return col;
    }

    /** 音频区整块重建：隐藏/显示轨道、切横竖表都走这里 */
    private void rebuildAudio() {
        if (audioWrap == null) return;
        java.util.List<Integer> as = activeSrcs();
        int[] arr = new int[as.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = as.get(i);
        AudioAdvancedPanel.active = arr;
        /* 旧轨道控件的引用先丢掉：轨道集合变了以后 Map 里的老 View 不该再被 ticker 摸到 */
        faders.clear(); gainLabs.clear(); meters.clear(); dbLabs.clear();
        outIcs.clear(); monIcs.clear();
        audioWrap.removeAllViews();
        audioWrap.addView(buildMeterArea());
    }

    /** 轨道上下文菜单（长按轨道）：隐藏 / 显示本轨、锁定 / 解锁音量；菜单左上角钉在手指按下的点 */
    /* ---------------- 右上角菜单（照 OBS 主窗口那颗菜单） ---------------- */

    private void showMainMenu(final View anchor) {
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        float dp = getResources().getDisplayMetrics().density;
        java.util.List<MixerPopup.Item> items = new java.util.ArrayList<MixerPopup.Item>();
        items.add(new MixerPopup.Item(3, L.t("settings")));
        items.add(new MixerPopup.Item(1, L.t("qssLoad")));
        if (ObsQss.active(this)) items.add(new MixerPopup.Item(2, L.t("qssClear")));
        items.add(new MixerPopup.Item(4, L.t("quit")));
        MixerPopup.show(this, anchor, loc[0] + anchor.getWidth() - 150 * dp,
                loc[1] + anchor.getHeight(), items, new MixerPopup.OnPick() {
                    @Override public void onPick(int id) {
                        if (id == 4) {
                            confirmAndExit();
                        } else if (id == 3) {
                            showSettings();
                        } else if (id == 1) {
                            pickQss();
                        } else if (id == 2) {
                            ObsQss.clear(MainActivity.this);
                            Toast.makeText(MainActivity.this, L.t("qssReset"),
                                    Toast.LENGTH_SHORT).show();
                            recreate();
                        }
                    }
                }, null);
    }

    /* ⋮ → 设置：左边类别列表、右边具体项目（OBS 那套左右分栏） */
    private TextView titleView;
    private LinearLayout settingsContent;
    private TextView[] settingsTabs;
    private int settingsCat;

    /** 设置页：右上角 ⋮ → 设置。左栏选类别，右栏出对应内容；返回用 recreate() 把主界面重搭回来 */
    private void showSettings() {
        final float dp = getResources().getDisplayMetrics().density;
        final int pad = (int) (dp * 16);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(PanelKit.BG_ROOT);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.setPadding(pad, pad, pad, (int) (dp * 8));

        Button back = new Button(this);
        back.setText(L.t("back"));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { recreate(); }
        });
        head.addView(back);

        TextView title = new TextView(this);
        title.setText(L.t("settings"));
        title.setTextColor(PanelKit.TEXT);
        title.setTextSize(20);
        title.setPadding(pad, 0, 0, 0);
        head.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(head);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setBackgroundColor(PanelKit.GREY6);
        rail.setPadding(0, (int) (dp * 6), 0, (int) (dp * 6));
        body.addView(rail, new LinearLayout.LayoutParams((int) (dp * 128),
                LinearLayout.LayoutParams.MATCH_PARENT));

        final String[] cats = { L.t("general"), L.t("accounts"), L.t("output"),
                L.t("video"), L.t("audio"), L.t("bossKey"), L.t("storage"),
                L.t("terminal"), L.t("about") };
        settingsTabs = new TextView[cats.length];
        for (int i = 0; i < cats.length; i++) {
            TextView tv = new TextView(this);
            tv.setText(cats[i]);
            tv.setTextSize(13);
            tv.setTextColor(PanelKit.TEXT_MUTED);
            tv.setPadding((int) (dp * 14), (int) (dp * 11), (int) (dp * 10), (int) (dp * 11));
            tv.setClickable(true);
            final int idx = i;
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { fillSettingsCat(idx); }
            });
            rail.addView(tv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            settingsTabs[i] = tv;
        }

        android.widget.ScrollView right = new android.widget.ScrollView(this);
        right.setBackgroundColor(PanelKit.BG_ROOT);
        right.setFillViewport(true);
        settingsContent = new LinearLayout(this);
        settingsContent.setOrientation(LinearLayout.VERTICAL);
        settingsContent.setPadding((int) (dp * 20), (int) (dp * 6), pad, pad);
        right.addView(settingsContent);
        body.addView(right, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        page.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        inSettings = true;
        PanelKit.themeAll(page, dp);
        setContentView(page);
        fillSettingsCat(settingsCat);
    }

    /** 切换右栏内容：选中项按 OBS 的 QListWidget::item 出蓝底 + 浅蓝描边 */
    private void fillSettingsCat(int idx) {
        if (settingsContent == null || settingsTabs == null) return;
        settingsCat = idx;
        final float dp = getResources().getDisplayMetrics().density;
        settingsContent.removeAllViews();
        for (int i = 0; i < settingsTabs.length; i++) {
            boolean on = (i == idx);
            settingsTabs[i].setBackground(PanelKit.itemBg(on, dp, PanelKit.GREY6));
            settingsTabs[i].setTextColor(on ? PanelKit.TEXT : PanelKit.TEXT_MUTED);
        }
        if (idx == 0) fillGeneralPane(settingsContent);
        else if (idx == 1) fillAccountsPane(settingsContent);
        else if (idx == 2) fillOutputPane(settingsContent);
        else if (idx == 3) fillVideoPane(settingsContent);
        else if (idx == 4) fillAudioPane(settingsContent);
        else if (idx == 5) fillBossPane(settingsContent);
        else if (idx == 6) fillStoragePane(settingsContent);
        else if (idx == 7) fillTerminalPane(settingsContent);
        else fillAboutPane(settingsContent);
        /* 切类别时右栏是新建的控件，样式得补一遍，否则还是系统按钮模样 */
        PanelKit.themeAll(settingsContent, dp);
    }

    /** 通用（照 OBS 的 General）：语言、界面样式 */
    private static final String[] LANG_NAMES = {
            "\u4e2d\u6587", "English", "\u0420\u0443\u0441\u0441\u043a\u0438\u0439",
            "Fran\u00e7ais", "\u65e5\u672c\u8a9e", "Deutsch", "Espa\u00f1ol", "Portugu\u00eas"};

    private String langLabel(int v) {
        return v < 0 ? L.t("langSystem")
                : (v < LANG_NAMES.length ? LANG_NAMES[v] : L.t("langSystem"));
    }

    private void fillGeneralPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        final int pad = (int) (dp * 16);
        final Config gcfg = new Config(this);

        /* ---- 语言：OBS 的 Language，用同一套自绘 QComboBox ---- */
        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        langRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        langRow.setPadding(0, (int) (dp * 8), 0, (int) (dp * 8));

        TextView langLab = new TextView(this);
        langLab.setText(L.t("language"));
        langLab.setTextColor(PanelKit.TEXT);
        langLab.setTextSize(13);
        langRow.addView(langLab, new LinearLayout.LayoutParams((int) (dp * 96),
                LinearLayout.LayoutParams.WRAP_CONTENT));

        String[] langItems = new String[L.CODES.length + 1];
        langItems[0] = L.t("langSystem");
        for (int i = 0; i < L.CODES.length; i++) langItems[i + 1] = LANG_NAMES[i];
        final Combo langCombo = new Combo(this);
        langCombo.setItems(langItems);
        langCombo.setSelected(gcfg.lang() + 1);
        langCombo.setOnPick(new Combo.OnPick() {
            @Override public void onPick(int index) {
                final int v = index - 1;
                if (v == new Config(MainActivity.this).lang()) return;
                new Config(MainActivity.this).setLang(v);
                L.setLang(v);
                DiagLog.log("界面语言：" + (v < 0 ? "跟随系统" : L.CODES[v]));
                recreate();                 /* OBS 改语言也是界面重来一遍才成套 */
            }
        });
        langRow.addView(langCombo, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(langRow);

        /* ---- 界面样式：OBS 的 Theme，落在 QSS 上 ---- */
        box.addView(PanelKit.sectionLabel(this, L.t("uiStyle")));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, (int) (dp * 8), 0, (int) (dp * 8));

        Button load = new Button(this);
        load.setText(L.t("qssLoad"));
        load.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickQss(); }
        });
        row.addView(load);

        Button clr = new Button(this);
        clr.setText(L.t("qssClear"));
        clr.setEnabled(ObsQss.active(this));
        clr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ObsQss.clear(MainActivity.this);
                Toast.makeText(MainActivity.this, L.t("qssReset"), Toast.LENGTH_SHORT).show();
                recreate();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = (int) (dp * 8);
        row.addView(clr, clp);
        box.addView(row);

        /* ---- 设备名称：标题栏那一行 ---- */
        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        nameRow.setPadding(0, (int) (dp * 8), 0, (int) (dp * 8));
        TextView nameLab = new TextView(this);
        nameLab.setText(L.t("optDevName"));
        nameLab.setTextColor(PanelKit.TEXT);
        nameLab.setTextSize(13);
        nameRow.addView(nameLab, new LinearLayout.LayoutParams((int) (dp * 96),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        final android.widget.EditText nameEd = new android.widget.EditText(this);
        nameEd.setSingleLine(true);
        nameEd.setText(gcfg.devName());
        nameEd.setHint(L.t("devNameHint"));
        nameEd.setTextSize(13);
        nameEd.setTextColor(PanelKit.TEXT);
        nameEd.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                if (has) return;
                String nm = nameEd.getText().toString().trim();
                new Config(MainActivity.this).setDevName(nm);
                if (titleView != null) titleView.setText(nm);
                DiagLog.log("设备名称：" + nm);
            }
        });
        nameRow.addView(nameEd, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(nameRow);

        /* ---- 启动：OBS General 里那条自动检查更新 ---- */
        box.addView(PanelKit.sectionLabel(this, L.t("startup")));
        android.widget.CheckBox auto = new android.widget.CheckBox(this);
        auto.setText(L.t("optAutoCheck"));
        auto.setTextColor(Color.parseColor("#DDDDDD"));
        auto.setChecked(gcfg.autoCheck());
        auto.setPadding(0, (int) (dp * 6), 0, (int) (dp * 6));
        auto.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                new Config(MainActivity.this).setAutoCheck(on);
                DiagLog.log("启动时自动检查更新：" + (on ? "开" : "关"));
            }
        });
        box.addView(auto);

        android.widget.CheckBox autoStart = confirmSwitch(L.t("optAutoStart"),
                gcfg.autoStart(), new ConfirmSet() {
                    @Override public void set(boolean on) {
                        new Config(MainActivity.this).setAutoStart(on);
                    }
                }, "打开就自动推流");
        box.addView(autoStart);

        box.addView(confirmSwitch(L.t("optBootStart"), gcfg.bootStart(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setBootStart(on);
                if (on) {
                    Toast.makeText(MainActivity.this,
                            "还要在系统里允许本应用自启动，否则开机收不到广播",
                            Toast.LENGTH_LONG).show();
                }
            }
        }, "开机登录后自动启动服务"));


        box.addView(confirmSwitch(L.t("optStatsOnStart"), gcfg.statsOnStart(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setStatsOnStart(on);
            }
        }, "启动时显示状态"));

        box.addView(confirmSwitch(L.t("optHideCapture"), gcfg.hideFromCapture(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setHideFromCapture(on);
                try {
                    if (on) {
                        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
                    } else {
                        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
                    }
                } catch (Throwable ignored) { }
            }
        }, "截屏时隐藏界面"));

        box.addView(confirmSwitch(L.t("optBgOnStart"), gcfg.bgOnStart(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setBgOnStart(on);
            }
        }, "启动后进后台"));

        /* ---- 确认提示：OBS 那几条 warn before … ---- */
        box.addView(PanelKit.sectionLabel(this, L.t("notices")));
        box.addView(confirmSwitch(L.t("optConfirmExit"), gcfg.confirmExit(), new ConfirmSet() {
            @Override public void set(boolean on) { new Config(MainActivity.this).setConfirmExit(on); }
        }, "退出前确认"));
        box.addView(confirmSwitch(L.t("optConfirmStart"), gcfg.confirmStart(), new ConfirmSet() {
            @Override public void set(boolean on) { new Config(MainActivity.this).setConfirmStart(on); }
        }, "开播前确认"));
        box.addView(confirmSwitch(L.t("optConfirmStop"), gcfg.confirmStop(), new ConfirmSet() {
            @Override public void set(boolean on) { new Config(MainActivity.this).setConfirmStop(on); }
        }, "停播前确认"));
        box.addView(confirmSwitch(L.t("optBgOnBack"), gcfg.bgOnBack(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setBgOnBack(on);
            }
        }, "返回键退到后台"));
        box.addView(confirmSwitch(L.t("optKeepAwake"), gcfg.keepAwake(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setKeepAwake(on);
                try {
                    if (on) {
                        getWindow().addFlags(
                                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    } else {
                        getWindow().clearFlags(
                                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                } catch (Throwable ignored) { }
            }
        }, "保持屏幕常亮"));
    }

    /** 确认类开关的回写口子（三个勾选框共用一套样式） */
    private interface ConfirmSet { void set(boolean on); }

    private android.widget.CheckBox confirmSwitch(String label, boolean init, final ConfirmSet setter,
                                  final String logName) {
        float dp = getResources().getDisplayMetrics().density;
        android.widget.CheckBox cb = new android.widget.CheckBox(this);
        cb.setText(label);
        cb.setTextColor(Color.parseColor("#DDDDDD"));
        cb.setChecked(init);
        cb.setPadding(0, (int) (dp * 6), 0, (int) (dp * 6));
        cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                setter.set(on);
                DiagLog.log(logName + "：" + (on ? "开" : "关"));
            }
        });
        return cb;
    }

    /** 语言选择：OBS 的 Language 下拉，含「跟随系统」。换了要重建界面（OBS 也是重启才成套） */
    private void pickLanguage(View anchor) {
        final Config gcfg = new Config(this);
        final int cur = gcfg.lang();
        java.util.List<MixerPopup.Item> items = new java.util.ArrayList<MixerPopup.Item>();
        items.add(new MixerPopup.Item(0, L.t("langSystem"), true, false, cur < 0));
        for (int i = 0; i < L.CODES.length; i++) {
            items.add(new MixerPopup.Item(i + 1, LANG_NAMES[i], true, false, cur == i));
        }
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        MixerPopup.show(this, anchor, loc[0], loc[1] + anchor.getHeight(), items,
                new MixerPopup.OnPick() {
                    @Override public void onPick(int id) {
                        int v = (id == 0) ? -1 : (id - 1);
                        if (v == gcfg.lang()) return;
                        gcfg.setLang(v);
                        L.setLang(v);
                        DiagLog.log("界面语言：" + (v < 0 ? "跟随系统" : L.CODES[v]));
                        recreate();
                    }
                }, null);
    }

    /** 存储：清理装过的安装包 */
    /* ---- 输出（照 OBS 的 Output 页）：编码尺寸、帧率、画质、编码方式、端口、双摄、音频 ---- */

    private static final String[] OUT_PRESETS = {"480p", "720p", "1080p", "max"};
    private static final int[] OUT_FPS = {5, 10, 15, 20, 24, 25, 30};
    private static final int[] OUT_QUAL = {60, 70, 75, 80, 85, 90, 95};
    private static final String[] OUT_MODES = {"yuv", "jpeg"};

    /** 一行「标签 + 自绘下拉」，返回整行 */
    private LinearLayout comboRow(String label, String[] items, int sel, Combo.OnPick pick) {
        final float dp = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) (dp * 7), 0, (int) (dp * 7));

        TextView lab = new TextView(this);
        lab.setText(label);
        lab.setTextColor(PanelKit.TEXT);
        lab.setTextSize(13);
        row.addView(lab, new LinearLayout.LayoutParams((int) (dp * 108),
                LinearLayout.LayoutParams.WRAP_CONTENT));

        Combo cb = new Combo(this);
        cb.setItems(items);
        if (sel >= 0 && sel < items.length) cb.setSelected(sel);
        cb.setOnPick(pick);
        row.addView(cb, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    /** 设备下拉的选中位：先按存档串精确匹配，id 变了就按设备名认，都不行落到第 0 项 */
    private int devIndex(String[] vals, String token) {
        int i = indexOf(vals, token);
        if (i >= 0) return i;
        String name = AudioDevs.nameOf(token);
        if (name != null) {
            for (int k = 1; k < vals.length; k++) {
                if (name.equals(AudioDevs.nameOf(vals[k]))) return k;
            }
        }
        return 0;
    }

    private int indexOf(String[] arr, String v) {
        for (int i = 0; i < arr.length; i++) if (arr[i].equals(v)) return i;
        return 0;
    }

    private int indexOf(int[] arr, int v) {
        int best = 0;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == v) return i;
            if (Math.abs(arr[i] - v) < Math.abs(arr[best] - v)) best = i;
        }
        return best;
    }

    private void fillOutputPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        final int pad = (int) (dp * 16);
        final Config ocfg = new Config(this);

        TextView desc = new TextView(this);
        desc.setText(L.t("outHint"));
        desc.setTextColor(Color.parseColor("#9AA0A6"));
        desc.setTextSize(12);
        desc.setLineSpacing(3, 1);
        desc.setPadding(0, 0, 0, (int) (dp * 8));
        box.addView(desc);

        box.addView(PanelKit.sectionLabel(this, L.t("outVideo")));

        /* 画质（JPEG 压缩质量，服务端 quality 30~100） */
        String[] qLabels = new String[OUT_QUAL.length];
        for (int i = 0; i < OUT_QUAL.length; i++) qLabels[i] = OUT_QUAL[i] + "%";
        box.addView(comboRow(L.t("outQuality"), qLabels,
                indexOf(OUT_QUAL, ocfg.quality()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setQuality(OUT_QUAL[i]);
                        DiagLog.log("画质：" + OUT_QUAL[i]);
                    }
                }));

        /* 动态码率：OBS Output 页的 Dynamic Bitrate，按实际发送耗时升降 JPEG 质量 */
        box.addView(confirmSwitch(L.t("optDynRate"), ocfg.dynRate(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setDynRate(on);
                DiagLog.log("动态码率：" + (on ? "开" : "关"));
            }
        }, "动态码率"));

        final TextView dynNow = new TextView(this);
        dynNow.setTextColor(Color.parseColor("#9AA0A6"));
        dynNow.setTextSize(12);
        dynNow.setPadding(0, (int) (dp * 2), 0, (int) (dp * 8));
        box.addView(dynNow);
        dynNow.post(new Runnable() {
            @Override public void run() {
                if (dynNow.getParent() == null) return;   /* 面板已切走，停掉刷新 */
                int q = -1;
                CameraServerService svc = CameraServerService.inst();
                if (svc != null) q = svc.qualityNow(false);
                dynNow.setText(L.t("dynRateNow") + (q > 0 ? (q + "%") : "—") + "   " + L.t("dynRateHint"));
                dynNow.postDelayed(this, 1000);
            }
        });

        /* 编码方式：OBS 的 Encoder，这里 yuv420 走软转、jpeg 直接出 */
        String[] modeLabels = {L.t("outModeYuv"), L.t("outModeJpeg")};
        box.addView(comboRow(L.t("outMode"), modeLabels,
                indexOf(OUT_MODES, ocfg.mode()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setMode(OUT_MODES[i]);
                        DiagLog.log("编码方式：" + OUT_MODES[i]);
                    }
                }));

        /* 场景里有多路视频源时，客户端默认看什么：整场景合成，还是某一路单信号 */
        String[] mmLabels = {L.t("mmScene"), L.t("mmSingle")};
        box.addView(comboRow(L.t("mmMode"), mmLabels,
                "single".equals(ocfg.multiMode()) ? 1 : 0, new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setMultiMode(i == 1 ? "single" : "scene");
                        DiagLog.log("多视频源输出：" + (i == 1 ? "单信号" : "场景"));
                    }
                }));
        TextView mmTip = new TextView(this);
        mmTip.setText(L.t("mmHint"));
        mmTip.setTextColor(Color.parseColor("#9AA0A6"));
        mmTip.setTextSize(12);
        mmTip.setLineSpacing(3, 1);
        mmTip.setPadding(0, 0, 0, (int) (dp * 8));
        box.addView(mmTip);

        /* 歌曲信息直接烧进 /video：开着画面里就有歌名封面，关着就零成本直转 */
        android.widget.CheckBox npv = new android.widget.CheckBox(this);
        npv.setText(L.t("npVideo"));
        npv.setTextColor(Color.parseColor("#DDDDDD"));
        npv.setChecked(ocfg.npOnVideo());
        npv.setPadding(0, (int) (dp * 6), 0, (int) (dp * 6));
        npv.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                new Config(MainActivity.this).setNpOnVideo(on);
                DiagLog.log("视频画面里显示歌曲信息：" + (on ? "开" : "关"));
            }
        });
        box.addView(npv);
        TextView npTip = new TextView(this);
        npTip.setText(L.t("npVideoHint"));
        npTip.setTextColor(Color.parseColor("#9AA0A6"));
        npTip.setTextSize(12);
        npTip.setLineSpacing(3, 1);
        npTip.setPadding(0, 0, 0, (int) (dp * 8));
        box.addView(npTip);

        /* 服务端口：改完要重开 HTTP 才听新端口 */
        LinearLayout portRow = new LinearLayout(this);
        portRow.setOrientation(LinearLayout.HORIZONTAL);
        portRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        portRow.setPadding(0, (int) (dp * 7), 0, (int) (dp * 7));
        TextView portLab = new TextView(this);
        portLab.setText(L.t("outPort"));
        portLab.setTextColor(PanelKit.TEXT);
        portLab.setTextSize(13);
        portRow.addView(portLab, new LinearLayout.LayoutParams((int) (dp * 108),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        final android.widget.EditText portEd = new android.widget.EditText(this);
        portEd.setSingleLine(true);
        portEd.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        portEd.setText(String.valueOf(ocfg.port()));
        portEd.setTextSize(13);
        portEd.setTextColor(PanelKit.TEXT);
        portEd.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean has) {
                if (has) return;
                String t = portEd.getText().toString().trim();
                int pv;
                try { pv = Integer.parseInt(t); } catch (Exception e) { pv = -1; }
                Config c = new Config(MainActivity.this);
                if (pv > 0 && pv < 65536) {
                    c.setPort(pv);
                    DiagLog.log("服务端口：" + pv);
                } else {
                    portEd.setText(String.valueOf(c.port()));
                    Toast.makeText(MainActivity.this, L.t("outPortBad"), Toast.LENGTH_SHORT).show();
                }
            }
        });
        portRow.addView(portEd, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(portRow);

        box.addView(PanelKit.sectionLabel(this, L.t("outExtra")));

        box.addView(confirmSwitch(L.t("outDual"), ocfg.dual(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setDual(on);
                DiagLog.log("双摄同时输出：" + (on ? "开" : "关"));
            }
        }, "双摄同时输出"));

        box.addView(PanelKit.sectionLabel(this, L.t("outAudio")));

        box.addView(confirmSwitch(L.t("outMic"), ocfg.micOn(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setMicOn(on);
                DiagLog.log("麦克风音频：" + (on ? "开" : "关"));
            }
        }, "麦克风音频"));

        Button restart = new Button(this);
        restart.setText(L.t("outRestart"));
        PanelKit.obsButton(restart, dp);
        restart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                DiagLog.log("从设置页重启推流服务");
                stopCamService();
                startCamService();
                Toast.makeText(MainActivity.this, L.t("outRestarted"), Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = (int) (dp * 14);
        box.addView(restart, rlp);
    }

    /* ---- 视频（照 OBS 的 Video 页）：采集尺寸、帧率、方向 ---- */

    private static final String[] ROT_VALUES = {"auto", "0", "90", "180", "270"};

    private String rotLabel(String v) {
        if (v == null || v.length() == 0 || "auto".equals(v)) return L.t("vRotAuto");
        return v + "\u00b0";
    }

    private void fillVideoPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        final Config vcfg = new Config(this);

        TextView desc = new TextView(this);
        desc.setText(L.t("vHint"));
        desc.setTextColor(Color.parseColor("#9AA0A6"));
        desc.setTextSize(12);
        desc.setLineSpacing(3, 1);
        desc.setPadding(0, 0, 0, (int) (dp * 8));
        box.addView(desc);

        /* 基础分辨率：OBS 的 Base (Canvas) Resolution，这里就是采集 preset */
        box.addView(comboRow(L.t("outResolution"), OUT_PRESETS,
                indexOf(OUT_PRESETS, vcfg.preset()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setPreset(OUT_PRESETS[i]);
                        DiagLog.log("采集分辨率：" + OUT_PRESETS[i]);
                    }
                }));

        /* 场景画面尺寸：source=scene 合成时，画布按输入尺寸还是要按图层右下边缘自动收 */
        final String[] smVals = {"in", "edge"};
        String[] smLabels = {L.t("sizeIn"), L.t("sizeEdge")};
        box.addView(comboRow(L.t("sceneSize"), smLabels,
                indexOf(smVals, vcfg.sizeMode()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setSizeMode(smVals[i]);
                        DiagLog.log("场景画面尺寸：" + smVals[i]);
                    }
                }));

        /* 输出（编码）分辨率：OBS 的 Output (Scaled) Resolution，真在压缩前缩放 */
        String[] outItems = {L.t("outResSrc"), "1080p", "720p", "480p", "360p"};
        String[] outVals = {"src", "1080p", "720p", "480p", "360p"};
        box.addView(comboRow(L.t("outResOut"), outItems,
                indexOf(outVals, vcfg.outPreset()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setOutPreset(outVals[i]);
                        DiagLog.log("输出分辨率：" + outVals[i]);
                    }
                }));

        /* 缩放滤波器：OBS Video 页的 Downscale Filter，真作用于压缩前的缩放 */
        final String[] vfVals = {"disable", "bilinear", "bicubic", "lanczos", "area"};
        String[] vfLabels = {L.t("vfDisable"), L.t("vfBilinear"), L.t("vfBicubic"),
                L.t("vfLanczos"), L.t("vfArea")};
        box.addView(comboRow(L.t("vFilter"), vfLabels,
                indexOf(vfVals, vcfg.vFilter()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setVFilter(vfVals[i]);
                        DiagLog.log("缩放滤波器：" + vfVals[i]);
                    }
                }));

        String[] fpsLabels = new String[OUT_FPS.length];
        for (int i = 0; i < OUT_FPS.length; i++) fpsLabels[i] = OUT_FPS[i] + " fps";
        box.addView(comboRow(L.t("outFps"), fpsLabels,
                indexOf(OUT_FPS, vcfg.maxFps()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setMaxFps(OUT_FPS[i]);
                        DiagLog.log("帧率上限：" + OUT_FPS[i]);
                    }
                }));

        String[] rotLabels = new String[ROT_VALUES.length];
        for (int i = 0; i < ROT_VALUES.length; i++) rotLabels[i] = rotLabel(ROT_VALUES[i]);
        box.addView(comboRow(L.t("vRotation"), rotLabels,
                indexOf(ROT_VALUES, vcfg.rotation()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setRotation(ROT_VALUES[i]);
                        DiagLog.log("旋转：" + ROT_VALUES[i]);
                    }
                }));

        String[] rot2Labels = new String[ROT_VALUES.length];
        for (int i = 0; i < ROT_VALUES.length; i++) rot2Labels[i] = rotLabel(ROT_VALUES[i]);
        box.addView(comboRow(L.t("outDual") + " " + L.t("vRotation"), rot2Labels,
                indexOf(ROT_VALUES, vcfg.rotation2()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setRotation2(ROT_VALUES[i]);
                        DiagLog.log("第二路旋转：" + ROT_VALUES[i]);
                    }
                }));
    }

    /* ---- 声音（照 OBS 的 Audio 页）：麦克风、提示音、总线信息 ---- */

    private void fillAudioPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        final Config acfg = new Config(this);

        final String[] rateVals = {"48000", "44100", "32000", "24000", "16000"};
        String[] rateItems = new String[rateVals.length];
        for (int i = 0; i < rateVals.length; i++) rateItems[i] = rateVals[i] + " Hz";
        box.addView(comboRow(L.t("aRate"), rateItems,
                indexOf(rateVals, String.valueOf(acfg.audioRate())), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setAudioRate(Integer.parseInt(rateVals[i]));
                        DiagLog.log("音频采样率：" + rateVals[i]);
                        fillSettingsCat(4);
                    }
                }));

        String[] chItems = {L.t("aChStereo"), L.t("aChMono")};
        final int[] chVals = {2, 1};
        box.addView(comboRow(L.t("aCh"), chItems,
                indexOf(chVals, acfg.audioCh()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setAudioCh(chVals[i]);
                        DiagLog.log("音频声道：" + chVals[i]);
                        fillSettingsCat(4);
                    }
                }));

        TextView rateInfo = new TextView(this);
        int kbps = acfg.audioRate() * acfg.audioCh() * 16 / 1000;
        rateInfo.setText(kbps + " kbps = " + acfg.audioRate() + " Hz \u00d7 "
                + acfg.audioCh() + " ch \u00d7 16 bit");
        rateInfo.setTextColor(Color.parseColor("#9AA0A6"));
        rateInfo.setTextSize(12);
        rateInfo.setPadding(0, (int) (dp * 2), 0, (int) (dp * 8));
        box.addView(rateInfo);

        box.addView(PanelKit.sectionLabel(this, L.t("aGlobalDevs")));

        /* 麦克风（OBS 的 Mic/Aux）：已禁用 / 默认 / 具体输入设备 */
        final java.util.List<android.media.AudioDeviceInfo> ins = AudioDevs.inputs(this);
        String[] micLabels = new String[ins.size() + 2];
        final String[] micVals = new String[ins.size() + 2];
        micLabels[0] = L.t("aDevOff");
        micVals[0] = AudioDevs.OFF;
        micLabels[1] = L.t("aDevDefault");
        micVals[1] = AudioDevs.DEFAULT;
        for (int i = 0; i < ins.size(); i++) {
            micLabels[i + 2] = AudioDevs.label(ins.get(i));
            micVals[i + 2] = AudioDevs.token(ins.get(i));
        }
        String micCur = acfg.micOn()
                ? (acfg.micDev().length() == 0 ? AudioDevs.DEFAULT : acfg.micDev())
                : AudioDevs.OFF;
        box.addView(comboRow(L.t("aMicDev"), micLabels, devIndex(micVals, micCur),
                new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        Config c = new Config(MainActivity.this);
                        if (i == 0) {
                            c.setMicOn(false);
                            Mic.stopAll();
                            DiagLog.log("麦克风：已禁用");
                        } else {
                            c.setMicOn(true);
                            c.setMicDev(micVals[i]);
                            Mic.stopAll();
                            Mic.get().start(MainActivity.this);
                            DiagLog.log("麦克风：选 " + micVals[i]);
                        }
                        fillSettingsCat(4);
                    }
                }));

        /* 播放器音频（OBS 的 Desktop Audio）：本 APP 内播放的声音 */
        final String[] audVals = {AudioDevs.OFF, AudioDevs.DEFAULT};
        String[] audLabels = {L.t("aDevOff"), L.t("aDevDefault")};
        box.addView(comboRow(L.t("aAudioDev"), audLabels, acfg.audioOn() ? 1 : 0,
                new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setAudioOn(i == 1);
                        DiagLog.log("播放器音频：" + (i == 1 ? "开" : "关"));
                    }
                }));

        /* 监听设备（OBS 的 Monitoring Device）：监听走哪个输出。
           这里把手机当前挂着的输出设备全列出来——内置扬声器/听筒、AUX 耳机、USB-C 声卡、
           蓝牙耳机都算。前面加个类别标签只是方便认，不按类别过滤，插着几个就列几个。 */
        java.util.List<android.media.AudioDeviceInfo> outs = AudioDevs.outputs(this);
        String[] monLabels = new String[outs.size() + 2];
        final String[] monVals = new String[outs.size() + 2];
        int monN = outs.size();
        monLabels[0] = L.t("aDevOff");
        monVals[0] = AudioDevs.OFF;
        monLabels[1] = L.t("aDevDefault");
        monVals[1] = AudioDevs.DEFAULT;
        for (int mi = 0; mi < outs.size(); mi++) {
            android.media.AudioDeviceInfo d = outs.get(mi);
            String tag = AudioDevs.shortTag(d.getType());
            monLabels[mi + 2] = (tag.length() > 0 ? tag + " · " : "") + AudioDevs.label(d);
            monVals[mi + 2] = AudioDevs.token(d);
        }
        String monCur = acfg.monDev().length() == 0 ? AudioDevs.OFF : acfg.monDev();
        box.addView(comboRow(L.t("aMonDev"), monLabels, devIndex(monVals, monCur),
                new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setMonDev(monVals[i]);
                        /* 统一交给总线判断：选「已禁用」只停混音，各轨监听开关原样保留；
                           选具体设备就按现有开关重建 AudioTrack。以前这里在「已禁用」时
                           把每路监听硬清成 false，切回设备就全灭、再点播放还多出一路 */
                        AudioBus.get().reloadMonitor();
                        DiagLog.log("监听设备：" + monVals[i]);
                        Toast.makeText(MainActivity.this,
                                i == 0 ? L.t("monDevOffKept")
                                       : L.t("monDevSwitched") + " " + monLabels[i],
                                Toast.LENGTH_SHORT).show();
                        fillSettingsCat(4);
                    }
                }));

        if (monN == 0) {
            TextView monNone = new TextView(this);
            monNone.setText(L.t("monDevNone"));
            monNone.setTextColor(Color.parseColor("#9AA0A6"));
            monNone.setTextSize(12);
            monNone.setLineSpacing(3, 1);
            monNone.setPadding(0, 0, 0, (int) (dp * 4));
            box.addView(monNone);
        }

        /* 音频设备是即插即用的：插上耳机、连上蓝牙后重进一次这一页就能看到新项，
           所以那行提示直接写清楚，不用用户去猜为什么列表是空的 */

        TextView monHint = new TextView(this);
        monHint.setText(L.t("aMonHint"));
        monHint.setTextColor(Color.parseColor("#9AA0A6"));
        monHint.setTextSize(12);
        monHint.setLineSpacing(3, 1);
        monHint.setPadding(0, (int) (dp * 2), 0, (int) (dp * 8));
        box.addView(monHint);

        box.addView(confirmSwitch(L.t("aGuideMute"), acfg.guideMuted(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setGuideMuted(on);
                DiagLog.log("语音提示静音：" + (on ? "开" : "关"));
            }
        }, "语音提示静音"));

        TextView hint = new TextView(this);
        hint.setText(L.t("aReconnectHint"));
        hint.setTextColor(Color.parseColor("#9AA0A6"));
        hint.setTextSize(12);
        hint.setLineSpacing(3, 1);
        hint.setPadding(0, 0, 0, (int) (dp * 8));
        box.addView(hint);

        TextView info = new TextView(this);
        info.setText(L.t("aBusInfo") + "  /  \u6e90\u7aef 48 kHz \u00b7 \u7acb\u4f53\u58f0");
        info.setTextColor(Color.parseColor("#9AA0A6"));
        info.setTextSize(12);
        info.setPadding(0, (int) (dp * 10), 0, 0);
        box.addView(info);
    }

    /* ---- 老板键：连按音量下键停播 + 退后台 ---- */

    private static final int[] BOSS_PRESS = {2, 3, 4, 5};
    private int bossHits;
    private long bossLastAt;

    private void fillBossPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        final Config bcfg = new Config(this);

        TextView desc = new TextView(this);
        desc.setText(L.t("bossHint"));
        desc.setTextColor(Color.parseColor("#9AA0A6"));
        desc.setTextSize(12);
        desc.setLineSpacing(3, 1);
        desc.setPadding(0, 0, 0, (int) (dp * 8));
        box.addView(desc);

        box.addView(confirmSwitch(L.t("optBossOn"), bcfg.bossOn(), new ConfirmSet() {
            @Override public void set(boolean on) {
                new Config(MainActivity.this).setBossOn(on);
                DiagLog.log("老板键：" + (on ? "开" : "关"));
                /* 开的时候没授权无障碍：Toast 提示 + 直接带去授权页 */
                if (on && !BossService.connected()) {
                    Toast.makeText(MainActivity.this, L.t("bossGrantToast"),
                            Toast.LENGTH_LONG).show();
                    try {
                        startActivity(new Intent(
                                android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "老板键"));

        /* 全局热键（OBS 的 Hotkeys 那套，靠无障碍过滤按键） */
        String[] hkItems = new String[BossKey.CODES.length];
        for (int i = 0; i < hkItems.length; i++) hkItems[i] = BossKey.label(BossKey.CODES[i]);
        box.addView(comboRow(L.t("bossHotkey"), hkItems,
                indexOf(BossKey.CODES, bcfg.bossHotkey()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setBossHotkey(BossKey.CODES[i]);
                        DiagLog.log("老板键热键：" + BossKey.CODES[i]);
                    }
                }));

        /* 两条状态：授权有没有、键盘在不在 */
        TextView acc = new TextView(this);
        acc.setText(BossService.connected() ? L.t("bossAccOk") : L.t("bossAccNo"));
        acc.setTextColor(BossService.connected() ? Color.parseColor("#7BC67E") : Color.parseColor("#E0A030"));
        acc.setTextSize(12);
        acc.setPadding(0, (int) (dp * 6), 0, (int) (dp * 2));
        box.addView(acc);

        TextView kb = new TextView(this);
        boolean hasKb;
        try {
            android.hardware.input.InputManager im =
                    (android.hardware.input.InputManager) getSystemService(INPUT_SERVICE);
            hasKb = false;
            if (im != null) {
                for (int id : im.getInputDeviceIds()) {
                    android.view.InputDevice d = im.getInputDevice(id);
                    if (d == null) continue;
                    if ((d.getSources() & android.view.InputDevice.SOURCE_KEYBOARD) == 0) continue;
                    if (d.getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_NONE) continue;
                    if (Build.VERSION.SDK_INT >= 29) {
                        if (d.isExternal()) { hasKb = true; break; }
                    } else if (id > 0) { hasKb = true; break; }
                }
            }
        } catch (Throwable t) {
            hasKb = false;
        }
        kb.setText(hasKb ? L.t("bossKbOk") : L.t("bossKbNo"));
        kb.setTextColor(hasKb ? Color.parseColor("#7BC67E") : Color.parseColor("#9AA0A6"));
        kb.setTextSize(12);
        kb.setPadding(0, 0, 0, (int) (dp * 8));
        box.addView(kb);

        TextView front = new TextView(this);
        front.setText(L.t("bossFrontHint"));
        front.setTextColor(Color.parseColor("#9AA0A6"));
        front.setTextSize(12);
        front.setLineSpacing(3, 1);
        front.setPadding(0, 0, 0, (int) (dp * 6));
        box.addView(front);

        String[] pressLabels = new String[BOSS_PRESS.length];
        for (int i = 0; i < BOSS_PRESS.length; i++) pressLabels[i] = BOSS_PRESS[i] + " \u6b21";
        box.addView(comboRow(L.t("bossPress"), pressLabels,
                indexOf(BOSS_PRESS, bcfg.bossPress()), new Combo.OnPick() {
                    @Override public void onPick(int i) {
                        new Config(MainActivity.this).setBossPress(BOSS_PRESS[i]);
                        DiagLog.log("老板键连按次数：" + BOSS_PRESS[i]);
                    }
                }));
    }

    /** 老板键：停播并退后台，不弹任何提示（避免暴露） */
    private void bossKeyNow() {
        bossHits = 0;
        DiagLog.log("老板键触发：停止推流并退到后台");
        try { stopCamService(); } catch (Throwable ignored) { }
        try { moveTaskToBack(true); } catch (Throwable ignored) { }
    }

    /** 老板键开启时拦截音量下键，连按够次数就执行 */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        try {
            Config c = new Config(this);
            if (c.bossOn() && e.getKeyCode() == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - bossLastAt > 1500L) bossHits = 0;
                    bossLastAt = now;
                    bossHits++;
                    if (bossHits >= c.bossPress()) {
                        bossKeyNow();
                        return true;
                    }
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        /* 外接键盘：记着 Ctrl 的状态，列表行点一下就是勾选/取消，不是播放（跟文件管理器一个手感） */
        if (e.getKeyCode() == android.view.KeyEvent.KEYCODE_CTRL_LEFT
                || e.getKeyCode() == android.view.KeyEvent.KEYCODE_CTRL_RIGHT) {
            ctrlDown = e.getAction() == android.view.KeyEvent.ACTION_DOWN;
            return super.dispatchKeyEvent(e);
        }
        return super.dispatchKeyEvent(e);
    }

    /** 账户（Accounts）：原来主界面的「用户与账号」搬进来，行为不动 */
    private void fillAccountsPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        final int pad = (int) (dp * 16);
        box.addView(PanelKit.sectionLabel(this, L.t("accounts")));

        TextView desc = new TextView(this);
        desc.setText(L.t("accDesc"));
        desc.setTextColor(Color.parseColor("#9AA0A6"));
        desc.setTextSize(12);
        desc.setLineSpacing(4, 1);
        desc.setPadding(0, (int) (dp * 6), 0, (int) (dp * 8));
        box.addView(desc);

        int total = 0, admin = 0;
        try {
            org.json.JSONArray arr = usersApi().list();
            total = arr == null ? 0 : arr.length();
            for (int i = 0; i < total; i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null && "admin".equals(o.optString("r"))) admin++;
            }
        } catch (Throwable t) {
            DiagLog.log("账户页：读账号失败 " + t);
        }
        TextView st = new TextView(this);
        try {
            st.setText(String.format(L.t("accState"), total, admin));
        } catch (Throwable t) {
            st.setText(total + " / " + admin);
        }
        st.setTextColor(Color.parseColor("#9AA0A6"));
        st.setTextSize(12);
        st.setPadding(0, 0, 0, pad);
        box.addView(st);

        Button usersBtn = new Button(this);
        usersBtn.setText(L.t("usersBtn"));
        PanelKit.obsButton(usersBtn, dp);
        usersBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openUsers(); }
        });
        box.addView(usersBtn);
    }

    /** 终端（Termux）：原来摆主界面那四个按钮挪到这里，行为一律不动 */
    private void fillTerminalPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        final int pad = (int) (dp * 16);
        box.addView(PanelKit.sectionLabel(this, L.t("terminal")));

        TextView desc = new TextView(this);
        desc.setText(L.t("termDesc"));
        desc.setTextColor(Color.parseColor("#9AA0A6"));
        desc.setTextSize(12);
        desc.setLineSpacing(4, 1);
        desc.setPadding(0, (int) (dp * 6), 0, (int) (dp * 8));
        box.addView(desc);

        /* 状态一行：只看本地条件（装没装、RUN_COMMAND 有没有），不发包探活 */
        TextView st = new TextView(this);
        st.setText(L.t("termState") + " " + termuxStateText());
        st.setTextColor(Color.parseColor("#9AA0A6"));
        st.setTextSize(12);
        st.setPadding(0, 0, 0, pad);
        box.addView(st);

        Button termuxBtn = new Button(this);
        termuxBtn.setText(L.t("termuxConsole"));
        PanelKit.obsButton(termuxBtn, dp);
        termuxBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openTermuxConsole(); }
        });
        box.addView(termuxBtn);

        Button termuxUpBtn = new Button(this);
        termuxUpBtn.setText(L.t("termuxUpdate"));
        PanelKit.obsButton(termuxUpBtn, dp);
        termuxUpBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doTermuxUpdate(); }
        });
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = (int) (dp * 8);
        box.addView(termuxUpBtn, ulp);

        Button adbInjectBtn = new Button(this);
        adbInjectBtn.setText(L.t("adbInject"));
        PanelKit.obsButton(adbInjectBtn, dp);
        adbInjectBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doAdbInject(); }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = (int) (dp * 8);
        box.addView(adbInjectBtn, alp);

        Button termuxSetupBtn = new Button(this);
        termuxSetupBtn.setText(L.t("termuxSetup"));
        PanelKit.obsButton(termuxSetupBtn, dp);
        /* 长按：指导被关掉以后，从这里重新打开 */
        termuxSetupBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { askRestoreGuide(); return true; }
        });
        termuxSetupBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { warnTermuxSetup(); }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = (int) (dp * 8);
        box.addView(termuxSetupBtn, slp);

        TextView hint = new TextView(this);
        hint.setText(L.t("termHint"));
        hint.setTextColor(Color.parseColor("#6B7280"));
        hint.setTextSize(11);
        hint.setLineSpacing(4, 1);
        hint.setPadding(0, pad, 0, 0);
        box.addView(hint);
    }

    /** 终端状态文案：装没装、权限有没有 */
    private String termuxStateText() {
        try {
            int d = TermuxSetup.diagnose(MainActivity.this);
            if (d == TermuxSetup.DIAG_NOT_INSTALLED) return L.t("termNoApp");
            if (d == TermuxSetup.DIAG_NO_PERM) return L.t("termNoPerm");
            if (d == TermuxSetup.DIAG_NO_SERVICE) return L.t("termNoSvc");
            if (d == TermuxSetup.DIAG_NO_REPLY) return L.t("termNoReply");
            return L.t("termOk");
        } catch (Throwable t) {
            return "-";
        }
    }

    private void fillStoragePane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (dp * 16);
        box.addView(PanelKit.sectionLabel(this, L.t("storage")));

        TextView desc = new TextView(this);
        desc.setText(L.t("cleanupApkDesc"));
        desc.setTextColor(Color.parseColor("#6B7280"));
        desc.setTextSize(12);
        desc.setLineSpacing(4, 1);
        desc.setPadding(0, (int) (dp * 8), 0, pad);
        box.addView(desc);

        Button cleanApkBtn = new Button(this);
        cleanApkBtn.setText(L.t("cleanupApk"));
        PanelKit.obsButton(cleanApkBtn, dp);
        cleanApkBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doCleanupApks(); }
        });
        box.addView(cleanApkBtn);
    }

    /** 关于：版本、包名、隐私政策 */
    private void fillAboutPane(LinearLayout box) {
        final float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (dp * 16);
        box.addView(PanelKit.sectionLabel(this, L.t("about")));

        String verName = "-";
        int verCode = 0;
        try {
            android.content.pm.PackageInfo pi =
                    getPackageManager().getPackageInfo(getPackageName(), 0);
            verName = pi.versionName == null ? "-" : pi.versionName;
            verCode = Build.VERSION.SDK_INT >= 28
                    ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Throwable ignored) { }

        TextView v = new TextView(this);
        v.setText(String.format(L.t("aboutVer"), Ver.display(verName), verCode));
        v.setTextColor(PanelKit.TEXT);
        v.setTextSize(14);
        v.setPadding(0, (int) (dp * 8), 0, (int) (dp * 4));
        box.addView(v);

        TextView pkg = new TextView(this);
        pkg.setText(String.format(L.t("aboutPkg"), getPackageName()));
        pkg.setTextColor(Color.parseColor("#6B7280"));
        pkg.setTextSize(12);
        pkg.setPadding(0, 0, 0, pad);
        box.addView(pkg);

        Button priv = new Button(this);
        priv.setText(L.t("privacyPolicy"));
        PanelKit.obsButton(priv, dp);
        priv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Privacy.openUrl(MainActivity.this); }
        });
        box.addView(priv);

        /* 离线源码包：安装包里带着整个版本库，导出来就能 git clone，不联网 */
        box.addView(PanelKit.sectionLabel(this, L.t("srcExport")));

        boolean hasSrc = SourceExport.has(this);
        String desc;
        if (hasSrc) {
            long bytes = SourceExport.bundleBytes(this);
            desc = String.format(L.t("srcExportDesc"),
                    SourceExport.infoField(this, "commits"),
                    SourceExport.infoField(this, "tags"),
                    SourceExport.infoField(this, "head"),
                    bytes / 1048576.0);
        } else {
            desc = L.t("srcExportNone");
        }
        TextView srcTip = new TextView(this);
        srcTip.setText(desc);
        srcTip.setTextColor(Color.parseColor("#6B7280"));
        srcTip.setTextSize(12);
        srcTip.setPadding(0, (int) (dp * 4), 0, (int) (dp * 8));
        box.addView(srcTip);

        Button srcBtn = new Button(this);
        srcBtn.setText(L.t("srcExportBtn"));
        PanelKit.obsButton(srcBtn, dp);
        srcBtn.setEnabled(hasSrc);
        srcBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    SourceExport.start(MainActivity.this, REQ_SRC_EXPORT);
                } catch (Throwable t) {
                    DiagLog.log("打开源码导出对话框失败：" + t);
                    Toast.makeText(MainActivity.this, L.t("srcExportFail") + t,
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        box.addView(srcBtn);

        TextView srcHow = new TextView(this);
        srcHow.setText(L.t("srcExportHow"));
        srcHow.setTextColor(Color.parseColor("#6B7280"));
        srcHow.setTextSize(11);
        srcHow.setPadding(0, (int) (dp * 6), 0, pad);
        box.addView(srcHow);
    }

    /** 把 assets 里的 bundle 等写成用户选的位置（SAF），完事报体积 */
    private void doSrcExport(android.net.Uri uri) {
        try {
            final long n = SourceExport.write(this, uri);
            DiagLog.log("离线源码包已导出到 " + uri + "（" + n + " 字节）");
            Toast.makeText(this, String.format(L.t("srcExportOk"), n / 1048576.0),
                    Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            DiagLog.log("导出离线源码包失败：" + t);
            Toast.makeText(this, L.t("srcExportFail") + t, Toast.LENGTH_LONG).show();
        }
    }

    /** 选样式表：OBS 的 .qss 和主题 .obt 都是纯文本，类型索性全开 */
    private void pickQss() {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_QSS);
        } catch (Exception e) {
            Toast.makeText(this, L.t("pickUiFail") + e, Toast.LENGTH_LONG).show();
        }
    }

    private void doQssPick(android.net.Uri uri) {
        if (uri == null) return;
        try {
            int n = ObsQss.load(this, uri);
            if (n <= 0) {
                Toast.makeText(this, L.t("qssNoColor"), Toast.LENGTH_LONG).show();
                return;
            }
            Toast.makeText(this, String.format(L.t("qssLoadedFmt"), n),
                    Toast.LENGTH_SHORT).show();
            recreate();          /* 颜色是全局调色板，重建一遍所有控件才一起换 */
        } catch (Throwable t) {
            DiagLog.log("QSS 加载失败：" + t);
            Toast.makeText(this, L.t("qssFail") + t, Toast.LENGTH_LONG).show();
        }
    }

    private void showTrackMenu(View anchor, final int src) {
        final AudioBus bus = AudioBus.get();
        java.util.List<MixerPopup.Item> items = new java.util.ArrayList<MixerPopup.Item>();
        items.add(new MixerPopup.Item(1, bus.isHidden(src) ? L.t("showTrack") : L.t("hideTrack")));
        items.add(new MixerPopup.Item(2, bus.isLocked(src) ? L.t("unlockVol") : L.t("lockVol")));
        MixerPopup.show(this, anchor, lpX, lpY, items, new MixerPopup.OnPick() {
            @Override public void onPick(int id) {
                if (id == 1) {
                    bus.setHidden(src, !bus.isHidden(src));
                    rebuildAudio();
                } else if (id == 2) {
                    bus.setLocked(src, !bus.isLocked(src));
                    rebuildAudio();
                }
            }
        }, null);
    }

    /** 所有轨道下面的「选项」：就一项开关——把隐藏的轨道临时摆出来看，不动它们隐藏的状态 */
    private void showMixerOptions(final View anchor) {
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        java.util.List<MixerPopup.Item> items = new java.util.ArrayList<MixerPopup.Item>();
        items.add(new MixerPopup.Item(100, L.t("showHidden"), true, false, showHiddenTracks));
        MixerPopup.show(this, anchor, loc[0], loc[1] + anchor.getHeight(), items,
                new MixerPopup.OnPick() {
                    @Override public void onPick(int id) {
                        if (id == 100) {
                            showHiddenTracks = !showHiddenTracks;
                            rebuildAudio();
                        }
                    }
                }, null);
    }

    private View mixerRow() {
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) (dp * 6), 0, 0);

        final MixIcon ic = new MixIcon(this, MixIcon.MIXER);
        ic.setOn(true);                       /* 它是入口不是开关，常亮 */
        row.addView(ic);

        TextView tv = new TextView(this);
        tv.setText(L.t("advMixer"));
        tv.setTextColor(Color.parseColor("#E5E7EB"));
        tv.setTextSize(13);
        tv.setPadding((int) (dp * 8), 0, 0, 0);
        /* 让出剩余宽度，把切换按钮推到最右边 */
        tv.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tv);

        /* 混音器选项：子菜单里管被隐藏的轨道怎么恢复 */
        final MixIcon optIc = new MixIcon(this, MixIcon.OPTS);
        optIc.setOn(true);
        optIc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMixerOptions(v); }
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        olp.rightMargin = (int) (dp * 8);
        row.addView(optIc, olp);

        /* 电平表横/竖切换（图标按钮） */
        final MixIcon meterIc = new MixIcon(this, MixIcon.METER);
        meterIc.setOn(true);
        meterIc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean nv = !AudioBus.get().meterVertical();
                AudioBus.get().setMeterVertical(nv);
                /* 竖表并排、横表上下叠，两种摆法不一样，整块重建最省事也最不容易错 */
                rebuildAudio();
            }
        });
        row.addView(meterIc);

        View.OnClickListener open = new View.OnClickListener() {
            @Override public void onClick(View v) {
                AudioAdvancedPanel.show(MainActivity.this, new Runnable() {
                    @Override public void run() { refreshAudioIcons(); }
                });
            }
        };
        ic.setOnClickListener(open);
        tv.setOnClickListener(open);
        row.setOnClickListener(open);
        return row;
    }

    /** 混音器里改完开关后，把主界面图标同步回来 */
    private void refreshAudioIcons() {
        AudioBus bus = AudioBus.get();
        for (Integer sk : outIcs.keySet()) {
            MixIcon o = outIcs.get(sk);
            if (o != null) o.setOn(bus.isOutput(sk));
        }
        for (Integer sk : monIcs.keySet()) {
            MixIcon o = monIcs.get(sk);
            if (o != null) o.setOn(bus.isMonitor(sk));
        }
        for (Integer sk : faders.keySet()) {
            Fader f = faders.get(sk);
            if (f != null) {
                f.syncDb(bus.gainDb(sk));
                f.setEnabled(!bus.isLocked(sk));
            }
        }
        for (Integer sk : gainLabs.keySet()) {
            TextView g = gainLabs.get(sk);
            if (g != null) g.setText(gainLabel(sk));
        }
        for (Integer sk : meters.keySet()) {
            LevelMeter m = meters.get(sk);
            if (m != null) m.setVertical(bus.meterVertical());
        }
    }

    /* 刷新节奏照 OBS：它是一只 16 ms 的 PreciseTimer 驱动所有表（约 60 fps），
       50 ms 那种 20 fps 看着就是一跳一跳的 */
    private int audioTickN;

    private final Runnable audioTick = new Runnable() {
        @Override public void run() {
            for (Integer sk : meters.keySet()) {
                LevelMeter m = meters.get(sk);
                if (m != null) m.refresh();
            }
            /* 数字没必要 60 fps 刷，约每 64 ms 一次，省掉 setText 的布局开销 */
            if ((++audioTickN & 3) == 0) {
                AudioBus b = AudioBus.get();
                for (Integer sk : dbLabs.keySet()) {
                    TextView d = dbLabs.get(sk);
                    if (d != null) d.setText(dbLabel(meters.get(sk)));
                }
                for (Integer sk : faders.keySet()) {
                    Fader f = faders.get(sk);
                    if (f != null) f.syncDb(b.gainDb(sk));
                }
            }
            if (audioTickOn) audioTicker.postDelayed(this, 16);
        }
    };

    private String gainLabel(int src) {
        AudioBus bus = AudioBus.get();
        String lock = bus.isLocked(src) ? L.t("lockTag") : "";
        float g = bus.gainDb(src);
        if (g <= AudioBus.GAIN_MIN_DB + 0.01f) return lock + "-\u221e dB";
        String s = String.format(java.util.Locale.US, "%.1f dB", g);
        return lock + (g > 0.01f ? "+" + s : s);
    }

    private String dbLabel(LevelMeter m) {
        if (m == null) return "";
        float peak = m.peakDb();
        float mag = m.magDb();
        if (m.lastClip()) return "PK CLIP";
        String pk = peak <= AudioBus.MIN_DB + 0.01f ? "-∞" : String.format(java.util.Locale.US, "%.1f", peak);
        String vu = mag <= AudioBus.MIN_DB + 0.01f ? "-∞" : String.format(java.util.Locale.US, "%.1f", mag);
        return "PK " + pk + "\nVU " + vu;
    }


    @Override
    protected void onPause() {
        super.onPause();
        if (uiRef != null && uiRef.get() == this) uiRef = null;
        tickOn = false;
        ticker.removeCallbacksAndMessages(null);
        audioTickOn = false;
        audioTicker.removeCallbacksAndMessages(null);
        /* 跟 OBS 退出时一样，把每轨的监听/输出/推子/同步整份落一次盘：
           进程随后被系统收掉也不丢最后那几次点击 */
        try { AudioBus.get().saveAll(); } catch (Throwable ignored) { }
    }

    /** ADB 注入：先试着直连（配对过就能连），连不上再要配对码 */
    private void doAdbInject() {
        if (!termuxInstalled()) { termuxNeedInstall(); return; }
        /* 改之前先在通知面板里说清楚：要改哪一行、为什么非改不可 */
        Notify.info(this, L.t("ntBeforeTitle"), L.t("ntBeforeBody"));
        Toast.makeText(this, L.t("termuxWorking"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder log = new StringBuilder();
                String out = null;
                try {
                    if (AdbInject.connect(MainActivity.this, log)) {
                        out = AdbInject.injectTermuxConfig(MainActivity.this, log);
                    }
                } catch (Throwable t) {
                    DiagLog.log("ADB 注入异常：" + t);
                    log.append(String.valueOf(t)).append("\n");
                }
                final String fo = out;
                final String fl = log.toString();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fo != null) {
                            Toast.makeText(MainActivity.this,
                                    L.t("adbInjectDone") + "\n" + fo, Toast.LENGTH_LONG).show();
                            /* 改完立刻告诉用户下一步要下什么、这工具是干什么的，
                               并用通知里的确认/取消把「那边到底装好没有」交回给用户判断 */
                            Notify.info(MainActivity.this, L.t("ntAfterTitle"), L.t("ntAfterBody"));
                            Notify.ask(MainActivity.this, L.t("ntAskTitle"), L.t("ntAskBody"),
                                    L.t("ntAskOk"), L.t("ntAskNo"), "termux-change-repo");
                        } else {
                            askPairCode(fl);
                        }
                    }
                });
            }
        }, "adb-inject").start();
    }

    /** 要配对码：让用户去无线调试页开配对窗口，把 6 位码填进来 */
    private void askPairCode(final String why) {
        final EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        et.setHint(L.t("adbPairHint"));
        new ObsDialog(this)
                .setTitle(L.t("adbPairTitle"))
                .setMessage(L.t("adbPairBody") + (why.isEmpty() ? "" : "\n\n" + why))
                .setView(et)
                .setPositiveButton(L.t("adbPairOk"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        String code = et.getText().toString().trim();
                        if (code.length() < 6) {
                            Toast.makeText(MainActivity.this, L.t("adbPairBadCode"), Toast.LENGTH_LONG).show();
                            return;
                        }
                        runPairAndInject(code);
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void runPairAndInject(final String code) {
        Toast.makeText(this, L.t("termuxWorking"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder log = new StringBuilder();
                boolean ok = false;
                String out = null;
                try {
                    if (AdbInject.pair(MainActivity.this, code, log)) {
                        ok = AdbInject.connect(MainActivity.this, log);
                        if (ok) out = AdbInject.injectTermuxConfig(MainActivity.this, log);
                    }
                } catch (Throwable t) {
                    DiagLog.log("ADB 配对/注入异常：" + t);
                    log.append(String.valueOf(t));
                }
                final boolean fok = ok && out != null;
                final String fo = out;
                final String fl = log.toString();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fok) {
                            Toast.makeText(MainActivity.this,
                                    L.t("adbInjectDone") + "\n" + fo, Toast.LENGTH_LONG).show();
                            Notify.info(MainActivity.this, L.t("ntAfterTitle"), L.t("ntAfterBody"));
                            Notify.ask(MainActivity.this, L.t("ntAskTitle"), L.t("ntAskBody"),
                                    L.t("ntAskOk"), L.t("ntAskNo"), "termux-change-repo");
                        } else {
                            Toast.makeText(MainActivity.this,
                                    L.t("adbInjectFail") + "\n" + fl, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }, "adb-pair").start();
    }

    private boolean termuxInstalled() {
        try {
            getPackageManager().getPackageInfo("com.termux", 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 四个 Termux 按钮统一的前置：装了没 → 有没有 RUN_COMMAND 权限 → 没有就当场申请。
     *
     * 以前只有「打开控制台」走这条，另外三个（更新 camctl / ADB 注入 / 初始化环境）只判断了
     * 「Termux 装没装」，于是权限没给的时候一发包就被 Termux 拒，界面却按「通道坏了」去引导
     * 用户敲 adb、开 allow-external-apps —— 这既是引导出错，也是那几个按钮全都不好用的原因。
     */
    private void withTermux(final Runnable then) {
        if (!termuxInstalled()) { termuxNeedInstall(); return; }
        final String perm = "com.termux.permission.RUN_COMMAND";
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(perm)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            termuxPending = then;
            DiagLog.log("Termux 按钮：没有 RUN_COMMAND 权限，先申请（" + TermuxSetup.permState(this) + "）");
            try {
                requestPermissions(new String[]{perm}, REQ_TERMUX_CHAIN);
            } catch (Throwable t) {
                termuxPending = null;
                DiagLog.log("Termux 权限申请失败：" + t);
                Toast.makeText(this, L.t("termuxNoPerm"), Toast.LENGTH_LONG).show();
            }
            return;
        }
        then.run();
    }

    /** 圆圈式等待框：耗时 IO 期间占住界面，别让主线程干这些活 */
    private android.app.ProgressDialog busyDlg;

    private void showBusy(final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                hideBusyNow();
                /* 等待框出来之前先把屏上的 Toast 撤掉，别让提示压在进度框上面 */
                Toaster.killNow();
                try {
                    android.app.ProgressDialog d = new android.app.ProgressDialog(MainActivity.this);
                    d.setMessage(msg);
                    d.setIndeterminate(true);
                    d.setProgressStyle(android.app.ProgressDialog.STYLE_SPINNER);
                    d.setCancelable(false);
                    d.setCanceledOnTouchOutside(false);
                    d.show();
                    busyDlg = d;
                } catch (Throwable t) {
                    DiagLog.log("等待框打不开：" + t);
                }
            }
        });
    }

    private void setBusy(final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (busyDlg == null) return;
                try { busyDlg.setMessage(msg); } catch (Throwable ignored) {}
            }
        });
    }

    /** 收起等待框；子线程也可以直接调（内部转主线程） */
    private void hideBusy() {
        runOnUiThread(new Runnable() {
            @Override public void run() { hideBusyNow(); }
        });
    }

    private void hideBusyNow() {
        if (busyDlg != null) {
            try { if (busyDlg.isShowing()) busyDlg.dismiss(); } catch (Throwable ignored) {}
            busyDlg = null;
        }
    }

    @Override
    protected void onDestroy() {
        hideBusyNow();     /* 否则 Activity 走了、拖盘还在，会 window leaked */
        Toaster.killNow(); /* 页面走了，别把提示留在别的界面顶上 */
        super.onDestroy();
    }

    /** 设置页「清理装过留下的安装包」：子线程删，前台圆圈进度 */
    private void doSweepPkgs() {
        Toaster.kill();          /* 点了清理，先撤掉屏上还挂着的旧提示 */
        showBusy(L.t("cleanDeleting"));
        new Thread(new Runnable() {
            @Override public void run() {
                final long[] r;
                try {
                    r = PkgClean.sweep(MainActivity.this);
                } catch (Throwable t) {
                    hideBusy();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toaster.show(MainActivity.this,
                                    String.format(L.t("cleanFailed"), String.valueOf(t)), true);
                        }
                    });
                    return;
                }
                hideBusy();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        String mb = String.format(java.util.Locale.US, "%.1f", r[1] / 1048576.0);
                        Toaster.show(MainActivity.this,
                                L.t("cleanDone") + " " + r[0] + " 个 / " + mb + " MB", true);
                    }
                });
            }
        }, "pkg-clean").start();
    }

    /** 清理已安装过的 APK 残留：先扫、列清单确认、再删。扫描和删除都在子线程 */
    private void doCleanupApks() {
        Toaster.kill();
        showBusy(L.t("cleanScanning"));
        new Thread(new Runnable() {
            @Override public void run() {
                final java.util.List<ApkCleanup.Item> items;
                try {
                    items = ApkCleanup.scan(MainActivity.this);
                } catch (Throwable t) {
                    hideBusy();
                    DiagLog.log("清理安装包：扫描失败 " + t);
                    return;
                }
                hideBusy();
                runOnUiThread(new Runnable() {
                    @Override public void run() { showCleanupList(items); }
                });
            }
        }, "apk-scan").start();
    }

    /** 扫描结果：列清单给用户确认 */
    private void showCleanupList(final java.util.List<ApkCleanup.Item> items) {
        if (items.isEmpty()) {
            Toaster.show(this, L.t("cleanupApkNone"));
            return;
        }
        long total = 0;
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (ApkCleanup.Item it : items) {
            total += it.size;
            if (shown < 8) {
                sb.append(it.file.getName()).append("  ")
                  .append(String.format(java.util.Locale.US, "%.1f MB", it.size / 1048576.0))
                  .append(it.verName.isEmpty() ? "" : "  v" + it.verName)
                  .append('\n');
                shown++;
            }
        }
        if (items.size() > shown) sb.append("…\n");
        final String list = sb.toString();
        final String size = String.format(java.util.Locale.US, "%.1f MB", total / 1048576.0);
        new ObsDialog(this)
                .setTitle(L.t("cleanupApk"))
                .setMessage(String.format(L.t("cleanupApkAsk"), items.size(), size, list))
                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        deleteApks(items);
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 确认后真删：子线程逐个删，圆圈进度上顺手报「第几个/共几个」 */
    private void deleteApks(final java.util.List<ApkCleanup.Item> items) {
        Toaster.kill();
        showBusy(L.t("cleanDeleting"));
        new Thread(new Runnable() {
            @Override public void run() {
                final long[] r = ApkCleanup.delete(items, new ApkCleanup.Prog() {
                    @Override public void on(int done, int total) {
                        /* 每删 5 个刷一次就够，免得刷得比删得还忙 */
                        if (done == total || done % 5 == 0) {
                            setBusy(String.format(L.t("cleanDeletingN"), done, total));
                        }
                    }
                });
                DiagLog.log("清理安装包：删除 " + r[0] + " 个，释放 " + r[1] + " 字节，失败 " + r[2]);
                hideBusy();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        String mb = String.format(java.util.Locale.US, "%.1f MB", r[1] / 1048576.0);
                        String msg = r[2] > 0
                                ? String.format(L.t("cleanupApkSome"), r[0], mb, r[2])
                                : String.format(L.t("cleanupApkDone"), r[0], mb);
                        Toaster.show(MainActivity.this, msg, true);
                    }
                });
            }
        }, "apk-clean").start();
    }

    private void copyText(String s) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("camstream", s));
        } catch (Throwable ignored) {}
    }

    /** 没装 Termux：把 adb 安装命令抄给用户，同时打开官方下载页 */
    private void termuxNeedInstall() {
        final String adb = "adb install -r termux-app_v0.118.3+github-debug_arm64-v8a.apk";
        copyText(adb);
        Toast.makeText(this, L.t("termuxNeedTermux"), Toast.LENGTH_LONG).show();
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/termux/termux-app/releases")));
        } catch (Throwable ignored) {}
    }

    /** 通道被拒：给手动改法 + ADB 命令 */
    /** 按真实原因给下一步：没装 / 没授权 / 服务起不来 / 开了没回执 */
    private void termuxDiagGuide(int diag) {
        DiagLog.log("Termux 通道诊断=" + diag);
        if (diag == TermuxSetup.DIAG_NOT_INSTALLED) {
            Toast.makeText(this, L.t("termuxMissing"), Toast.LENGTH_LONG).show();
            try {
                Intent i = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/termux/termux-app/releases"));
                startActivity(i);
            } catch (Throwable ignored) {}
            return;
        }
        if (diag == TermuxSetup.DIAG_NO_PERM) {
            /* 这段要念 adb 命令，机器音会把字母和符号一个个念得没法听，
               所以在 APK 里带了一段人声录音，有就放，没有才退回 TTS */
            VoiceClip.playOrFallback(this, "termux_no_perm", L.t("termuxNoPermVoice"));
            new ObsDialog(this)
                    .setTitle(L.t("termuxNoPermTitle"))
                    .setMessage(L.t("termuxNoPermBody"))
                    .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                        @Override public void onClick(android.content.DialogInterface x, int w) {
                            VoiceClip.stop();
                        }
                    })
                    .show();
            return;
        }
        if (diag == TermuxSetup.DIAG_NO_SERVICE) {
            new ObsDialog(this)
                    .setTitle(L.t("termuxNoSvcTitle"))
                    .setMessage(L.t("termuxNoSvcBody"))
                    .setPositiveButton(L.t("ok"), null)
                    .show();
            return;
        }
        termuxManualGuide();
    }

    private void termuxManualGuide() {
        final String adb = "adb shell run-as com.termux sh -c \'mkdir -p ~/.termux; "
                + "grep -q ^allow-external-apps ~/.termux/termux.properties || "
                + "echo allow-external-apps = true >> ~/.termux/termux.properties\'";
        copyText(adb);
        DiagLog.log("Termux 通道被拒，已复制 ADB 命令");
        new ObsDialog(this)
                .setTitle(L.t("termuxManualTitle"))
                .setMessage(L.t("termuxManualBody") + "\n\n" + adb)
                .setPositiveButton(L.t("ok"), null)
                .show();
    }

    private void termuxChannelProblem(TermuxSetup.R r) {
        String brief = r == null ? "" : r.brief();
        DiagLog.log("Termux 操作失败：" + brief);
        if (r == null || !r.reached) { termuxManualGuide(); return; }
        Toast.makeText(this, L.t("termuxFailed") + "\n" + brief, Toast.LENGTH_LONG).show();
    }

    /** 更新 Termux 里的 camctl（随包版本覆盖） */
    private void doTermuxUpdate() {
        withTermux(new Runnable() {
            @Override public void run() { doTermuxUpdateNow(); }
        });
    }

    private void doTermuxUpdateNow() {
        Toast.makeText(this, L.t("termuxWorking"), Toast.LENGTH_SHORT).show();
        final String busy = L.t("termuxWorking");
        new Thread(new Runnable() {
            @Override public void run() {
                final TermuxSetup.R r = TermuxSetup.updateCamctl(MainActivity.this, 40000);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (r.ok()) {
                            Toast.makeText(MainActivity.this,
                                    L.t("termuxUpdateDone") + "\n" + r.brief(), Toast.LENGTH_LONG).show();
                        } else {
                            termuxChannelProblem(r);
                        }
                    }
                });
            }
        }, "termux-update").start();
    }

    /** 安装 Termux 终端 / 初始化环境：先警告，再干活 */
    private void warnTermuxSetup() {
        new ObsDialog(this)
                .setTitle(L.t("termuxSetupWarnTitle"))
                .setMessage(L.t("termuxSetupWarnBody"))
                .setPositiveButton(L.t("termuxSetupGo"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { doTermuxSetup(); }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void doTermuxSetup() {
        if (!termuxInstalled()) {
            /* 全自动：APP 自己按 ABI 下 Termux、拉系统安装器；装完靠 PACKAGE_ADDED 立刻接着初始化，
               中间不用去浏览器、也不用敲 adb。系统安装界面本身必须人手点一下，那是 Android 的硬限制 */
            Toast.makeText(this, L.t("termuxAutoInstall"), Toast.LENGTH_LONG).show();
            TermuxInstall.ensure(this, new TermuxInstall.Cb() {
                @Override public void done(final boolean ok, final String how) {
                    if (!ok) return;
                    /* 装完收 Termux 安装包：纯文件 IO，放后台，回调线程不一定是子线程 */
                    new Thread(new Runnable() {
                        @Override public void run() { PkgClean.sweepTermux(MainActivity.this); }
                    }, "termux-pkg-clean").start();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(MainActivity.this, L.t("termuxWorking"), Toast.LENGTH_SHORT).show();
                            beginGuidedInit();
                        }
                    });
                }
            });
            return;
        }
        beginGuidedInit();
    }

    /**
     * 进初始化之前问一次：要不要听操作指导。
     * 选「我已知道操作步骤，请不要指导我操作」就记住这个决定，以后不再弹框、不再播报；
     * 想恢复，长按「安装Termux终端(自动初始化环境)」那个按钮。
     */
    private void beginGuidedInit() {
        final Config cfg = new Config(this);
        if (cfg.guideMuted()) {
            Toast.makeText(this, L.t("guideOffToast"), Toast.LENGTH_SHORT).show();
            doTermuxInit();
            return;
        }
        new ObsDialog(this)
                .setTitle(L.t("guideTitle"))
                .setMessage(L.t("guideBody"))
                .setPositiveButton(L.t("guideOk"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { doTermuxInit(); }
                })
                .setNegativeButton(L.t("guideSkip"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        cfg.setGuideMuted(true);
                        Toast.makeText(MainActivity.this, L.t("guideOffToast"), Toast.LENGTH_LONG).show();
                        doTermuxInit();
                    }
                })
                .show();
    }

    /** 长按安装按钮：把被关掉的指导重新打开 */
    private void askRestoreGuide() {
        final Config cfg = new Config(this);
        if (!cfg.guideMuted()) {
            Toast.makeText(this, L.t("guideOnToast"), Toast.LENGTH_SHORT).show();
            return;
        }
        new ObsDialog(this)
                .setTitle(L.t("guideBackTitle"))
                .setMessage(L.t("guideBackBody"))
                .setPositiveButton(L.t("guideBackOk"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        cfg.setGuideMuted(false);
                        Toast.makeText(MainActivity.this, L.t("guideOnToast"), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 通道探测 + 刷 camctl + 写 allow-external-apps，全程自动 */
    private void doTermuxInit() {
        /* Termux 的 RUN_COMMAND 是 dangerous 级权限，Manifest 声明还不够，
           必须运行时由系统弹框授予。不先要就发 Intent，Termux 一律拒绝，
           而失败提示又会误导成「allow-external-apps 没开」 */
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(TermuxSetup.PERM_RUN)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{TermuxSetup.PERM_RUN}, REQ_TERMUX_RUN);
            } catch (Throwable t) {
                termuxFallback(L.t("termuxNoPerm"), true);
            }
            return;
        }
        /* 先把「该选哪个镜像源、为什么选它」念出来：这条命令一跑，后面所有 pkg/curl 都吃这个源 */
        Speak.say(this, L.t("speakRepo") + " " + L.t("speakCredit"));
        Notify.progress(this, L.t("ntProgStep1"), -1);
        new Thread(new Runnable() {
            @Override public void run() {
                /* 先探通道，并且把失败原因分开：四种原因四种处置，不能一律让人去开 allow-external-apps */
                final int diag = TermuxSetup.diagnose(MainActivity.this);
                if (diag != TermuxSetup.DIAG_OK) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Notify.progressEnd(MainActivity.this);
                            termuxDiagGuide(diag);
                        }
                    });
                    return;
                }
                Notify.progress(MainActivity.this, L.t("ntProgStep2"), 20);
                TermuxSetup.R a = TermuxSetup.updateCamctl(MainActivity.this, 40000);
                if (!a.ok()) {
                    final TermuxSetup.R fa = a;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Notify.progressEnd(MainActivity.this);
                            termuxChannelProblem(fa);
                        }
                    });
                    return;
                }
                Notify.progress(MainActivity.this, L.t("ntProgStep3"), 70);
                final TermuxSetup.R b = TermuxSetup.initEnv(MainActivity.this, 25000);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Notify.progressEnd(MainActivity.this);
                        if (b.ok()) {
                            Notify.info(MainActivity.this, L.t("ntProgDone"), b.brief());
                            Toast.makeText(MainActivity.this,
                                    L.t("termuxSetupDone") + "\n" + b.brief(), Toast.LENGTH_LONG).show();
                        } else {
                            termuxChannelProblem(b);
                        }
                    }
                });
            }
        }, "termux-setup").start();
    }

    /**
     * 不靠系统弹框拿权限：走已经配对的无线调试，用 adb shell 自己给自己 pm grant。
     *
     * 为什么要这条：Termux 的 RUN_COMMAND 是它自定义的 dangerous 权限，没有声明
     * permissionGroup。Android 16 会把它当成「其他权限」弹出来，Android 13 这类
     * 归不了类就直接静默拒绝——弹框根本不会出现，用户点「更新控制台程序」只会看到
     * 一个「没权限」，无从下手。改走 adb 后各版本行为一致。
     */
    private void grantTermuxViaAdb() {
        /* 无线调试是 Android 11 才引入的：10 及以下连 _adb-tls-connect 这个 mDNS
           服务都不存在，去连只会白等一个 20 秒超时，不如直接把三条路讲清楚 */
        if (Build.VERSION.SDK_INT < 30) {
            DiagLog.log("Android " + Build.VERSION.RELEASE + " 没有无线调试，跳过 ADB 授权");
            termuxNoPermDialog();
            return;
        }
        Notify.progress(this, L.t("termuxAdbTrying"), -1);
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder log = new StringBuilder();
                boolean ok = false;
                String out = "";
                try {
                    if (AdbInject.connect(MainActivity.this, log)) {
                        out = AdbInject.shell(MainActivity.this,
                                "pm grant " + getPackageName() + " " + TermuxSetup.PERM_RUN);
                        ok = checkSelfPermission(TermuxSetup.PERM_RUN)
                                == android.content.pm.PackageManager.PERMISSION_GRANTED;
                    }
                } catch (Throwable t) {
                    log.append("ADB 授权异常：").append(t).append('\n');
                }
                final boolean okf = ok;
                final String logf = log.toString() + (out == null ? "" : out.trim());
                DiagLog.log("ADB 授权结果：" + (okf ? "成功" : "失败")
                        + " " + TermuxSetup.permState(MainActivity.this));
                if (!okf) DiagLog.log("ADB 授权明细：" + logf);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Notify.progressEnd(MainActivity.this);
                        if (okf) {
                            Toast.makeText(MainActivity.this,
                                    L.t("termuxAdbGranted"), Toast.LENGTH_LONG).show();
                            doTermuxInit();
                        } else {
                            termuxNoPermDialog();
                        }
                    }
                });
            }
        }, "adb-grant").start();
    }

    /** 自动授权也失败时的兜底说明：三条路，按可行性排 */
    private void termuxNoPermDialog() {
        new ObsDialog(this)
                .setTitle(L.t("termuxNoPermTitle"))
                .setMessage(L.t("termuxNoPermBody"))
                .setPositiveButton(L.t("termuxRetryAdb"), new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        grantTermuxViaAdb();
                    }
                })
                .setNeutralButton(L.t("goSettings"), new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            startActivity(new android.content.Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.parse("package:" + getPackageName())));
                        } catch (Throwable ignored) {}
                    }
                })
                .setNegativeButton(L.t("ok"), null)
                .show();
    }

    /** 打开 Termux 控制台：先确认 Termux 装了、有命令执行授权，再发 RUN_COMMAND；全失败就退回复制命令 */
    private void openTermuxConsole() {
        withTermux(new Runnable() {
            @Override public void run() {
                String err = TermuxFs.openConsole(MainActivity.this);
                if (err != null) { termuxFallback(L.t("termuxConsoleCopy"), true); return; }
                /* 命令已经进了 Termux 的新会话，但人还停在 CamStream 这一屏 —— 得把 Termux 本体拉到前台，
                   否则新会话在后台跑，界面上什么都没发生。给 Termux 600ms 把会话挂起来再切过去 */
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override public void run() { bringTermuxToFront(); }
                }, 600);
            }
        });
    }

    /** 把 Termux 拉到手前：已经在栈里的实例用 REORDER_TO_FRONT 提上来（保住它自己的会话），没有再新建 */
    private void bringTermuxToFront() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.termux");
            if (i == null) { DiagLog.log("Termux 拉前台：拿不到启动 Intent"); return; }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            startActivity(i);
            DiagLog.log("Termux 控制台：已把 Termux 拉到前台");
        } catch (Throwable t) {
            DiagLog.log("Termux 控制台 拉前台失败：" + t);
        }
    }

    /** 兜底：把 camctl config 放剪贴板、提示一句，并把 Termux 本体拉到前台，让人至少能粘上去跑 */
    private void termuxFallback(String msg, boolean launch) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("camctl", "camctl config"));
            }
        } catch (Throwable ignored) {}
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        if (!launch) return;
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.termux");
            if (i != null) startActivity(i);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    /** 首次引导：强制设置配置口令，设好才放行进入主界面 */
    private void firstRunSetPass() {
        final float dp0 = getResources().getDisplayMetrics().density;
        int pad = (int) (dp0 * 20);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(PanelKit.BG_ROOT);

        TextView h = new TextView(this);
        h.setText("首次使用：设置配置口令");
        h.setTextColor(PanelKit.TEXT);
        h.setTextSize(22);
        root.addView(h);

        TextView tip = new TextView(this);
        tip.setText("这台设备的画面和控制口在局域网里是开放的。没有口令，同网段的任何设备都能看画面、改设置、关摄像头。\n"
                + "请设一个只有你知道的口令（至少 6 位），网页控制台、OBS 插件、camctl 都用它。口令只保存哈希，不上传。");
        tip.setTextColor(Color.parseColor("#9AA3B2"));
        tip.setTextSize(13);
        tip.setPadding(0, pad / 2, 0, pad);
        root.addView(tip);

        final EditText p1 = new EditText(this);
        p1.setHint("输入口令");
        p1.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        p1.setSingleLine(true);
        p1.setTextColor(Color.parseColor("#E6E9EF"));
        p1.setHintTextColor(Color.parseColor("#6B7280"));
        root.addView(p1);

        final EditText p2 = new EditText(this);
        p2.setHint("再输一次");
        p2.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        p2.setSingleLine(true);
        p2.setTextColor(Color.parseColor("#E6E9EF"));
        p2.setHintTextColor(Color.parseColor("#6B7280"));
        root.addView(p2);

        final TextView err = new TextView(this);
        err.setTextColor(Color.parseColor("#FF6B6B"));
        err.setTextSize(13);
        err.setPadding(0, pad / 3, 0, 0);
        root.addView(err);

        TextView ok = new TextView(this);
        ok.setText("设置并进入");
        ok.setTextColor(PanelKit.TEXT);
        ok.setTextSize(16);
        ok.setGravity(android.view.Gravity.CENTER);
        ok.setBackground(PanelKit.buttonBg(dp0));
        ok.setClickable(true);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (dp0 * 46));
        olp.topMargin = pad;
        ok.setLayoutParams(olp);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String a = p1.getText().toString();
                String b = p2.getText().toString();
                if (a.length() < 6) { err.setText("口令至少 6 位"); return; }
                if (!a.equals(b)) { err.setText("两次输入不一致"); return; }
                cfg.setPassHash(SigCheck.sha256Hex(Config.PREFIX_HASH + a));
                DiagLog.log("首次引导：配置口令已设置（长度 " + a.length() + "）");
                Toast.makeText(MainActivity.this, "口令已设置", Toast.LENGTH_SHORT).show();
                recreate();
            }
        });
        root.addView(ok);

        TextView foot = new TextView(this);
        foot.setText("设好之后可在网页控制台「设置」里修改；忘记口令只能在设备上重设（需锁屏验证）。");
        foot.setTextColor(Color.parseColor("#6B7280"));
        foot.setTextSize(12);
        foot.setPadding(0, pad / 2, 0, 0);
        root.addView(foot);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(root);
        sv.setBackgroundColor(PanelKit.BG_ROOT);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        uiRef = new java.lang.ref.WeakReference<MainActivity>(this);
        /* 从「安装未知应用」设置回来时，补上刚才没拉起来的安装器 */
        try {
            Updater.retryPending(this);
        } catch (Exception ignored) {
        }
        /* 隐私政策还没同意时界面是空白的，字段全是 null：
           这里必须先返回，否则 updateUi() 空指针、一打开就崩 */
        if (!Privacy.agreed(this)) return;
        /* 首次引导页（还没设口令）时主界面控件同样不存在，updateUi/refreshSets 会空指针 */
        if (cfg == null || !cfg.hasPass()) return;
        DiagLog.init(this);
        updateUi();
        /* 通知里点了「已就绪，继续」：不管是从栈顶复用还是新建实例，都在这里统一消费一次 */
        Intent ii = getIntent();
        if (ii != null && ii.getBooleanExtra(EXTRA_TERMUX_READY, false)) {
            ii.removeExtra(EXTRA_TERMUX_READY);
            Toast.makeText(this, L.t("termuxWorking"), Toast.LENGTH_SHORT).show();
            beginGuidedInit();
        }
        if (!bootLoaded) {
            /* 冷启动第一次进来：把「当前集合 / 当前场景」的播放列表装回队列。
               以前只有手动切场景才装，进程重启后第一页永远是 0 首 */
            bootLoaded = true;
            PlaylistStore ps0 = PlaylistStore.get(this);
            String c0 = ps0.currentName();
            applyScene(c0, ps0.curSceneName(c0), true);
            DiagLog.log("启动恢复队列：" + c0 + " / " + ps0.curSceneName(c0));
        }
        refreshSets();
        if (!tickOn) { tickOn = true; ticker.post(tick); }
        if (!audioTickOn) { audioTickOn = true; audioTicker.post(audioTick); }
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
        b.setText(L.t("overlayGrant") + (ov ? " ✓" : " ✗") + " / " + L.t("battery") + (batt ? " ✓" : " ✗"));
    }

    /* ---------------- 配置导出 / 导入 ---------------- */

    private static final int REQ_EXPORT = 21;
    private static final int REQ_IMPORT = 22;
    private static final int REQ_QSS = 25;
    private static final int REQ_M3U_IN = 23;
    private static final int REQ_M3U_OUT = 24;
    private static final int REQ_PICK_SONG = 26;
    private static final int REQ_PICK_DIR = 27;
    private static final int REQ_SRC_EXPORT = 28;   /* 导出离线源码包（git bundle） */

    /** 刷新集合下拉（增删改名后调） */
    /** 队列是 post 出去换的，等它落地再刷一遍界面，避免列表还停在旧队列 */
    private void postSyncViews() {
        android.view.View anchor = findViewById(android.R.id.content);
        if (anchor == null) {
            syncViews();
            return;
        }
        anchor.postDelayed(new Runnable() {
            @Override public void run() {
                syncViews();
            }
        }, 250);
    }

    /**
     * 一次把「顶部集合下拉 + 主界面控件 + 三个选项卡页」刷到同一份数据上。
     * 切集合、切场景、增删改源之后都走这里，避免某一页还停在上一套数据。
     */
    /** 播放列表页底部那排：只有图标、不带字；长按弹一句这是什么 */
    private android.widget.ImageView libIconBtn(int res, final String tip,
                                                View.OnClickListener l, float dp) {
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(res);
        iv.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        iv.setBackground(PanelKit.buttonBg(dp));
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setContentDescription(tip);
        iv.setPadding(0, (int) (dp * 6), 0, (int) (dp * 6));
        iv.setOnClickListener(l);
        iv.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                Toast.makeText(MainActivity.this, tip, Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        return iv;
    }

    /** 底栏上的文字按钮：和图标按钮同高、同一套底色，按内容取宽 */
    private TextView libTextBtn(String text, final String tip,
                                View.OnClickListener l, float dp) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(PanelKit.TEXT);
        t.setGravity(android.view.Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(PanelKit.buttonBg(dp));
        t.setPadding((int) (dp * 10), 0, (int) (dp * 10), 0);
        t.setClickable(true);
        t.setFocusable(true);
        t.setContentDescription(tip);
        t.setOnClickListener(l);
        t.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                Toast.makeText(MainActivity.this, tip, Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        return t;
    }

    /** 循环键图标跟档位走：顺序 / 列表 / 单曲 / 随机 四种形状，都带圆角 */
    private void applyLoopIcon() {
        if (loopBtn == null) return;
        Player p = cur();
        int m = p == null ? Player.MODE_LIST : p.mode();
        int res;
        switch (m) {
            case Player.MODE_SEQ: res = R.drawable.ic_obs_loop_seq; break;
            case Player.MODE_ONE: res = R.drawable.ic_obs_loop_one; break;
            case Player.MODE_SHUFF: res = R.drawable.ic_obs_loop_shuff; break;
            default: res = R.drawable.ic_obs_loop_list; break;
        }
        loopBtn.setImageResource(res);
        loopBtn.setContentDescription(L.t(Player.modeKey(m)));
    }

    /** A-B 键图标跟设点状态走：没设 / 只定了 A / A 和 B 都有；状态没变就不重设（tick 会来叫） */
    private void applyAbIcon() {
        if (abBtn == null) return;
        Player p = cur();
        int st;
        int res;
        if (p == null || p.abA() < 0) {
            st = 0; res = R.drawable.ic_obs_loop_ab;
        } else if (p.abB() <= p.abA()) {
            st = 1; res = R.drawable.ic_obs_loop_ab_a;
        } else {
            st = 2; res = R.drawable.ic_obs_loop_ab_on;
        }
        if (st == abIconState) return;
        abIconState = st;
        abBtn.setImageResource(res);
    }

    /** 播放键图标跟播放状态走：播放中显示双竖条，其余显示三角 */
    private void applyPlayIcon() {
        if (playBtn == null) return;
        playBtn.setImageResource(playerPlaying ? R.drawable.ic_obs_pause : R.drawable.ic_obs_play);
        playBtn.setContentDescription(playerPlaying ? L.t("pause") : L.t("play"));
    }

    @Override public void onBackPressed() {
        if (renamingId != null) { cancelRename(); return; }
        /* 设置页先回主界面，别一按返回就把 APP 关了 */
        if (inSettings) { inSettings = false; recreate(); return; }
        if (new Config(this).bgOnBack()) { moveTaskToBack(true); return; }
        if (new Config(this).confirmExit()) { askExit(); return; }
        super.onBackPressed();
    }

    private boolean inSettings;

    /** ⋮ 菜单里的退出：按配置问一句，确定才真退 */
    private void confirmAndExit() {
        if (!new Config(this).confirmExit()) { finish(); return; }
        askExit();
    }

    /** 只弹那句话，不决定退不退 */
    private void askExit() {
        new ObsDialog(this)
                .setTitle(L.t("exitAskTitle"))
                .setMessage(L.t("exitAskBody"))
                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                                                finish();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 把某一行拎起来准备换顺序（长按触发） */
    private boolean startDragRow(View row, int real) {
        if (row == null || plScrolling) return false;
        android.content.ClipData cd =
                android.content.ClipData.newPlainText("track", String.valueOf(real));
        @SuppressWarnings("deprecation")
        boolean ok = row.startDrag(cd, new DragShadow(row),
                Integer.valueOf(real), 0);
        if (ok) {
            plDragging = true;
            plDropInsert = -1;
            /* 不给行设 alpha：被拖的那行保持原色，拖影也是原样重画，不出系统那层灰蒙版 */
            row.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            Toast.makeText(MainActivity.this, L.t("plDragMoving"), Toast.LENGTH_SHORT).show();
        }
        return ok;
    }

    /**
     * 手指在列表内的 y 落在哪个边界：返回「插到第几行之前」（0..行数）。
     * 顺便把白线摆到那条边界上，看到的线和实际落点用的是同一个计算。
     */
    private int aimDropLine(float y) {
        int kids = playList.getChildCount();
        int[] tops = new int[kids];
        int[] bots = new int[kids];
        for (int k = 0; k < kids; k++) {
            View ch = playList.getChildAt(k);
            /* 取不到 view 时退化成一条零高边界、接在上一行下沿。
               不能塞 0——塞 0 会让它跑到列表最顶上，插位直接跳回第一行 */
            if (ch == null) {
                tops[k] = k > 0 ? bots[k - 1] : 0;
                bots[k] = tops[k];
            } else {
                tops[k] = ch.getTop();
                bots[k] = ch.getBottom();
            }
        }
        float[] aim = DropAim.aim(y, tops, bots);
        int insert = (int) aim[0];
        float edge = aim[1];
        if (plDropLine != null) {
            float dp = getResources().getDisplayMetrics().density;
            int h = plDropLine.getLayoutParams() == null
                    ? Math.max(2, (int) (dp * 2f))
                    : plDropLine.getLayoutParams().height;
            /* 滞回：白线已经在一条边界上时，新算出来的边界离它不到 6dp 就不动，
               免得行边界差一两像素就把插位带偏一行 */
            if (plDropInsert >= 0 && plDropLine.getVisibility() == View.VISIBLE) {
                float cur = plDropLine.getTranslationY() + h / 2f;
                if (Math.abs(edge - cur) < dp * 6f) return plDropInsert;
            }
            /* 只用 translationY 平移：不碰 LayoutParams、不调 bringToFront。
               那两样每帧都会 requestLayout，把 ListView 反复重排，
               行边界跟着抖，插位就在这一抖里算偏了 */
            plDropLine.setTranslationY(edge - h / 2f);
            plDropLine.setVisibility(View.VISIBLE);
        }
        plDropInsert = insert;
        return insert;
    }

    private void hideDropLine() {
        plDropInsert = -1;
        if (plDropLine != null) plDropLine.setVisibility(View.GONE);
    }

    /** 界面上的插位（0..可见行数）换成真实队列里的落点下标；末尾就是队列长度 */
    private int insertReal(int insert) {
        int n = playAdapter.getCount();
        if (insert < 0) return -1;
        /* insert 是「屏幕上第几行」，要先加上第一个可见行的位置才等于 adapter 的数据位置。
           少了这一步，列表滚动过 first 行之后，落点就永远比白线偏 first 首：
           滚 1 行差 1 首，滚 2 行差 2 首。 */
        int pos = DropAim.adapterPos(insert, playList.getFirstVisiblePosition(), n);
        if (pos >= n) {
            java.util.List<java.io.File> q = cur().queue();
            return q == null ? n : q.size();
        }
        return playAdapter.realIndex(pos);
    }

    /**
     * 拖影：把那一行原样重画一遍，完全不透明。
     * 系统默认的 DragShadowBuilder 会给一层灰色蒙版、还带缩放，看着像安卓自带的拖放控件，
     * 这里自己画，跟列表里那一行长得一模一样，只是跟着手指走。
     */
    private static final class DragShadow extends View.DragShadowBuilder {
        private final View src;

        DragShadow(View v) {
            super(v);
            src = v;
        }

        @Override public void onProvideShadowMetrics(android.graphics.Point size,
                                                     android.graphics.Point touch) {
            int w = Math.max(1, src.getWidth());
            int h = Math.max(1, src.getHeight());
            size.set(w, h);
            /* 抓在行的左侧三分之一处，跟手的位置更接近按下去的那一点 */
            int tx = (int) (src.getResources().getDisplayMetrics().density * 36);
            touch.set(Math.min(w / 3, tx), h / 2);
        }

        @Override public void onDrawShadow(android.graphics.Canvas c) {
            src.draw(c);
        }
    }

    /**
     * 点某一行：切到那一首（Ctrl 按着就是多选）。
     * ListView 的 onItemClick 和行内文字区的点击都走这里，400ms 内同一首只认一次，
     * 免得两套事件各触发一遍把同一首播两次。
     */
    private void playRealAt(int real) {
        if (real < 0) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (ctrlDown) {
            toggleChecked(real);
            return;
        }
        if (real == plLastClickReal && now - plLastClickAt < 400L) return;
        plLastClickReal = real;
        plLastClickAt = now;
        cur().play(real);
    }

    /** 列表闲着才刷：正在滚、手指按着、或者没有新数据，都不动 */
    private void flushMetaIfIdle() {
        if (playList == null || !plMetaDirty) return;
        if (plTouchDown || plScrolling || plDragging) return;
        plMetaDirty = false;
        playList.invalidateViews();
    }

    /** 显示编辑器：勾选每行显示什么，立即生效并记住 */
    private void showPlEditor() {
        final Config cfg = new Config(this);
        final int now = cfg.plFlags();
        final float dp = getResources().getDisplayMetrics().density;

        final int[] bits = {Config.PL_NAME, Config.PL_META, Config.PL_SONG, Config.PL_COVER};
        String[] names = {L.t("plShowNameOnly"), L.t("plShowMetaOnly"),
                          L.t("plShowSongOnly"), L.t("plShowCoverOnly")};
        final android.widget.CheckBox[] cbs = new android.widget.CheckBox[bits.length];

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < bits.length; i++) {
            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            cb.setText(names[i]);
            cb.setTextSize(13);
            cb.setTextColor(PanelKit.TEXT);
            cb.setChecked((now & bits[i]) != 0);
            cb.setPadding(0, (int) (dp * 7), 0, (int) (dp * 7));
            box.addView(cb, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            cbs[i] = cb;
        }

        new ObsDialog(this)
                .setTitle(L.t("plShowTip"))
                .setMessage(L.t("plShowMultiTip"))
                .setView(box)
                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        int flags = 0;
                        for (int i = 0; i < cbs.length; i++) if (cbs[i].isChecked()) flags |= bits[i];
                        cfg.setPlFlags(flags);
                        plFlags = cfg.plFlags();
                        playAdapter.notifyDataSetChanged();
                        playList.invalidateViews();
                        /* 勾了技术参数：把还没探的补起来 */
                        if ((plFlags & Config.PL_META) != 0) {
                            java.util.List<String> st = playlistPathsNow();
                            java.util.List<java.io.File> fs = new java.util.ArrayList<java.io.File>();
                            for (String s2 : st) fs.add(new java.io.File(s2));
                            MetaStore.prefetch(MainActivity.this, fs, new Runnable() {
                                @Override public void run() {
                                    runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            plMetaDirty = true;
                                            flushMetaIfIdle();
                                        }
                                    });
                                }
                            });
                        }
                        /* 勾了歌曲信息或封面：后台读标签，读完再刷一次行 */
                        if ((plFlags & (Config.PL_SONG | Config.PL_COVER)) != 0) {
                            java.util.List<String> st = playlistPathsNow();
                            for (String s2 : st) {
                                SongTags.request(s2, new Runnable() {
                                    @Override public void run() {
                                        runOnUiThread(new Runnable() {
                                            @Override public void run() {
                                                if (playAdapter != null) playAdapter.notifyDataSetChanged();
                                            }
                                        });
                                    }
                                });
                            }
                        }
                        Toast.makeText(MainActivity.this, L.t("plShowDone"),
                                Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 当前场景库里的路径（显示编辑器要拿它去探元数据） */
    private java.util.List<String> playlistPathsNow() {
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        return ps.tracksOf(col, ps.curSceneName(col), curInst);
    }

    /** Ctrl+点 / 勾选框：勾上或取消勾选（真实队列下标） */
    private void toggleChecked(int real) {
        if (plChecked.contains(Integer.valueOf(real))) plChecked.remove(Integer.valueOf(real));
        else plChecked.add(Integer.valueOf(real));
        refreshCheckedTitle();
    }

    /** 勾选变了以后统一刷标题计数和行上的勾（三连按钮和单点共用这一处） */
    private void refreshCheckedTitle() {
        if (listTitle != null) {
            listTitle.setText(plChecked.isEmpty()
                    ? L.t("playlist")
                    : String.format(L.t("plCheckedN"), plChecked.size()));
        }
        if (playList != null) playList.invalidateViews();
    }

    /** 队列里现在有几首（拿不到就 0） */
    private int queueSizeNow() {
        java.util.List<java.io.File> q = cur().queue();
        return q == null ? 0 : q.size();
    }

    /** 全选：当前场景的每一首都勾上 */
    private void selectAllTracks() {
        int n = queueSizeNow();
        plChecked.clear();
        for (int i = 0; i < n; i++) plChecked.add(Integer.valueOf(i));
        refreshCheckedTitle();
        Toast.makeText(this, String.format(L.t("plCheckedN"), plChecked.size()),
                Toast.LENGTH_SHORT).show();
    }

    /** 反选：勾上的取消，没勾的勾上 */
    private void invertChecked() {
        int n = queueSizeNow();
        java.util.TreeSet<Integer> old = new java.util.TreeSet<Integer>(plChecked);
        plChecked.clear();
        for (int i = 0; i < n; i++) {
            if (!old.contains(Integer.valueOf(i))) plChecked.add(Integer.valueOf(i));
        }
        refreshCheckedTitle();
    }

    /** 清除：一个不留 */
    private void clearChecked() {
        if (plChecked.isEmpty()) {
            refreshCheckedTitle();
            return;
        }
        plChecked.clear();
        refreshCheckedTitle();
        Toast.makeText(this, L.t("plCheckedCleared"), Toast.LENGTH_SHORT).show();
    }

    /** 把 from 这一首挪到 to 的位置：播放器队列、库、界面一起改 */
    private void moveTrackAt(int from, int to) {
        Player p = cur();
        int wasIdx = p.index();
        p.moveTrackNow(from, to);
        java.util.List<java.io.File> q = p.queue();
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        ps.replaceTracks(col, ps.curSceneName(col), curInst, q);
        /* 顺序变了，之前勾的下标就不再指同一首，直接清掉最不容易误删 */
        if (!plChecked.isEmpty()) {
            plChecked.clear();
            Toast.makeText(this, L.t("plCheckedCleared"), Toast.LENGTH_SHORT).show();
        }
        DiagLog.log("拖动排序 " + from + " → " + to
                + "（当前曲 " + wasIdx + " → " + p.index() + "）");
        syncViews();
    }

    /** 删除勾选的曲目：确认后从队列和库里一起删 */
    private void deleteChecked() {
        if (plChecked.isEmpty()) {
            Toast.makeText(this, L.t("plDelNone"), Toast.LENGTH_LONG).show();
            return;
        }
        final java.util.List<Integer> ids = new java.util.ArrayList<Integer>(plChecked);
        new ObsDialog(this)
                .setTitle(L.t("plDelTip"))
                .setMessage(String.format(L.t("plDelConfirm"), ids.size()))
                .setPositiveButton(L.t("plDelOk"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        Player p = cur();
                        boolean curGone = p.removeTracksNow(ids);
                        java.util.List<java.io.File> q = p.queue();
                        PlaylistStore ps = PlaylistStore.get(MainActivity.this);
                        String col = ps.currentName();
                        ps.replaceTracks(col, ps.curSceneName(col), curInst, q);
                        plChecked.clear();
                        DiagLog.log("删除勾选 " + ids.size() + " 首，剩 " + q.size()
                                + (curGone ? "（含正在放的）" : ""));
                        Toast.makeText(MainActivity.this,
                                String.format(L.t("plDelDone"), ids.size()),
                                Toast.LENGTH_SHORT).show();
                        syncViews();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void syncViews() {
        PlaylistStore ps = PlaylistStore.get(this);

        /* 顶部集合下拉 */
        if (setSpin != null) {
            java.util.List<String> names = ps.names();
            setSpin.setItems(names.toArray(new String[names.size()]));
            int i = names.indexOf(ps.currentName());
            if (i >= 0) setSpin.setSelected(i);
        }

        /* 主界面录音设备勾选：跟着真实硬件状态走，updated 时不反向回写场景 */
        boolean micOn = Mic.isOn();
        if (micChk != null && micChk.isChecked() != micOn) {
            applyingScene = true;
            try {
                micChk.setChecked(micOn);
            } finally {
                applyingScene = false;
            }
        }

        /* 播放按钮文案 */
        applyPlayIcon();
        /* 循环档位：切场景/切实例之后可能不是同一个 Player 的档位，跟着刷一次 */
        applyLoopIcon();
        applyAbIcon();

        /* 三个页面：第一页列表与标题由 refreshPlayList 一起刷 */
        refreshPlayList();
        refreshSetsPage();
        refreshSourcesPage();

        /* 混音器（音频区轨道 + 高级混音器那张表）跟着场景走：
           切场景后轨道换成这个场景挂的那几路，高级混音器的 active 也一起更新，
           否则面板里还是上一个场景的轨道 */
        rebuildAudio();
    }

    private void refreshSets() {
        if (setSpin == null) return;
        syncViews();
    }

    /**
     * 选项卡第二页：照 OBS 的「场景集合 → 场景」两层。
     *
     * 上半段是集合级的东西：录音设备（OBS 里场景集合的全局音频设备），
     * 它属于整套集合，切集合才跟着变；
     * 下半段是这套集合里的场景列表 —— 场景属于集合内部，一个集合可以有好几个场景，
     * 场景里挂的源又是另一层（第三页）。
     */
    private void refreshSetsPage() {
        if (setsPage == null) return;
        setsPage.removeAllViews();
        final float dp = getResources().getDisplayMetrics().density;
        final PlaylistStore ps = PlaylistStore.get(this);
        final String col = ps.currentName();

        /* —— 集合级设备 —— */
        setsPage.addView(sectionLabel(L.t("devSection"), dp));
        setsPage.addView(deviceRow(dp));
        TextView devHint = new TextView(this);
        devHint.setText(L.t("devHint"));
        devHint.setTextColor(PanelKit.TEXT_MUTED);
        devHint.setTextSize(10);
        devHint.setPadding(0, (int) (dp * 4), 0, (int) (dp * 12));
        setsPage.addView(devHint);

        /* —— 当前集合里的场景 —— */
        setsPage.addView(sectionLabel(L.t("sceneSection") + " · " + col, dp));
        final java.util.List<String> scenes = ps.sceneNames(col);
        final String curSc = ps.curSceneName(col);
        for (int i = 0; i < scenes.size(); i++) {
            String n = scenes.get(i);
            setsPage.addView(sceneRow(n, n.equals(curSc), dp));
        }

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = (int) (dp * 8);
        bar.setLayoutParams(blp);
        bar.addView(toolIcon(R.drawable.ic_obs_plus, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { newScene(); }
        }));
        bar.addView(toolIcon(R.drawable.ic_obs_minus, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { delScene(); }
        }));
        bar.addView(toolIcon(R.drawable.ic_obs_up, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { moveScene(-1); }
        }));
        bar.addView(toolIcon(R.drawable.ic_obs_down, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { moveScene(1); }
        }));
        setsPage.addView(bar);

        TextView hint = new TextView(this);
        hint.setText(L.t("sceneHint"));
        hint.setTextColor(PanelKit.TEXT_MUTED);
        hint.setTextSize(11);
        hint.setPadding(0, (int) (dp * 8), 0, 0);
        setsPage.addView(hint);
    }

    /** Yami 的 QTabBar 标签页底：只有上圆角 4dp，1dp 描边 */
    private static android.graphics.drawable.Drawable tabBg(int fill, int stroke, float dp) {
        android.graphics.drawable.GradientDrawable g =
                new android.graphics.drawable.GradientDrawable();
        float r = dp * 4;
        g.setCornerRadii(new float[] { r, r, r, r, 0, 0, 0, 0 });
        g.setColor(fill);
        g.setStroke(Math.max(1, (int) dp), stroke);
        return g;
    }

    /** 面板里的小节标题 */
    private View sectionLabel(String text, float dp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(PanelKit.TEXT_MUTED);
        tv.setTextSize(11);
        tv.setPadding(0, (int) (dp * 4), 0, (int) (dp * 6));
        return tv;
    }

    /** 集合级设备的一行：录音设备（麦克风），跟场景里的源不是一层 */
    private View deviceRow(float dp) {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String col = ps.currentName();
        final boolean on = Mic.isOn();          /* 显示真实硬件状态，不读配置文件 */

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackground(PanelKit.roundBg(PanelKit.GREY6, PanelKit.GREY6, dp, 3));
        row.setPadding((int) (dp * 10), (int) (dp * 8), (int) (dp * 10), (int) (dp * 8));

        android.widget.ImageView kind = new android.widget.ImageView(this);
        kind.setImageResource(R.drawable.ic_obs_mic);
        kind.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                (int) (dp * 20), (int) (dp * 20));
        klp.rightMargin = (int) (dp * 8);
        kind.setLayoutParams(klp);
        row.addView(kind);

        TextView title = new TextView(this);
        title.setText(L.t("devAudio"));
        title.setTextColor(Color.parseColor("#D5D8DE"));
        title.setTextSize(13);
        row.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView state = new TextView(this);
        state.setText(on ? L.t("recOn") : L.t("recOff"));
        state.setTextColor(on ? Color.parseColor("#8FD8FF") : PanelKit.TEXT_MUTED);
        state.setTextSize(11);
        state.setPadding((int) (dp * 6), 0, (int) (dp * 8), 0);
        row.addView(state);

        android.widget.ImageView eye = new android.widget.ImageView(this);
        eye.setImageResource(on ? R.drawable.ic_obs_eye_on : R.drawable.ic_obs_eye_off);
        eye.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        eye.setLayoutParams(new LinearLayout.LayoutParams((int) (dp * 22), (int) (dp * 22)));
        row.addView(eye);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean want = !PlaylistStore.get(MainActivity.this).micOf(col);
                if (want && Build.VERSION.SDK_INT >= 23
                        && checkSelfPermission("android.permission.RECORD_AUDIO")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    PermAsk.ask(MainActivity.this, "android.permission.RECORD_AUDIO",
                            L.t("permMicBody"), 4);
                    return;
                }
                if (micChk != null && micChk.isChecked() != want) {
                    applyingScene = true;
                    try {
                        micChk.setChecked(want);        /* 走它的 listener 真正开关 Mic */
                    } finally {
                        applyingScene = false;
                    }
                }
                PlaylistStore.get(MainActivity.this).setMic(col, want);
                syncViews();
            }
        });
        return row;
    }

    /**
     * 选项卡第三页：播放源 —— 当前场景里挂了哪些源（对应 OBS 的「来源」面板）。
     * 一个场景的源就是它实际输出的那几路：媒体播放器（播放列表）、麦克风（录音设备）。
     * 点一行启用/停用，↑↓ 调顺序，+ − 增删（播放器源至少留一个）。
     */
    private void refreshSourcesPage() {
        if (sourcesPage == null) return;
        sourcesPage.removeAllViews();
        final float dp = getResources().getDisplayMetrics().density;
        final PlaylistStore ps = PlaylistStore.get(this);
        final String cur = ps.currentName();
        final java.util.List<String> srcs = ps.sourcesOf(cur, ps.curSceneName(cur));
        if (renamingId != null && !srcs.contains(renamingId)) renamingId = null;

        for (int i = 0; i < srcs.size(); i++) {
            sourcesPage.addView(sourceRow(srcs.get(i), dp));
        }
        /* 摄像头是场景的必备底层：固定挂在列表最下面（越靠下越在底层），不许删也不许隐藏 */
        sourcesPage.addView(camFixedRow(dp));

        /* 拖到哪一行上松手 = 插到那个位置，按落点高低算 */
        sourcesPage.setOnDragListener(new View.OnDragListener() {
            @Override public boolean onDrag(View v, android.view.DragEvent e) {
                if (e.getAction() == android.view.DragEvent.ACTION_DRAG_STARTED) return true;
                if (e.getAction() != android.view.DragEvent.ACTION_DROP) return true;
                Object ls = e.getLocalState();
                if (!(ls instanceof String)) return false;
                int to = dropIndexIn(sourcesPage, e.getY(), dp);
                if (to >= 0) moveSourceTo((String) ls, to);
                return true;
            }
        });

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = (int) (dp * 8);
        bar.setLayoutParams(blp);
        bar.addView(toolIcon(R.drawable.ic_obs_plus, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { addSource(); }
        }));
        bar.addView(toolIcon(R.drawable.ic_obs_minus, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { removeSource(); }
        }));
        bar.addView(toolIcon(R.drawable.ic_obs_up, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { moveSource(-1); }
        }));
        bar.addView(toolIcon(R.drawable.ic_obs_down, dp, new View.OnClickListener() {
            @Override public void onClick(View v) { moveSource(1); }
        }));
        sourcesPage.addView(bar);

        TextView hint = new TextView(this);
        hint.setText(L.t("srcHint3"));
        hint.setTextColor(PanelKit.TEXT_MUTED);
        hint.setTextSize(11);
        hint.setPadding(0, (int) (dp * 8), 0, 0);
        sourcesPage.addView(hint);
    }

    /** 落点 y 落在第几行上（只数带 tag 的源行）；超出底部算最后一行 */
    private int dropIndexIn(LinearLayout box, float y, float dp) {
        java.util.List<Float> mids = new java.util.ArrayList<Float>();
        for (int i = 0; i < box.getChildCount(); i++) {
            View c = box.getChildAt(i);
            if (!(c.getTag() instanceof String)) continue;
            mids.add(Float.valueOf((c.getTop() + c.getBottom()) / 2f));
        }
        float[] arr = new float[mids.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = mids.get(i).floatValue();
        return QueueOps.dropIndex(y, arr);
    }

    /** 把源 id 挪到第 to 位，写回库并重排（不动正在输出的东西） */
    private void moveSourceTo(String id, int to) {
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        java.util.List<String> srcs = ps.sourcesOf(col, ps.curSceneName(col));
        int from = srcs.indexOf(id);
        if (to >= srcs.size()) to = srcs.size() - 1;     /* 落到最下面那一行=cam 行时别越界 */
        if (from < 0 || from == to || to < 0) return;
        srcs.add(to, srcs.remove(from));
        ps.setSources(col, ps.curSceneName(col), srcs);
        DiagLog.log("源拖动排序：" + id + " " + from + " → " + to);
        syncViews();
    }

    /** 源名字：重命名过就用自定义名，否则按类型自动编号（Media player 2 …） */
    private String sourceName(String id) {
        if (id == null) return "";
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String custom = ps.srcName(col, ps.curSceneName(col), id);
        if (custom.length() > 0) return custom;
        return PlaylistStore.instLabel(id, "mic".equals(id) ? L.t("srcMic") : L.t("srcPlayer"));
    }

    private String sourceNameOld(String id) {
        if ("mic".equals(id)) return L.t("srcMic");
        return L.t("srcPlayer");
    }

    /** 源当前是否在输出 */
    private boolean sourceOn(String id) {
        if ("mic".equals(id)) return Mic.isOn();
        Player pl = playerFor(id);
        return pl != null && pl.isPlayingNow();
    }

    /** 播放列表页 / 进度条当前编辑与跟随的媒体源实例（默认主实例） */
    private String curInst = "player";
    /**
     * 用户自己点选了要编辑的那一路（尤其是还没加歌的空轨道）。
     * 钉住之后 tick 里的「控制条跟到正在出声的那一路」不再把他拽走 ——
     * 以前一边放歌一边去编辑空轨道，光标和列表会自己跳回正在播的那一首。
     * 界面重建（onCreate）时自然复位成 false，重建后仍然会跟一次。
     */
    private boolean followPinned;
    private String lastTapId;
    /** 正在原地改名的源实例（null = 没有在改名） */
    private String renamingId;
    private long lastTapAt;

    /** 源的一行：名字 + 实时状态 + 启停开关（开关只作显示，点整行切换） */
    /** 源的长按菜单（OBS 右键菜单的那几项：Rename / Properties） */
    private void showSourceMenu(View anchor, final String id) {
        /* 菜单左上角钉在手指按下的那一点（跟轨道菜单、OBS 右键一个位置） */
        float x = lpX, y = lpY;
        if (x <= 0f && y <= 0f) {
            int[] loc = new int[2];
            anchor.getLocationOnScreen(loc);
            x = loc[0];
            y = loc[1];
        }
        java.util.List<MixerPopup.Item> items = new java.util.ArrayList<MixerPopup.Item>();
        items.add(new MixerPopup.Item(1, L.t("setRename")));
        items.add(new MixerPopup.Item(2, L.t("propsTitle")));
        MixerPopup.show(this, anchor, x, y, items, new MixerPopup.OnPick() {
            @Override public void onPick(int which) {
                if (which == 1) renameSource(id);
                else showSourceProps(id);
            }
        }, null);
    }

    /** 重命名这个源（OBS 里改名只影响显示名，不动实例本身） */
    /**
     * OBS 的 Rename：名字直接在源行里变成输入框，回车/点别处生效，
     * 返回键或 Esc 撤销——不是弹一个确认对话框。
     */
    private void renameSource(final String id) {
        renamingId = id;
        refreshSourcesPage();
        DiagLog.log("开始重命名：" + id);
    }

    /** 改名落库：写进场景的 srcNames，总线名、列表标题、混音器轨道一起换 */
    private void finishRename(String id, String text) {
        PlaylistStore ps = PlaylistStore.get(this);
        ps.setSrcName(ps.currentName(), ps.curSceneName(ps.currentName()), id, text);
        renamingId = null;
        String nm = sourceName(id);
        AudioBus.get().setSrcName(PlaylistStore.busOf(id), nm);
        DiagLog.log("源已改名：" + id + " → " + nm);
        refreshPlayList();
        refreshSourcesPage();
        syncViews();
    }

    private void cancelRename() {
        renamingId = null;
        refreshSourcesPage();
    }

    /* ---------------- 远程（camctl / 网页）动界面时的桥 ---------------- */

    /** 主界面活着就留个弱引用：camctl 切场景、选源、加曲时让界面跟着变，别只改了库、
        界面还挂着老的那一套（用户切回来看到 0 首就是这么来的） */
    private static java.lang.ref.WeakReference<MainActivity> uiRef;

    static void uiSwitchScene(final String col, final String name) {
        final MainActivity a = uiRef == null ? null : uiRef.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() { a.applyScene(col, name, true); }
        });
    }

    static void uiSelectInst(final String inst) {
        final MainActivity a = uiRef == null ? null : uiRef.get();
        if (a == null || inst == null || inst.length() == 0) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() { a.selectSource(inst); }
        });
    }

    static void uiReloadPlaylist() {
        final MainActivity a = uiRef == null ? null : uiRef.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() { a.refreshPlayList(); a.refreshSourcesPage(); }
        });
    }

    /** 在场景里切换「要编辑哪个媒体源的播放列表」：点源行就选它 */
    /**
     * OBS 的选中语义：点一行只是「选中这个源」——高亮它，播放列表面板跟着它走。
     * 不启停、不改可见性，选中本身不产生任何副作用的开关变化。
     */
    private void selectSource(String id) {
        if ("mic".equals(id)) {
            refreshSourcesPage();
            return;
        }
        if (id.equals(curInst)) { followPinned = true; refreshPlayList(); return; }
        curInst = id;
        /* 手动点过这一路 = 钉住，控制条不再自己跟去别处 */
        followPinned = true;
        try {
            PlaylistStore pE = PlaylistStore.get(this);
            pE.setEditInst(pE.currentName(), pE.curSceneName(pE.currentName()), id);
        } catch (Throwable ignored) { }
        DiagLog.log("选中源：" + sourceName(id));
        refreshPlayList();
        refreshSourcesPage();
        syncViews();
    }

    /** 源列表里那条固定的「摄像头」：永远在最底层，不参与排序/删除/隐藏 */
    private View camFixedRow(float dp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackground(PanelKit.itemBg(false, dp, PanelKit.GREY6));
        row.setPadding((int) (dp * 10), (int) (dp * 8), (int) (dp * 10), (int) (dp * 8));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = (int) (dp * 4);
        row.setLayoutParams(rlp);

        android.widget.ImageView kind = new android.widget.ImageView(this);
        kind.setImageResource(R.drawable.ic_obs_cam);
        kind.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                (int) (dp * 20), (int) (dp * 20));
        klp.rightMargin = (int) (dp * 8);
        row.addView(kind, klp);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView nm = new TextView(this);
        nm.setText(L.t("camSrc"));
        nm.setTextSize(13);
        nm.setTextColor(Color.parseColor("#D5D8DE"));
        box.addView(nm);
        TextView sub = new TextView(this);
        sub.setText(L.t("camSrcSub"));
        sub.setTextSize(10);
        sub.setTextColor(Color.parseColor("#7D8590"));
        box.addView(sub);
        row.addView(box);

        android.widget.ImageView lock = new android.widget.ImageView(this);
        lock.setImageResource(R.drawable.ic_obs_lock);
        lock.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        row.addView(lock, new LinearLayout.LayoutParams(
                (int) (dp * 16), (int) (dp * 16)));

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Toast.makeText(MainActivity.this, L.t("camSrcTip"),
                        Toast.LENGTH_SHORT).show();
            }
        });
        return row;
    }

    private View sourceRow(final String id, float dp) {
        final PlaylistStore ps = PlaylistStore.get(this);
        final boolean playing = sourceOn(id);
        final int bsrc = PlaylistStore.busOf(id);
        final AudioBus busRow = AudioBus.get();
        /* 眼睛只表示这一路「输出开没开」（OBS 里眼睛=可见），跟正在播放与否分开，
           否则点到另一个源、这一路一暂停，眼睛就莫名熄了 */
        final boolean eyeOn = "mic".equals(id) ? Mic.isOn()
                : (busRow.isOutput(bsrc) && !busRow.isMuted(bsrc));
        final boolean sel = !"mic".equals(id) && id.equals(curInst);
        final String sid = id;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        /* 照 OBS 的 QListWidget::item：选中是 --primary 底 + 1px --primary_light 描边，
           未选中跟列表底同色、无描边，不再用灰块表示选中 */
        row.setBackground(PanelKit.itemBg(sel, dp, PanelKit.GREY6));
        row.setPadding((int) (dp * 10), (int) (dp * 8), (int) (dp * 10), (int) (dp * 8));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = (int) (dp * 4);
        row.setLayoutParams(rlp);
        /* 长按任一行就能拖动排序（箭头也还在，手感和 OBS 的来源面板一样） */
        row.setTag(sid);
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                android.content.ClipData cd =
                        android.content.ClipData.newPlainText("src", sid);
                @SuppressWarnings("deprecation")
                boolean ok = v.startDrag(cd, new DragShadow(v), sid, 0);
                if (ok) Toast.makeText(MainActivity.this, L.t("plDragMoving"),
                        Toast.LENGTH_SHORT).show();
                return ok;
            }
        });

        /* 源类型图标：OBS 来源面板每个源前面都带类型图标 */
        android.widget.ImageView kind = new android.widget.ImageView(this);
        kind.setImageResource("mic".equals(id) ? R.drawable.ic_obs_mic : R.drawable.ic_obs_media);
        kind.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                (int) (dp * 20), (int) (dp * 20));
        klp.rightMargin = (int) (dp * 8);
        kind.setLayoutParams(klp);
        row.addView(kind);

        if (id.equals(renamingId)) {
            final android.widget.EditText ed = new android.widget.EditText(this);
            ed.setSingleLine(true);
            ed.setTextSize(13);
            ed.setTextColor(Color.parseColor("#D5D8DE"));
            ed.setText(sourceName(id));
            ed.setSelection(ed.getText().length());
            ed.setBackground(PanelKit.roundBg(PanelKit.GREY3, PanelKit.BORDER, dp, 3));
            ed.setPadding((int) (dp * 6), (int) (dp * 2), (int) (dp * 6), (int) (dp * 2));
            ed.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            ed.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
            ed.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            final boolean[] settled = { false };
            ed.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                @Override public boolean onEditorAction(TextView v, int actionId,
                                                        android.view.KeyEvent ev) {
                    if (settled[0]) return true;
                    settled[0] = true;
                    finishRename(sid, v.getText().toString());
                    return true;
                }
            });
            /* 点别处就走人：跟 OBS 的 inline 编辑一致，失焦即生效 */
            ed.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean has) {
                    if (!has && !settled[0]) {
                        settled[0] = true;
                        finishRename(sid, ((TextView) v).getText().toString());
                    }
                }
            });
            ed.setOnKeyListener(new View.OnKeyListener() {
                @Override public boolean onKey(View v, int code, android.view.KeyEvent e) {
                    if (e.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
                    if (code == android.view.KeyEvent.KEYCODE_ESCAPE) {
                        settled[0] = true;
                        cancelRename();
                        return true;
                    }
                    return false;
                }
            });
            row.addView(ed);
            /* 这一行正在改名：别让点击/长按再抢事件 */
            row.setClickable(false);
            row.setLongClickable(false);
            ed.post(new Runnable() {
                @Override public void run() {
                    ed.requestFocus();
                    try {
                        android.view.inputmethod.InputMethodManager imm =
                                (android.view.inputmethod.InputMethodManager) getSystemService(
                                        android.content.Context.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.showSoftInput(ed,
                                android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                    } catch (Throwable ignored) { }
                }
            });
            return row;
        }

        TextView title = new TextView(this);
        title.setText(sourceName(id));
        title.setTextColor(Color.parseColor("#D5D8DE"));
        title.setTextSize(13);
        row.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView state = new TextView(this);
        if ("mic".equals(id)) {
            state.setText(playing ? L.t("recOn") : L.t("recOff"));
        } else {
            Player prow = playerFor(id);
            int cnt = prow == null ? 0 : prow.count();
            state.setText(String.format(L.t("trackCountFmt"), cnt) + (playing ? " · " + L.t("playOn") : ""));
        }
        state.setTextColor(playing ? Color.parseColor("#8FD8FF") : PanelKit.TEXT_MUTED);
        state.setTextSize(11);
        state.setPadding((int) (dp * 6), 0, (int) (dp * 8), 0);
        row.addView(state);

        /* 眼睛位：OBS 的 visible / invisible 图标，只表示开/关，点击交给整行 */
        android.widget.ImageView eye = new android.widget.ImageView(this);
        eye.setImageResource(eyeOn ? R.drawable.ic_obs_eye_on : R.drawable.ic_obs_eye_off);
        eye.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        eye.setPadding((int) (dp * 6), (int) (dp * 6), (int) (dp * 6), (int) (dp * 6));
        eye.setLayoutParams(new LinearLayout.LayoutParams((int) (dp * 30), (int) (dp * 30)));
        /* 眼睛 = 可见性：跟 OBS 一样只管「这个源出不出东西」，不动它的播放进度。
           隐藏了它照样在播，只是不进混音、不推进流——对齐 OBS 里隐藏源不打断播放。 */
        eye.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if ("mic".equals(sid)) {
                    toggleSource("mic");
                } else {
                    AudioBus.get().setOutput(bsrc, !AudioBus.get().isOutput(bsrc));
                }
                refreshSourcesPage();
                syncViews();
            }
        });
        row.addView(eye);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                long now = android.os.SystemClock.uptimeMillis();
                if (sid.equals(lastTapId) && now - lastTapAt < 420) {
                    lastTapId = null;               /* 双击 = OBS 的双击源 → Properties */
                    showSourceProps(sid);
                    return;
                }
                lastTapId = sid;
                lastTapAt = now;
                selectSource(sid);
            }
        });
        row.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getActionMasked();
                if (a == android.view.MotionEvent.ACTION_DOWN
                        || a == android.view.MotionEvent.ACTION_MOVE) {
                    lpX = e.getRawX();
                    lpY = e.getRawY();
                }
                return false;                   /* 不吃事件，点击/长按照常 */
            }
        });

        /* 长按 = OBS 右键菜单：重命名 / 属性（属性里就是原来那张面板） */
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                showSourceMenu(v, sid);
                return true;
            }
        });
        return row;
    }

    /**
     * 源属性面板（对应 OBS 右键 → Properties）。
     * 里头每一项都直接落到 AudioBus 那一路的真实开关上，不做假选项。
     */
    /* ---------------- 源属性（照 OBS 右键 → 属性 那一页排） ---------------- */

    private void showSourceProps(final String id) {
        final float dp = getResources().getDisplayMetrics().density;
        final int src = PlaylistStore.busOf(id);
        final AudioBus bus = AudioBus.get();
        final PlaylistStore ps = PlaylistStore.get(this);
        final String inst = id;                       /* 属性是挂在这个实例上的（player / player#2…） */
        final Player pl = playerFor(id);
        final String col = ps.currentName();
        final String scene = ps.curSceneName(col);

        /* 取消要能真取消：进来先把这一页会动到的值记下来，点 Cancel 原样还回去 */
        final boolean sLoop = ps.srcFlag(col, scene, inst, "loop", true);
        final boolean sAuto = ps.srcFlag(col, scene, inst, "autoActive", false);
        final boolean sHw = ps.srcFlag(col, scene, inst, "hw", true);
        final boolean sFfOn = ps.srcFlag(col, scene, inst, "ffmpegOn", false);
        final int sTrack = ps.srcInt(col, scene, inst, "track", 0);
        final String sFf = ps.srcProp(col, scene, inst, "ffmpeg", "");
        final boolean sOut = bus.isOutput(src);
        final boolean sMon = bus.isMonitor(src);
        final boolean sMute = bus.isMuted(src);
        final float sGain = bus.gainDb(src);
        final int sSync = bus.syncMs(src);
        final android.os.Handler ffH = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable[] ffReload = new Runnable[1];

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, (int) (dp * 4), 0, 0);

        if (PlaylistStore.isMedia(id)) {
            /* ---- 播放：OBS 媒体源 Playback 那组 ---- */
            box.addView(sectionLabel(L.t("propGroupPlayback"), dp));
            box.addView(propFlag(inst, "loop", L.t("propLoop"), true, dp));
            box.addView(propFlag(inst, "autoActive", L.t("propAutoActive"), false, dp));
            TextView cnt = new TextView(this);
            cnt.setText(String.format(L.t("propSceneTracksFmt"), pl == null ? 0 : pl.count(),
                    scene));
            cnt.setTextColor(PanelKit.TEXT_MUTED);
            cnt.setTextSize(11);
            cnt.setPadding(0, (int) (dp * 2), 0, (int) (dp * 6));
            box.addView(cnt);

            /* ---- 解码：硬解 + 音轨 ---- */
            box.addView(sectionLabel(L.t("propGroupDecoding"), dp));
            box.addView(propFlag(inst, "hw", L.t("propHwDecode"), true, dp));

            final int tracks = countAudioTracks(pl == null ? "" : pl.trackPath(pl.index()));
            final TextView trackLab = new TextView(this);
            trackLab.setText(String.format(L.t("propTrackFmt"),
                    ps.srcInt(col, scene, inst, "track", 0) + 1, tracks));
            trackLab.setTextColor(Color.parseColor("#DDDDDD"));
            trackLab.setTextSize(13);
            trackLab.setPadding(0, (int) (dp * 4), 0, (int) (dp * 4));
            trackLab.setBackground(PanelKit.roundBg(PanelKit.GREY6, PanelKit.GREY6, dp, 3));
            trackLab.setPadding((int) (dp * 10), (int) (dp * 8),
                    (int) (dp * 10), (int) (dp * 8));
            trackLab.setClickable(true);
            trackLab.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    java.util.List<MixerPopup.Item> its = new java.util.ArrayList<MixerPopup.Item>();
                    for (int i = 0; i < tracks; i++) {
                        its.add(new MixerPopup.Item(10 + i,
                                String.format(L.t("propTrackItemFmt"), i + 1),
                                true, false, i == PlaylistStore.get(MainActivity.this)
                                .srcInt(PlaylistStore.get(MainActivity.this).currentName(),
                                        PlaylistStore.get(MainActivity.this)
                                                .curSceneName(PlaylistStore.get(MainActivity.this)
                                                        .currentName()),
                                        inst, "track", 0)));
                    }
                    int[] loc = new int[2];
                    v.getLocationOnScreen(loc);
                    MixerPopup.show(MainActivity.this, v, loc[0], loc[1] + v.getHeight(), its,
                            new MixerPopup.OnPick() {
                                @Override public void onPick(int id) {
                                    PlaylistStore p2 = PlaylistStore.get(MainActivity.this);
                                    String c2 = p2.currentName();
                                    String s2 = p2.curSceneName(c2);
                                    p2.setSrcProp(c2, s2, inst, "track",
                                            String.valueOf(id - 10));
                                    if (pl != null) pl.applySourceProps(
                                            p2.srcFlag(c2, s2, inst, "loop", true),
                                            p2.srcFlag(c2, s2, inst, "hw", true),
                                            p2.srcInt(c2, s2, inst, "track", 0));
                                    trackLab.setText(String.format(L.t("propTrackFmt"),
                                            id - 10 + 1, tracks));
                                    DiagLog.log("属性：音轨=" + (id - 10 + 1));
                                }
                            }, null);
                }
            });
            box.addView(trackLab);

            /* ---- 音频：输出 / 监听 / 静音 / 增益 / 同步（原来那几个） ---- */
            box.addView(sectionLabel(L.t("propGroupAudio"), dp));
            box.addView(propAudioBus(id, src, bus, dp));

            /* ---- FFmpeg 选项：OBS 媒体源最后那组 ---- */
            box.addView(sectionLabel(L.t("propGroupFfmpeg"), dp));
            final android.widget.EditText ff = new android.widget.EditText(this);
            ff.setText(ps.srcProp(col, scene, inst, "ffmpeg",
                    pl == null ? "" : pl.ffmpegOptions()));
            ff.setHint("-af \"volume=1.0\"");
            ff.setTextColor(PanelKit.TEXT);
            ff.setTextSize(12);
            ff.setHintTextColor(PanelKit.TEXT_MUTED);
            ff.setBackground(PanelKit.inputBg(dp));
            ff.setPadding((int) (dp * 8), (int) (dp * 6), (int) (dp * 8), (int) (dp * 6));
            ff.setMinLines(2);
            ff.setMaxLines(4);
            ff.setEnabled(ps.srcFlag(col, scene, inst, "ffmpegOn", false));
            ff.setAlpha(ps.srcFlag(col, scene, inst, "ffmpegOn", false) ? 1f : 0.55f);
            ff.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void afterTextChanged(android.text.Editable e) {
                    PlaylistStore p5 = PlaylistStore.get(MainActivity.this);
                    String c5 = p5.currentName();
                    String s5 = p5.curSceneName(c5);
                    String txt = e.toString().trim();
                    p5.setSrcProp(c5, s5, inst, "ffmpeg", txt);
                    if (pl != null) {
                        pl.setFfmpegOptions(txt);
                        /* 打完了再生效：停手 700ms 才重载，免得边打字边重启 */
                        if (pl.isPlayingNow()
                                && p5.srcFlag(c5, s5, inst, "ffmpegOn", false)) {
                            if (ffReload[0] != null) ffH.removeCallbacks(ffReload[0]);
                            ffReload[0] = new Runnable() {
                                @Override public void run() {
                                    if (pl != null) pl.reloadCurrent();
                                }
                            };
                            ffH.postDelayed(ffReload[0], 700);
                        }
                    }
                }
                @Override public void beforeTextChanged(CharSequence cs, int a2, int b2, int c2) { }
                @Override public void onTextChanged(CharSequence cs, int a2, int b2, int c2) { }
            });

            boolean ffHas = Ffmpeg.available(this);
            String ffVer = ffHas ? Ffmpeg.version(this) : "";
            final boolean ffOk = ffHas && ffVer.length() > 0;
            final android.widget.CheckBox ffOn = new android.widget.CheckBox(this);
            ffOn.setText(L.t("propFfmpeg"));
            ffOn.setTextColor(Color.parseColor("#DDDDDD"));
            ffOn.setTextSize(13);
            ffOn.setChecked(ps.srcFlag(col, scene, inst, "ffmpegOn", false));
            PanelKit.obsCheck(ffOn, dp);
            if (!ffOk) {
                ffOn.setEnabled(false);
                ff.setEnabled(false);
            }
            ffOn.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                    ff.setEnabled(on);
                    PlaylistStore p3 = PlaylistStore.get(MainActivity.this);
                    String c3 = p3.currentName();
                    String s3 = p3.curSceneName(c3);
                    p3.setSrcFlag(c3, s3, inst, "ffmpegOn", on);
                    ff.setAlpha(on ? 1f : 0.55f);
                    if (pl != null) {
                        pl.applySourceProps(
                                p3.srcFlag(c3, s3, inst, "loop", true),
                                p3.srcFlag(c3, s3, inst, "hw", true),
                                p3.srcInt(c3, s3, inst, "track", 0),
                                on);
                        /* 当场重载这一首：不然继续用老解码链路，听起来「一模一样」 */
                        if (pl.isPlayingNow()) pl.reloadCurrent();
                    }
                    DiagLog.log("属性：自定义 FFmpeg 选项=" + on);
                }
            });
            /* 先「使用下列…」再填，跟 OBS 的读法一致 */
            box.addView(ffOn);
            box.addView(ff, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView ffHint = new TextView(this);
            ffHint.setText(L.t("propFfmpegHint"));
            ffHint.setTextColor(PanelKit.TEXT_MUTED);
            ffHint.setTextSize(10);
            ffHint.setPadding(0, (int) (dp * 6), 0, 0);
            box.addView(ffHint);

            /* 引擎状态：跟 OBS 属性页底部那行提示等价，告诉用户这串参数到底谁在跑 */
            TextView ffState = new TextView(this);
            if (ffOk) {
                ffState.setText(L.t("propFfmpegEngine") + "：" + ffVer);
                ffState.setTextColor(PanelKit.TEXT_MUTED);
            } else if (ffHas) {
                /* 文件在但跑不起来：多半是 exec 被系统拒了，得让用户看见 */
                ffState.setText("⚠ " + L.t("propFfmpegBroken"));
                ffState.setTextColor(PanelKit.PRIMARY);
            } else {
                ffState.setText("⚠ " + L.t("propFfmpegMissing"));
                ffState.setTextColor(PanelKit.PRIMARY);
            }
            ffState.setTextSize(10);
            ffState.setPadding(0, (int) (dp * 4), 0, 0);
            box.addView(ffState);
        } else {
            /* ---- 麦克风源：设备 + 音频 ---- */
            box.addView(sectionLabel(L.t("propGroupDevice"), dp));
            TextView dev = new TextView(this);
            String desc = Mic.describe();
            dev.setText(desc.length() == 0 ? L.t("micOffDesc") : desc);
            dev.setTextColor(PanelKit.TEXT_MUTED);
            dev.setTextSize(11);
            dev.setPadding(0, 0, 0, (int) (dp * 6));
            box.addView(dev);

            box.addView(sectionLabel(L.t("propGroupAudio"), dp));
            box.addView(propAudioBus(id, src, bus, dp));
        }

        new ObsDialog(this)
                .setTitle(L.t("propsTitle") + " \u00b7 " + sourceName(id))
                .setView(box)
                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        /* 打了字还没到点就点 OK：立刻按新选项重载，不留到 700ms 后 */
                        if (ffReload[0] != null) {
                            ffH.removeCallbacks(ffReload[0]);
                            Runnable r = ffReload[0];
                            ffReload[0] = null;
                            r.run();
                        }
                        playPropSync();     /* 把这一页的配置灌给播放器 */
                        syncViews();
                    }
                })
                .setNegativeButton(L.t("cancel"),
                        new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        /* Cancel 就该什么都不改：把进来时记下的值全部还回去，并让播放器按旧值重来 */
                        if (ffReload[0] != null) {
                            ffH.removeCallbacks(ffReload[0]);
                            ffReload[0] = null;
                        }
                        ps.setSrcFlag(col, scene, inst, "loop", sLoop);
                        ps.setSrcFlag(col, scene, inst, "autoActive", sAuto);
                        ps.setSrcFlag(col, scene, inst, "hw", sHw);
                        ps.setSrcProp(col, scene, inst, "track", String.valueOf(sTrack));
                        ps.setSrcFlag(col, scene, inst, "ffmpegOn", sFfOn);
                        ps.setSrcProp(col, scene, inst, "ffmpeg", sFf);
                        AudioBus bx = AudioBus.get();
                        bx.setOutput(src, sOut);
                        bx.setMonitor(src, sMon);
                        bx.setMuted(src, sMute);
                        bx.setGainDb(src, sGain);
                        bx.setSyncMs(src, sSync);
                        if (pl != null) {
                            playPropSync();
                            if (pl.isPlayingNow()) pl.reloadCurrent();
                        }
                        DiagLog.log("属性：" + sourceName(id) + " 取消，已还原");
                        syncViews();
                    }
                })
                .show();
    }

    /** 音轨下拉用的：这个文件里有几条音轨 */
    private int countAudioTracks(String path) {
        if (path == null || path.length() == 0) return 1;
        android.media.MediaExtractor ex = new android.media.MediaExtractor();
        try {
            ex.setDataSource(path);
            int n = 0;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String m = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) n++;
            }
            return Math.max(1, n);
        } catch (Throwable t) {
            return 1;
        } finally {
            try { ex.release(); } catch (Throwable ignored) { }
        }
    }

    /** 一个属性复选：勾了就写回当前场景的源配置，并让 Player 立刻按新配置来 */
    private View propFlag(final String srcId, final String key, String label, boolean def,
                          float dp) {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String c0 = ps.currentName();
        final String s0 = ps.curSceneName(c0);
        final android.widget.CheckBox cb = new android.widget.CheckBox(this);
        cb.setText(label);
        cb.setTextColor(Color.parseColor("#DDDDDD"));
        cb.setTextSize(13);
        cb.setChecked(ps.srcFlag(c0, s0, srcId, key, def));
        PanelKit.obsCheck(cb, dp);
        cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                PlaylistStore p = PlaylistStore.get(MainActivity.this);
                String c = p.currentName();
                String sc = p.curSceneName(c);
                p.setSrcFlag(c, sc, srcId, key, on);
                if ("player".equals(srcId)) {
                    if (player != null) player.applySourceProps(
                            p.srcFlag(c, sc, "player", "loop", true),
                            p.srcFlag(c, sc, "player", "hw", true),
                            p.srcInt(c, sc, "player", "track", 0));
                }
                DiagLog.log("属性：" + sourceName(srcId) + " " + key + "=" + on);
            }
        });
        return cb;
    }

    /** 音频那组：输出 / 监听 / 静音 / 增益 / 同步（原属性框里的东西，原样搬进来） */
    private View propAudioBus(final String id, final int src, final AudioBus bus, float dp) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        final android.widget.CheckBox cbOut = new android.widget.CheckBox(this);
        cbOut.setText(L.t("propOutput"));
        cbOut.setTextColor(Color.parseColor("#DDDDDD"));
        cbOut.setTextSize(13);
        cbOut.setChecked(bus.isOutput(src));
        PanelKit.obsCheck(cbOut, dp);
        cbOut.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                AudioBus.get().setOutput(src, on);
                DiagLog.log("属性：" + sourceName(id) + " 输出=" + on);
            }
        });
        box.addView(cbOut);

        final android.widget.CheckBox cbMon = new android.widget.CheckBox(this);
        cbMon.setText(L.t("propMonitor"));
        cbMon.setTextColor(Color.parseColor("#DDDDDD"));
        cbMon.setTextSize(13);
        cbMon.setChecked(bus.isMonitor(src));
        PanelKit.obsCheck(cbMon, dp);
        cbMon.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                AudioBus.get().setMonitor(src, on);
                if (on && src == AudioBus.MIC) {
                    Toast.makeText(MainActivity.this, L.t("micMonitorWarn"), Toast.LENGTH_LONG).show();
                }
                DiagLog.log("属性：" + sourceName(id) + " 监听=" + on);
            }
        });
        box.addView(cbMon);

        final android.widget.CheckBox cbMute = new android.widget.CheckBox(this);
        cbMute.setText(L.t("propMute"));
        cbMute.setTextColor(Color.parseColor("#DDDDDD"));
        cbMute.setTextSize(13);
        cbMute.setChecked(bus.isMuted(src));
        PanelKit.obsCheck(cbMute, dp);
        cbMute.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                AudioBus.get().setMuted(src, on);
                DiagLog.log("属性：" + sourceName(id) + " 静音=" + on);
            }
        });
        box.addView(cbMute);

        TextView gainLab = new TextView(this);
        gainLab.setText(L.t("propGain") + "：" + String.format(java.util.Locale.US, "%+.1f dB",
                bus.gainDb(src)));
        gainLab.setTextColor(PanelKit.TEXT_MUTED);
        gainLab.setTextSize(12);
        gainLab.setPadding(0, (int) (dp * 12), 0, (int) (dp * 4));
        box.addView(gainLab);
        final TextView gainVal = gainLab;

        SliderBar gainBar = new SliderBar(this);
        gainBar.setMax(1000);
        int gp = (int) ((bus.gainDb(src) - AudioBus.GAIN_MIN_DB)
                / (AudioBus.GAIN_MAX_DB - AudioBus.GAIN_MIN_DB) * 1000f);
        gainBar.setProgress(Math.max(0, Math.min(1000, gp)));
        gainBar.setOnChange(new SliderBar.OnChange() {
            @Override public void onProgress(int p, boolean fromUser) {
                float db = AudioBus.GAIN_MIN_DB
                        + (AudioBus.GAIN_MAX_DB - AudioBus.GAIN_MIN_DB) * p / 1000f;
                if (fromUser) AudioBus.get().setGainDb(src, db);
                gainVal.setText(L.t("propGain") + "：" + String.format(java.util.Locale.US, "%+.1f dB", db));
            }
            @Override public void onStart() { }
            @Override public void onStop() { }
        });
        box.addView(gainBar);

        TextView syncLab = new TextView(this);
        syncLab.setText(L.t("propSync") + "：" + bus.syncMs(src) + " ms");
        syncLab.setTextColor(PanelKit.TEXT_MUTED);
        syncLab.setTextSize(12);
        syncLab.setPadding(0, (int) (dp * 12), 0, (int) (dp * 4));
        box.addView(syncLab);
        final TextView syncVal = syncLab;

        SliderBar syncBar = new SliderBar(this);
        syncBar.setMax(500);
        syncBar.setProgress(Math.max(0, Math.min(500, bus.syncMs(src))));
        syncBar.setOnChange(new SliderBar.OnChange() {
            @Override public void onProgress(int p, boolean fromUser) {
                if (fromUser) AudioBus.get().setSyncMs(src, p);
                syncVal.setText(L.t("propSync") + "：" + p + " ms");
            }
            @Override public void onStart() { }
            @Override public void onStop() { }
        });
        box.addView(syncBar);
        return box;
    }

    /** 播放列表页顶部点一下：在这个场景的多个媒体源之间切换（OBS 里就是选中哪个源就编辑哪个） */
    private void pickCurInst() {
        PlaylistStore ps = PlaylistStore.get(this);
        final String col = ps.currentName();
        final String scene = ps.curSceneName(col);
        final java.util.List<String> media = new java.util.ArrayList<String>();
        for (String id : ps.sourcesOf(col, scene)) if (PlaylistStore.isMedia(id)) media.add(id);
        if (media.size() <= 1) {
            Toast.makeText(this, "这个场景只有一个媒体源：到「播放源」页点 + 再加一个",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[media.size()];
        for (int i = 0; i < media.size(); i++) {
            Player p = playerFor(media.get(i));
            labels[i] = sourceName(media.get(i)) + " · " + (p == null ? 0 : p.count()) + " 首";
        }
        new ObsDialog(this)
                .setTitle(L.t("srcEdit"))
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        curInst = media.get(which);
                        try {
                            PlaylistStore pE2 = PlaylistStore.get(MainActivity.this);
                            String cE = pE2.currentName();
                            pE2.setEditInst(cE, pE2.curSceneName(cE), curInst);
                        } catch (Throwable ignored) { }
                        DiagLog.log("播放列表正在编辑：" + sourceName(curInst));
                        refreshPlayList();
                        refreshSourcesPage();
                        rebuildAudio();
                        syncViews();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 打开内置媒体选择器：song=true 选单曲，false 选文件夹 */
    private void pickMediaIn(boolean song) {
        try {
            Intent it = new Intent(this, PickMediaActivity.class);
            it.putExtra(PickMediaActivity.EXT_MODE, song ? "song" : "folder");
            /* 起点跟命令弹窗的 pwd 走：cd 到哪个目录，追加音频就从哪个目录开 */
            String start = cmdCwdNow();
            if (!new java.io.File(start).isDirectory()) start = mediaDirNow();
            it.putExtra(PickMediaActivity.EXT_START, start);
            startActivityForResult(it, song ? REQ_PICK_SONG : REQ_PICK_DIR);
        } catch (Throwable t) {
            Toast.makeText(this, L.t("pickUiFail") + t, Toast.LENGTH_LONG).show();
        }
    }

    /** 把一批路径加进当前场景的播放列表；有重复的先问一次（用户选的就是「弹框问我一次」） */
    private void appendToScene(final java.util.List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            Toast.makeText(this, L.t("appendEmpty"), Toast.LENGTH_SHORT).show();
            return;
        }
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String scene = ps.curSceneName(col);
        java.util.List<String> cur = ps.tracksOf(col, scene, curInst);
        int dup = 0;
        for (String p : paths) if (cur.contains(p)) dup++;
        if (dup == 0) { commitAppend(paths, false); return; }
        new ObsDialog(this)
                .setTitle(String.format(L.t("appendDupTitle"), dup))
                .setPositiveButton(L.t("appendAddAll2"),
                        new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        commitAppend(paths, true);
                    }
                })
                .setNeutralButton(L.t("appendSkipDup"),
                        new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        commitAppend(paths, false);
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 真正落库 + 播放器队列尾部追加（不打断正在放的那首） */
    private void commitAppend(java.util.List<String> paths, boolean allowDup) {
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String scene = ps.curSceneName(col);
        int before = ps.tracksOf(col, scene, curInst).size();
        int add = ps.appendTracks(col, scene, curInst, paths, allowDup);
        java.util.List<String> after = ps.tracksOf(col, scene, curInst);
        Player pl3 = playerFor(curInst);
        if (pl3 != null && add > 0) {
            java.util.List<java.io.File> newly = new java.util.ArrayList<java.io.File>();
            for (int i = before; i < after.size(); i++) newly.add(new java.io.File(after.get(i)));
            pl3.appendQueue(newly, true);
        }
        try { ps.setEditInst(col, scene, curInst); } catch (Throwable ignored) { }
        int skipped = paths.size() - add;
        Toast.makeText(this, String.format(L.t("appendDone"), add, skipped),
                Toast.LENGTH_SHORT).show();
        refreshPlayList();
        syncViews();
    }

    /** 扫文件夹里的音视频；递归时连子目录一起 */
    private void appendFolder(final String folder, final boolean recurse) {
        final java.util.List<String> out = new java.util.ArrayList<String>();
        new Thread(new Runnable() {
            @Override public void run() {
                scanFolder(new java.io.File(folder), recurse, out, 0);
                final java.util.List<String> got = out;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (got.isEmpty()) {
                            Toast.makeText(MainActivity.this, L.t("appendEmpty"),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        appendToScene(got);
                    }
                });
            }
        }, "append-scan").start();
    }

    /* ---------------- 命令弹窗：一行命令批量递归「加壳」 ---------------- */

    private String cmdLast = "";
    private String cmdCwd = "";        /* 命令弹窗的当前目录，跟 Termux 的 pwd 一个意思 */
    private String cmdPrev = "";       /* cd - 回上一个用的 */

    /** 当前目录：没设过就用曲库目录；设过但已经不在了就退回曲库目录。
        追加本地音频页面的当前目录就是同一个 key（acl/cmd_cwd），那边点进点出目录这里跟着变 */
    private String cmdCwdNow() {
        String s = null;
        try {
            s = getSharedPreferences("acl", MODE_PRIVATE).getString("cmd_cwd", "");
        } catch (Throwable ignored) { }
        if (s != null && s.length() > 0 && new java.io.File(s).isDirectory()) {
            cmdCwd = s;
            return s;
        }
        if (cmdCwd.length() > 0 && new java.io.File(cmdCwd).isDirectory()) return cmdCwd;
        cmdCwd = mediaDirNow();
        return cmdCwd;
    }

    private void setCmdCwd(String p) {
        cmdPrev = cmdCwdNow();
        cmdCwd = p;
        try {
            getSharedPreferences("acl", MODE_PRIVATE).edit()
                    .putString("cmd_cwd", cmdCwd)
                    .putString("cmd_cwd_prev", cmdPrev).apply();
        } catch (Throwable ignored) { }
    }

    private String cmdPrevNow() {
        if (cmdPrev.length() > 0) return cmdPrev;
        try {
            String s = getSharedPreferences("acl", MODE_PRIVATE).getString("cmd_cwd_prev", "");
            if (s != null) cmdPrev = s;
        } catch (Throwable ignored) { }
        return cmdPrev;
    }

    /** 空目录参数落在这里：播放器的曲库目录，没设就用配置里的 */
    private String mediaDirNow() {
        try {
            if (player != null && player.dirValue().length() > 0) return player.dirValue();
            return cfg.playerDir();
        } catch (Throwable t) {
            return "/sdcard";
        }
    }

    private void showCmdBar() {
        final android.widget.EditText ed = new android.widget.EditText(this);
        ed.setSingleLine(true);
        ed.setTextSize(14);
        ed.setTypeface(android.graphics.Typeface.MONOSPACE);
        ed.setHint(L.t("cmdHint"));
        if (cmdLast.length() > 0) {
            ed.setText(cmdLast);
            ed.setSelection(ed.getText().length());
        }
        new ObsDialog(this)
                .setTitle(L.t("cmdTitle"))
                .setMessage(L.t("cmdHelp") + "\n\n" + cmdCwdNow())
                .setView(ed)
                .setPositiveButton(L.t("cmdRun"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        runCmd(ed.getText().toString());
                    }
                })
                .setNeutralButton(L.t("cmdHelpBtn"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        showCmdHelp();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void showCmdHelp() {
        new ObsDialog(this)
                .setTitle(L.t("cmdHelpTitle"))
                .setMessage(CmdBar.help())
                .setPositiveButton(L.t("ok"), null)
                .show();
    }

    private void runCmd(final String line) {
        /* find … -exec <外部命令> { } ; 是「找到并执行」，先把这种拦下来真跑一遍 */
        String bare = line == null ? "" : line.trim();
        if (bare.startsWith(":")) bare = bare.substring(1).trim();
        if (CmdBar.hasRealExec(bare)) { runFindExec(bare); return; }

        final CmdBar.Cmd c = CmdBar.parse(line);
        if (c.error != null) {
            String msg = c.error.length() == 0 ? L.t("cmdEmpty")
                    : String.format(L.t("cmdUnknown"), c.error);
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            return;
        }
        if (c.isHelp()) { showCmdHelp(); return; }

        /* pwd：把当前目录直接吐出来 */
        if (c.isPwd()) {
            Toast.makeText(this, String.format(L.t("cmdCdOk"), cmdCwdNow()), Toast.LENGTH_LONG).show();
            return;
        }
        /* cd：切目录（cd .. / cd - / cd 空 都按 Termux 的语义） */
        if (c.isCd()) {
            String here = cmdCwdNow();
            String arg = c.arg == null ? "" : c.arg.trim();
            String target;
            if (arg.equals("-")) {
                String prev = cmdPrevNow();
                if (prev.length() == 0 || !new java.io.File(prev).isDirectory()) {
                    Toast.makeText(this, L.t("cmdNoPrev"), Toast.LENGTH_LONG).show();
                    return;
                }
                target = prev;
            } else if (arg.length() == 0) {
                target = CmdBar.home();
            } else {
                target = CmdBar.norm(CmdBar.resolve(arg, here));
            }
            java.io.File nf = new java.io.File(target);
            if (!nf.isDirectory()) {
                Toast.makeText(this, String.format(L.t("cmdBadDir"), target), Toast.LENGTH_LONG).show();
                return;
            }
            setCmdCwd(CmdBar.norm(nf));
            cmdLast = line.trim();
            Toast.makeText(this, String.format(L.t("cmdCdOk"), cmdCwd), Toast.LENGTH_SHORT).show();
            return;
        }
        /* ls：列目录，目录名带 / */
        if (c.isLs()) {
            final java.io.File d = CmdBar.resolve(c.arg, cmdCwdNow());
            if (d == null || !d.isDirectory()) {
                Toast.makeText(this, String.format(L.t("cmdBadDir"),
                        c.arg.length() == 0 ? cmdCwdNow() : c.arg), Toast.LENGTH_LONG).show();
                return;
            }
            cmdLast = line.trim();
            new Thread(new Runnable() {
                @Override public void run() {
                    final java.util.List<String> names = CmdBar.lsList(d);
                    final String path = CmdBar.norm(d);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (names == null) {
                                Toast.makeText(MainActivity.this,
                                        String.format(L.t("cmdLsDenied"), path), Toast.LENGTH_LONG).show();
                                return;
                            }
                            StringBuilder b = new StringBuilder(path).append("\n\n");
                            if (names.isEmpty()) {
                                b.append(L.t("cmdLsEmpty"));
                            } else {
                                int cap = 60;
                                for (int i = 0; i < names.size() && i < cap; i++) {
                                    if (i > 0) b.append("\n");
                                    b.append(names.get(i));
                                }
                                if (names.size() > cap)
                                    b.append("\n").append(String.format(L.t("cmdLsMore"), names.size() - cap));
                            }
                            new ObsDialog(MainActivity.this)
                                    .setTitle(L.t("cmdLsTitle"))
                                    .setMessage(b.toString())
                                    .setPositiveButton(L.t("ok"), null)
                                    .show();
                        }
                    });
                }
            }, "cmd-ls").start();
            return;
        }

        /* gnu：整串参数交给随包编进来的 GNU find，借 Termux 通道跑；
           输出里存在的文件就是候选，跟 add 一样追加进当前场景 */
        if (c.isGnu()) {
            cmdLast = line.trim();
            final String cwd = cmdCwdNow();
            Toast.makeText(this, L.t("cmdGnuRunning"), Toast.LENGTH_SHORT).show();
            new Thread(new Runnable() {
                @Override public void run() {
                    final StringBuilder why = new StringBuilder();
                    final String out = GnuFind.run(MainActivity.this, cwd, c.arg, why);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (out == null) {
                                Toast.makeText(MainActivity.this,
                                        String.format(L.t("cmdGnuFail"), why.toString()),
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                            java.util.List<String> got = new java.util.ArrayList<String>();
                            String note = "";
                            for (String s : out.split("\n")) {
                                s = s.trim();
                                if (s.length() == 0) continue;
                                if (s.startsWith("find:") || s.startsWith("GNUPUT")) {
                                    if (note.length() == 0) note = s;
                                    continue;
                                }
                                java.io.File f = s.startsWith("/")
                                        ? new java.io.File(s) : new java.io.File(cwd, s);
                                if (f.isFile()) got.add(CmdBar.norm(f));
                            }
                            DiagLog.log("gnu：" + line.trim() + " → " + got.size() + " 个文件");
                            if (got.isEmpty()) {
                                Toast.makeText(MainActivity.this,
                                        note.length() == 0 ? L.t("cmdNoMatch")
                                                : String.format(L.t("cmdGnuFail"), note),
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                            appendToScene(got);
                        }
                    });
                }
            }, "cmd-gnu").start();
            return;
        }

        final java.util.List<java.io.File> dirs = new java.util.ArrayList<java.io.File>();
        for (String p : c.dirs) {
            String use = p.length() == 0 ? cmdCwdNow() : p;
            java.io.File f = CmdBar.resolve(use, cmdCwdNow());
            if (f == null || !f.exists() || !f.isDirectory()) {
                Toast.makeText(this, String.format(L.t("cmdBadDir"), use), Toast.LENGTH_LONG).show();
                return;
            }
            dirs.add(f);
        }
        cmdLast = line.trim();
        new Thread(new Runnable() {
            @Override public void run() {
                final java.util.List<String> got = new java.util.ArrayList<String>();
                for (java.io.File f : dirs) CmdBar.scan(c, f, got);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (got.isEmpty()) {
                            Toast.makeText(MainActivity.this, L.t("cmdNoMatch"),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (c.isScan()) { showCmdResult(got); return; }
                        DiagLog.log("命令：" + line.trim() + " → 扫到 " + got.size() + " 个");
                        appendToScene(got);
                    }
                });
            }
        }, "cmd-scan").start();
    }

    /** -exec 真执行：整段交给随包 GNU find，命令由它 execvp 逐个跑，输出用对话框给人看 */
    private void runFindExec(final String line) {
        final String args = CmdBar.findArgs(line);
        final String cwd = cmdCwdNow();
        Toast.makeText(this, L.t("cmdGnuRunning"), Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder why = new StringBuilder();
                final String out = GnuFind.runFindExec(MainActivity.this, cwd, line, why);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (out == null) {
                            Toast.makeText(MainActivity.this,
                                    String.format(L.t("cmdGnuFail"), why.toString()),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        StringBuilder s = new StringBuilder();
                        int n = 0;
                        for (String x : out.split("\n")) {
                            if (x.trim().length() == 0) continue;
                            if (s.length() > 6000) { s.append("…\n"); break; }
                            s.append(x).append('\n');
                            n++;
                        }
                        if (n == 0) s.append(L.t("cmdNoMatch"));
                        new ObsDialog(MainActivity.this)
                                .setTitle(L.t("cmdExecTitle"))
                                .setMessage(s.toString())
                                .setPositiveButton(L.t("ok"), null)
                                .show();
                        DiagLog.log("find -exec " + args + " → " + n + " 行");
                    }
                });
            }
        }, "cmd-exec").start();
    }

    private void showCmdResult(java.util.List<String> got) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < got.size() && i < 8; i++) {
            s.append(new java.io.File(got.get(i)).getName()).append('\n');
        }
        if (got.size() > 8) s.append("…\n");
        new ObsDialog(this)
                .setTitle(L.t("cmdScanTitle"))
                .setMessage(String.format(L.t("cmdScanFmt"), got.size(), s.toString()))
                .setPositiveButton(L.t("ok"), null)
                .show();
    }

    private static final String[] MEDIA_EXT = {
        ".mp3", ".m4a", ".aac", ".wav", ".ogg", ".oga", ".flac", ".opus",
        ".mp4", ".m4v", ".mkv", ".webm", ".3gp", ".ts"
    };

    private static void scanFolder(java.io.File d, boolean recurse, java.util.List<String> out, int depth) {
        if (d == null || depth > 8 || out.size() > 5000) return;
        java.io.File[] fs = d.listFiles();
        if (fs == null) return;
        java.util.Arrays.sort(fs, new java.util.Comparator<java.io.File>() {
            @Override public int compare(java.io.File a, java.io.File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (java.io.File f : fs) {
            if (f.isDirectory()) {
                if (recurse) scanFolder(f, true, out, depth + 1);
                continue;
            }
            String n = f.getName().toLowerCase();
            for (String e : MEDIA_EXT) {
                if (n.endsWith(e)) {
                    if (f.length() > 0) out.add(f.getAbsolutePath());
                    break;
                }
            }
        }
    }

    /** 把当前场景的媒体源属性灌给 Player（切场景、改属性之后调） */
    private void playPropSync() {
        if (player == null) return;
        PlaylistStore p = PlaylistStore.get(this);
        String c = p.currentName();
        String sc = p.curSceneName(c);
        player.applySourceProps(
                p.srcFlag(c, sc, "player", "loop", true),
                p.srcFlag(c, sc, "player", "hw", true),
                p.srcInt(c, sc, "player", "track", 0),
                p.srcFlag(c, sc, "player", "ffmpegOn", false));
        player.setFfmpegOptions(p.srcProp(c, sc, "player", "ffmpeg", ""));
    }

    /** 启用/停用某个源（都是真的动到那一路，不是只改个标记） */
    private void toggleSource(String id) {
        if ("mic".equals(id)) {
            if (Mic.isOn()) {
                Mic.stopAll();
                PlaylistStore psM = PlaylistStore.get(this);
                psM.setMic(psM.currentName(), false);   /* 集合级设备状态：用户关过 */
                DiagLog.log("播放源：麦克风停用");
                return;
            }
            if (Build.VERSION.SDK_INT >= 23
                    && checkSelfPermission("android.permission.RECORD_AUDIO")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                PermAsk.ask(MainActivity.this, "android.permission.RECORD_AUDIO",
                        L.t("permMicBody"), 4);
                return;
            }
            Mic.get().start(MainActivity.this);
            PlaylistStore psM2 = PlaylistStore.get(this);
            psM2.setMic(psM2.currentName(), true);      /* 集合级设备状态：用户开过 */
            DiagLog.log("播放源：麦克风启用");
            return;
        }
        final Player pl = playerFor(id);
        final String nm = sourceName(id);
        if (pl.isPlayingNow()) {
            pl.pause();
            DiagLog.log("播放源：" + nm + " 停用");
        } else if (pl.count() > 0) {
            pl.resume();
            DiagLog.log("播放源：" + nm + " 启用");
        } else {
            pl.play(-1);
            DiagLog.log("播放源：" + nm + " 启动");
        }
        if ("player".equals(id)) {
            playerPlaying = pl.isPlayingNow();
            playerHasTrack = pl.count() > 0;
            if (playBtn != null) {
                applyPlayIcon();
            }
        }
    }

    /** + ：把还没加入的源加进当前场景 */
    private void addSource() {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String cur = ps.currentName();
        final String scene = ps.curSceneName(cur);
        final java.util.List<String> srcs = ps.sourcesOf(cur, scene);
        final java.util.List<String> can = new java.util.ArrayList<String>();
        /* 媒体源可以重复加：每加一次自动编号成「播放器 2」「播放器 3」 */
        can.add("player");
        /* 录音设备这一项常驻。以前它只在「场景里还没有麦克风」时才列出来，
           场景一旦挂了一路麦克风，添加源里就整项消失，看起来像被删掉了 ——
           现在照旧列着，只是标上「已在场景」，点它给一句提示，不再让人猜 */
        final boolean hasMic = srcs.contains("mic");
        can.add("mic");
        final String[] labels = new String[can.size()];
        for (int i = 0; i < can.size(); i++) {
            String base = can.get(i);
            if ("mic".equals(base)) {
                /* 跟「设置 · 音频」里那一行同一个说法（录音设备（麦克风）），
                   以前这里只写「麦克风」，找「录音设备」的人会以为这一项不见了 */
                labels[i] = L.t("devAudio") + (hasMic ? "（已在场景）" : "");
                continue;
            }
            int slot = 1;
            while (srcs.contains(slot == 1 ? "player" : "player#" + slot)) slot++;
            labels[i] = slot == 1 ? L.t("srcPlayer")
                    : L.t("srcPlayer") + " " + slot;      /* OBS 的 Media player 2 */
        }
        new ObsDialog(this)
                .setTitle(L.t("srcAdd"))
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        /* 麦克风一个场景只能挂一路：已经有了就说清楚，别悄悄什么都不做 */
                        if ("mic".equals(can.get(which)) && hasMic) {
                            Toast.makeText(MainActivity.this,
                                    L.t("srcMicAlready"), Toast.LENGTH_LONG).show();
                            return;
                        }
                        String got = ps.addSource(cur, scene, can.get(which));
                        if (got == null) {
                            Toast.makeText(MainActivity.this, L.t("srcAddNone"),
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (PlaylistStore.isMedia(got)) {
                            /* 建出这一路的播放器并继承主路的监听/输出，加完就听得到 */
                            playerFor(got);
                        }
                        applyScene(cur, scene, true);
                        if (PlaylistStore.isMedia(got)) {
                            /* 刚加的这一路直接成为编辑源（OBS 里新增源就是选中它）：
                               空轨道也能立刻往里加歌，不会再被「这一路没曲目」抢回主路，
                               更不会因为 applyScene 重装队列把正在放的歌从头来过 */
                            curInst = got;
                            followPinned = true;
                            try {
                                PlaylistStore pS = PlaylistStore.get(MainActivity.this);
                                pS.setEditInst(cur, scene, got);
                            } catch (Throwable ignored) { }
                            refreshPlayList();
                            refreshSourcesPage();
                        }
                        DiagLog.log("源已添加：" + sourceName(got));
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** − ：把最后一个源从场景里移掉（播放器源不会被移掉） */
    private void removeSource() {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String cur = ps.currentName();
        final String scene = ps.curSceneName(cur);
        final java.util.List<String> srcs = ps.sourcesOf(cur, scene);
        if (srcs.size() <= 1) {
            Toast.makeText(this, L.t("srcKeepPlayer"), Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[srcs.size()];
        for (int i = 0; i < srcs.size(); i++) labels[i] = sourceName(srcs.get(i));
        new ObsDialog(this)
                .setTitle(L.t("srcRemove"))
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        String id = srcs.get(which);
                        ps.removeSource(cur, scene, id);
                        Player p = players.remove(id);
                        if (p != null) p.stop();
                        if (id.equals(curInst)) curInst = ps.firstMediaInst(cur, scene);
                        applyScene(cur, scene, true);
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** ↑ ↓ ：源顺序 */
    /** ↑ ↓ ：把**选中的那一条**在场景里挪一位（之前是死换前两条，选谁都没用） */
    private void moveSource(int delta) {
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        String scene = ps.curSceneName(col);
        java.util.List<String> srcs = ps.sourcesOf(col, scene);
        if (srcs.size() < 2) return;
        int idx = srcs.indexOf(curInst);
        if (idx < 0) {
            Toast.makeText(this, "先在源列表里点一条再挪", Toast.LENGTH_SHORT).show();
            return;
        }
        int to = Math.max(0, Math.min(srcs.size() - 1, idx + delta));
        if (to == idx) return;
        srcs.add(to, srcs.remove(idx));
        ps.setSources(col, scene, srcs);
        DiagLog.log("源上移下移：" + curInst + " " + idx + " → " + to);
        syncViews();
    }

    /** 场景面板的一行：场景名 + 这个场景挂了几路源，当前场景高亮 */
    private View sceneRow(final String name, boolean active, float dp) {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String col = ps.currentName();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackground(active
                ? PanelKit.itemBg(true, dp, 0)
                : PanelKit.itemBg(false, dp, PanelKit.GREY6));
        row.setPadding((int) (dp * 10), (int) (dp * 8), (int) (dp * 10), (int) (dp * 8));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = (int) (dp * 4);
        row.setLayoutParams(rlp);

        TextView title = new TextView(this);
        title.setText(name);
        title.setTextColor(PanelKit.TEXT);
        title.setTextSize(13);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        java.util.List<String> srcs = ps.sourcesOf(col, name);
        TextView info = new TextView(this);
        info.setText(String.format(L.t("srcCountFmt"), srcs.size()));
        info.setTextColor(PanelKit.TEXT_MUTED);
        info.setTextSize(11);
        row.addView(info);

        /* 每个场景自己的「画面布局」入口：编辑这个场景里各路画面的位置大小 */
        TextView layoutBtn = new TextView(this);
        layoutBtn.setText("▦");
        layoutBtn.setTextSize(15);
        layoutBtn.setTextColor(Color.parseColor("#8FD8FF"));
        layoutBtn.setPadding((int) (dp * 10), (int) (dp * 2), (int) (dp * 4), (int) (dp * 2));
        layoutBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openLayout(col, name); }
        });
        row.addView(layoutBtn);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                applyScene(col, name);
            }
        });
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { sceneMenu(name); return true; }
        });
        return row;
    }

    /** 场景长按 = OBS 右键：重命名 / 删除 */
    private void sceneMenu(final String name) {
        new ObsDialog(this)
                .setTitle(name)
                .setItems(new String[] { L.t("sceneLayout"), L.t("propsTitle"), L.t("setRename"), L.t("sceneDel") },
                        new android.content.DialogInterface.OnClickListener() {
                            @Override public void onClick(android.content.DialogInterface d, int w) {
                                if (w == 0) openLayout(PlaylistStore.get(MainActivity.this).currentName(), name);
                                else if (w == 1) openSceneProps(name);
                                else if (w == 2) renameScene(name);
                                else delScene(name);
                            }
                        })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 打开某个场景的画面布局编辑器（不用先切到那个场景） */
    private void openLayout(String colName, String sceneName) {
        try {
            android.content.Intent it =
                    new android.content.Intent(MainActivity.this, SceneEditorActivity.class);
            it.putExtra("col", colName);
            it.putExtra("scene", sceneName);
            startActivity(it);
        } catch (Throwable t) {
            Toast.makeText(this, "打开画面布局失败：" + t, Toast.LENGTH_LONG).show();
        }
    }

    /** 场景菜单里的「属性」：打开这个场景里那个源的属性页（先切到该场景再开） */
    private void openSceneProps(String name) {
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        applyScene(col, name, true);
        java.util.List<String> srcs = ps.sourcesOf(col, name);
        if (srcs.contains("player")) showSourceProps("player");
        else if (srcs.contains("mic")) showSourceProps("mic");
        else Toast.makeText(this, L.t("srcAddNone"), Toast.LENGTH_SHORT).show();
    }

    private void applyScene(String col, String name) {
        applyScene(col, name, false);
    }

    /**
     * 切场景：换这个场景自己的播放列表（列表跟着场景走），
     * 再按它的源清单启停播放器与麦克风；集合不变。
     * force=true 用于切集合后强制重设队列（场景名可能同名但属于另一套集合）。
     */
    private void applyScene(String col, String name, boolean force) {
        PlaylistStore ps = PlaylistStore.get(this);
        String before = ps.curSceneName(col);
        if (!ps.setCurScene(col, name)) return;
        boolean switched = force || !before.equals(name);

        java.util.List<String> srcs = ps.sourcesOf(col, name);
        java.util.List<String> mediaIds = new java.util.ArrayList<String>();
        for (String id : srcs) if (PlaylistStore.isMedia(id)) mediaIds.add(id);
        boolean wantPl = !mediaIds.isEmpty();
        boolean wantMic = srcs.contains("mic");

        if (switched && player != null) {
            /* 播放列表跟着场景走：这个场景有几首就是几首，空场景就把队列清空，
               绝不沿用上一个场景的队列（也不偷偷回落到曲库目录） */
            boolean wasPlaying = player.isPlayingNow();
            /* 主实例只在场景真的挂了「播放器」时才装列表。场景里只有「播放器 2」这类追加实例时，
               主实例保持空着 —— 以前这里按「第一路」取，把 2 号的曲目灌进了主实例，
               2 号自己反倒空着，切回来就显示 0 首。 */
            boolean hasMain = mediaIds.contains("player");
            java.util.List<java.io.File> files = hasMain
                    ? sceneFiles(col, name, "player")
                    : new java.util.ArrayList<java.io.File>();
            int lost = hasMain
                    ? Math.max(0, ps.tracksOf(col, name, "player").size() - files.size()) : 0;
            boolean loopOn = ps.srcFlag(col, name, "player", "loop", true);
            boolean hwOn = ps.srcFlag(col, name, "player", "hw", true);
            int trk = ps.srcInt(col, name, "player", "track", 0);
            player.applySourceProps(loopOn, hwOn, trk,
                    ps.srcFlag(col, name, "player", "ffmpegOn", false));
            player.setFfmpegOptions(ps.srcProp(col, name, "player", "ffmpeg", ""));
            boolean autoActive = ps.srcFlag(col, name, "player", "autoActive", false);
            /* 本来就在放就接着放；勾了「源激活时自动播放」也直接从头起；
               冷启动恢复队列时不要自己出声 */
            player.setQueue(files, 0, hasMain && (wasPlaying || autoActive));
            playerPlaying = wantPl;
            DiagLog.log("切到场景 " + col + " / " + name + "：player " + files.size() + " 首"
                    + (lost > 0 ? "（" + lost + " 个文件找不到，已跳过）" : "")
                    + (hasMain ? "" : "（本场景没挂主播放器）"));
            postSyncViews();
        } else if (wantPl != playerPlaying) {
            toggleSource("player");
        }

        /* 场景里挂的每一路追加实例（播放器 2、播放器 3…）各自装自己那份列表，跟主实例无关 */
        if (switched) {
            for (String inst : mediaIds) {
                if ("player".equals(inst)) continue;
                Player pl = playerFor(inst);
                java.util.List<java.io.File> files2 = sceneFiles(col, name, inst);
                int lost2 = Math.max(0, ps.tracksOf(col, name, inst).size() - files2.size());
                pl.applySourceProps(ps.srcFlag(col, name, inst, "loop", true),
                        ps.srcFlag(col, name, inst, "hw", true),
                        ps.srcInt(col, name, inst, "track", 0),
                        ps.srcFlag(col, name, inst, "ffmpegOn", false));
                pl.setFfmpegOptions(ps.srcProp(col, name, inst, "ffmpeg", ""));
                boolean auto2 = ps.srcFlag(col, name, inst, "autoActive", false);
                pl.setQueue(files2, 0, auto2 || pl.isPlayingNow());
                DiagLog.log("场景 " + col + " / " + name + "：" + inst + " 装 " + files2.size() + " 首"
                        + (lost2 > 0 ? "（" + lost2 + " 个文件找不到）" : ""));
            }
        }
        if (switched) {
            java.util.List<String> dead = new java.util.ArrayList<String>();
            for (String k2 : players.keySet()) if (!mediaIds.contains(k2)) dead.add(k2);
            for (String k2 : dead) {
                Player p2 = players.remove(k2);
                if (p2 != null) p2.stop();
                DiagLog.log("不在本场景的播放器实例已停：" + k2);
            }
        }

        /* 麦克风：集合级设备 + 场景里的 mic 源，两个条件都成立才采集。
           目标场景没有 mic 源就直接停采集（不然表还在动、推流里还有声），
           有 mic 源且这套集合里用户开过，才恢复——没权限就保持关着，不乱弹框 */
        if (!wantMic && Mic.isOn()) {
            Mic.stopAll();
            DiagLog.log("切到场景 " + name + "：本场景没有麦克风源，已停采集");
        } else if (wantMic && !Mic.isOn() && ps.micOf(col)) {
            if (Build.VERSION.SDK_INT < 23
                    || checkSelfPermission("android.permission.RECORD_AUDIO")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                Mic.get().start(this);
                DiagLog.log("切到场景 " + name + "：恢复麦克风采集");
            }
        }
        /* 切回来别乱跳源：优先回到上次在这个场景里编辑的那一路；
           它不在这个场景、或者那一路上没有曲目，就挑真有曲目的那一路，最后才退回第一路。
           注意 switched：从只有「播放器」的场景切回来时，curInst 会停在 player（它确实挂在
           这个场景里），可曲目躺在 player#2 上 —— 那种情况下「还在本场景里」不足以说明能用，
           所以切场景一律重选一次。 */
        String storeHere = curInst == null ? "" : String.valueOf(ps.tracksOf(col, name, curInst).size());
        /* switched 里也包含 force（同场景再对账一次）。真换场景当然要重选编辑源；
           同场景的 force 只是对账，用户手动钉住的那一路（哪怕它还是空的、还没加歌）
           不能被「这一路没曲目」这条判据抢走，否则加个源、切个监听设备回来，
           正在编辑的空轨道就被换成了有歌的那一路。 */
        boolean realSwitch = !before.equals(name);
        boolean pinnedHere = followPinned && curInst != null && mediaIds.contains(curInst);
        if ((switched && realSwitch && !pinnedHere)
                || curInst == null || !mediaIds.contains(curInst)
                || (!followPinned && ps.tracksOf(col, name, curInst).isEmpty())) {
            String remember = ps.editInst(col, name);
            boolean remOk = remember.length() > 0 && mediaIds.contains(remember)
                    && !ps.tracksOf(col, name, remember).isEmpty();
            /* 头上这一路有几首、哪一路最多，先算出来：只靠「这一路非空」不够 ——
               留下了 1 首的旧路、而真正那 12 首在另一路上，就是它把界面卡在 1 首。 */
            String pick = "";
            int best = 0;
            int hereN = curInst == null ? 0 : ps.tracksOf(col, name, curInst).size();
            for (String id2 : mediaIds) {
                int c2 = ps.tracksOf(col, name, id2).size();
                if (c2 > best) { best = c2; pick = id2; }
            }
            if (remOk) {
                curInst = remember;
            } else if (best > hereN) {
                /* 别的那一路比手上这路多，就跟多的走 */
                curInst = pick;
            } else if (curInst != null && mediaIds.contains(curInst) && hereN > 0) {
                /* 手上这一路本来就是最多的，不动它 */
            } else if (remember.length() > 0 && mediaIds.contains(remember)) {
                curInst = remember;
            } else {
                curInst = best > 0 ? pick : ps.firstMediaInst(col, name);
            }
            DiagLog.log("切场景后编辑源落到：" + (curInst == null ? "player" : curInst)
                    + "（切前那一路有 " + storeHere + " 首）");
        }
        /* 老数据兜底：平铺曲目有、player 这一路的列表却是空（旧版只写了平铺），补回去。
           跟当前编辑哪一路无关：只要主实例那份是空的、平铺里有东西，就是没同步。 */
        java.util.List<String> flat = ps.tracksOf(col, name);
        if (!flat.isEmpty() && ps.tracksOf(col, name, "player").isEmpty()) {
            java.util.List<java.io.File> tobk = new java.util.ArrayList<java.io.File>();
            for (String fp : flat) tobk.add(new java.io.File(fp));
            ps.replaceTracks(col, name, "player", tobk);
            if (player != null) player.setQueue(sceneFiles(col, name, "player"), 0, false);
            DiagLog.log("场景 " + name + " 的曲目从平铺列表补回 player：" + flat.size() + " 首");
            postSyncViews();
        }
        DiagLog.log("场景源：" + col + " / " + name + "（" + srcs + "） · 编辑中：" + curInst
                + "（" + ps.tracksOf(col, name, curInst).size() + " 首）");
        syncViews();
    }

    /** 面板底下的小图标按钮（照 OBS 场景/来源 dock 底栏的 + − ↑ ↓） */
    private View toolIcon(int resId, float dp, View.OnClickListener l) {
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageResource(resId);
        iv.setScaleType(android.widget.ImageView.ScaleType.CENTER);
        iv.setBackground(PanelKit.buttonBg(dp));
        iv.setClickable(true);
        iv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                (int) (dp * 44), (int) (dp * 32));
        lp.rightMargin = (int) (dp * 6);
        iv.setLayoutParams(lp);
        return iv;
    }

    /** + ：在这个集合里新建一个场景（自带播放器源与当前队列，建完切过去） */
    private void newScene() {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String col = ps.currentName();
        final int n = ps.sceneNames(col).size() + 1;
        askText(L.t("sceneNew"), L.t("sceneNameFmt") + " " + n, new TextCb() {
            @Override public void onText(String v) {
                if (!ps.createScene(col, v)) {
                    Toast.makeText(MainActivity.this, L.t("nameBad"), Toast.LENGTH_SHORT).show();
                    return;
                }
                /* 新场景继承当前这套曲目，免得建完是空的 */
                ps.replaceTracks(col, v, player.queue());
                applyScene(col, v, true);
                Toast.makeText(MainActivity.this, L.t("sceneNewOk"), Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** − ：删当前场景（至少留一个） */
    private void delScene() {
        PlaylistStore ps = PlaylistStore.get(this);
        delScene(ps.curSceneName(ps.currentName()));
    }

    private void delScene(final String name) {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String col = ps.currentName();
        if (ps.sceneNames(col).size() <= 1) {
            Toast.makeText(this, L.t("sceneKeepOne"), Toast.LENGTH_SHORT).show();
            return;
        }
        new ObsDialog(this)
                .setMessage(String.format(L.t("delKeepOne"), name))
                .setPositiveButton(L.t("del"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        ps.removeScene(col, name);
                        applyScene(col, ps.curSceneName(col), true);
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** ↑ ↓ ：调场景顺序 */
    private void moveScene(int delta) {
        PlaylistStore ps = PlaylistStore.get(this);
        String col = ps.currentName();
        ps.moveScene(col, ps.curSceneName(col), delta);
        syncViews();
    }

    /** 长按改名（对应 OBS 双击重命名，只改集合内部的场景） */
    private void renameScene(final String name) {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String col = ps.currentName();
        askText(L.t("setRename"), name, new TextCb() {
            @Override public void onText(String v) {
                ps.renameScene(col, name, v);
                syncViews();
            }
        });
    }

    /** 切集合：换到这套集合当前选中的那个场景（播放列表 + 源一起换） */
    private void applySet(String name) {
        if (player == null || name == null) return;
        PlaylistStore ps = PlaylistStore.get(this);
        ps.setCurrent(name);
        applyScene(name, ps.curSceneName(name), true);
        DiagLog.log("切到集合：" + name);
    }

    /** 自动化切换：轮到下一套 */
    private void rotateNext() {
        PlaylistStore ps = PlaylistStore.get(this);
        if (ps.count() <= 1) return;
        String next = ps.nextName();
        if (next == null || next.equals(ps.currentName())) return;
        applySet(next);
        refreshSets();
        DiagLog.log("自动切换到集合：" + next);
    }

    private void manageSets() {
        final PlaylistStore ps = PlaylistStore.get(this);
        final String cur = ps.currentName();
        final String[] items = {
            L.t("setNew"),
            L.t("setRename"),
            L.t("setDelete"),
            L.t("setImport"),
            L.t("setExport")
        };
        new ObsDialog(this)
            .setTitle(String.format(L.t("setsTitle"), cur, ps.count()))
            .setItems(items, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    if (which == 0) {
                        askText(L.t("setNamePrompt"), cur + " " + L.t("copySuffix"), new TextCb() {
                            @Override public void onText(String v) {
                                if (!PlaylistStore.get(MainActivity.this)
                                        .create(v, player.queue())) {
                                    Toast.makeText(MainActivity.this,
                                            L.t("nameBad"), Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                refreshSets();
                            }
                        });
                    } else if (which == 1) {
                        askText(L.t("setRename"), cur, new TextCb() {
                            @Override public void onText(String v) {
                                PlaylistStore.get(MainActivity.this).rename(cur, v);
                                refreshSets();
                            }
                        });
                    } else if (which == 2) {
                        new ObsDialog(MainActivity.this)
                            .setMessage(String.format(L.t("delKeepOne"), cur))
                            .setPositiveButton(L.t("del"), new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(android.content.DialogInterface d, int w) {
                                    if (!PlaylistStore.get(MainActivity.this).remove(cur))
                                        Toast.makeText(MainActivity.this, "删不掉（只剩这一套或不存在）",
                                                Toast.LENGTH_SHORT).show();
                                    refreshSets();
                                }
                            })
                            .setNegativeButton(L.t("cancel"), null).show();
                    } else if (which == 3) {
                        m3uImportAsNewSet = true;
                        pickM3u();
                    } else {
                        exportM3u();
                    }
                }
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private interface TextCb { void onText(String v); }

    private void askText(String title, String def, final TextCb cb) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(def);
        et.setSelection(def.length());
        et.setTextColor(Color.parseColor("#E5E7EB"));
        PanelKit.themeAll(et, getResources().getDisplayMetrics().density);
        new ObsDialog(this)
            .setTitle(title)
            .setView(et)
            .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int w) {
                    cb.onText(et.getText().toString());
                }
            })
            .setNegativeButton(L.t("cancel"), null)
            .show();
    }

    private void pickM3u() {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_M3U_IN);
        } catch (Exception e) {
            Toast.makeText(this, "打不开选择界面：" + e, Toast.LENGTH_LONG).show();
        }
    }

    private void exportM3u() {
        try {
            android.content.Intent i = new android.content.Intent(
                    android.content.Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            i.setType("audio/x-mpegurl");
            i.putExtra(android.content.Intent.EXTRA_TITLE, "camstream-playlist.m3u8");
            startActivityForResult(i, REQ_M3U_OUT);
        } catch (Exception e) {
            Toast.makeText(this, L.t("saveUiFail") + e, Toast.LENGTH_LONG).show();
        }
    }

    private String uriName(android.net.Uri u) {
        String p = u.getLastPathSegment();
        if (p == null || p.length() == 0) p = L.t("importSetName");
        int d = p.lastIndexOf('.');
        if (d > 0) p = p.substring(0, d);
        return p;
    }

    /** 上一次按库重灌播放器队列的时间（防止 setQueue 还没落到 UI 线程时反复重灌） */
    private long plRebuildAt = 0;

    /** 重建播放列表（曲目数变了才调，别每 500ms 都重建） */
    /** 把播放列表滚到当前光标所在的那一行（重扫曲库 / 重灌列表之后用） */
    private void scrollPlayToCurrent() {
        if (playList == null || playAdapter == null) return;
        final Player p = cur();
        if (p == null) return;
        final int want = p.index();
        if (want < 0) return;
        for (int i = 0; i < playAdapter.getCount(); i++) {
            if (playAdapter.realIndex(i) != want) continue;
            final int shown = i;
            playList.post(new Runnable() {
                @Override public void run() {
                    if (playList != null) playList.setSelection(shown);
                }
            });
            return;
        }
    }

    private void refreshPlayList() {
        if (playList == null || playAdapter == null) return;
        PlaylistStore psr = PlaylistStore.get(this);
        String colR = psr.currentName();
        String sceneR = psr.curSceneName(colR);
        /* 不自己换源：这一路是空的就显示空的（新建的源本来就该是空的），
           换到别的一路会让人以为「刚建的源里被塞了几百首」。切场景用哪一路由 applyScene 决定 */
        Player p = cur();
        if (p == null) return;
        java.util.List<String> stored = psr.tracksOf(colR, sceneR, curInst);
        /* 队列跟库里对不上（数量不等）：以库为准重灌，别让界面显示成 0 首或者少几首 */
        if (!stored.isEmpty() && p.count() != stored.size()) {
            long now = android.os.SystemClock.uptimeMillis();
            /* 正在放的时候先不动队列：setQueue 会把解码链路拆掉，界面就成了
               「歌还在响、控制条却 00:00 并暂停」。界面这一轮照样按库显示，队列等它停了再对 */
            if (p.isPlayingNow()) {
                DiagLog.log("列表与库不一致但正在播，队列先不动（库 " + stored.size()
                        + " 首 / 队列 " + p.count() + " 首）");
            } else if (now - plRebuildAt > 1500) {
                plRebuildAt = now;
                java.util.List<java.io.File> all = new java.util.ArrayList<java.io.File>();
                for (String s : stored) all.add(new java.io.File(s));
                p.setQueue(all, 0, false);
                DiagLog.log("列表按库重灌：库 " + stored.size() + " 首 / 队列原 " + p.count()
                        + " 首（" + colR + " / " + sceneR + " / " + curInst + "）");
                return;
            }
        }
        /* 显示以库为准：库里有什么就列什么；库为空才回落到播放器队列 */
        java.util.List<String> rows = new java.util.ArrayList<String>();
        java.util.List<String> paths = new java.util.ArrayList<String>();
        if (!stored.isEmpty()) {
            for (int i = 0; i < stored.size(); i++) {
                rows.add((i + 1) + ".  " + new java.io.File(stored.get(i)).getName());
                paths.add(stored.get(i));
            }
        } else {
            for (int i = 0; i < p.count(); i++) {
                rows.add((i + 1) + ".  " + p.trackName(i));
                paths.add(p.trackPath(i));
            }
        }
        int n = rows.size();
        plFlags = new Config(this).plFlags();
        playAdapter.setRows(rows, paths, p.index());
        /* 元数据后台慢慢探：探好只置个脏标记，等列表闲着（没在滚、没按着）再刷，
           来回刷会让滑动抖、点击被吞。同一批列表只提交一次预取。 */
        if (!stored.isEmpty()) {
            String sig = stored.size() + "|" + stored.hashCode();
            if (!sig.equals(plPrefetchSig)) {
                plPrefetchSig = sig;
                final java.util.List<java.io.File> fs = new java.util.ArrayList<java.io.File>();
                for (String sp2 : stored) fs.add(new java.io.File(sp2));
                MetaStore.prefetch(this, fs, new Runnable() {
                    @Override public void run() {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                plMetaDirty = true;
                                flushMetaIfIdle();
                            }
                        });
                    }
                });
            }
        }
        if (listTitle != null) {
            /* 选项卡已经写着「播放列表」，这里报数量 + 集合 / 场景 / 正在编辑哪个媒体源 */
            PlaylistStore ps = PlaylistStore.get(this);
            String col = ps.currentName();
            String inst = PlaylistStore.instSlot(curInst) <= 1 ? ""
                    : " · " + L.t("srcEdit") + " " + sourceName(curInst);
            /* 库里的条数跟显示的不一致时把它也报出来，一眼能看出是哪一层不对 */
            if (stored.size() != n) inst = inst + "，库 " + stored.size() + " 首";
            /* 这个场景挂着好几路媒体源时，每路各有几首一并写在标题上：
               哪一路是 0、哪一路装了几十首，一眼就能看出来 */
            String sceneNow = ps.curSceneName(col);
            java.util.List<String> ms = new java.util.ArrayList<String>();
            for (String sid : ps.sourcesOf(col, sceneNow))
                if (PlaylistStore.isMedia(sid)) ms.add(sid);
            if (ms.size() > 1) {
                StringBuilder sb = new StringBuilder(" · ");
                for (String sid : ms) {
                    sb.append(sourceName(sid)).append(' ')
                            .append(ps.tracksOf(col, sceneNow, sid).size()).append("首 ");
                }
                inst = inst + sb.toString().trim();
            }
            listTitle.setText(String.format(L.t("listCountFmt"), n,
                    col + " / " + sceneNow + inst));
        }
    }

    /**
     * 自己画列表项：系统的 simple_list_item 是黑字，配深色底等于看不见，
     * 所以上一条反馈L.t("listNoName")其实字一直在，只是黑字配黑底。
     */
    /**
     * 主界面整体在 ScrollView 里，播放列表又在里面自己滚。
     * 手指落在列表上时整段手势必须交给列表，否则外层 ScrollView 会把竖向滑动
     * 抢走（表现成列表滚不动），或者把轻点判成滑动（表现成点了不切歌）。
     */
    private static class ListAwareScrollView extends android.widget.ScrollView {
        private android.view.View blockArea;
        private boolean passThrough;

        ListAwareScrollView(android.content.Context c) { super(c); }

        void setBlockArea(android.view.View v) { blockArea = v; }

        private boolean inArea(android.view.MotionEvent e) {
            if (blockArea == null || blockArea.getVisibility() != android.view.View.VISIBLE) {
                return false;
            }
            if (blockArea.getWidth() <= 0 || blockArea.getHeight() <= 0) return false;
            int[] loc = new int[2];
            blockArea.getLocationOnScreen(loc);
            float x = e.getRawX();
            float y = e.getRawY();
            return x >= loc[0] && x <= loc[0] + blockArea.getWidth()
                    && y >= loc[1] && y <= loc[1] + blockArea.getHeight();
        }

        @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_DOWN) {
                passThrough = inArea(e);
            } else if (a == android.view.MotionEvent.ACTION_UP
                    || a == android.view.MotionEvent.ACTION_CANCEL) {
                boolean r = super.onInterceptTouchEvent(e);
                passThrough = false;
                return r;
            }
            if (passThrough) return false;
            return super.onInterceptTouchEvent(e);
        }
    }

    private class PlaylistAdapter extends android.widget.BaseAdapter {
        /** 完整队列（未过滤）：过滤只影响显示，播放下标永远按这份算 */
        private final java.util.ArrayList<String> all = new java.util.ArrayList<String>();
        /** 与 all 同序的真实文件路径：取元数据用（显示文本里只有名字） */
        private final java.util.ArrayList<String> allPaths = new java.util.ArrayList<String>();
        private final java.util.ArrayList<String> rows = new java.util.ArrayList<String>();
        /** rows 里第 k 行对应原队列的哪一首——过滤后下标会错位，点行要靠它换算回去 */
        private final java.util.ArrayList<Integer> mapIdx = new java.util.ArrayList<Integer>();
        private String filter = "";
        private int cur = -1;
        private final int padH = (int) (MainActivity.this.getResources()
                .getDisplayMetrics().density * 12);
        private final int padV = (int) (MainActivity.this.getResources()
                .getDisplayMetrics().density * 9);

        void setRows(java.util.List<String> r, int current) {
            setRows(r, null, current);
        }

        void setRows(java.util.List<String> r, java.util.List<String> paths, int current) {
            all.clear();
            all.addAll(r);
            allPaths.clear();
            if (paths != null) allPaths.addAll(paths);
            cur = current;
            applyFilter();
        }

        /** 搜索框每敲一个字都走这里：只按中文名/文件名子串匹配，不做拼音索引 */
        void setFilter(String f) {
            filter = f == null ? "" : f.trim().toLowerCase(java.util.Locale.ROOT);
            applyFilter();
        }

        private void applyFilter() {
            rows.clear();
            mapIdx.clear();
            for (int i = 0; i < all.size(); i++) {
                String s = all.get(i);
                if (filter.length() > 0 && (s == null
                        || s.toLowerCase(java.util.Locale.ROOT).indexOf(filter) < 0)) continue;
                rows.add(s);
                mapIdx.add(Integer.valueOf(i));
            }
            notifyDataSetChanged();
        }

        /** 界面上第 shown 行在真实队列里的下标；越界返回 -1 */
        int realIndex(int shown) {
            if (shown < 0 || shown >= mapIdx.size()) return -1;
            return mapIdx.get(shown).intValue();
        }

        void setCurrent(int i) {
            if (i != cur) { cur = i; notifyDataSetChanged(); }
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return realIndex(i); }

        @Override public android.view.View getView(int i, android.view.View conv,
                                                   android.view.ViewGroup parent) {
            LinearLayout row;
            LinearLayout box;
            android.widget.ImageView ck;
            android.widget.ImageView cover;
            TextView tv;
            TextView sub;
            if (conv instanceof LinearLayout && ((LinearLayout) conv).getChildCount() == 3) {
                row = (LinearLayout) conv;
                ck = (android.widget.ImageView) row.getChildAt(0);
                cover = (android.widget.ImageView) row.getChildAt(1);
                box = (LinearLayout) row.getChildAt(2);
                tv = (TextView) box.getChildAt(0);
                sub = (TextView) box.getChildAt(1);
            } else {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.setPadding(padH, 0, padH, 0);
                /* 三档显示的行高必须一致，否则滚动时行高一高一低，看着一顿一顿 */
                row.setMinimumHeight((int) (MainActivity.this.getResources()
                        .getDisplayMetrics().density * 46));

                /* 勾选框照 OBS 主题自绘：空心灰框 + 同色对勾（Mark），不用系统 CheckBox
                   那种 Material 方块；26dp 的小图标外面留 30dp 的点击区 */
                ck = new android.widget.ImageView(MainActivity.this);
                ck.setScaleType(android.widget.ImageView.ScaleType.CENTER);
                ck.setClickable(true);
                ck.setFocusable(false);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        (int) (MainActivity.this.getResources().getDisplayMetrics().density * 30),
                        (int) (MainActivity.this.getResources().getDisplayMetrics().density * 40));
                row.addView(ck, clp);

                /* 封面小图：34dp 方块，勾了「显示封面」且有图才占位，没图就整块收起来 */
                cover = new android.widget.ImageView(MainActivity.this);
                cover.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                int cpx = (int) (MainActivity.this.getResources().getDisplayMetrics().density * 34);
                LinearLayout.LayoutParams cvlp = new LinearLayout.LayoutParams(cpx, cpx);
                cvlp.rightMargin = (int) (MainActivity.this.getResources()
                        .getDisplayMetrics().density * 10);
                cover.setVisibility(View.GONE);
                row.addView(cover, cvlp);

                box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setGravity(android.view.Gravity.CENTER_VERTICAL);
                tv = new TextView(MainActivity.this);
                tv.setTextSize(14);
                tv.setSingleLine(true);
                tv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                box.addView(tv, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                sub = new TextView(MainActivity.this);
                sub.setTextSize(11);
                sub.setSingleLine(true);
                sub.setTextColor(PanelKit.TEXT_MUTED);
                box.addView(sub, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
                row.addView(box, new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                /* 文字区不能设成 clickable：一旦可点，它会把 DOWN 吃在自己身上，
                   行的长按（拖动排序）就永远收不到。点击靠 ListView 的 onItemClick */
            }

            final int real = realIndex(i);
            box.setTag(Integer.valueOf(real));
            String name = rows.get(i);
            String path = (real >= 0 && real < allPaths.size()) ? allPaths.get(real) : null;
            final int flags = plFlags;
            boolean wantName = (flags & Config.PL_NAME) != 0;
            boolean wantMeta = (flags & Config.PL_META) != 0;
            boolean wantSong = (flags & Config.PL_SONG) != 0;
            boolean wantCover = (flags & Config.PL_COVER) != 0;

            Meta meta = (path == null || !wantMeta) ? null : MetaStore.cached(new java.io.File(path));
            SongTag tag = path == null ? null : SongTags.get(path);
            if (path != null && (wantSong || wantCover) && tag == null) {
                /* 还没读过标签：排进后台，读完刷一次列表；行里先不显示假名字 */
                SongTags.request(path, new Runnable() {
                    @Override public void run() {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (playAdapter != null) playAdapter.notifyDataSetChanged();
                            }
                        });
                    }
                });
            }

            /* 主行：勾了文件名就显示文件名；只勾歌曲信息时用歌名顶上 */
            String title = (tag != null && tag.title != null && tag.title.length() > 0)
                    ? tag.title : null;
            String head = wantName ? name : (title != null ? title : name);

            /* 副行：技术参数与歌曲信息各自独立，勾了才拼进来 */
            StringBuilder sb = new StringBuilder();
            if (wantMeta) {
                if (meta == null) sb.append(L.t("metaProbing"));
                else sb.append(meta.ok ? meta.summary(true) : L.t("metaNone"));
            }
            if (wantSong && tag != null) {
                String songLine = tag.line();
                if (songLine.length() > 0) {
                    if (sb.length() > 0) sb.append("  ·  ");
                    sb.append(songLine);
                }
            }

            tv.setVisibility(View.VISIBLE);
            tv.setText(head);
            tv.setTextSize(14);
            tv.setTextColor(PanelKit.TEXT);
            if (sb.length() > 0) {
                sub.setVisibility(View.VISIBLE);
                sub.setText(sb.toString());
            } else {
                sub.setVisibility(View.GONE);
            }

            /* 封面：勾了且这张确实带图才显示 */
            int tpx = (int) (row.getResources().getDisplayMetrics().density * 34);
            android.graphics.Bitmap th = (wantCover && tag != null && tag.hasCover())
                    ? SongTags.thumb(path, tpx) : null;
            if (th != null) {
                cover.setImageBitmap(th);
                cover.setVisibility(View.VISIBLE);
            } else {
                cover.setImageDrawable(null);
                cover.setVisibility(View.GONE);
            }

            boolean on = (real == cur);
            float d = row.getResources().getDisplayMetrics().density;
            row.setBackground(PanelKit.itemBg(on, d, PanelKit.GREY6));

            final boolean checked = plChecked.contains(Integer.valueOf(real));
            ck.setImageDrawable(new Mark(checked, d));
            ck.setTag(Integer.valueOf(real));
            ck.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Object t = v.getTag();
                    if (!(t instanceof Integer)) return;
                    int r = ((Integer) t).intValue();
                    /* 走统一的 toggleChecked：标题上的「已勾选 N 首」跟着一起变，行也会重画 */
                    toggleChecked(r);
                }
            });
            /* 勾选框本身可点，会把 ListView 的长按吞掉：按住它也算长按拖行 */
            ck.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    Object t = v.getTag();
                    if (!(t instanceof Integer)) return false;
                    ViewGroup p = (ViewGroup) v.getParent();
                    return startDragRow(p, ((Integer) t).intValue());
                }
            });

            row.setTag(Integer.valueOf(real));
            return row;
        }
    }

    /** 导入 M3U8：解析 → 替换队列 → 立刻开播 */
    private void doM3uImport(android.net.Uri uri) {
        try {
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) { Toast.makeText(this, "读不到这个文件", Toast.LENGTH_LONG).show(); return; }
            java.util.List<java.io.File> list = M3u.parse(
                    new java.io.InputStreamReader(in, "UTF-8"),
                    new java.io.File(cfg.playerDir()));
            try { in.close(); } catch (Throwable ignored) { }
            if (list.isEmpty()) {
                Toast.makeText(this,
                        L.t("listNoFile"),
                        Toast.LENGTH_LONG).show();
                DiagLog.log("M3U8 导入：没有可用条目");
                return;
            }
            if (m3uImportAsNewSet) {
                PlaylistStore ps = PlaylistStore.get(this);
                String nm = uriName(uri);
                if (!ps.create(nm, list)) {           /* 重名就换一个名字，别丢内容 */
                    nm = nm + " " + System.currentTimeMillis() % 1000;
                    ps.create(nm, list);
                }
                refreshSets();
                applySet(nm);
                m3uImportAsNewSet = false;
                DiagLog.log("M3U8 导入为新集合：" + nm + "（" + list.size() + " 首）");
                Toast.makeText(this, String.format(L.t("newSetFmt"), nm),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            /* 导入是明确的「按这份列表从头来一遍」：即便跟当前队列内容一样也要真的重装起播，
               所以走 forceSetQueue，不吃 setQueue 里那条「内容没变就别动」的捷径 */
            cur().forceSetQueue(list, 0, true, "（M3U8 播放列表）");
            /* 播放列表是挂在场景上的：导入的东西必须落到当前集合的当前场景，
               否则一切场景/一重启就跟没导入过一样 */
            PlaylistStore psImp = PlaylistStore.get(this);
            psImp.replaceTracks(psImp.currentName(),
                    psImp.curSceneName(psImp.currentName()), curInst, list);
            postSyncViews();
            DiagLog.log("M3U8 导入：" + list.size() + " 首，已开始播放");
            Toast.makeText(this, String.format(L.t("importedFmt"), list.size()),
                    Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            DiagLog.log("M3U8 导入失败：" + t);
            Toast.makeText(this, L.t("importFail") + t, Toast.LENGTH_LONG).show();
        }
    }

    /** 导出当前队列为 m3u8（Audacious / VLC 可直接打开） */
    private void doM3uExport(android.net.Uri uri) {
        try {
            java.util.List<java.io.File> list = cur().queue();
            java.io.OutputStream out = getContentResolver().openOutputStream(uri);
            if (out == null) throw new java.io.IOException("openOutputStream 返回空");
            java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(out, "UTF-8");
            M3u.write(w, list);
            w.flush();
            w.close();
            DiagLog.log("M3U8 导出：" + list.size() + " 首");
            Toast.makeText(this, String.format(L.t("exportedFmt"), list.size()), Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            DiagLog.log("M3U8 导出失败：" + t);
            Toast.makeText(this, "导出失败：" + t, Toast.LENGTH_LONG).show();
        }
    }

    /** 与 camctl config export 同一个格式，两边可互换 */
    private String exportText() {
        StringBuilder sb = new StringBuilder();
        sb.append("# camstream-config v2\n");
        sb.append("# 导入：camctl config import <文件>  /  APP 的「从文件导入配置」\n");
        sb.append("camera=").append(cfg.cameraId()).append('\n');
        sb.append("preset=").append(cfg.preset()).append('\n');
        sb.append("quality=").append(cfg.quality()).append('\n');
        sb.append("mode=").append(cfg.mode()).append('\n');
        sb.append("fps=").append(cfg.maxFps()).append('\n');
        sb.append("rot=").append(cfg.rotation()).append('\n');
        sb.append("port=").append(cfg.port()).append('\n');
        return sb.toString();
    }

    private void doExport(android.net.Uri uri) {
        try {
            java.io.OutputStream o = getContentResolver().openOutputStream(uri);
            o.write(exportText().getBytes("UTF-8"));
            o.close();
            DiagLog.log("配置已导出到 " + uri);
            Toast.makeText(this, "已导出当前配置", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            DiagLog.log("导出失败：" + e);
            Toast.makeText(this, "导出失败：" + e, Toast.LENGTH_LONG).show();
        }
    }

    private void doImport(android.net.Uri uri) {
        try {
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            String text = bo.toString("UTF-8");

            StringBuilder q = new StringBuilder();
            int cnt = 0;
            for (String line : text.split("\n")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (k.isEmpty() || v.isEmpty()) continue;
                if (cnt++ > 0) q.append('&');
                q.append(k).append('=').append(v);
            }
            if (cnt == 0) {
                Toast.makeText(this, "文件里没有可用的 key=value", Toast.LENGTH_LONG).show();
                return;
            }
            askPassThen(q.toString(), cnt);
        } catch (Exception e) {
            DiagLog.log("导入失败：" + e);
            Toast.makeText(this, "导入失败：" + e, Toast.LENGTH_LONG).show();
        }
    }

    /** 设了口令就先要口令，再下发 */
    private void askPassThen(String query, int cnt) {
        if (!cfg.hasPass()) { doApply(query, null, cnt); return; }
        final EditText et = new EditText(this);
        et.setHint(L.t("cfgPass"));
        et.setSingleLine(true);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        PanelKit.themeAll(et, getResources().getDisplayMetrics().density);
        new ObsDialog(this)
                .setTitle(L.t("needPass"))
                .setMessage(L.t("passHint"))
                .setView(et)
                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String p = et.getText().toString();
                        if (p.length() == 0) { Toast.makeText(MainActivity.this, L.t("passEmptyCancel"), Toast.LENGTH_SHORT).show(); return; }
                        String h = SigCheck.sha256Hex(Config.PREFIX_HASH + p);
                        doApply(query, h, cnt);
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void doApply(String query, String passHash, int cnt) {
        String err = applyViaLocal(query, passHash);
        if (err == null)
            Toast.makeText(this, String.format(L.t("importedItems"), cnt), Toast.LENGTH_SHORT).show();
        else
            Toast.makeText(this, L.t("pushFail") + err, Toast.LENGTH_LONG).show();
    }

    /** 走明文兼容口（主口-1）下发：清单头 + 自身签名 + 口令哈希 */
    private String applyViaLocal(String query, String passHash) {
        java.net.HttpURLConnection c = null;
        try {
            int port = cfg.port() - 1;
            String manif = android.util.Base64.encodeToString(
                    CamManifest.plain().getBytes("UTF-8"), android.util.Base64.NO_WRAP);
            String path = "/api/config?" + query;
            java.net.URL u = new java.net.URL("http://127.0.0.1:" + port + path);
            c = (java.net.HttpURLConnection) u.openConnection();
            c.setRequestProperty("X-Cam-Manifest", manif);
            // 配置端点要签名：APP 用自己固定身份，没有 key 时本地自建一份
            String selfApp = AppId.tag("android-ui");
            byte[] k = PairStore.find(selfApp);
            if (k == null) k = PairStore.issue(selfApp);
            c.setRequestProperty(AppId.HEADER, selfApp);
            c.setRequestProperty(SigCheck.HEADER, SigCheck.sign(k, selfApp, path));
            if (passHash != null) c.setRequestProperty("X-Cam-Pass", passHash);
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            int code = c.getResponseCode();
            DiagLog.log("导入下发 HTTP " + code + " → " + query);
            return code == 200 ? null : ("HTTP " + code);
        } catch (Exception e) {
            return String.valueOf(e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** ---------------- 账号管理（多用户） ---------------- */

    private Users usersApi() {
        CameraServerService svc = CameraServerService.inst();
        if (svc != null) return svc.users();
        return new Users(this);
    }

    private void openUsers() {
        final Users us = usersApi();
        org.json.JSONArray arr = us.list();
        final String[] names = new String[arr.length()];
        final String[] labels = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            String n = o == null ? "" : o.optString("n");
            String r = o == null ? "user" : o.optString("r", "user");
            names[i] = n;
            labels[i] = n + "  ·  " + ("admin".equals(r) ? L.t("roleAdmin") : L.t("roleUser"));
        }
        new ObsDialog(this)
                .setTitle(L.t("usersTitle"))
                .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        userOps(us, names[which]);
                    }
                })
                .setPositiveButton(L.t("usersAdd"), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        addUserDialog(us);
                    }
                })
                .setNegativeButton(L.t("close"), null)
                .show();
    }

    private void userOps(final Users us, final String name) {
        final String[] ops = {L.t("usersReset"), L.t("usersDel")};
        new ObsDialog(this)
                .setTitle(name)
                .setItems(ops, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) {
                            askText(L.t("usersPass"), "", new TextCb() {
                                @Override
                                public void onText(String v) {
                                    if (v == null || v.trim().length() < 4) {
                                        Toast.makeText(MainActivity.this, L.t("usersPass"),
                                                Toast.LENGTH_SHORT).show();
                                        return;
                                    }
                                    String r = us.passwd(name, v.trim());
                                    Toast.makeText(MainActivity.this,
                                            r.contains("\"ok\":true") ? L.t("usersPassOk") : L.t("usersFail") + r,
                                            Toast.LENGTH_LONG).show();
                                }
                            });
                        } else {
                            new ObsDialog(MainActivity.this)
                                    .setTitle(L.t("usersDel"))
                                    .setMessage(name)
                                    .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(android.content.DialogInterface d, int w) {
                                            String r = us.remove(name);
                                            Toast.makeText(MainActivity.this,
                                                    r.contains("\"ok\":true") ? L.t("usersDeleted") + name : L.t("usersFail") + r,
                                                    Toast.LENGTH_LONG).show();
                                            openUsers();
                                        }
                                    })
                                    .setNegativeButton(L.t("cancel"), null)
                                    .show();
                        }
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void addUserDialog(final Users us) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (12 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p, p, p);
        final EditText nameEd = new EditText(this);
        nameEd.setHint(L.t("usersName"));
        nameEd.setSingleLine(true);
        final EditText passEd = new EditText(this);
        passEd.setHint(L.t("usersPass"));
        passEd.setSingleLine(true);
        passEd.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final android.widget.CheckBox adminChk = new android.widget.CheckBox(this);
        adminChk.setText(L.t("usersIsAdmin"));
        box.addView(nameEd);
        box.addView(passEd);
        box.addView(adminChk);
        PanelKit.themeAll(box, getResources().getDisplayMetrics().density);
        new ObsDialog(this)
                .setTitle(L.t("usersAdd"))
                .setView(box)
                .setPositiveButton(L.t("ok"), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String n = nameEd.getText().toString().trim();
                        String pw = passEd.getText().toString();
                        if (n.length() == 0 || pw.length() < 4) {
                            Toast.makeText(MainActivity.this, L.t("usersNeedName"),
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String r = us.add(n, pw, adminChk.isChecked());
                        Toast.makeText(MainActivity.this,
                                r.contains("\"ok\":true") ? L.t("usersCreated") + n : L.t("usersFail") + r,
                                Toast.LENGTH_LONG).show();
                        openUsers();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    @Override
    protected void onActivityResult(int req, int res, android.content.Intent data) {
        super.onActivityResult(req, res, data);
        /* 注意：内置媒体选择器是 extras 回传（不 setData），所以这里不能要求 data.getData() 非空，
           否则加单曲 / 追加文件夹会在这一步被静默吞掉 */
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_EXPORT) { if (data.getData() != null) doExport(data.getData()); }
        else if (req == REQ_SRC_EXPORT) { if (data.getData() != null) doSrcExport(data.getData()); }
        else if (req == REQ_IMPORT) { if (data.getData() != null) doImport(data.getData()); }
        else if (req == REQ_QSS) doQssPick(data.getData());
        else if (req == REQ_M3U_IN) { if (data.getData() != null) doM3uImport(data.getData()); }
        else if (req == REQ_M3U_OUT) { if (data.getData() != null) doM3uExport(data.getData()); }
        else if (req == REQ_PICK_SONG) {
            if (res != RESULT_OK || data == null) return;
            java.util.ArrayList<String> ps2 = data.getStringArrayListExtra(PickMediaActivity.EXT_PATHS);
            appendToScene(ps2);
        }
        else if (req == REQ_PICK_DIR) {
            if (res != RESULT_OK || data == null) return;
            final String folder = data.getStringExtra(PickMediaActivity.EXT_FOLDER);
            if (folder == null || folder.length() == 0) return;
            new ObsDialog(this)
                    .setTitle(L.t("appendDepth"))
                    .setMessage(folder)
                    .setPositiveButton(L.t("appendRecur"),
                            new android.content.DialogInterface.OnClickListener() {
                        @Override public void onClick(android.content.DialogInterface d, int w) {
                            appendFolder(folder, true);
                        }
                    })
                    .setNegativeButton(L.t("appendFlat"),
                            new android.content.DialogInterface.OnClickListener() {
                        @Override public void onClick(android.content.DialogInterface d, int w) {
                            appendFolder(folder, false);
                        }
                    })
                    .show();
        }
    }
}
