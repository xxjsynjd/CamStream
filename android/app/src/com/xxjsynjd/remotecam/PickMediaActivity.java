package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 内置文件浏览器：给播放列表「添加单曲」「追加文件夹」用。
 *
 * 不用系统 SAF 是因为它给的是 content:// 树，MediaExtractor 只吃真实路径，
 * 非主存储还原不出路径就会白选一场；这里直接走 /sdcard 真实目录，选完就是路径。
 *
 * mode = song   ：文件可多选，返回 paths（ArrayList&lt;String&gt;）
 * mode = folder ：点「选这个文件夹」，返回 folder（String）
 *
 * song 模式顶部还有一条命令行（照 Termux 里 find 的习惯）：
 *   /mp3                                   本层搜名字含 mp3 的文件
 *   :find -name "*.mp3" -exec add {} \;    从当前目录往下递归，把 mp3 全挑出来并勾上
 * 认得 -name / -iname / -maxdepth / -type f / -o / -exec … ; ，其余参数会提示看不懂。
 */
public class PickMediaActivity extends Activity {

    public static final String EXT_MODE = "mode";
    public static final String EXT_START = "start";
    public static final String EXT_PATHS = "paths";
    public static final String EXT_FOLDER = "folder";

    private static final String[] AUDIO = {
            ".mp3", ".m4a", ".aac", ".wav", ".ogg", ".oga", ".flac", ".opus",
            ".mp4", ".m4v", ".mkv", ".webm", ".3gp", ".ts"
    };

    /** 递归搜索的安全阀：扫太多会卡，命中太多列表也没法看 */
    private static final int MAX_SCAN = 200000;
    private static final int MAX_HITS = 3000;

    private String mode = "song";
    private File dir;
    /** cd - 用：上一个目录 */
    private String lastDir;
    private final List<File> rows = new ArrayList<File>();
    private final List<String> picked = new ArrayList<String>();
    private final List<Boolean> isDir = new ArrayList<Boolean>();
    /** 当前目录这一层的内容（不过滤），/ 模式只在这上面筛 */
    private final List<File> levelRows = new ArrayList<File>();
    /** 命令搜索结果；null 表示在浏览目录 */
    private List<File> hitRows = null;
    private String filter = "";
    private ListView list;
    private TextView pathLab;
    private TextView cmdHint;
    private EditText cmdBox;
    private Button okBtn;

    /** 每次执行命令 +1，老线程回灌时对不上就丢掉 */
    private int findGen = 0;
    private volatile boolean findCancel = false;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Secure.apply(this);
        mode = getIntent() == null ? "song" : getIntent().getStringExtra(EXT_MODE);
        if (!"folder".equals(mode)) mode = "song";
        /* 当前目录和命令弹窗的 pwd 共用一份（acl/cmd_cwd）：命令里 cd 到哪儿这里就从哪儿开，
           这里点进、点上一级出去，命令里 pwd 也跟着变。以前两边各记各的，看着像两个目录 */
        String st = getIntent() == null ? null : getIntent().getStringExtra(EXT_START);
        if (st == null || st.length() == 0) st = acl().getString("cmd_cwd", "");
        dir = new File(st != null && st.length() > 0 ? st : "/sdcard");
        if (!dir.isDirectory()) dir = new File("/sdcard");
        if (!dir.isDirectory()) dir = new File("/sdcard/Music");
        if (!dir.isDirectory()) dir = new File("/");
        shareCwd();
        DiagLog.log("打开媒体选择器（" + mode + "）起始 " + dir.getAbsolutePath());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#1E1E1E"));

        final float dp = getResources().getDisplayMetrics().density;

        TextView title = new TextView(this);
        title.setText("song".equals(mode) ? "添加单曲" : "追加文件夹");
        title.setTextColor(Color.parseColor("#E5E7EB"));
        title.setTextSize(16);
        title.setPadding((int) (dp * 14), (int) (dp * 12), (int) (dp * 14), (int) (dp * 4));
        root.addView(title);

        pathLab = new TextView(this);
        pathLab.setTextColor(PanelKit.TEXT_MUTED);
        pathLab.setTextSize(11);
        pathLab.setPadding((int) (dp * 14), 0, (int) (dp * 14), (int) (dp * 8));
        root.addView(pathLab);

        /* 命令行：只在挑文件的模式里出现，选文件夹时用不上 */
        if ("song".equals(mode)) {
            cmdBox = new EditText(this);
            cmdBox.setSingleLine(true);
            cmdBox.setTextSize(13);
            cmdBox.setTypeface(android.graphics.Typeface.MONOSPACE);
            cmdBox.setTextColor(Color.parseColor("#E5E7EB"));
            cmdBox.setHintTextColor(Color.parseColor("#6B7280"));
            cmdBox.setHint(L.t("pickCmdPh"));
            cmdBox.setBackgroundColor(Color.parseColor("#2A2A2A"));
            cmdBox.setInputType(InputType.TYPE_CLASS_TEXT);
            cmdBox.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            cmdBox.setPadding((int) (dp * 10), (int) (dp * 7), (int) (dp * 10), (int) (dp * 7));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.setMargins((int) (dp * 10), 0, (int) (dp * 10), (int) (dp * 4));
            root.addView(cmdBox, clp);

            cmdHint = new TextView(this);
            cmdHint.setText(L.t("pickCmdHint"));
            cmdHint.setTextColor(Color.parseColor("#6B7280"));
            cmdHint.setTextSize(10);
            cmdHint.setPadding((int) (dp * 14), 0, (int) (dp * 14), (int) (dp * 6));
            root.addView(cmdHint);

            cmdBox.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b2, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b2, int c) { }
                @Override public void afterTextChanged(Editable s) { onCmdChanged(s.toString()); }
            });
            cmdBox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                @Override public boolean onEditorAction(TextView v, int action, android.view.KeyEvent e) {
                    String text = v.getText().toString();
                    if (text.startsWith(":")) {
                        runFind(text.substring(1).trim());
                        return true;
                    }
                    return false;
                }
            });
        }

        list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(new RowAdapter());
        root.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding((int) (dp * 8), (int) (dp * 6), (int) (dp * 8), (int) (dp * 8));

        Button cancel = new Button(this);
        cancel.setText(L.t("cancel"));
        cancel.setTextSize(12);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                findCancel = true;
                finish();
            }
        });
        bar.addView(cancel, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        okBtn = new Button(this);
        okBtn.setTextSize(12);
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent out = new Intent();
                if ("folder".equals(mode)) {
                    out.putExtra(EXT_FOLDER, dir.getAbsolutePath());
                } else {
                    out.putStringArrayListExtra(EXT_PATHS, new ArrayList<String>(picked));
                }
                setResult(RESULT_OK, out);
                finish();
            }
        });
        bar.addView(okBtn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bar);

        setContentView(root);

        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                File f = rows.get(pos);
                if (isDir.get(pos)) {
                    /* 从搜索结果里点目录：回到浏览，别让结果列表和 dir 打架 */
                    hitRows = null;
                    if (cmdBox != null) cmdBox.setText("");
                    dir = f;
                    shareCwd();
                    loadDir();
                    return;
                }
                String path = f.getAbsolutePath();
                if (!"song".equals(mode)) return;
                if (picked.contains(path)) picked.remove(path);
                else picked.add(path);
                refreshOk();
                ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
            }
        });
        loadDir();
    }

    @Override protected void onDestroy() {
        findCancel = true;
        super.onDestroy();
    }

    /* ---------------- 命令行：/ 本层搜索，: 跑 find ---------------- */

    private void onCmdChanged(String text) {
        if (cmdBox == null) return;
        if (text.startsWith(":")) {
            /* 命令模式：等回车再跑，输入过程中别反复扫盘 */
            filter = "";
            if (hitRows == null) applyView();
            if (cmdHint != null) cmdHint.setText(L.t("pickCmdHint"));
            return;
        }
        findCancel = true;           /* 一改输入就放弃上一条命令的结果 */
        hitRows = null;
        if (text.startsWith("/")) {
            filter = text.substring(1).trim().toLowerCase();
        } else {
            filter = "";
        }
        applyView();
    }

    /** 跑 find：从当前目录往下递归，把匹配到的媒体文件全勾上 */
    /** cd：按 Termux 的语义切目录（.. 上一级、- 回上一个、空回 /sdcard、其余按当前目录解析） */
    private void cmdCd(String arg) {
        String a = arg == null ? "" : arg.trim();
        File t;
        if (a.length() == 0) {
            t = new File(CmdBar.home());
        } else if (a.equals("..")) {
            t = dir.getParentFile();
        } else if (a.equals("-")) {
            t = new File(lastDir == null ? CmdBar.home() : lastDir);
        } else {
            t = CmdBar.resolve(a, dir.getAbsolutePath());
        }
        if (t == null || !t.isDirectory()) {
            Toast.makeText(this, String.format(L.t("cmdBadDir"), a), Toast.LENGTH_LONG).show();
            return;
        }
        lastDir = dir.getAbsolutePath();
        dir = t;
        shareCwd();
        if (cmdBox != null) cmdBox.setText("");
        findCancel = true;
        loadDir();
        pathLab.setText(dir.getAbsolutePath());
    }

    /** -exec 真执行：把整段交给随包 GNU find，外部命令由它 fork/exec 逐个跑，输出原样给人看 */
    private void runFindExec(String line) {
        final String args = CmdBar.findArgs(line);
        final int myGen = ++findGen;
        findCancel = false;
        pathLab.setText(L.t("pickCmdRunning"));
        final String base = dir == null ? "/sdcard" : dir.getAbsolutePath();
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder why = new StringBuilder();
                final String out = GnuFind.runFindExec(PickMediaActivity.this, base, line, why);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (myGen != findGen || isFinishing()) return;
                        if (out == null) {
                            pathLab.setText(L.t("pickCmdPh"));
                            Toast.makeText(PickMediaActivity.this,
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
                        pathLab.setText(String.format(L.t("cmdExecDone"), n));
                        new ObsDialog(PickMediaActivity.this)
                                .setTitle(L.t("cmdExecTitle"))
                                .setMessage(s.toString())
                                .setPositiveButton(L.t("ok"), null)
                                .show();
                        DiagLog.log("find -exec " + args + " → " + n + " 行");
                    }
                });
            }
        }).start();
    }

    /** 这一条是不是 ":gnu ..." —— 是就整串交给随包编的 GNU find */
    private static boolean isGnuExpr(String expr) {
        if (expr == null || expr.length() < 3) return false;
        if (!expr.substring(0, 3).equalsIgnoreCase("gnu")) return false;
        return expr.length() == 3 || Character.isWhitespace(expr.charAt(3));
    }

    /** 借 Termux 跑 GNU find，命中的文件全部勾上 */
    private void runGnu(String args) {
        final int myGen = ++findGen;
        findCancel = false;
        pathLab.setText(L.t("pickCmdRunning"));
        final String base = dir == null ? "/sdcard" : dir.getAbsolutePath();
        new Thread(new Runnable() {
            @Override public void run() {
                final StringBuilder why = new StringBuilder();
                final String out = GnuFind.run(PickMediaActivity.this, base, args, why);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (myGen != findGen || isFinishing()) return;
                        if (out == null) {
                            pathLab.setText(L.t("pickCmdPh"));
                            Toast.makeText(PickMediaActivity.this,
                                    String.format(L.t("cmdGnuFail"), why.toString()),
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        final List<File> hits = new ArrayList<File>();
                        for (String line : out.split("\n")) {
                            line = line.trim();
                            if (line.length() == 0) continue;
                            if (line.startsWith("find:") || line.startsWith("GNUPUT")) continue;
                            File f = line.startsWith("/") ? new File(line) : new File(base, line);
                            if (f.isFile()) hits.add(f);
                        }
                        hitRows = hits;
                        rows.clear();
                        isDir.clear();
                        picked.clear();
                        for (File f : hits) {
                            rows.add(f);
                            isDir.add(false);
                            picked.add(f.getAbsolutePath());
                        }
                        pathLab.setText(String.format(L.t("pickCmdFound"), hits.size()));
                        refreshOk();
                        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
                        list.setSelection(0);
                        DiagLog.log("gnu " + args + " 命中 " + hits.size() + " 个");
                    }
                });
            }
        }).start();
    }

    private void runFind(String expr) {
        /* 先认命令词。原来这里直接丢给 parseCmd，而 parseCmd 会把任何不以 - 开头的
           第一个词当成文件通配符 —— 于是 :cd / :ls / :pwd 这种单字命令全变成「搜一个叫
           cd 的文件」，看着就像"敲什么都在搜索"。命令就是命令，得先分流掉。 */
        String line = expr == null ? "" : expr.trim();
        int sp = line.indexOf(' ');
        String word = (sp < 0 ? line : line.substring(0, sp)).toLowerCase(java.util.Locale.ROOT);
        String rest = sp < 0 ? "" : line.substring(sp + 1).trim();

        if (word.equals("gnu")) {
            if (CmdBar.hasRealExec(line)) { runFindExec(line); return; }
            runGnu(rest);
            return;
        }
        if (word.equals("cd") || word.equals("chdir")) { cmdCd(rest); return; }
        if (word.equals("pwd")) {
            if (cmdBox != null) cmdBox.setText("");
            pathLab.setText(dir.getAbsolutePath());
            Toast.makeText(this, dir.getAbsolutePath(), Toast.LENGTH_LONG).show();
            return;
        }
        if (word.equals("ls") || word.equals("ll") || word.equals("dir")) {
            if (cmdBox != null) cmdBox.setText("");
            pathLab.setText(dir.getAbsolutePath());
            Toast.makeText(this, L.t("pickLsHint"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (word.equals("add") || word.equals("scan")) {
            if (cmdBox != null) cmdBox.setText("");
            Toast.makeText(this, L.t("pickAddHint"), Toast.LENGTH_LONG).show();
            return;
        }
        if (word.equals("help") || word.equals("?")) {
            if (cmdBox != null) cmdBox.setText("");
            Toast.makeText(this, L.t("pickCmdHint"), Toast.LENGTH_LONG).show();
            return;
        }
        /* find 后面跟 -exec 的是「找到并执行」，得真跑，不能只勾选 */
        if (word.equals("find") && CmdBar.hasRealExec(line)) { runFindExec(line); return; }
        /* 剩下的：只认 find 写法和带通配符的写法，别的一律报错，不能默默变成「搜全部」 */
        if (!word.equals("find") && line.indexOf('*') < 0) {
            if (cmdBox != null) cmdBox.setText("");
            Toast.makeText(this, L.t("pickCmdBad"), Toast.LENGTH_LONG).show();
            return;
        }
        final Cmd c = parseCmd(expr);
        if (c == null) {
            Toast.makeText(this, L.t("pickCmdBad"), Toast.LENGTH_LONG).show();
            return;
        }
        final int myGen = ++findGen;
        findCancel = false;
        pathLab.setText(L.t("pickCmdRunning"));
        final File start = dir;
        new Thread(new Runnable() {
            @Override public void run() {
                final List<File> hits = new ArrayList<File>();
                final int[] scanned = new int[] { 0 };
                scan(start, c, 0, hits, scanned);
                final boolean cut = hits.size() >= MAX_HITS || scanned[0] >= MAX_SCAN;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (myGen != findGen || isFinishing()) return;
                        hitRows = hits;
                        rows.clear();
                        isDir.clear();
                        picked.clear();
                        for (File f : hits) {
                            rows.add(f);
                            isDir.add(false);
                            picked.add(f.getAbsolutePath());
                        }
                        pathLab.setText(cut
                                ? String.format(L.t("pickCmdTooMany"), hits.size())
                                : String.format(L.t("pickCmdFound"), hits.size()));
                        refreshOk();
                        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
                        list.setSelection(0);
                        DiagLog.log("命令 " + expr + " 命中 " + hits.size() + " 个（扫了 "
                                + scanned[0] + " 项）");
                    }
                });
            }
        }).start();
    }

    /** 解析 find 那套参数；认不出的返回 null */
    private static class Cmd {
        final List<String> globs = new ArrayList<String>();
        final List<Boolean> icase = new ArrayList<Boolean>();
        int maxDepth = 99;
    }

    private Cmd parseCmd(String expr) {
        List<String> tk = tokenize(expr);
        Cmd c = new Cmd();
        for (int i = 0; i < tk.size(); i++) {
            String t = tk.get(i);
            if ("find".equals(t) || ".".equals(t)) continue;
            if ("-name".equals(t) || "-iname".equals(t)) {
                if (i + 1 >= tk.size()) return null;
                c.globs.add(tk.get(++i));
                c.icase.add("-iname".equals(t));
            } else if ("-maxdepth".equals(t)) {
                if (i + 1 >= tk.size()) return null;
                try {
                    c.maxDepth = Integer.parseInt(tk.get(++i));
                } catch (Exception e) {
                    return null;
                }
                if (c.maxDepth < 0) return null;
            } else if ("-type".equals(t)) {
                if (i + 1 >= tk.size()) return null;
                i++;                          /* 只处理文件，-type 的值不参与筛选 */
            } else if ("-exec".equals(t)) {
                i = skipExec(tk, i);
                if (i < 0) return null;
            } else if ("-o".equals(t) || "-or".equals(t) || "-a".equals(t)
                    || "-and".equals(t) || "-print".equals(t) || "-print0".equals(t)) {
                /* 逻辑连接和打印项，结果一样 */
            } else if (!t.startsWith("-") && c.globs.isEmpty()
                    && (t.indexOf('*') >= 0 || t.indexOf('.') >= 0)) {
                c.globs.add(t);               /* 裸写 *.mp3 / mp3 这种才当通配符 */
                c.icase.add(false);
            } else {
                return null;
            }
        }
        return c.globs.isEmpty() ? null : c;
    }

    /** 跳过 -exec … ; 这一段，返回分号所在下标 */
    private static int skipExec(List<String> tk, int i) {
        for (int j = i + 1; j < tk.size(); j++) {
            if (";".equals(tk.get(j)) || "\\;".equals(tk.get(j))) return j;
        }
        return -1;
    }

    /** 按 shell 的规矩切词：双引号里算一个词，反斜杠转义下一个字符 */
    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false, has = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (inQuote) {
                if (ch == '"') inQuote = false;
                else if (ch == '\\' && i + 1 < s.length()) cur.append(s.charAt(++i));
                else cur.append(ch);
                continue;
            }
            if (ch == '"') { inQuote = true; has = true; continue; }
            if (ch == '\\' && i + 1 < s.length()) { cur.append(s.charAt(++i)); has = true; continue; }
            if (ch == ' ' || ch == '\t' || ch == '\n') {
                if (has || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
                continue;
            }
            cur.append(ch);
        }
        if (has || cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static boolean matchAny(String name, Cmd c) {
        for (int i = 0; i < c.globs.size(); i++) {
            if (matchGlob(name, c.globs.get(i), c.icase.get(i))) return true;
        }
        return false;
    }

    /** 通配符 → 正则：* 任意串、? 单字符 */
    private static boolean matchGlob(String name, String glob, boolean icase) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char ch = glob.charAt(i);
            if (ch == '*') re.append(".*");
            else if (ch == '?') re.append('.');
            else if ("\\.[]{}()+-^$|".indexOf(ch) >= 0) re.append('\\').append(ch);
            else re.append(ch);
        }
        try {
            return name.matches((icase ? "(?i)" : "") + re);
        } catch (Exception e) {
            return false;
        }
    }

    private void scan(File d, Cmd c, int depth, List<File> hits, int[] scanned) {
        if (findCancel || hits.size() >= MAX_HITS || scanned[0] >= MAX_SCAN) return;
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (findCancel || hits.size() >= MAX_HITS || scanned[0] >= MAX_SCAN) return;
            scanned[0]++;
            if (f.isDirectory()) {
                if (depth + 1 > c.maxDepth) continue;
                scan(f, c, depth + 1, hits, scanned);
            } else if (depth <= c.maxDepth && isMedia(f.getName()) && matchAny(f.getName(), c)) {
                hits.add(f);
            }
        }
    }

    /* ---------------- 目录浏览 / 过滤 ---------------- */

    private android.content.SharedPreferences acl() {
        return getSharedPreferences("acl", MODE_PRIVATE);
    }

    /** 把这里的当前目录交给命令弹窗的 pwd：两边同一个 key，谁动了另一头都看得见 */
    private void shareCwd() {
        try {
            acl().edit().putString("cmd_cwd", dir.getAbsolutePath()).apply();
        } catch (Throwable ignored) { }
    }

    private void loadDir() {
        hitRows = null;
        levelRows.clear();
        File parent = dir.getParentFile();
        if (parent != null) levelRows.add(parent);
        File[] fs = dir.listFiles();
        if (fs != null) {
            Arrays.sort(fs, new java.util.Comparator<File>() {
                @Override public int compare(File a, File b) {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (File f : fs) {
                if (f.isDirectory()) levelRows.add(f);
                else if (isMedia(f.getName())) levelRows.add(f);
            }
        }
        applyView();
        list.setSelection(0);
    }

    /** 按当前状态铺列表：浏览（可带 / 关键字）或命令结果 */
    private void applyView() {
        rows.clear();
        isDir.clear();
        int matched = 0;
        if (hitRows != null) {
            for (File f : hitRows) {
                rows.add(f);
                isDir.add(false);
            }
            pathLab.setText(dir.getAbsolutePath() + "  →  " + hitRows.size() + " 个结果");
        } else {
            for (File f : levelRows) {
                boolean isParent = f.equals(dir.getParentFile());
                if (isParent) {
                    rows.add(f);
                    isDir.add(true);
                    continue;
                }
                if (f.isDirectory()) {
                    if (filter.length() > 0) continue;   /* 搜索只看文件 */
                    rows.add(f);
                    isDir.add(true);
                } else {
                    if (filter.length() > 0
                            && f.getName().toLowerCase().indexOf(filter) < 0) continue;
                    if (filter.length() > 0) matched++;
                    rows.add(f);
                    isDir.add(false);
                }
            }
            pathLab.setText(filter.length() > 0
                    ? dir.getAbsolutePath() + "  →  " + String.format(L.t("pickFilterFound"), matched)
                    : dir.getAbsolutePath());
        }
        refreshOk();
        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
    }

    private void refreshOk() {
        if (okBtn == null) return;
        if ("folder".equals(mode)) {
            okBtn.setText("选这个文件夹");
        } else {
            okBtn.setText(picked.isEmpty() ? "选这些（0）" : "选这些（" + picked.size() + "）");
        }
        okBtn.setEnabled("folder".equals(mode) || !picked.isEmpty());
    }

    private static boolean isMedia(String n) {
        String ln = n.toLowerCase();
        for (String e : AUDIO) if (ln.endsWith(e)) return true;
        return false;
    }

    private class RowAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int pos, View cv, ViewGroup parent) {
            TextView tv = cv instanceof TextView ? (TextView) cv : new TextView(PickMediaActivity.this);
            float dp = getResources().getDisplayMetrics().density;
            tv.setTextSize(13);
            tv.setPadding((int) (dp * 14), (int) (dp * 9), (int) (dp * 14), (int) (dp * 9));
            File f = rows.get(pos);
            boolean d = isDir.get(pos);
            if (d) {
                boolean up = f.equals(dir.getParentFile());
                tv.setText(up ? "..  上一级" : f.getName() + "/");
                tv.setTextColor(Color.parseColor("#E5E7EB"));
                tv.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_obs_folder, 0, 0, 0);
            } else {
                boolean sel = picked.contains(f.getAbsolutePath());
                tv.setText((sel ? "✓ " : "") + f.getName());
                tv.setTextColor(sel ? Color.parseColor("#3B82F6") : Color.parseColor("#DDDDDD"));
                tv.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_obs_media, 0, 0, 0);
            }
            tv.setCompoundDrawablePadding((int) (dp * 8));
            tv.setBackgroundColor(Color.parseColor("#2A2A2A"));
            return tv;
        }
    }
}
