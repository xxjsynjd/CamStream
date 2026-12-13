package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.AlertDialog;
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
            public void onClick(View v) { editDialog(index, Rules.IN); }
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
        if (selected.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle(L.t("rulesDel"))
                .setMessage(L.t("rulesDeleteConfirm") + selected.size() + " ?")
                .setPositiveButton(L.t("ok"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Rules.remove(new ArrayList<Integer>(selected));
                        DiagLog.log("删除规则 " + selected.size() + " 条");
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

        final EditText addr = new EditText(this);
        addr.setHint(L.t("rulesAddrHint"));
        addr.setText(r.addr);
        box.addView(addr);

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
