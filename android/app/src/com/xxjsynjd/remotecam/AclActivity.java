package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 权限管理界面：列出所有「设备 · 程序」的授权状态，可逐条改成允许 / 拉黑 / 删除，也能一键清空。
 */
public class AclActivity extends Activity {

    private LinearLayout list;
    private TextView tip;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Acl.init(this);

        int pad = (int) (getResources().getDisplayMetrics().density * 16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(L.t("aclManage"));
        title.setTextSize(20f);
        root.addView(title);

        tip = new TextView(this);
        tip.setTextSize(12f);
        tip.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(tip);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button clear = new Button(this);
        clear.setText(L.t("aclClearAll"));
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { confirmClear(); }
        });
        root.addView(clear);

        Button back = new Button(this);
        back.setText(L.t("close"));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { finish(); }
        });
        root.addView(back);

        setContentView(root);
        render();
    }

    @Override
    public boolean onCreateOptionsMenu(android.view.Menu menu) {
        menu.add(0, 9, 0, L.t("rulesSettings"));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() == 9) {
            startActivity(new android.content.Intent(this, RulesActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void render() {
        list.removeAllViews();
        String[][] es = Acl.entries();
        tip.setText(L.t("aclCountPrefix") + es.length);
        if (es.length == 0) {
            TextView empty = new TextView(this);
            empty.setText(L.t("aclEmpty"));
            empty.setPadding(0, 24, 0, 24);
            list.addView(empty);
            return;
        }
        int pad = (int) (getResources().getDisplayMetrics().density * 10);
        for (int i = 0; i < es.length; i++) {
            final String state = es[i][0];
            final String key = es[i][1];
            String[] parts = key.split("\\\\|", 2);
            String ip = parts.length > 0 ? parts[0] : key;
            String ua = parts.length > 1 ? parts[1] : "";

            TextView row = new TextView(this);
            row.setText(("allow".equals(state) ? "✓  " : ("once".equals(state) ? "◐  " : "✕  "))
                    + ip + "\n    " + ua + "   [" + state + "]");
            row.setTextSize(14f);
            row.setTextColor("deny".equals(state) ? Color.rgb(200, 70, 70)
                    : ("allow".equals(state) ? Color.rgb(40, 150, 90) : Color.rgb(180, 140, 40)));
            row.setPadding(0, pad, 0, pad);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { choose(key, state); }
            });
            list.addView(row);
        }
    }

    private void choose(final String key, String state) {
        final String[] items = {
                L.t("aclSetAllow"), L.t("aclSetDeny"), L.t("aclRemove"), L.t("cancel")
        };
        new AlertDialog.Builder(this)
                .setTitle(key)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) Acl.setKey(key, Acl.ALLOW);
                        else if (which == 1) Acl.setKey(key, Acl.DENY);
                        else if (which == 2) Acl.removeKey(key);
                        DiagLog.log("权限管理改动：" + key + " → " + which);
                        render();
                    }
                })
                .show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(L.t("aclClearAll"))
                .setMessage(L.t("aclClearConfirm"))
                .setPositiveButton(L.t("ok"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Acl.clearAll();
                        DiagLog.log("权限表已清空");
                        render();
                    }
                })
                .setNegativeButton(L.t("cancel"), null)
                .show();
    }
}
