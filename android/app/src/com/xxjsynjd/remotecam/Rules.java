package com.xxjsynjd.remotecam;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 站点与请求规则（对标 Windows 高级防火墙）：
 * 入站规则先于设备授权生效，出站规则管 APP 自己往外发请求。
 */
public final class Rules {

    public static final int IN = 0, OUT = 1;
    public static final int ALLOW = 1, DENY = 2, ASK = 3;
    public static final int KIND_WEB = 0, KIND_PROGRAM = 1;

    public static class Rule {
        public int dir = IN;
        public int action = ASK;
        public boolean enabled = true;
        public String name = "";
        public String addr = "*";
        public String ports = "*";
        public String note = "";
        public int kind = KIND_WEB;
    }

    private static final ArrayList<Rule> LIST = new ArrayList<Rule>();
    private static SharedPreferences sp;
    private static boolean loaded;

    private Rules() {
    }

    public static synchronized void init(Context c) {
        if (loaded) return;
        sp = c.getSharedPreferences("rules", Context.MODE_PRIVATE);
        String raw = sp.getString("list", "");
        if (raw != null && raw.length() > 0) {
            try {
                JSONArray a = new JSONArray(raw);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Rule r = new Rule();
                    r.dir = o.optInt("dir", IN);
                    r.action = o.optInt("action", ASK);
                    r.enabled = o.optBoolean("enabled", true);
                    r.name = o.optString("name", "");
                    r.addr = o.optString("addr", "*");
                    r.ports = o.optString("ports", "*");
                    r.note = o.optString("note", "");
                    r.kind = o.optInt("kind", KIND_WEB);
                    LIST.add(r);
                }
            } catch (Exception ignored) {
            }
        }
        loaded = true;
    }

    public static synchronized void save() {
        if (sp == null) return;
        JSONArray a = new JSONArray();
        try {
            for (Rule r : LIST) {
                JSONObject o = new JSONObject();
                o.put("dir", r.dir);
                o.put("action", r.action);
                o.put("enabled", r.enabled);
                o.put("name", r.name);
                o.put("addr", r.addr);
                o.put("ports", r.ports);
                o.put("note", r.note);
                o.put("kind", r.kind);
                a.put(o);
            }
        } catch (Exception ignored) {
        }
        sp.edit().putString("list", a.toString()).apply();
    }

    public static synchronized List<Rule> list() {
        return new ArrayList<Rule>(LIST);
    }

    public static synchronized Rule get(int i) {
        return (i >= 0 && i < LIST.size()) ? LIST.get(i) : null;
    }

    /** 按方向清空（0=入站 1=出站） */
    public static synchronized int clearDir(int dir) {
        int n = 0;
        for (int i = LIST.size() - 1; i >= 0; i--)
            if (LIST.get(i).dir == dir) { LIST.remove(i); n++; }
        save();
        return n;
    }

    public static synchronized int add(Rule r) {
        LIST.add(r);
        save();
        return LIST.size() - 1;
    }

    public static synchronized void set(int i, Rule r) {
        if (i >= 0 && i < LIST.size()) {
            LIST.set(i, r);
            save();
        }
    }

    public static synchronized int remove(List<Integer> idx) {
        if (idx == null || idx.isEmpty()) return 0;
        /* 必须从大到小删：先删小下标会让后面的大下标整体前移，删成别的条目 */
        java.util.List<Integer> order = new java.util.ArrayList<Integer>(idx);
        java.util.Collections.sort(order, java.util.Collections.reverseOrder());
        int n = 0;
        int last = -1;
        for (int k = 0; k < order.size(); k++) {
            int i = order.get(k).intValue();
            if (i == last) continue;                 /* 去重 */
            last = i;
            if (i >= 0 && i < LIST.size()) { LIST.remove(i); n++; }
        }
        save();
        return n;
    }

    public static synchronized void clear() {
        LIST.clear();
        save();
    }

    public static synchronized String export() {
        save();
        return sp == null ? "[]" : sp.getString("list", "[]");
    }

    public static synchronized boolean importJson(String raw) {
        try {
            JSONArray a = new JSONArray(raw);
            LIST.clear();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Rule r = new Rule();
                r.dir = o.optInt("dir", IN);
                r.action = o.optInt("action", ASK);
                r.enabled = o.optBoolean("enabled", true);
                r.name = o.optString("name", "");
                r.addr = o.optString("addr", "*");
                r.ports = o.optString("ports", "*");
                r.note = o.optString("note", "");
                r.kind = o.optInt("kind", KIND_WEB);
                LIST.add(r);
            }
            save();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- 匹配 ----------------

    /** 返回命中的 action，0 表示没有规则命中。程序类规则用 User-Agent 认程序。 */
    public static int evaluate(int dir, String host, int port, String ua) {
        List<Rule> ls = list();
        for (Rule r : ls) {
            if (!r.enabled || r.dir != dir) continue;
            if (r.kind == KIND_PROGRAM) {
                if (!programMatch(r.addr, ua)) continue;
            } else if (!addrMatch(r.addr, host)) continue;
            if (!portMatch(r.ports, port)) continue;
            return r.action;
        }
        return 0;
    }

    static boolean programMatch(String path, String ua) {
        if (path == null) return true;
        String p = path.trim();
        if (p.length() == 0 || "*".equals(p)) return true;
        String base = p;
        int slash = p.lastIndexOf('/');
        if (slash >= 0) base = p.substring(slash + 1);
        if (base.endsWith(".so")) base = base.substring(0, base.length() - 3);
        if (ua == null || ua.length() == 0) return false;
        return ua.toLowerCase(java.util.Locale.ROOT).contains(base.toLowerCase(java.util.Locale.ROOT));
    }

    static boolean addrMatch(String rule, String ip) {
        if (rule == null) return true;
        String[] parts = rule.split(",");
        for (String raw : parts) {
            String r = raw.trim();
            if (r.length() == 0 || "*".equals(r)) return true;
            if (r.equals(ip)) return true;
            if (r.indexOf('/') > 0) {
                String[] c = r.split("/");
                if (c.length != 2) continue;
                long base = ip2long(c[0]);
                long want = ip2long(ip);
                if (base < 0 || want < 0) continue;
                int bits;
                try { bits = Integer.parseInt(c[1].trim()); } catch (Exception e) { continue; }
                if (bits < 0) bits = 0;
                if (bits > 32) bits = 32;
                long mask = bits == 0 ? 0L : ((0xFFFFFFFFL << (32 - bits)) & 0xFFFFFFFFL);
                if ((base & mask) == (want & mask)) return true;
            }
        }
        return false;
    }

    static boolean portMatch(String rule, int port) {
        if (rule == null || rule.trim().length() == 0 || "*".equals(rule.trim())) return true;
        for (String raw : rule.split(",")) {
            String r = raw.trim();
            if (r.length() == 0 || "*".equals(r)) return true;
            int dash = r.indexOf('-');
            try {
                if (dash > 0) {
                    int a = Integer.parseInt(r.substring(0, dash).trim());
                    int b = Integer.parseInt(r.substring(dash + 1).trim());
                    if (port >= Math.min(a, b) && port <= Math.max(a, b)) return true;
                } else if (Integer.parseInt(r) == port) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    private static long ip2long(String ip) {
        if (ip == null) return -1;
        String[] p = ip.trim().split("\\.");
        if (p.length != 4) return -1;
        long v = 0;
        for (int i = 0; i < 4; i++) {
            int n;
            try { n = Integer.parseInt(p[i]); } catch (Exception e) { return -1; }
            if (n < 0 || n > 255) return -1;
            v = (v << 8) | n;
        }
        return v & 0xFFFFFFFFL;
    }
}
