package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;

/**
 * 站点与请求规则：入站 / 出站两张规则表，右上角菜单增删改，支持多选批量删除。
 */
public class RulesActivity extends Activity {

    private LinearLayout body;
    private LinearLayout selectBar;
    private TextView selectInfo;
    private final ArrayList<Integer> selected = new ArrayList<Integer>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Rules.init(this);
        setTitle(L.t("rulesTitle"));

        int pad = (int) (getResources().getDisplayMetrics().density * 12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        selectBar = new LinearLayout(this);
        selectBar.setOrientation(LinearLayout.HORIZONTAL);
        selectBar.setVisibility(View.GONE);
        selectBar.setPadding(pad, pad / 2, pad, pad / 2);

        selectInfo = new TextView(this);
        selectInfo.setTextSize(13f);
        selectBar.addView(selectInfo, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button delBtn = new Button(this);
        delBtn.setText(L.t("rulesDel"));
        delBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { deleteSelected(); }
        });
        selectBar.addView(delBtn);

        root.addView(selectBar);

        ScrollView sv = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(pad, 0, pad, pad);
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        render();
    }

    private void render() {
        body.removeAllViews();
        selected.clear();
        selectBar.setVisibility(View.GONE);

        java.util.List<Rules.Rule> ls = Rules.list();
        addGroup(L.t("rulesIn"), Rules.IN, ls);
        addGroup(L.t("rulesOut"), Rules.OUT, ls);

        if (ls.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(L.t("rulesEmpty"));
            empty.setPadding(0, 30, 0, 30);
            body.addView(empty);
        }
        invalidateOptionsMenu();
    }

    private void addGroup(String title, int dir, java.util.List<Rules.Rule> ls) {
        TextView h = new TextView(this);
        h.setText("▶ " + title);
        h.setTextSize(16f);
        h.setTextColor(Color.rgb(60, 60, 60));
        h.setPadding(0, 26, 0, 10);
        body.addView(h);

        int shown = 0;
        for (int i = 0; i < ls.size(); i++) {
            Rules.Rule r = ls.get(i);
            if (r.dir != dir) continue;
            shown++;
            body.addView(rowView(i, r));
        }
        if (shown == 0) {
            TextView none = new TextView(this);
            none.setText("    " + L.t("rulesNone"));
            none.setTextSize(12f);
            none.setTextColor(Color.rgb(140, 140, 140));
            body.addView(none);
        }
    }

    private View rowView(final int index, Rules.Rule r) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 10, 0, 10);

        final CheckBox cb = new CheckBox(this);
        cb.setChecked(false);
        cb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (cb.isChecked()) { if (!selected.contains(index)) selected.add(index); }
                else selected.remove(Integer.valueOf(index));
                refreshSelectBar();
            }
        });
        row.addView(cb);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        String act = r.action == Rules.ALLOW ? L.t("rulesAllow")
                : (r.action == Rules.DENY ? L.t("rulesDeny") : L.t("rulesAsk"));
        TextView line1 = new TextView(this);
        line1.setText((r.enabled ? "● " : "○ ") + (r.name.length() == 0 ? L.t("rulesUnnamed") : r.name)
                + "   [" + act + "]");
        line1.setTextSize(15f);
        int color;
        if (!r.enabled) color = Color.rgb(150, 150, 150);
        else if (r.action == Rules.DENY) color = Color.rgb(190, 60, 60);
        else if (r.action == Rules.ALLOW) color = Color.rgb(40, 140, 80);
        else color = Color.rgb(170, 130, 30);
        line1.setTextColor(color);
        col.addView(line1);

        TextView line2 = new TextView(this);
        line2.setText(L.t("rulesAddr") + " " + r.addr + "    " + L.t("rulesPorts") + " " + r.ports
                + (r.note.length() > 0 ? "    " + r.note : ""));
        line2.setTextSize(12f);
        line2.setTextColor(Color.rgb(120, 120, 120));
        col.addView(line2);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { editDialog(index, r.dir); }
        });
        return row;
    }

    private void refreshSelectBar() {
        if (selected.isEmpty()) {
            selectBar.setVisibility(View.GONE);
        } else {
            selectBar.setVisibility(View.VISIBLE);
            selectInfo.setText(L.t("rulesSelected") + selected.size());
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, L.t("rulesNewIn"));
        menu.add(0, 2, 1, L.t("rulesNewOut"));
        if (!selected.isEmpty()) {
            menu.add(0, 3, 2, L.t("rulesDel"));
            menu.add(0, 4, 3, L.t("rulesRename"));
        }
        menu.add(0, 5, 4, L.t("rulesExport"));
        menu.add(0, 6, 5, L.t("rulesImport"));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case 1: editDialog(-1, Rules.IN); return true;
            case 2: editDialog(-1, Rules.OUT); return true;
            case 3: deleteSelected(); return true;
            case 4: renameSelected(); return true;
            case 5: exportRules(); return true;
            case 6: importRules(); return true;
            default: return super.onOptionsItemSelected(item);
        }
    }

    private void deleteSelected() {
        if (selected.isEmpty()) {
            Toast.makeText(this, L.t("rulesDelNone"), Toast.LENGTH_SHORT).show();
            return;
        }
        final int count = selected.size();
        new AlertDialog.Builder(this)
                .setTitle(L.t("rulesDel"))
                .setMessage(L.t("rulesDeleteConfirm") + " " + count + " " + L.t("rulesDelUnit"))
                .setPositiveButton(L.t("ok"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        int n = Rules.remove(new ArrayList<Integer>(selected));
                        DiagLog.log("删除规则 " + n + " 条");
                        Toast.makeText(RulesActivity.this, L.t("rulesDelDone") + n, Toast.LENGTH_SHORT).show();
                        render();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void renameSelected() {
        if (selected.size() != 1) {
            Toast.makeText(this, L.t("rulesRenameOne"), Toast.LENGTH_SHORT).show();
            return;
        }
        final int idx = selected.get(0);
        Rules.Rule r = Rules.get(idx);
        if (r == null) return;
        final EditText et = new EditText(this);
        et.setText(r.name);
        new AlertDialog.Builder(this)
                .setTitle(L.t("rulesRename"))
                .setView(et)
                .setPositiveButton(L.t("ok"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Rules.Rule nr = Rules.get(idx);
                        if (nr != null) { nr.name = et.getText().toString(); Rules.set(idx, nr); }
                        render();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void editDialog(final int index, int dir) {
        final Rules.Rule cur = index >= 0 ? Rules.get(index) : null;
        final Rules.Rule r = cur != null ? cur : new Rules.Rule();
        if (cur == null) r.dir = dir;

        int pad = (int) (getResources().getDisplayMetrics().density * 16);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);

        final EditText name = new EditText(this);
        name.setHint(L.t("rulesName"));
        name.setText(r.name);
        box.addView(name);

        // 筛选条件：网站（按域名/IP）/ 程序（按 Termux 里的二进制路径）
        TextView fl = new TextView(this);
        fl.setText(L.t("rulesFilter"));
        fl.setTextSize(13f);
        fl.setPadding(0, 10, 0, 2);
        box.addView(fl);

        final RadioGroup kg = new RadioGroup(this);
        kg.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton kw = new RadioButton(this);
        kw.setText(L.t("rulesKindWeb"));
        kw.setId(200);
        RadioButton kp = new RadioButton(this);
        kp.setText(L.t("rulesKindProgram"));
        kp.setId(201);
        kg.addView(kw);
        kg.addView(kp);
        kg.check(r.kind == Rules.KIND_PROGRAM ? 201 : 200);
        box.addView(kg);

        LinearLayout addrRow = new LinearLayout(this);
        addrRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText addr = new EditText(this);
        addr.setText(r.addr);
        addrRow.addView(addr, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Button browse = new Button(this);
        browse.setText(L.t("rulesBrowse"));
        browse.setVisibility(r.kind == Rules.KIND_PROGRAM ? View.VISIBLE : View.GONE);
        browse.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { browseFor(addr); }
        });
        addrRow.addView(browse);
        box.addView(addrRow);

        addr.setHint(r.kind == Rules.KIND_PROGRAM ? L.t("rulesProgramHint") : L.t("rulesAddrHint"));
        kg.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup g, int id) {
                boolean prog = (id == 201);
                browse.setVisibility(prog ? View.VISIBLE : View.GONE);
                addr.setHint(prog ? L.t("rulesProgramHint") : L.t("rulesAddrHint"));
            }
        });

        final EditText ports = new EditText(this);
        ports.setHint(L.t("rulesPortsHint"));
        ports.setText(r.ports);
        box.addView(ports);

        final RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rbA = new RadioButton(this);
        rbA.setText(L.t("rulesAllow"));
        rbA.setId(100);
        RadioButton rbD = new RadioButton(this);
        rbD.setText(L.t("rulesDeny"));
        rbD.setId(101);
        RadioButton rbQ = new RadioButton(this);
        rbQ.setText(L.t("rulesAsk"));
        rbQ.setId(102);
        rg.addView(rbA);
        rg.addView(rbD);
        rg.addView(rbQ);
        rg.check(r.action == Rules.ALLOW ? 100 : (r.action == Rules.DENY ? 101 : 102));
        box.addView(rg);

        final EditText note = new EditText(this);
        note.setHint(L.t("rulesNote"));
        note.setText(r.note);
        box.addView(note);

        final CheckBox en = new CheckBox(this);
        en.setText(L.t("rulesEnabled"));
        en.setChecked(r.enabled);
        box.addView(en);

        new AlertDialog.Builder(this)
                .setTitle((r.dir == Rules.IN ? L.t("rulesIn") : L.t("rulesOut"))
                        + " · " + (index >= 0 ? L.t("rulesEdit") : L.t("rulesNew")))
                .setView(box)
                .setPositiveButton(L.t("rulesSave"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        r.name = name.getText().toString();
                        r.addr = addr.getText().toString().trim();
                        if (r.addr.length() == 0) r.addr = "*";
                        r.ports = ports.getText().toString().trim();
                        if (r.ports.length() == 0) r.ports = "*";
                        r.note = note.getText().toString();
                        r.enabled = en.isChecked();
                        r.kind = (kg.getCheckedRadioButtonId() == 201)
                                ? Rules.KIND_PROGRAM : Rules.KIND_WEB;
                        int id = rg.getCheckedRadioButtonId();
                        r.action = id == 100 ? Rules.ALLOW : (id == 101 ? Rules.DENY : Rules.ASK);
                        if (index >= 0) Rules.set(index, r);
                        else Rules.add(r);
                        DiagLog.log("规则保存：" + r.name + " dir=" + r.dir + " act=" + r.action);
                        render();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 浏览：Termux 二进制清单（camctl binlist 生成）/ 本地文件 */
    private void browseFor(final EditText addr) {
        String[] src = {L.t("rulesBrowseTermux"), L.t("rulesBrowseLocal")};
        new AlertDialog.Builder(this)
                .setTitle(L.t("rulesBrowse"))
                .setItems(src, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (w == 0) browseRemote(addr, "/data/data/com.termux/files/usr/bin");
                        else browseDir(addr, "/sdcard/CamStream");
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    /** 实时向 camctl web（12570）要目录内容，拿不到再退到本地清单文件 */
    private String fetchFs(String path) {
        try {
            String u = "http://127.0.0.1:12570/fs?path="
                    + java.net.URLEncoder.encode(path, "UTF-8");
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
            c.setConnectTimeout(1800);
            c.setReadTimeout(3500);
            if (c.getResponseCode() != 200) return null;
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            in.close();
            c.disconnect();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private android.app.ProgressDialog scanDlg;

    /** 扫描期的等待框 */
    private void showScan(final String path) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                hideScanNow();
                scanDlg = new android.app.ProgressDialog(RulesActivity.this);
                scanDlg.setMessage(L.t("rulesScanning") + "\n" + path);
                scanDlg.setIndeterminate(true);
                scanDlg.setCancelable(true);
                scanDlg.setCanceledOnTouchOutside(false);
                try { scanDlg.show(); } catch (Throwable ignored) {}
            }
        });
    }

    private void hideScan() {
        runOnUiThread(new Runnable() {
            @Override public void run() { hideScanNow(); }
        });
    }

    private void hideScanNow() {
        if (scanDlg != null) {
            try { if (scanDlg.isShowing()) scanDlg.dismiss(); } catch (Throwable ignored) {}
            scanDlg = null;
        }
    }

    private void browseRemote(final EditText addr, final String path) {
        showScan(path);
        browseRemote0(addr, path);
    }

    private void browseRemote0(final EditText addr, final String path) {
        new Thread(new Runnable() {
            @Override public void run() {
                String viaIntent = TermuxFs.list(RulesActivity.this, path, 4500);
                if (viaIntent == null || viaIntent.trim().isEmpty()) viaIntent = fetchFs(path);
                final String body = viaIntent;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        hideScanNow();
                        if (body == null || body.trim().isEmpty()) {
                            Toast.makeText(RulesActivity.this, L.t("rulesFsOffline"), Toast.LENGTH_LONG).show();
                            browseFallbackList(addr);
                            return;
                        }
                        showRemoteList(addr, path, body);
                    }
                });
            }
        }).start();
    }

    /** 兼容两种输出：Termux 的 ls -1p（目录带 /）与 camctl /fs 的 "D/F 名字 大小" */
    private void showRemoteList(final EditText addr, final String path, String body) {
        java.util.ArrayList<String> names = new java.util.ArrayList<String>();
        java.util.ArrayList<Boolean> dirs = new java.util.ArrayList<Boolean>();
        names.add("..  " + L.t("rulesUp"));
        dirs.add(Boolean.TRUE);
        for (String ln : body.split("\n")) {
            String t = ln.replace("\r", "").trim();
            if (t.length() == 0) continue;
            boolean isDir;
            String nm;
            if ((t.startsWith("D ") || t.startsWith("F ")) && t.length() > 2) {
                isDir = t.charAt(0) == 'D';
                String rest = t.substring(2);
                int sp = rest.indexOf(' ');
                nm = sp > 0 ? rest.substring(0, sp) : rest;
            } else {
                isDir = t.endsWith("/");
                nm = isDir ? t.substring(0, t.length() - 1) : t;
            }
            if (nm.length() == 0) continue;
            names.add(isDir ? nm + "/" : nm);
            dirs.add(Boolean.valueOf(isDir));
        }
        final String[] items = names.toArray(new String[names.size()]);
        new AlertDialog.Builder(this)
                .setTitle(path)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (w == 0) {
                            int i = path.lastIndexOf('/');
                            if (i > 0) browseRemote(addr, path.substring(0, i));
                            return;
                        }
                        String nm = items[w];
                        if (dirs.get(w).booleanValue()) browseRemote(addr, path + "/" + nm.substring(0, nm.length() - 1));
                        else addr.setText(path + "/" + nm);
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void browseFallbackList(final EditText addr) {
        File f = new File("/sdcard/CamStream/bin-list.txt");
        if (!f.exists()) {
            Toast.makeText(this, L.t("rulesBinListMissing"), Toast.LENGTH_LONG).show();
            return;
        }
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int n = in.read(buf);
            in.close();
            String[] lines = new String(buf, 0, Math.max(0, n), "UTF-8").split("\n");
            final String prefix = "/data/data/com.termux/files/usr/bin/";
            java.util.ArrayList<String> names = new java.util.ArrayList<String>();
            for (String ln : lines) {
                String t = ln.trim();
                if (t.length() > 0) names.add(t);
            }
            final String[] items = names.toArray(new String[names.size()]);
            new AlertDialog.Builder(this)
                    .setTitle(L.t("rulesBrowseTermux") + " (" + items.length + ")")
                    .setItems(items, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            addr.setText(prefix + items[w]);
                        }
                    })
                    .setNegativeButton(L.t("cancel"), null)
                    .show();
        } catch (Exception e) {
            Toast.makeText(this, L.t("rulesImportFail") + e, Toast.LENGTH_LONG).show();
        }
    }

    private void browseDir(final EditText addr, String path) {
        File dir = new File(path);
        File[] fs = dir.listFiles();
        if (fs == null) {
            Toast.makeText(this, L.t("rulesImportFail") + path, Toast.LENGTH_SHORT).show();
            return;
        }
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }
        });
        final String[] names = new String[fs.length + 1];
        names[0] = "..  " + L.t("rulesUp");
        for (int i = 0; i < fs.length; i++) {
            names[i + 1] = fs[i].isDirectory() ? fs[i].getName() + "/" : fs[i].getName();
        }
        final File[] dirs = fs;
        new AlertDialog.Builder(this)
                .setTitle(path)
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (w == 0) {
                            File parent = new File(path).getParentFile();
                            if (parent != null) browseDir(addr, parent.getAbsolutePath());
                            return;
                        }
                        File f = dirs[w - 1];
                        if (f.isDirectory()) browseDir(addr, f.getAbsolutePath());
                        else addr.setText(f.getAbsolutePath());
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }

    private void exportRules() {
        try {
            File f = new File("/sdcard/CamStream/rules.json");
            File d = f.getParentFile();
            if (d != null) d.mkdirs();
            FileOutputStream o = new FileOutputStream(f);
            o.write(Rules.export().getBytes("UTF-8"));
            o.close();
            Toast.makeText(this, L.t("rulesExportOk") + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, L.t("rulesExportFail") + e, Toast.LENGTH_LONG).show();
        }
    }

    private void importRules() {
        try {
            File f = new File("/sdcard/CamStream/rules.json");
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int n = in.read(buf);
            in.close();
            String raw = new String(buf, 0, Math.max(0, n), "UTF-8");
            if (Rules.importJson(raw)) {
                Toast.makeText(this, L.t("rulesImportOk"), Toast.LENGTH_SHORT).show();
                render();
            } else {
                Toast.makeText(this, L.t("rulesImportFail"), Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, L.t("rulesImportFail") + e, Toast.LENGTH_LONG).show();
        }
    }
}
