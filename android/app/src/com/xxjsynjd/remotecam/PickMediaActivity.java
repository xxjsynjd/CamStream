package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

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

    private String mode = "song";
    private File dir;
    private final List<File> rows = new ArrayList<File>();
    private final List<String> picked = new ArrayList<String>();
    private final List<Boolean> isDir = new ArrayList<Boolean>();
    private ListView list;
    private TextView pathLab;
    private Button okBtn;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Secure.apply(this);
        mode = getIntent() == null ? "song" : getIntent().getStringExtra(EXT_MODE);
        if (!"folder".equals(mode)) mode = "song";
        String st = getIntent() == null ? null : getIntent().getStringExtra(EXT_START);
        dir = new File(st != null && st.length() > 0 ? st : "/sdcard");
        if (!dir.isDirectory()) dir = new File("/sdcard");
        if (!dir.isDirectory()) dir = new File("/sdcard/Music");
        if (!dir.isDirectory()) dir = new File("/");
        DiagLog.log("打开媒体选择器（" + mode + "）起始 " + dir.getAbsolutePath());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#1E1E1E"));

        float dp = getResources().getDisplayMetrics().density;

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
            @Override public void onClick(View v) { finish(); }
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
                    dir = f;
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

    private void loadDir() {
        rows.clear();
        isDir.clear();
        File parent = dir.getParentFile();
        if (parent != null) {
            rows.add(parent);
            isDir.add(true);
        }
        File[] fs = dir.listFiles();
        if (fs != null) {
            Arrays.sort(fs, new java.util.Comparator<File>() {
                @Override public int compare(File a, File b) {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (File f : fs) {
                if (f.isDirectory()) {
                    rows.add(f);
                    isDir.add(true);
                } else if (isMedia(f.getName())) {
                    rows.add(f);
                    isDir.add(false);
                }
            }
        }
        pathLab.setText(dir.getAbsolutePath());
        refreshOk();
        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
        list.setSelection(0);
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
