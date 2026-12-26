package com.xxjsynjd.remotecam;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放列表集合（照 OBS 的「场景集合」那套来）：
 *
 * - 一台设备可以有多套命名的播放列表，同一时刻只有一套「当前集合」生效
 * - 切集合 = 换整条队列并立刻开播，当前集合名持久化，重启后自动回到这一套
 * - 每套集合只存曲目的绝对路径，应用时过滤掉已经不存在的文件
 *
 * 落盘位置：APP 私有目录 playlists.json（跟曲库目录、M3U8 文件都不冲突）。
 */
public final class PlaylistStore {

    private static PlaylistStore inst;

    public static synchronized PlaylistStore get(Context c) {
        if (inst == null) inst = new PlaylistStore(c.getApplicationContext());
        return inst;
    }

    public static final class Set {
        public String name;
        public final List<String> tracks = new ArrayList<String>();
        /** 这个场景里录音设备（手机麦克风）是开着的 —— 切到它时一并应用 */
        public boolean mic;
        /** 这个场景里挂了哪些源（OBS 来源面板那一层）：player / mic，按顺序输出 */
        public final List<String> sources = new ArrayList<String>();
        public Set(String n) { name = n; }
    }

    private final File file;
    private final List<Set> sets = new ArrayList<Set>();
    private String current = "";
    private boolean loaded;

    private PlaylistStore(Context c) {
        file = new File(c.getFilesDir(), "playlists.json");
    }

    /* ---------------- 落盘 ---------------- */

    private synchronized void load() {
        if (loaded) return;
        loaded = true;
        try {
            if (!file.isFile()) return;
            InputStreamReader r = new InputStreamReader(new FileInputStream(file), "UTF-8");
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            r.close();
            JSONObject o = new JSONObject(sb.toString());
            JSONArray arr = o.optJSONArray("sets");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject s = arr.optJSONObject(i);
                    if (s == null) continue;
                    Set st = new Set(s.optString("name", "未命名"));
                    st.mic = s.optBoolean("mic", false);
                    JSONArray ss = s.optJSONArray("sources");
                    if (ss != null) for (int k = 0; k < ss.length(); k++) {
                        String id = ss.optString(k, "");
                        if (id.length() > 0 && !st.sources.contains(id)) st.sources.add(id);
                    }
                    if (st.sources.isEmpty()) {          /* 老数据：没有来源清单，按默认两类补 */
                        st.sources.add("player");
                        if (st.mic) st.sources.add("mic");
                    }
                    JSONArray ts = s.optJSONArray("tracks");
                    if (ts != null) for (int k = 0; k < ts.length(); k++) {
                        String p = ts.optString(k, "");
                        if (p.length() > 0) st.tracks.add(p);
                    }
                    sets.add(st);
                }
            }
            current = o.optString("current", "");
        } catch (Throwable t) {
            DiagLog.log("播放列表集合读取失败：" + t);
        }
        if (sets.isEmpty()) {
            Set st = new Set("默认");
            sets.add(st);
            current = st.name;
        }
        if (current.length() == 0 || indexOf(current) < 0) current = sets.get(0).name;
    }

    private synchronized void save() {
        try {
            JSONObject o = new JSONObject();
            JSONArray arr = new JSONArray();
            for (Set s : sets) {
                JSONObject so = new JSONObject();
                so.put("name", s.name);
                s.mic = s.sources.contains("mic");       /* 来源清单是准的，mic 字段只为兼容旧版 */
                so.put("mic", s.mic);
                JSONArray ss = new JSONArray();
                for (String id : s.sources) ss.put(id);
                so.put("sources", ss);
                JSONArray ts = new JSONArray();
                for (String p : s.tracks) ts.put(p);
                so.put("tracks", ts);
                arr.put(so);
            }
            o.put("sets", arr);
            o.put("current", current);
            FileOutputStream fos = new FileOutputStream(file);
            OutputStreamWriter w = new OutputStreamWriter(fos, "UTF-8");
            w.write(o.toString());
            w.flush();
            w.close();
        } catch (Throwable t) {
            DiagLog.log("播放列表集合写盘失败：" + t);
        }
    }

    /* ---------------- 查询 ---------------- */

    private synchronized int indexOf(String name) {
        for (int i = 0; i < sets.size(); i++)
            if (sets.get(i).name.equals(name)) return i;
        return -1;
    }

    public synchronized List<String> names() {
        load();
        List<String> out = new ArrayList<String>();
        for (Set s : sets) out.add(s.name);
        return out;
    }

    public synchronized String currentName() {
        load();
        return current;
    }

    public synchronized Set get(String name) {
        load();
        int i = indexOf(name);
        return i < 0 ? null : sets.get(i);
    }

    public synchronized int count() {
        load();
        return sets.size();
    }

    public synchronized List<String> tracksOf(String name) {
        load();
        int i = indexOf(name);
        if (i < 0) return new ArrayList<String>();
        return new ArrayList<String>(sets.get(i).tracks);
    }

    /* ---------------- 修改 ---------------- */

    /** 新建一套集合：name 已存在时返回 false，不覆盖 */
    public synchronized boolean create(String name, List<File> files) {
        return create(name, files, false);
    }

    /** 新建一套场景：连录音设备状态一起存进去 */
    public synchronized boolean create(String name, List<File> files, boolean mic) {
        load();
        String n = clean(name);
        if (n.length() == 0 || indexOf(n) >= 0) return false;
        Set st = new Set(n);
        st.mic = mic;
        if (files != null)
            for (File f : files) st.tracks.add(f.getAbsolutePath());
        sets.add(st);
        save();
        DiagLog.log("集合已新建：" + n + "（" + st.tracks.size() + " 首，麦克风 "
                + (mic ? "开" : "关") + "）");
        return true;
    }

    public synchronized boolean rename(String from, String to) {
        load();
        int i = indexOf(from);
        String n = clean(to);
        if (i < 0 || n.length() == 0 || indexOf(n) >= 0) return false;
        sets.get(i).name = n;
        if (current.equals(from)) current = n;
        save();
        DiagLog.log("集合已改名：" + from + " → " + n);
        return true;
    }

    public synchronized boolean remove(String name) {
        load();
        if (sets.size() <= 1) return false;          /* 至少留一套 */
        int i = indexOf(name);
        if (i < 0) return false;
        sets.remove(i);
        if (current.equals(name)) current = sets.get(0).name;
        save();
        DiagLog.log("集合已删除：" + name);
        return true;
    }

    public synchronized boolean replaceTracks(String name, List<File> files) {
        load();
        int i = indexOf(name);
        if (i < 0) return false;
        Set st = sets.get(i);
        st.tracks.clear();
        if (files != null)
            for (File f : files) st.tracks.add(f.getAbsolutePath());
        save();
        return true;
    }

    public synchronized void setCurrent(String name) {
        load();
        if (indexOf(name) < 0) return;
        current = name;
        save();
        DiagLog.log("当前集合：" + current);
    }

    /** 这套场景里挂了哪些源（按面板顺序） */
    public synchronized List<String> sourcesOf(String name) {
        load();
        int i = indexOf(name);
        if (i < 0) return new ArrayList<String>();
        return new ArrayList<String>(sets.get(i).sources);
    }

    /** 改写这套场景的源清单 */
    public synchronized void setSources(String name, List<String> ids) {
        load();
        int i = indexOf(name);
        if (i < 0) return;
        Set st = sets.get(i);
        st.sources.clear();
        if (ids != null) st.sources.addAll(ids);
        if (!st.sources.contains("player")) st.sources.add(0, "player");  /* 至少留一个播放器源 */
        st.mic = st.sources.contains("mic");
        save();
    }

    /** 这套场景里录音设备（麦克风）是否开着 */
    public synchronized boolean micOf(String name) {
        load();
        int i = indexOf(name);
        return i >= 0 && sets.get(i).mic;
    }

    /** 记下某套场景的录音设备状态 */
    public synchronized void setMic(String name, boolean on) {
        load();
        int i = indexOf(name);
        if (i < 0 || sets.get(i).mic == on) return;
        sets.get(i).mic = on;
        save();
    }

    /** 场景上移 / 下移（OBS 场景面板的 ↑ ↓） */
    public synchronized boolean move(String name, int delta) {
        load();
        int i = indexOf(name);
        int j = i + delta;
        if (i < 0 || j < 0 || j >= sets.size()) return false;
        Set st = sets.remove(i);
        sets.add(j, st);
        save();
        DiagLog.log("场景顺序：" + name + " → 第 " + (j + 1) + " 位");
        return true;
    }

    /** 下一套（自动切换用）：按声明顺序循环 */
    public synchronized String nextName() {
        load();
        int i = indexOf(current);
        if (i < 0) return current;
        return sets.get((i + 1) % sets.size()).name;
    }

    private static String clean(String n) {
        return n == null ? "" : n.trim().replace('\n', ' ');
    }
}
