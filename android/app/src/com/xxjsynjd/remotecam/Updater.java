package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 更新来源：GitHub / Gitee / 极狐 GitLab / AtomGit 四个发行版平台。
 * 四个源都拉一遍，取版本号最高的那个；同版本按数组顺序优先。
 * 选中源没有 .apk 资产时，先用其它同版本源的资产，最后回落到 Gitee 的固定下载路径。
 */
public final class Updater {

    /** 源名 | 出站校验用域名 | 版本接口 | 仓库页 | 接口形态（gh / v5 / gl） */
    private static final String[][] SRC = {
            {"GitHub", "api.github.com",
                    "https://api.github.com/repos/xxjsynjd/CamStream/releases/latest",
                    "https://github.com/xxjsynjd/CamStream", "gh"},
            {"Gitee", "gitee.com",
                    "https://gitee.com/api/v5/repos/xxjsynjd01/camstream-release-2/releases/latest",
                    "https://gitee.com/xxjsynjd01/camstream-release-2", "v5"},
            {"极狐GitLab", "jihulab.com",
                    "https://jihulab.com/api/v4/projects/xxjsynjd%2Fcamstream/releases",
                    "https://jihulab.com/xxjsynjd/camstream", "gl"},
            {"AtomGit", "gitcode.com",
                    "https://gitcode.com/api/v5/repos/xxjsynjd01/camstream/releases/latest",
                    "https://gitcode.com/xxjsynjd01/camstream", "v5"},
    };

    /** Gitee 组织仓库的固定下载路径，任何源缺资产都往这里回退 */
    /** 分发仓库：每版在这里挂一个 apk 附件，源码那个仓库附件配额满了 */
    private static final String GITEE_DL =
            "https://gitee.com/xxjsynjd01/camstream-release-2/releases/download/%s/CameraStreamingService-%s.apk";

    /**
     * GitHub 的发行版资产落在 release-assets.githubusercontent.com，国内多数网络拉不动，
     * 直接下就是「下载失败」。这几个前缀能把同一个资产转成国内可达的地址，
     * 按顺序试，前面的通就停。
     */
    private static final String[] GH_MIRROR = {
            "https://ghproxy.net/",
            "https://gh-proxy.com/",
    };

    /** 把 GitHub 资产地址展开成一串候选：镜像优先，原始地址放最后兜底 */
    private static List<String> urlChain(String u) {
        List<String> l = new ArrayList<String>();
        if (u != null && u.startsWith("https://github.com/") && u.indexOf("/releases/download/") > 0) {
            for (int i = 0; i < GH_MIRROR.length; i++) l.add(GH_MIRROR[i] + u);
        }
        l.add(u);
        return l;
    }

    private static final String REPO_URL = "https://github.com/xxjsynjd/CamStream";

    /** 下载镜像偏好：智能选择开关 + 手选的源名 */
    private static final String PREF = "camstream";
    private static final String P_AUTO = "upd_auto";
    private static final String P_SRC = "upd_src";

    private Updater() {
    }

    /** 单个源查出来的结果 */
    private static final class Rel {
        String src;
        String tag;
        String html;
        String apk;
        String apkName;
        String body;
        /** 该源本次没查通的原因（成功时为 null） */
        String err;
    }

    public static String currentVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    public static void check(final Activity act) {
        check(act, false);
    }

    /** silent=true：启动时自动检查用，没新版/查不到都不打扰，只有真有新版才弹 */
    public static void check(final Activity act, final boolean silent) {
        final Handler ui = new Handler(Looper.getMainLooper());
        if (!silent) Toast.makeText(act, L.t("checking"), Toast.LENGTH_SHORT).show();

        new Thread(new Runnable() {
            public void run() {
                String err = null;
                List<Rel> ok = new ArrayList<Rel>();   /* 查得通的源 */
                List<Rel> all = new ArrayList<Rel>();  /* 四源全列，没查通的带原因 */
                for (int i = 0; i < SRC.length; i++) {
                    Rel r;
                    try {
                        r = query(i);
                        if (r == null) {
                            r = new Rel();
                            r.src = SRC[i][0];
                            r.err = "接口无数据";
                        }
                    } catch (Exception e) {
                        /* 单个源失败不影响其它源，但要把原因留在列表里 */
                        r = new Rel();
                        r.src = SRC[i][0];
                        r.err = msg(e);
                    }
                    if (r.tag != null && r.tag.length() > 0) {
                        r.err = null;
                        ok.add(r);
                    }
                    all.add(r);
                }
                /* GitHub 未认证接口 60 次/小时，超了整条就没了；用网页 302 把它补回来 */
                Rel gh = all.get(0);
                if (gh.err != null) {
                    try {
                        Object[] w = viaWeb();
                        gh.tag = (String) w[0];
                        gh.apk = (String) w[1];
                        gh.apkName = "CameraStreamingService-" + ver(gh.tag) + ".apk";
                        gh.html = REPO_URL + "/releases/tag/" + gh.tag;
                        gh.err = null;
                        ok.add(0, gh);
                    } catch (Exception ignored) {
                    }
                }
                Rel best = null;
                if (ok.isEmpty()) {
                    /* 四源接口全挂：退回 GitHub 的 302 兜底，不受未认证限流影响 */
                    try {
                        Object[] w = viaWeb();
                        best = new Rel();
                        best.src = "GitHub";
                        best.tag = (String) w[0];
                        best.apk = (String) w[1];
                        best.apkName = "CameraStreamingService-" + ver(best.tag) + ".apk";
                        best.html = REPO_URL + "/releases/tag/" + best.tag;
                        Rel g0 = all.get(0);
                        g0.tag = best.tag;
                        g0.apk = best.apk;
                        g0.apkName = best.apkName;
                        g0.html = best.html;
                        g0.err = null;
                    } catch (Exception e2) {
                        err = L.t("checkFailPrefix") + msg(e2);
                    }
                } else {
                    for (Rel r : ok) {
                        if (best == null || cmp(r.tag, best.tag) > 0
                                || (cmp(r.tag, best.tag) == 0 && rank(r) < rank(best))) best = r;
                    }
                }
                if (best == null || best.tag == null || best.tag.length() == 0) {
                    if (err == null) err = L.t("noRelease");
                } else {
                    if (best.apk == null) {
                        /* 同版本的其它源若有 .apk，直接借过来 */
                        for (Rel r : ok) {
                            if (r.apk != null && cmp(r.tag, best.tag) == 0) {
                                best.apk = r.apk;
                                best.apkName = r.apkName;
                                break;
                            }
                        }
                    }
                    if (best.apk == null) {
                        String v = ver(best.tag);
                        /* 先走分发仓库（国内直连）；它没有再由下载环节换成 GitHub 资产+镜像 */
                        best.apk = String.format(GITEE_DL, best.tag, v);
                        best.apkName = "CameraStreamingService-" + v + ".apk";
                    }
                    if (best.html == null || best.html.length() == 0) {
                        best.html = SRC[0][3] + "/releases/tag/" + best.tag;
                    }
                }

                final Rel fb = best;
                final String fe = err;
                final String fsum = summary(all);
                final List<Rel> fok = all;
                ui.post(new Runnable() {
                    public void run() {
                        if (fe != null || fb == null) {
                            if (!silent) {
                                Toast.makeText(act, fe == null ? L.t("noRelease") : fe,
                                        Toast.LENGTH_LONG).show();
                            }
                            return;
                        }
                        String cur = currentVersion(act);
                        if (cmp(cur, fb.tag) >= 0) {
                            if (!silent) {
                                Toast.makeText(act, L.t("upToDatePrefix") + cur,
                                        Toast.LENGTH_SHORT).show();
                            }
                            return;
                        }
                        showNew(act, cur, fb.tag, fb.html, fb.apk, fb.apkName,
                                fb.body, fb.src, fsum, fok);
                    }
                });
            }
        }).start();
    }

    /**
     * 取源优先级：国内直连的先上，GitHub 放最后——它的资产域名在国内基本拉不动。
     * 只有同版本时才拿来比，版本更高的源照样优先。
     */
    private static int rank(Rel r) {
        if (r == null) return 9;
        if ("极狐GitLab".equals(r.src)) return 0;
        if ("Gitee".equals(r.src)) return 1;
        if ("AtomGit".equals(r.src)) return 2;
        return 3;
    }

    /** 四源各自的状态，一行一个；没查通的写明原因，别让它悄悄消失 */
    private static String summary(List<Rel> all) {
        if (all == null || all.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Rel r : all) {
            if (sb.length() > 0) sb.append("  ");
            sb.append(r.src);
            if (r.tag != null && r.tag.length() > 0) sb.append(' ').append(r.tag);
            else sb.append(" — ").append(r.err == null ? L.t("srcUnreachable") : r.err);
        }
        return sb.toString();
    }

    /** 按源形态解析接口，返回带 tag 的结果；取不到返回 null */
    private static Rel query(int i) throws Exception {
        String host = SRC[i][1];
        if (Rules.evaluate(Rules.OUT, host, 443, "") == Rules.DENY)
            throw new Exception(L.t("rulesOutBlocked"));
        HttpURLConnection c = (HttpURLConnection) new URL(SRC[i][2]).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "CameraStreamingService");
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new Exception("HTTP " + code);
        }
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String ln;
        while ((ln = r.readLine()) != null) sb.append(ln);
        r.close();

        String kind = SRC[i][4];
        Rel rel = new Rel();
        rel.src = SRC[i][0];

        if ("gl".equals(kind)) {
            /* GitLab 是数组，取 released_at 最新的那条 */
            JSONArray arr = new JSONArray(sb.toString());
            JSONObject o = null;
            String newest = "";
            for (int k = 0; k < arr.length(); k++) {
                JSONObject it = arr.getJSONObject(k);
                String at = it.optString("released_at", it.optString("created_at", ""));
                if (o == null || at.compareTo(newest) > 0) {
                    o = it;
                    newest = at;
                }
            }
            if (o == null) return null;
            rel.tag = o.optString("tag_name", "");
            String name = o.optString("name", "");
            String desc = o.optString("description", "");
            rel.body = (name.length() > 0 && !name.equals(rel.tag) ? name + "\n" : "") + desc;
            JSONObject links = o.optJSONObject("_links");
            rel.html = links == null ? "" : links.optString("self", "");
            if (rel.html.length() == 0)
                rel.html = SRC[i][3] + "/-/releases/" + rel.tag;
            JSONObject assets = o.optJSONObject("assets");
            JSONArray ls = assets == null ? null : assets.optJSONArray("links");
            if (ls != null) {
                for (int k = 0; k < ls.length(); k++) {
                    JSONObject a = ls.getJSONObject(k);
                    String u = a.optString("url", "");
                    String n = a.optString("name", "");
                    if (u.toLowerCase().endsWith(".apk")) {
                        rel.apk = u;
                        rel.apkName = n.length() > 0 ? n : nameOf(u);
                        break;
                    }
                }
            }
            return rel.tag.length() == 0 ? null : rel;
        }

        /* GitHub 与 Gitee/AtomGit(v5) 都是对象 */
        JSONObject o = new JSONObject(sb.toString());
        rel.tag = o.optString("tag_name", "");
        if (rel.tag.length() == 0) return null;
        rel.body = o.optString("body", o.optString("description", ""));
        rel.html = o.optString("html_url", "");
        if (rel.html == null || rel.html.length() == 0 || "null".equals(rel.html))
            rel.html = SRC[i][3] + "/releases/tag/" + rel.tag;
        JSONArray as = o.optJSONArray("assets");
        if (as != null) {
            String want = ver(rel.tag);
            int best = -1;
            for (int k = 0; k < as.length(); k++) {
                JSONObject a = as.getJSONObject(k);
                String n = a.optString("name", "");
                String t = a.optString("type", "");
                if ("source".equals(t)) continue;
                if (!n.toLowerCase().endsWith(".apk")) continue;
                String u = a.optString("browser_download_url", "");
                if (u.length() == 0) continue;
                String low = n.toLowerCase();
                /* 评分：既是本软件命名又带当前版本号的最优，历史版本号靠后 */
                int sc = 1;
                if (low.indexOf("camerastreamingservice") >= 0) sc += 2;
                if (want.length() > 0 && n.indexOf(want) >= 0) sc += 4;
                if (sc > best) {
                    best = sc;
                    rel.apk = u;
                    rel.apkName = n;
                }
            }
        }
        return rel;
    }

    /**
     * 按所选镜像给出下载地址。
     * 该源挂了这版安装包就用它；没挂（Gitee 附件配额满、极狐/AtomGit 没传）时
     * 绝不能落到 Gitee 那个固定路径——那里一定 404，用户看到的就是"换成别的源就装不上"。
     * 正确做法：借同版本里有资产的源，再不行就用 GitHub 的资产名，下载时会自动走国内镜像。
     */
    private static String[] resolve(List<Rel> ok, String tag, String srcName) {
        for (Rel r : ok) {
            if (r.src.equals(srcName) && r.apk != null && cmp(r.tag, tag) == 0)
                return new String[]{r.apk, r.apkName};
        }
        for (Rel r : ok) {
            if (r.apk != null && cmp(r.tag, tag) == 0)
                return new String[]{r.apk, r.apkName};
        }
        String v = ver(tag);
        /* 分销仓库的固定路径：国内直连、免登录，比走 GitHub 镜像稳 */
        return new String[]{String.format(GITEE_DL, tag, v),
                "CameraStreamingService-" + v + ".apk"};
    }

    private static String nameOf(String url) {
        int i = url.lastIndexOf('/');
        return i >= 0 ? url.substring(i + 1) : url;
    }

    /** v1.7.118 / 1.7.118 → 1.7.118 */
    private static String ver(String tag) {
        if (tag == null) return "";
        String s = tag.trim();
        if (s.length() > 1 && (s.charAt(0) == 'v' || s.charAt(0) == 'V')) s = s.substring(1);
        return s;
    }

    /**
     * 不走 API 的兜底：跟 releases/latest 的 302 重定向拿到 tag，
     * 下载走固定资产名，不受 60 次/小时的未认证限流影响。
     */
    private static Object[] viaWeb() throws Exception {
        if (Rules.evaluate(Rules.OUT, "github.com", 443, "") == Rules.DENY)
            throw new Exception(L.t("rulesOutBlocked"));
        HttpURLConnection c = (HttpURLConnection) new URL(REPO_URL + "/releases/latest").openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(8000);
        c.setReadTimeout(10000);
        c.setRequestProperty("User-Agent", "CameraStreamingService");
        c.getResponseCode();
        String u = c.getURL().toString();
        c.disconnect();
        String tag = "";
        int i = u.indexOf("/tag/");
        if (i > 0) tag = java.net.URLDecoder.decode(u.substring(i + 5), "UTF-8");
        if (tag.length() == 0) throw new Exception("no tag in " + u);
        return new Object[]{tag,
                REPO_URL + "/releases/download/" + tag + "/CameraStreamingService-" + ver(tag) + ".apk"};
    }

    private static void showNew(final Activity act, String cur, final String tag,
                                final String html, final String apk, final String apkName,
                                String notes, final String src, String sum, final List<Rel> all) {
        StringBuilder m = new StringBuilder();
        m.append(L.t("currentPrefix") + Ver.display(cur)).append("\n");
        m.append(L.t("latestPrefix")).append(tag).append("\n");
        if (src != null && src.length() > 0)
            m.append(L.t("srcPrefix") + src).append("\n");
        if (sum != null && sum.length() > 0)
            m.append(L.t("srcAllPrefix") + sum).append("\n");
        if (notes != null && notes.length() > 0) {
            /* 不再截断到 400 字：整段塞进可滚动区域，长 Release notes 也能看完 */
            m.append("\n").append(notes.trim()).append("\n");
        }

        ObsDialog b = new ObsDialog(act);
        b.setTitle(L.t("availTitle"));

        /* 正文改成滚动文本：外层 ScrollView，内层 TextView 自己也能滚动（长按可选中复制） */
        float d = act.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(act);
        tv.setText(m.toString());
        tv.setTextSize(13f);
        tv.setLineSpacing(0f, 1.15f);
        tv.setTextIsSelectable(true);
        tv.setMovementMethod(ScrollingMovementMethod.getInstance());
        int pad = (int) (16 * d);
        tv.setPadding(pad, pad, pad, pad);

        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        sv.addView(tv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        /* 短内容按内容高度；长 notes 才锁高开始滚，留出下面镜像选择的位置 */
        int h = m.length() > 700 ? (int) (300 * d) : ViewGroup.LayoutParams.WRAP_CONTENT;
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));

        /* ——— 下载镜像：单选按钮组 + 智能选择复选框 ——— */
        final android.content.SharedPreferences sp =
                act.getSharedPreferences(PREF, android.content.Context.MODE_PRIVATE);
        final boolean[] auto = {sp.getBoolean(P_AUTO, true)};
        final String savedSrc = sp.getString(P_SRC, src);

        TextView mTitle = new TextView(act);
        mTitle.setText(L.t("mirrorTitle"));
        mTitle.setTextSize(12f);
        mTitle.setPadding(pad, (int) (12 * d), pad, (int) (2 * d));
        box.addView(mTitle);

        final RadioGroup rg = new RadioGroup(act);
        rg.setOrientation(RadioGroup.VERTICAL);
        /* 四个源一律列出来；没查通的置灰并写明原因，不让它整条消失 */
        final RadioButton[] rbs = new RadioButton[all.size()];
        final boolean[] failed = new boolean[all.size()];
        int checkedIdx = 0;
        for (int k = 0; k < all.size(); k++) {
            final int idx = k;
            final Rel rr = all.get(k);
            boolean bad = rr.tag == null || rr.tag.length() == 0;
            failed[k] = bad;
            boolean noApk = !bad && rr.apk == null;
            RadioButton rb = new RadioButton(act);
            rb.setText(bad ? rr.src + "（" + (rr.err == null ? L.t("srcUnreachable") : rr.err) + "）"
                           : rr.src + "  " + rr.tag + (noApk ? L.t("noApkSuffix") : ""));
            rb.setTextSize(13f);
            rb.setId(7000 + k);
            rb.setPadding(pad, 0, pad, 0);
            rb.setEnabled(!bad);
            rb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (!auto[0]) sp.edit().putString(P_SRC, rr.src).apply();
                }
            });
            rg.addView(rb);
            rbs[k] = rb;
            if (rr.src.equals(savedSrc)) checkedIdx = k;
        }
        if (rbs.length > 0) rbs[checkedIdx].setChecked(true);
        box.addView(rg);

        final CheckBox cb = new CheckBox(act);
        cb.setText(L.t("autoPick"));
        cb.setTextSize(12f);
        cb.setChecked(auto[0]);
        cb.setPadding(pad, (int) (4 * d), pad, 0);
        box.addView(cb);

        final Runnable applyAuto = new Runnable() {
            public void run() {
                boolean on = auto[0];
                for (int k = 0; k < rbs.length; k++) rbs[k].setEnabled(!on && !failed[k]);
                /* 智能模式下把实际选中的源亮出来，让人知道这次走的是哪个镜像 */
                if (on) {
                    for (int k = 0; k < all.size(); k++)
                        if (all.get(k).src.equals(src) && !failed[k]) rbs[k].setChecked(true);
                }
            }
        };
        applyAuto.run();
        cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton v, boolean on) {
                auto[0] = on;
                sp.edit().putBoolean(P_AUTO, on).apply();
                applyAuto.run();
            }
        });

        b.setView(box);
        if (apk != null && apkName != null) {
            b.setPositiveButton(L.t("download"),
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            int idx = rg.getCheckedRadioButtonId() - 7000;
                            String pick = (idx >= 0 && idx < all.size()) ? all.get(idx).src : src;
                            String[] u = resolve(all, tag, pick);
                            /* 手选的源没有这版安装包时，说清楚实际从哪儿拿 */
                            boolean own = false;
                            for (int q = 0; q < all.size(); q++) {
                                Rel r = all.get(q);
                                if (pick.equals(r.src) && r.apk != null && u[0].equals(r.apk)) {
                                    own = true;
                                    break;
                                }
                            }
                            if (!own)
                                Toast.makeText(act, L.t("mirrorFallback"),
                                        Toast.LENGTH_LONG).show();
                            download(act, u[0], u[1]);
                        }
                    });
            b.setNeutralButton(L.t("releasePage"),
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(html)));
                            } catch (Exception ignored) {
                            }
                        }
                    });
        } else {
            b.setPositiveButton(L.t("releasePage"),
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            try {
                                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(html)));
                            } catch (Exception ignored) {
                            }
                        }
                    });
        }
        b.setNegativeButton(L.t("later"), null);
        b.show();
    }

    /* ——— 下载：自己拉，下完直接拉起系统安装器 ——— */

    private static final String UPD_CH = "upd";
    /** 下载完成但用户还没允许「安装未知应用」时，等回到应用再补装 */
    private static File PENDING;

    /** 本地已经有能完整打开的包就直接装，没有才走网络 */
    private static void download(final Activity act, final String url, final String name) {
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            public void run() {
                File have = null;
                try {
                    have = localReady(act, name);
                } catch (Throwable ignored) {
                }
                if (have != null) {
                    DiagLog.log("更新：本地已有完整包 " + have.getName()
                            + "（" + have.length() + " B），跳过下载直接安装");
                    notifyDone(act);
                    final File f = have;
                    ui.post(new Runnable() {
                        public void run() { install(act, f); }
                    });
                    return;
                }
                downloadFromNet(act, url, name);
            }
        }).start();
    }

    /**
     * 本地现成的包：应用私有 apk/ 目录优先（安装器只认这里），
     * 其次是公共下载目录那份复制品——能用就搬回 apk/ 再装。
     * 两个都不可用就返回 null，老老实实重下。
     */
    private static File localReady(Activity act, String name) {
        final String want = ApkCheck.versionOf(name);
        File dir = ApkProvider.dir(act);
        File own = new File(dir, name);
        if (usable(act, own, want)) return own;
        File pub = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), name);
        if (!usable(act, pub, want)) return null;
        try {
            java.io.FileInputStream fi = new java.io.FileInputStream(pub);
            java.io.FileOutputStream fo = new java.io.FileOutputStream(own);
            byte[] b = new byte[64 * 1024];
            int n;
            while ((n = fi.read(b)) > 0) fo.write(b, 0, n);
            fi.close();
            fo.close();
            if (usable(act, own, want)) return own;
        } catch (Throwable t) {
            DiagLog.log("更新：公共目录那份搬回失败 " + t);
        }
        return null;
    }

    /**
     * 能用 = 包能完整打开，而且包里写的版本就是这一次要的那一版。
     * 只认文件名会出事：往那个目录里塞一个改了名的旧包，名字对得上就照样装。
     */
    private static boolean usable(Activity act, File f, String want) {
        if (!ApkCheck.complete(f)) return false;
        String got = apkVersionName(act, f);
        if (got == null) {
            DiagLog.log("更新：读不出包里写的版本，不敢直接用 " + f.getName());
            return false;
        }
        if (want != null && !want.equals(got)) {
            DiagLog.log("更新：版本对不上（文件名要 " + want + "，包里写 " + got
                    + "），不用 " + f.getName());
            return false;
        }
        return true;
    }

    /** 读 APK 里记的 versionName；读不出来返回 null */
    private static String apkVersionName(Activity act, File f) {
        try {
            android.content.pm.PackageInfo pi = act.getPackageManager()
                    .getPackageArchiveInfo(f.getAbsolutePath(), 0);
            if (pi == null || pi.versionName == null || pi.versionName.length() == 0) return null;
            return pi.versionName;
        } catch (Throwable t) {
            return null;
        }
    }


    private static void downloadFromNet(final Activity act, final String url, final String name) {
        final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<HttpURLConnection> connRef =
                new java.util.concurrent.atomic.AtomicReference<HttpURLConnection>();

        /* 进度只在通知面板里给：界面上不弹任何东西，别挡操作，也别多出一堆卡片 */
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            public void run() {
                /* GitHub 资产在国内常拉不动：按镜像 → 原始地址顺序试，哪个通就用哪个 */
                final List<String> chain = urlChain(url);
                Exception last = null;
                for (int a = 0; a < chain.size(); a++) {
                    if (cancelled.get()) break;
                    final int step = a;
                    final int total = chain.size();
                    if (a > 0) {
                        notifyProgress(act, L.t("mirrorTry") + (step + 1) + "/" + total, -1);
                    }
                    try {
                        fetch(act, chain.get(a), name, cancelled, connRef, ui);
                        return;                                   /* 下完了，直接收工 */
                    } catch (Exception e) {
                        if (cancelled.get()) return;
                        last = e;
                    }
                }
                final Exception fe = last;
                final boolean canc = cancelled.get();
                ui.post(new Runnable() {
                    public void run() {
                        if (canc) {
                            Toast.makeText(act, L.t("cancel"), Toast.LENGTH_SHORT).show();
                        } else {
                            notifyFail(act, msg(fe));
                            Toast.makeText(act, L.t("dlFailPrefix") + msg(fe), Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    /** 拉一个候选地址；成功就改好名并拉起安装器，失败抛异常让上层换下一个镜像 */
    private static void fetch(final Activity act, final String url, final String name,
                              final java.util.concurrent.atomic.AtomicBoolean cancelled,
                              final java.util.concurrent.atomic.AtomicReference<HttpURLConnection> connRef,
                              final Handler ui) throws Exception {
                File dir = ApkProvider.dir(act);
                File out = new File(dir, name);
                File part = new File(dir, name + ".part");
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(url).openConnection();
                    connRef.set(c);
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(30000);
                    c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent", "CameraStreamingService");
                    int code = c.getResponseCode();
                    if (code != 200 && code != 206) throw new Exception("HTTP " + code);
                    final int total = c.getContentLength();
                    java.io.InputStream in = c.getInputStream();
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(part);
                    byte[] buf = new byte[64 * 1024];
                    long got = 0, t0 = System.nanoTime(), lastUi = 0;
                    int n, lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelled.get()) throw new Exception("cancelled");
                        fo.write(buf, 0, n);
                        got += n;
                        long now = System.nanoTime();
                        if (now - lastUi > 120_000_000L) {
                            lastUi = now;
                            final long g = got;
                            final double secs = (now - t0) / 1e9;
                            final double mbps = secs > 0.1 ? (g / 1048576.0) / secs : 0;
                            final int pct = total > 0 ? (int) Math.min(100, g * 100 / total)
                                                      : (int) ((now - t0) / 1e9 * 10) % 100;
                            if (total > 0) lastPct = pct;
                            if (total > 0) {
                                notifyProgress(act, pct + "% · " + mb(g) + " / " + mb(total)
                                        + " · " + String.format("%.1f MB/s", mbps), pct);
                            } else {
                                notifyProgress(act, mb(g) + " · "
                                        + String.format("%.1f MB/s", mbps), -1);
                            }
                        }
                    }
                    fo.close();
                    in.close();
                    if (cancelled.get()) throw new Exception("cancelled");
                    if (got <= 0) throw new Exception("空响应");
                    if (out.exists() && !out.delete()) throw new Exception("cannot replace " + name);
                    if (!part.renameTo(out)) throw new Exception("rename failed");
                    /* 字节收齐不等于包是好的（截断/中间缺一段都可能拿到全长的坏包），
                       落盘后按 ZIP 完整读一遍，不过关就删掉让上层换下一个镜像 */
                    if (!ApkCheck.complete(out)) {
                        out.delete();
                        throw new Exception("安装包不完整");
                    }
                    /* 公共下载目录再留一份，方便自己收着或分给别人 */
                    try {
                        File pub = new File(Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOWNLOADS), name);
                        java.io.FileInputStream fi = new java.io.FileInputStream(out);
                        java.io.FileOutputStream po = new java.io.FileOutputStream(pub);
                        byte[] b2 = new byte[64 * 1024];
                        int k;
                        while ((k = fi.read(b2)) > 0) po.write(b2, 0, k);
                        fi.close();
                        po.close();
                    } catch (Exception ignored) {
                    }
                    final File apk = out;
                    notifyDone(act);
                    ui.post(new Runnable() {
                        public void run() {
                            install(act, apk);
                        }
                    });
                } catch (Exception e) {
                    if (!cancelled.get()) {
                        try { part.delete(); } catch (Throwable ignored) {}
                    }
                    throw e;
                } finally {
                    if (c != null) c.disconnect();
                    connRef.set(null);
                }
    }

    /** 1024 进制的人类可读大小 */
    private static String mb(long b) {
        if (b >= 1048576) return String.format("%.1f MB", b / 1048576.0);
        return String.format("%.0f KB", b / 1024.0);
    }

    /** 下载进度通知：pct < 0 表示收掉 */
    /**
     * 下载进度只发在通知面板里：标题、明细（百分比/大小/速度）、细进度条。
     * pct<0 表示给不出百分比（还在换镜像），进度条转不确定态。
     */
    private static void notifyProgress(Activity act, String detail, int pct) {
        try {
            android.app.NotificationManager m =
                    (android.app.NotificationManager) act.getSystemService(Context.NOTIFICATION_SERVICE);
            if (m == null) return;
            android.app.Notification.Builder b = notifBase(act, L.t("downloading"));
            b.setContentText(detail)
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(detail))
                    .setProgress(100, pct < 0 ? 0 : pct, pct < 0)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true);
            m.notify(7001, b.build());
        } catch (Exception ignored) {
        }
    }

    private static void notifyDone(Activity act) {
        try {
            android.app.NotificationManager m =
                    (android.app.NotificationManager) act.getSystemService(Context.NOTIFICATION_SERVICE);
            if (m == null) return;
            android.app.Notification.Builder b = notifBase(act, L.t("downloaded"));
            b.setContentText(L.t("downloadedTip"))
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .setContentIntent(backIntent(act));
            m.notify(7001, b.build());
        } catch (Exception ignored) {
        }
    }

    private static void notifyFail(Activity act, String why) {
        try {
            android.app.NotificationManager m =
                    (android.app.NotificationManager) act.getSystemService(Context.NOTIFICATION_SERVICE);
            if (m == null) return;
            android.app.Notification.Builder b = notifBase(act, L.t("dlFailPrefix") + why);
            b.setOngoing(false).setAutoCancel(true);
            m.notify(7001, b.build());
        } catch (Exception ignored) {
        }
    }

    /** 点通知回到 APP（不承诺"点一下直接装"，装的动作还是安装器自己完成） */
    private static android.app.PendingIntent backIntent(Activity act) {
        android.content.Intent it = new android.content.Intent(act, MainActivity.class);
        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int f = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) f |= android.app.PendingIntent.FLAG_IMMUTABLE;
        return android.app.PendingIntent.getActivity(act, 0, it, f);
    }

    private static android.app.Notification.Builder notifBase(Activity act, String title) {
        android.app.Notification.Builder b =
                android.os.Build.VERSION.SDK_INT >= 26
                        ? new android.app.Notification.Builder(act, UPD_CH)
                        : new android.app.Notification.Builder(act);
        try {
            android.app.NotificationManager m =
                    (android.app.NotificationManager) act.getSystemService(Context.NOTIFICATION_SERVICE);
            if (android.os.Build.VERSION.SDK_INT >= 26 && m != null && m.getNotificationChannel(UPD_CH) == null) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        UPD_CH, L.t("availTitle"), android.app.NotificationManager.IMPORTANCE_DEFAULT);
                ch.setShowBadge(false);
                m.createNotificationChannel(ch);
            }
        } catch (Throwable ignored) {
        }
        b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setShowWhen(false)
                .setPriority(android.app.Notification.PRIORITY_LOW);
        return b;
    }

    /* ——— 先试 Shizuku 静默装（免 root），不行再弹系统安装器 ——— */

    private static final int REQ_SHZ = 4601;
    private static final String SHZ_PKG = "moe.shizuku.privileged.api";
    private static java.lang.ref.WeakReference<Activity> ACT_REF;
    private static boolean SHZ_LISTENER;
    private static boolean SHZ_WAITING;

    private static void install(final Activity act, File apk) {
        if (tryShizuku(act, apk)) return;
        if (awaitShizuku(act, apk)) return;
        openInstaller(act, apk);
    }

    /** 返回 true 表示这次交给 Shizuku 处理（含等授权），不再弹安装器 */
    private static boolean tryShizuku(final Activity act, File apk) {
        // Shizuku 只面向 Android 6.0+；低版本直接走系统安装器
        if (android.os.Build.VERSION.SDK_INT < 23) return false;
        try {
            return tryShizukuInner(act, apk);
        } catch (Throwable t) {
            DiagLog.log("Shizuku：入口异常 " + t);
            return false;
        }
    }

    private static boolean tryShizukuInner(final Activity act, File apk) {
        try {
            boolean ping = rikka.shizuku.Shizuku.pingBinder();
            DiagLog.log("Shizuku：pingBinder=" + ping + "，SDK=" + android.os.Build.VERSION.SDK_INT);
            if (!ping) return false;
            ACT_REF = new java.lang.ref.WeakReference<Activity>(act);
            int perm = rikka.shizuku.Shizuku.checkSelfPermission();
            DiagLog.log("Shizuku：checkSelfPermission=" + perm);
            if (perm != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                PENDING = apk;
                addShzListener();
                rikka.shizuku.Shizuku.requestPermission(REQ_SHZ);
                Toast.makeText(act, L.t("shzNeedPerm"), Toast.LENGTH_LONG).show();
                return true;
            }
            return shzInstall(act, apk);
        } catch (Throwable t) {
            DiagLog.log("Shizuku：检查异常 " + t);
            return false;
        }
    }

    /**
     * Shizuku 装着但还没连上（服务没起、或 binder 还没送到）时，等一小会儿再试，
     * 别一上来就判死刑直接甩给系统安装器。
     */
    private static boolean awaitShizuku(final Activity act, final File apk) {
        try {
            act.getPackageManager().getPackageInfo(SHZ_PKG, 0);
        } catch (Throwable t) {
            DiagLog.log("Shizuku：设备上没有装 Shizuku，直接走系统安装器");
            return false;
        }
        if (SHZ_WAITING) return true;
        SHZ_WAITING = true;
        PENDING = apk;
        ACT_REF = new java.lang.ref.WeakReference<Activity>(act);
        final Activity a = act;
        final Handler ui = new Handler(Looper.getMainLooper());
        final Runnable timeout = new Runnable() {
            public void run() {
                if (!SHZ_WAITING) return;
                SHZ_WAITING = false;
                File f = PENDING;
                PENDING = null;
                DiagLog.log("Shizuku：等 binder 超时（装着呢，但服务没连上）");
                if (f != null && f.exists()) {
                    Toast.makeText(a, L.t("shzNoBinder"), Toast.LENGTH_LONG).show();
                    openInstaller(a, f);
                }
            }
        };
        try {
            rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(
                    new rikka.shizuku.Shizuku.OnBinderReceivedListener() {
                        public void onBinderReceived() {
                            ui.post(new Runnable() {
                                public void run() {
                                    if (!SHZ_WAITING) return;
                                    SHZ_WAITING = false;
                                    ui.removeCallbacks(timeout);
                                    File f = PENDING;
                                    PENDING = null;
                                    DiagLog.log("Shizuku：binder 到了，接着静默安装");
                                    if (f != null && f.exists()) install(a, f);
                                }
                            });
                        }
                    });
        } catch (Throwable t) {
            DiagLog.log("Shizuku：注册 binder 监听失败 " + t);
            SHZ_WAITING = false;
            return false;
        }
        ui.postDelayed(timeout, 6000);
        Toast.makeText(act, L.t("shzConnecting"), Toast.LENGTH_SHORT).show();
        return true;
    }

    private static void addShzListener() {
        if (SHZ_LISTENER) return;
        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(
                    new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                        public void onRequestPermissionResult(int requestCode, int grantResult) {
                            if (requestCode != REQ_SHZ) return;
                            Activity a = ACT_REF == null ? null : ACT_REF.get();
                            File f = PENDING;
                            if (a == null || f == null || !f.exists()) return;
                            PENDING = null;
                            DiagLog.log("Shizuku：授权结果 " + grantResult);
                            if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                install(a, f);
                            } else {
                                Toast.makeText(a, L.t("shzDenied"), Toast.LENGTH_LONG).show();
                                openInstaller(a, f);
                            }
                        }
                    });
            SHZ_LISTENER = true;
        } catch (Throwable t) {
            DiagLog.log("Shizuku：注册授权回调失败 " + t);
        }
    }

    /**
     * 静默安装：把 APK 从 stdin 直接喂给 shell 里的 cat，落 /data/local/tmp 后再 pm install。
     * 这样完全不碰 /sdcard，不需要任何存储权限（用公共 Download 是会写不进去的）。
     */
    private static boolean shzInstall(final Activity act, final File apk) {
        Toast.makeText(act, L.t("shzInstalling"), Toast.LENGTH_SHORT).show();
        final Handler ui = new Handler(Looper.getMainLooper());
        final Activity a = act;
        new Thread(new Runnable() {
            public void run() {
                int code = -1;
                String out = "";
                try {
                    android.os.IBinder b = rikka.shizuku.Shizuku.getBinder();
                    if (b == null) {
                        DiagLog.log("Shizuku：getBinder() 是空的，改走系统安装器");
                    } else {
                        moe.shizuku.server.IShizukuService svc =
                                moe.shizuku.server.IShizukuService.Stub.asInterface(b);
                        String remote = "/data/local/tmp/camstream_update.apk";
                        String script = "cat > " + remote + " && pm install -r " + remote
                                + " && echo CAMSTREAM_INSTALL_OK";
                        moe.shizuku.server.IRemoteProcess rp = svc.newProcess(
                                new String[]{"sh", "-c", script}, null, null);
                        if (rp == null) {
                            DiagLog.log("Shizuku：newProcess 返回空");
                        } else {
                            android.os.ParcelFileDescriptor pfd = rp.getOutputStream();
                            java.io.FileInputStream fi = new java.io.FileInputStream(apk);
                            java.io.FileOutputStream fo =
                                    new java.io.FileOutputStream(pfd.getFileDescriptor());
                            byte[] buf = new byte[64 * 1024];
                            int n;
                            long total = 0;
                            while ((n = fi.read(buf)) > 0) {
                                fo.write(buf, 0, n);
                                total += n;
                            }
                            fi.close();
                            fo.flush();
                            fo.close();
                            try { pfd.close(); } catch (Throwable ignored) { }
                            DiagLog.log("Shizuku：已喂入 " + total + " 字节，等 pm install");
                            out = drain(rp);
                            code = rp.waitFor();
                            DiagLog.log("Shizuku：pm install 退出码 " + code + "，输出「" + out + "」");
                        }
                    }
                } catch (Throwable t) {
                    DiagLog.log("Shizuku：安装异常 " + t);
                }
                final int fc = code;
                final boolean ok = fc == 0 && (out.length() == 0 || out.contains("Success")
                        || out.contains("CAMSTREAM_INSTALL_OK"));
                if (ok) {
                    /* 装完就把下载的包删掉，别每次更新都在存储里留一份。
                       这一句留在当前子线程，不塞进 ui.post —— 文件删除不占主线程 */
                    try { if (apk.delete()) DiagLog.log("更新包已删除：" + apk.getName()); }
                    catch (Throwable ignored) { }
                }
                ui.post(new Runnable() {
                    public void run() {
                        if (ok) {
                            Toast.makeText(a, L.t("shzDone"), Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(a, L.t("shzFail"), Toast.LENGTH_LONG).show();
                            openInstaller(a, apk);
                        }
                    }
                });
            }
        }).start();
        return true;
    }

    /** 读远端子进程 stdout，最多留 4000 字符用于日志 */
    private static String drain(moe.shizuku.server.IRemoteProcess rp) {
        StringBuilder sb = new StringBuilder();
        try {
            android.os.ParcelFileDescriptor p = rp.getInputStream();
            java.io.FileInputStream in = new java.io.FileInputStream(p.getFileDescriptor());
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, "UTF-8"));
                if (sb.length() > 4000) break;
            }
            in.close();
            try { p.close(); } catch (Throwable ignored) { }
        } catch (Throwable ignored) {
        }
        return sb.toString().trim();
    }

    /** 拉起系统安装器；没给「安装未知应用」就先跳设置页 */
    private static void openInstaller(final Activity act, File apk) {
        if (android.os.Build.VERSION.SDK_INT >= 26
                && !act.getPackageManager().canRequestPackageInstalls()) {
            PENDING = apk;
            Toast.makeText(act, L.t("needInstallPerm"), Toast.LENGTH_LONG).show();
            try {
                act.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Exception ignored) {
                try {
                    act.startActivity(new Intent(
                            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
                } catch (Exception ignored2) {
                }
            }
            return;
        }
        PENDING = null;
        try {
            Uri u = ApkProvider.uriFor(apk.getName());
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(u, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, L.t("dlFailPrefix") + msg(e), Toast.LENGTH_LONG).show();
        }
    }

    /** MainActivity.onResume 调：从设置页回来后接着装，仍没权限就明说文件在哪 */
    public static void retryPending(Activity act) {
        if (PENDING == null || !PENDING.exists()) return;
        if (android.os.Build.VERSION.SDK_INT >= 26
                && !act.getPackageManager().canRequestPackageInstalls()) {
            File f = PENDING;
            PENDING = null;
            Toast.makeText(act, String.format(L.t("installPermDenied"), f.getName()),
                    Toast.LENGTH_LONG).show();
            return;
        }
        install(act, PENDING);
    }

    private static String msg(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    /** 版本号比较：1.6.2 vs v1.7 → 后者大 */
    private static int cmp(String a, String b) {
        int[] x = num(a), y = num(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int p = i < x.length ? x[i] : 0;
            int q = i < y.length ? y[i] : 0;
            if (p != q) return p > q ? 1 : -1;
        }
        return 0;
    }

    private static int[] num(String s) {
        if (s == null) return new int[]{0};
        StringBuilder d = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') d.append(c);
            else if (d.length() > 0) d.append('.');
        }
        String[] p = d.toString().split("\\.");
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            try {
                r[i] = Integer.parseInt(p[i]);
            } catch (Exception e) {
                r[i] = 0;
            }
        }
        return r;
    }
}
