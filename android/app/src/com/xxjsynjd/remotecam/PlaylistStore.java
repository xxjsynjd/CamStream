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

    /** 场景：一套源组合（OBS 的 Scene） */
    public static final class Scene {
        public String name;
        /** 这个场景里挂了哪些源（OBS 来源面板那一层）：player / mic，按顺序输出 */
        public final List<String> sources = new ArrayList<String>();
        /** 这个场景自己的播放列表：切场景就换这套曲目（OBS 里播放列表属于媒体源，媒体源属于场景） */
        public final List<String> tracks = new ArrayList<String>();
        /** 源的属性表（OBS 右键 → 属性 里那些）：键写成 "src.key"，比如 player.loop */
        public final java.util.LinkedHashMap<String, String> props =
                new java.util.LinkedHashMap<String, String>();
        /**
         * 每个媒体源实例自己的播放列表：键是实例 id（player / player#2 / player#3…）。
         * OBS 里播放列表本来就属于媒体源，一个场景里放两个媒体源就是两份列表。
         */
        public final java.util.LinkedHashMap<String, List<String>> instTracks =
                new java.util.LinkedHashMap<String, List<String>>();
        /** 每个实例的自定义名字（OBS 里源可以在菜单里 Rename）；没有就按类型自动编号 */
        public final java.util.LinkedHashMap<String, String> srcNames =
                new java.util.LinkedHashMap<String, String>();
        /** 上次在这个场景里编辑（选中）的是哪一路媒体源：切走再切回来还落在这一路 */
        public String editInst = "";
        public Scene(String n) { name = n; }

        /** 这个实例的曲目；没有就建一个空的 */
        public List<String> tracksFor(String inst) {
            List<String> l = instTracks.get(inst);
            if (l == null) { l = new ArrayList<String>(); instTracks.put(inst, l); }
            return l;
        }
    }

    /* ---------------- 源实例 id ---------------- */

    /** 媒体源实例：player、player#2、player#3…（#n 就是 OBS 里的「Media player n」） */
    public static boolean isMedia(String instId) {
        return instId != null && instId.startsWith("player");
    }

    public static String instBase(String instId) {
        if (instId == null) return "";
        int i = instId.indexOf('#');
        return i < 0 ? instId : instId.substring(0, i);
    }

    /** 实例序号：player=1、player#2=2…（麦克风恒为 1） */
    public static int instSlot(String instId) {
        if (instId == null) return 1;
        int i = instId.indexOf('#');
        if (i < 0) return 1;
        try { return Integer.parseInt(instId.substring(i + 1)); } catch (Throwable t) { return 1; }
    }

    /** 实例显示名：播放器 / 播放器 2 … 与 OBS 媒体源「Media player 2」一个意思 */
    public static String instLabel(String instId, String baseLabel) {
        int n = instSlot(instId);
        return n <= 1 ? baseLabel : baseLabel + " " + n;
    }

    /** 实例占哪一路音频总线：麦克风 0、主播放器 1、后面依次 2、3…（最多到 SRC_COUNT-1） */
    public static int busOf(String instId) {
        if (instId == null || instId.equals("mic")) return AudioBus.MIC;
        int s = 1 + (instSlot(instId) - 1);
        if (s >= AudioBus.SRC_COUNT) s = AudioBus.SRC_COUNT - 1;
        return s;
    }

    public static final class Set {
        public String name;
        /** 集合级：录音设备（OBS 场景集合里的全局音频设备，不属于任何场景） */
        public boolean mic;
        /** 集合里的场景，至少一个 */
        public final List<Scene> scenes = new ArrayList<Scene>();
        /** 当前场景下标 */
        public int curScene;
        public Set(String n) { name = n; }

        public Scene scene() {
            if (scenes.isEmpty()) scenes.add(new Scene("场景 1"));
            if (curScene < 0 || curScene >= scenes.size()) curScene = 0;
            return scenes.get(curScene);
        }

        public Scene scene(String nm) {
            for (Scene s : scenes) if (s.name.equals(nm)) return s;
            return null;
        }

        public String curSceneName() { return scene().name; }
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
            if (!file.isFile()) { fileMissing(); return; }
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

                    JSONArray scArr = s.optJSONArray("scenes");
                    if (scArr != null) for (int k = 0; k < scArr.length(); k++) {
                        JSONObject so = scArr.optJSONObject(k);
                        if (so == null) continue;
                        Scene sc = new Scene(so.optString("name", "场景 " + (k + 1)));
                        JSONArray ss = so.optJSONArray("sources");
                        if (ss != null) for (int m = 0; m < ss.length(); m++) {
                            String id = ss.optString(m, "");
                            if (id.length() > 0 && !sc.sources.contains(id)) sc.sources.add(id);
                        }
                        if (sc.sources.isEmpty()) sc.sources.add("player");
                        JSONArray sts = so.optJSONArray("tracks");
                        if (sts != null) for (int m = 0; m < sts.length(); m++) {
                            String p = sts.optString(m, "");
                            if (p.length() > 0) sc.tracks.add(p);
                        }
                        JSONArray itArr = so.optJSONArray("instTrackKeys");
                        JSONObject itObj = so.optJSONObject("instTracks");
                        if (itArr != null && itObj != null) {
                            for (int m = 0; m < itArr.length(); m++) {
                                String iid = itArr.optString(m, "");
                                if (iid.length() == 0) continue;
                                JSONArray list = itObj.optJSONArray(iid);
                                List<String> l = new ArrayList<String>();
                                if (list != null) for (int q = 0; q < list.length(); q++) {
                                    String pp2 = list.optString(q, "");
                                    if (pp2.length() > 0) l.add(pp2);
                                }
                                sc.instTracks.put(iid, l);
                            }
                        }
                        if (!sc.instTracks.containsKey("player")) {
                            sc.instTracks.put("player", new ArrayList<String>(sc.tracks));
                        } else if (sc.instTracks.get("player").isEmpty() && !sc.tracks.isEmpty()) {
                            /* 早期版本的追加只写了平铺列表：主实例那份空着，就从平铺补回，
                               否则一 save 就把曲目全写没了 */
                            sc.instTracks.get("player").addAll(sc.tracks);
                        }
                        for (String sid : sc.sources) {
                            if (isMedia(sid) && !sc.instTracks.containsKey(sid))
                                sc.instTracks.put(sid, new ArrayList<String>());
                        }
                        JSONObject nmO = so.optJSONObject("srcNames");
                        if (nmO != null) {
                            java.util.Iterator<String> itn = nmO.keys();
                            while (itn.hasNext()) {
                                String nk = itn.next();
                                String nv = nmO.optString(nk, "");
                                if (nv.length() > 0) sc.srcNames.put(nk, nv);
                            }
                        }
                        sc.editInst = so.optString("editInst", "");
                        JSONObject pr = so.optJSONObject("props");
                        if (pr != null) {
                            java.util.Iterator<String> it = pr.keys();
                            while (it.hasNext()) {
                                String pk = it.next();
                                sc.props.put(pk, pr.optString(pk, ""));
                            }
                        }
                        st.scenes.add(sc);
                    }
                    if (st.scenes.isEmpty()) {
                        /* 老数据（1.7.45 及以前）：源是挂在集合上的，迁移成一个场景 */
                        Scene sc = new Scene("场景 1");
                        JSONArray ss = s.optJSONArray("sources");
                        if (ss != null) for (int k = 0; k < ss.length(); k++) {
                            String id = ss.optString(k, "");
                            if (id.length() > 0 && !sc.sources.contains(id)) sc.sources.add(id);
                        }
                        if (sc.sources.isEmpty()) {
                            sc.sources.add("player");
                            if (st.mic) sc.sources.add("mic");
                        }
                        st.scenes.add(sc);
                    }
                    st.curScene = s.optInt("curScene", 0);
                    if (st.curScene < 0 || st.curScene >= st.scenes.size()) st.curScene = 0;
                    /* 老数据（1.7.47 及以前）：曲目挂在集合上，迁到当前场景 */
                    JSONArray ts = s.optJSONArray("tracks");
                    if (ts != null && ts.length() > 0) {
                        Scene sc = st.scene();
                        if (sc.tracks.isEmpty())
                            for (int k = 0; k < ts.length(); k++) {
                                String p = ts.optString(k, "");
                                if (p.length() > 0) sc.tracks.add(p);
                            }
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
            st.scene();
            sets.add(st);
            current = st.name;
        }
        if (current.length() == 0 || indexOf(current) < 0) current = sets.get(0).name;
    }

    /** 没配置文件时的兜底：至少有一套「默认」集合和一个场景，别让调用方拿到空名字 */
    private void fileMissing() {
        Set st = new Set("默认");
        Scene sc0 = st.scene();
        sc0.sources.add("player");                 /* 跟 load() 里补的默认一致 */
        sets.add(st);
        current = st.name;
        save();
    }

    private synchronized void save() {
        try {
            JSONObject o = new JSONObject();
            JSONArray arr = new JSONArray();
            for (Set s : sets) {
                JSONObject so = new JSONObject();
                so.put("name", s.name);
                so.put("mic", s.mic);                    /* 集合级录音设备 */
                so.put("curScene", s.curScene);
                JSONArray scArr = new JSONArray();
                for (Scene sc : s.scenes) {
                    JSONObject sco = new JSONObject();
                    sco.put("name", sc.name);
                    JSONArray ss = new JSONArray();
                    for (String id : sc.sources) ss.put(id);
                    sco.put("sources", ss);
                    /* 主实例的列表同时镜像进 tracks（旧版本读得到）。主实例那份要是空的、
                       平铺里却有东西，别拿空的去把 tracks 洗掉。 */
                    List<String> main = sc.instTracks.get("player");
                    if (main == null || (main.isEmpty() && !sc.tracks.isEmpty())) main = sc.tracks;
                    JSONArray sts = new JSONArray();
                    for (String p : main) sts.put(p);
                    sco.put("tracks", sts);
                    JSONObject itObj = new JSONObject();
                    JSONArray itKeys = new JSONArray();
                    for (String iid : sc.instTracks.keySet()) {
                        itKeys.put(iid);
                        JSONArray one = new JSONArray();
                        for (String p : sc.instTracks.get(iid)) one.put(p);
                        itObj.put(iid, one);
                    }
                    sco.put("instTracks", itObj);
                    sco.put("instTrackKeys", itKeys);
                    JSONObject pro = new JSONObject();
                    for (String k : sc.props.keySet()) pro.put(k, sc.props.get(k));
                    sco.put("editInst", sc.editInst);
                    sco.put("props", pro);
                    JSONObject nm = new JSONObject();
                    for (String k : sc.srcNames.keySet()) nm.put(k, sc.srcNames.get(k));
                    sco.put("srcNames", nm);
                    scArr.put(sco);
                }
                so.put("scenes", scArr);
                /* 兼容旧版读取：把当前场景的源再平铺一份 */
                JSONArray ss = new JSONArray();
                for (String id : s.scene().sources) ss.put(id);
                so.put("sources", ss);
                /* 兼容旧版读取：把当前场景的曲目再平铺一份 */
                JSONArray ts = new JSONArray();
                for (String p : s.scene().tracks) ts.put(p);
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

    /** 指定场景的播放列表 */
    public synchronized List<String> tracksOf(String col, String scene) {
        load();
        int i = indexOf(col);
        if (i < 0) return new ArrayList<String>();
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return new ArrayList<String>();
        return new ArrayList<String>(sc.tracks);
    }

    /** 便捷版：当前场景的播放列表 */
    public synchronized List<String> tracksOf(String col) {
        load();
        int i = indexOf(col);
        if (i < 0) return new ArrayList<String>();
        return new ArrayList<String>(sets.get(i).scene().tracks);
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
        Scene sc0 = st.scene();
        sc0.sources.add("player");
        if (mic) sc0.sources.add("mic");
        if (files != null)
            for (File f : files) sc0.tracks.add(f.getAbsolutePath());
        sets.add(st);
        save();
        DiagLog.log("集合已新建：" + n + "（" + st.scene().tracks.size() + " 首，麦克风 "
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

    /** 换掉指定场景的播放列表（等于换主实例那一份） */
    public synchronized boolean replaceTracks(String col, String scene, List<File> files) {
        return replaceTracks(col, scene, "player", files);
    }

    /** 指定实例的播放列表 */
    public synchronized List<String> tracksOf(String col, String scene, String inst) {
        load();
        int i = indexOf(col);
        if (i < 0) return new ArrayList<String>();
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return new ArrayList<String>();
        List<String> l = sc.instTracks.get(inst);
        if (l == null) {
            if ("player".equals(inst)) return new ArrayList<String>(sc.tracks);
            return new ArrayList<String>();
        }
        return new ArrayList<String>(l);
    }

    /** 源的自定义名字（重命名过才有），没有返回空串 */
    public synchronized String srcName(String col, String scene, String inst) {
        load();
        int i = indexOf(col);
        if (i < 0 || inst == null) return "";
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return "";
        String n = sc.srcNames.get(inst);
        return n == null ? "" : n;
    }

    /** 重命名一个源；传空等于恢复自动编号名 */
    public synchronized void setSrcName(String col, String scene, String inst, String name) {
        load();
        int i = indexOf(col);
        if (i < 0 || inst == null) return;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return;
        String v = name == null ? "" : name.trim();
        if (v.length() == 0) sc.srcNames.remove(inst);
        else sc.srcNames.put(inst, v);
        save();
        DiagLog.log("源重命名：" + inst + " → " + (v.length() == 0 ? "（自动名）" : v)
                + "（" + col + " / " + scene + "）");
    }

    /** 上次编辑的源：切场景回来还落在这一路 */
    public synchronized String editInst(String col, String scene) {
        load();
        int i = indexOf(col);
        if (i < 0) return "";
        Scene sc = sets.get(i).scene(scene);
        return sc == null ? "" : sc.editInst;
    }

    public synchronized void setEditInst(String col, String scene, String inst) {
        load();
        int i = indexOf(col);
        if (i < 0) return;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return;
        String v = inst == null ? "" : inst;
        if (v.equals(sc.editInst)) return;
        sc.editInst = v;
        save();
    }

    /** 往某个实例的播放列表尾部追加 */
    public synchronized int appendTracks(String col, String scene, String inst,
                                        List<String> paths, boolean allowDup) {
        load();
        int i = indexOf(col);
        if (i < 0 || paths == null) return 0;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return 0;
        List<String> list = sc.tracksFor(inst);
        int add = 0;
        for (String p : paths) {
            if (p == null || p.length() == 0) continue;
            if (!allowDup && list.contains(p)) continue;
            list.add(p);
            add++;
        }
        /* tracksFor 给的是副本：改完必须写回这个实例自己那份，否则 player#2 之类的追加会当场丢掉 */
        sc.instTracks.put(inst, list);
        if ("player".equals(inst)) {
            sc.tracks.clear();
            sc.tracks.addAll(list);
        }
        if (add > 0) save();
        DiagLog.log("播放列表追加：" + add + " 首 → " + col + " / " + scene + " / " + inst
                + "（共 " + list.size() + "）");
        return add;
    }

    /** 换掉某个实例的整条播放列表 */
    public synchronized boolean replaceTracks(String col, String scene, String inst,
                                              List<File> files) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return false;
        List<String> list = sc.tracksFor(inst);
        list.clear();
        if (files != null) for (File f : files) list.add(f.getAbsolutePath());
        sc.instTracks.put(inst, list);
        if ("player".equals(inst)) {
            sc.tracks.clear();
            sc.tracks.addAll(list);
        }
        save();
        return true;
    }

    /**
     * 再添加一个源实例（同一个源可以重复加）：
     * 媒体源按 player → player#2 → player#3 编号，麦克风只有一路、不允许重复。
     * 返回新实例 id，加不了返回 null。
     */
    public synchronized String addSource(String col, String scene, String base) {
        load();
        int i = indexOf(col);
        if (i < 0) return null;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return null;
        if ("mic".equals(base)) {
            if (sc.sources.contains("mic")) return null;      /* 只有一个麦克风 */
            sc.sources.add("mic");
            save();
            DiagLog.log("源已添加：mic → " + col + " / " + scene);
            return "mic";
        }
        int slot = 1;
        while (sc.sources.contains("player" + (slot == 1 ? "" : "#" + slot))) slot++;
        String id = slot == 1 ? "player" : "player#" + slot;
        sc.sources.add(id);
        if (!sc.instTracks.containsKey(id)) sc.instTracks.put(id, new ArrayList<String>());
        save();
        DiagLog.log("源已添加：" + id + " → " + col + " / " + scene);
        return id;
    }

    /**
     * 按指定编号放一路源：1 → player、2 → player#2、3 → player#3…
     * 跟 addSource 的区别是「位置由外面点名」，给 camctl 的
     * `create track player 01` 用；那一路本来就存在就直接当成功（幂等），
     * 不重复塞一个同名实例。
     */
    public synchronized String addSourceSlot(String col, String scene, String base, int slot) {
        load();
        int i = indexOf(col);
        if (i < 0) return null;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return null;
        if ("mic".equals(base)) {
            if (sc.sources.contains("mic")) return "mic";      /* 一个场景只挂一路录音设备 */
            sc.sources.add("mic");
            save();
            DiagLog.log("源已添加：mic → " + col + " / " + scene);
            return "mic";
        }
        if (slot < 1) slot = 1;
        /* 0 号总线归麦克风，播放器从 1 号起，所以最多 SRC_COUNT-1 路 */
        if (slot > AudioBus.SRC_COUNT - 1) return null;
        String id = slot == 1 ? "player" : "player#" + slot;
        if (sc.sources.contains(id)) {
            if (!sc.instTracks.containsKey(id)) sc.instTracks.put(id, new ArrayList<String>());
            return id;
        }
        sc.sources.add(id);
        if (!sc.instTracks.containsKey(id)) sc.instTracks.put(id, new ArrayList<String>());
        save();
        DiagLog.log("源已添加：" + id + " → " + col + " / " + scene + "（第 " + slot + " 路）");
        return id;
    }

    /**
     * 按名字找这一场里的源：重命名过的名字能找，直接写实例 id（player / player#2）也认。
     * camctl 的 `create|delete track player 01` 里那个 01 是名字，靠它定位到具体那一路。
     */
    public synchronized String instByName(String col, String scene, String name) {
        load();
        int i = indexOf(col);
        if (i < 0 || name == null) return "";
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return "";
        String n = name.trim();
        if (n.length() == 0) return "";
        for (String inst : sc.sources) {
            String cn = sc.srcNames.get(inst);
            if (cn != null && cn.equals(n)) return inst;
        }
        if (sc.sources.contains(n)) return n;
        return "";
    }

    /** 下一个空位：1 → player、2 → player#2…；放不下了返回 -1（0 号总线归麦克风） */
    public synchronized int freeSlot(String col, String scene, String base) {
        load();
        int i = indexOf(col);
        if (i < 0) return -1;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return -1;
        if ("mic".equals(base)) return sc.sources.contains("mic") ? -1 : 1;
        for (int s = 1; s <= AudioBus.SRC_COUNT - 1; s++) {
            String id = s == 1 ? "player" : "player#" + s;
            if (!sc.sources.contains(id)) return s;
        }
        return -1;
    }

    /** 集合在不在；要 `create collection` 时候用它判「新建」还是「本来就有」 */
    public synchronized boolean hasSet(String name) {
        load();
        String n = clean(name);
        return n.length() > 0 && indexOf(n) >= 0;
    }

    /** 场景在不在 */
    public synchronized boolean hasScene(String col, String name) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        String n = clean(name);
        return n.length() > 0 && sets.get(i).scene(n) != null;
    }

    /**
     * 集合不存在就建一套空的（自带一个场景、一个播放器源），已经存在就什么都不做。
     * 给 camctl 的 `--bind-scenes-collection` 兜底：绑的时候集合还没建也不用分两步。
     */
    public synchronized boolean ensureSet(String name) {
        load();
        String n = clean(name);
        if (n.length() == 0) return false;
        if (indexOf(n) >= 0) return true;
        return create(n, null, false);
    }

    /** 场景不存在就建（自带一个播放器源），已经存在就什么都不做 */
    public synchronized boolean ensureScene(String col, String name) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        String n = clean(name);
        if (n.length() == 0) return false;
        if (sets.get(i).scene(n) != null) return true;
        return createScene(col, n);
    }

    /** 从一个场景里拿掉某个源实例，顺手清掉它的属性与曲目 */
    public synchronized boolean removeSource(String col, String scene, String inst) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return false;
        if (!sc.sources.remove(inst)) return false;
        sc.instTracks.remove(inst);
        List<String> del = new ArrayList<String>();
        for (String k : sc.props.keySet()) if (k.startsWith(inst + ".")) del.add(k);
        for (String k : del) sc.props.remove(k);
        save();
        DiagLog.log("源已移除：" + inst + " ← " + col + " / " + scene);
        return true;
    }

    /** 当前场景里第一个媒体源实例（进度条、上一首下一首跟着它） */
    public synchronized String firstMediaInst(String col, String scene) {
        for (String id : sourcesOf(col, scene)) if (isMedia(id)) return id;
        return "player";
    }

    /**
     * 所有列表、所有场景里排过的视频源实例（去重，按出现顺序）。
     * 给 OBS 插件 / 网页的设备下拉用：不依赖「当前列表名对不对、当前场景是哪
     * 一个、这一路此刻有没有在出帧」——只要场景里排过它，用户就该能在下拉里
     * 选到它。之前只读 currentName() 的当前场景，一旦列表名或场景对不上，
     * 下拉里就只剩前后摄，表现成「切视频画面切不了、只有摄像头能切」。
     */
    public synchronized List<String> allMediaInsts() {
        load();
        List<String> out = new ArrayList<String>();
        for (Set st : sets) {
            for (Scene sc : st.scenes) {
                for (String id : sc.sources) {
                    if (isMedia(id) && !out.contains(id)) out.add(id);
                }
            }
        }
        return out;
    }

    /** 往指定场景的播放列表尾部追加：返回真正加进去的条数（已存在的算重复，看 allowDup） */
    public synchronized int appendTracks(String col, String scene, List<String> paths,
                                        boolean allowDup) {
        /* 老签名等于「往主实例加」：必须走带实例的那条路，否则只写平铺，
           主实例那份一直空着，下一次 save 就把曲目洗没了 */
        return appendTracks(col, scene, "player", paths, allowDup);
    }

    public synchronized void setCurrent(String name) {
        load();
        if (indexOf(name) < 0) return;
        current = name;
        save();
        DiagLog.log("当前集合：" + current);
    }

    /* ---------------- 集合内部的场景 ---------------- */

    /** 某个集合里的场景名 */
    public synchronized List<String> sceneNames(String col) {
        load();
        int i = indexOf(col);
        List<String> out = new ArrayList<String>();
        if (i < 0) return out;
        for (Scene sc : sets.get(i).scenes) out.add(sc.name);
        return out;
    }

    /** 某个集合当前选中的场景名 */
    public synchronized String curSceneName(String col) {
        load();
        int i = indexOf(col);
        return i < 0 ? "" : sets.get(i).curSceneName();
    }

    public synchronized boolean setCurScene(String col, String scene) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        Set st = sets.get(i);
        for (int k = 0; k < st.scenes.size(); k++) {
            if (st.scenes.get(k).name.equals(scene)) {
                st.curScene = k;
                save();
                DiagLog.log("当前场景：" + col + " / " + scene);
                return true;
            }
        }
        return false;
    }

    /** 新建场景：自带一个播放器源，并切过去 */
    public synchronized boolean createScene(String col, String name) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        Set st = sets.get(i);
        String n = clean(name);
        if (n.length() == 0 || st.scene(n) != null) return false;
        Scene sc = new Scene(n);
        sc.sources.add("player");
        st.scenes.add(sc);
        st.curScene = st.scenes.size() - 1;
        save();
        DiagLog.log("场景已新建：" + col + " / " + n);
        return true;
    }

    public synchronized boolean renameScene(String col, String from, String to) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        Set st = sets.get(i);
        Scene sc = st.scene(from);
        String n = clean(to);
        if (sc == null || n.length() == 0 || st.scene(n) != null) return false;
        sc.name = n;
        save();
        DiagLog.log("场景已改名：" + from + " → " + n);
        return true;
    }

    /** 删场景：至少留一个 */
    public synchronized boolean removeScene(String col, String name) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        Set st = sets.get(i);
        if (st.scenes.size() <= 1) return false;
        for (int k = 0; k < st.scenes.size(); k++) {
            if (st.scenes.get(k).name.equals(name)) {
                st.scenes.remove(k);
                if (st.curScene >= st.scenes.size()) st.curScene = st.scenes.size() - 1;
                save();
                DiagLog.log("场景已删除：" + name);
                return true;
            }
        }
        return false;
    }

    /** 场景上移 / 下移 */
    public synchronized boolean moveScene(String col, String name, int delta) {
        load();
        int i = indexOf(col);
        if (i < 0) return false;
        Set st = sets.get(i);
        int from = -1;
        for (int k = 0; k < st.scenes.size(); k++)
            if (st.scenes.get(k).name.equals(name)) { from = k; break; }
        int to = from + delta;
        if (from < 0 || to < 0 || to >= st.scenes.size()) return false;
        Scene sc = st.scenes.remove(from);
        st.scenes.add(to, sc);
        if (st.curScene == from) st.curScene = to;
        else if (st.curScene == to) st.curScene = from;
        save();
        return true;
    }

    /* ---------------- 场景里的源 ---------------- */

    /** 指定场景里挂了哪些源（按面板顺序） */
    public synchronized List<String> sourcesOf(String col, String scene) {
        load();
        int i = indexOf(col);
        if (i < 0) return new ArrayList<String>();
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return new ArrayList<String>();
        return new ArrayList<String>(sc.sources);
    }

    /** 改写指定场景的源清单（播放器源至少留一个） */
    public synchronized void setSources(String col, String scene, List<String> ids) {
        load();
        int i = indexOf(col);
        if (i < 0) return;
        Scene sc = sets.get(i).scene(scene);
        if (sc == null) return;
        sc.sources.clear();
        if (ids != null) sc.sources.addAll(ids);
        if (!sc.sources.contains("player")) sc.sources.add(0, "player");
        save();
    }

    /** 便捷版：当前场景的源 */
    /* ---------------- 源属性（OBS 右键 → 属性） ---------------- */

    /** 读某个源的一条属性；没有就用 def */
    public synchronized String srcProp(String col, String scene, String src, String key, String def) {
        Set st = get(col);
        if (st == null) return def;
        Scene sc = st.scene(scene);
        String v = sc.props.get(src + "." + key);
        return v == null ? def : v;
    }

    public synchronized boolean srcFlag(String col, String scene, String src, String key,
                                       boolean def) {
        return "1".equals(srcProp(col, scene, src, key, def ? "1" : "0"));
    }

    public synchronized int srcInt(String col, String scene, String src, String key, int def) {
        try {
            return Integer.parseInt(srcProp(col, scene, src, key, String.valueOf(def)));
        } catch (Throwable t) {
            return def;
        }
    }

    /** 写一条属性并落盘（值传 null 等于删掉，回到默认） */
    public synchronized void setSrcProp(String col, String scene, String src, String key,
                                        String val) {
        Set st = get(col);
        if (st == null) return;
        Scene sc = st.scene(scene);
        if (sc == null) return;
        String k = src + "." + key;
        if (val == null) sc.props.remove(k);
        else sc.props.put(k, val);
        save();
    }

    public synchronized void setSrcFlag(String col, String scene, String src, String key,
                                        boolean on) {
        setSrcProp(col, scene, src, key, on ? "1" : "0");
    }

    public synchronized List<String> sourcesOf(String col) {
        load();
        int i = indexOf(col);
        if (i < 0) return new ArrayList<String>();
        return new ArrayList<String>(sets.get(i).scene().sources);
    }

    /** 便捷版：改写当前场景的源 */
    public synchronized void setSources(String col, List<String> ids) {
        load();
        int i = indexOf(col);
        if (i < 0) return;
        setSources(col, sets.get(i).curSceneName(), ids);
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
