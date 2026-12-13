package com.xxjsynjd.remotecam;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Map;

/**
 * 客户端授权表。按「IP + 程序标识（User-Agent）」记录，
 * 三种状态：允许（永久）/ 仅本次（进程内存，服务重启即失效）/ 拉黑。
 */
public final class Acl {

    public static final int UNKNOWN = 0, ALLOW = 1, DENY = 2, ONCE = 3;

    private static final HashMap<String, Integer> SESSION = new HashMap<String, Integer>();
    private static SharedPreferences sp;

    private Acl() {
    }

    public static synchronized void init(Context c) {
        if (sp == null && c != null) {
            sp = c.getSharedPreferences("acl", Context.MODE_PRIVATE);
        }
    }

    /** 程序标识：UA 取产品名与版本，过长截断，避免一条 UA 撑爆 key */
    public static String tag(String ua) {
        if (ua == null || ua.trim().length() == 0) return "unknown";
        String s = ua.trim();
        if (s.length() > 48) s = s.substring(0, 48);
        return s;
    }

    public static String key(String ip, String ua) {
        return (ip == null ? "?" : ip) + "|" + tag(ua);
    }

    public static synchronized int lookup(String ip, String ua) {
        String k = key(ip, ua);
        Integer s = SESSION.get(k);
        if (s != null) return s.intValue();
        if (sp == null) return UNKNOWN;
        return sp.getInt(k, UNKNOWN);
    }

    public static synchronized void set(String ip, String ua, int v) {
        String k = key(ip, ua);
        if (v == ONCE) {
            SESSION.put(k, Integer.valueOf(ONCE));
            if (sp != null) sp.edit().remove(k).apply();
            return;
        }
        SESSION.remove(k);
        if (sp != null) {
            if (v == UNKNOWN) sp.edit().remove(k).apply();
            else sp.edit().putInt(k, v).apply();
        }
    }

    public static synchronized void clearAll() {
        SESSION.clear();
        if (sp != null) sp.edit().clear().apply();
    }

    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        if (sp != null) {
            Map<String, ?> all = sp.getAll();
            for (Map.Entry<String, ?> e : all.entrySet()) {
                if (!(e.getValue() instanceof Integer)) continue;
                sb.append(((Integer) e.getValue()).intValue() == ALLOW ? "ALLOW  " : "DENY   ")
                        .append(e.getKey()).append('\n');
            }
        }
        for (Map.Entry<String, Integer> e : SESSION.entrySet()) {
            sb.append("ONCE   ").append(e.getKey()).append('\n');
        }
        if (sb.length() == 0) sb.append("(空)");
        return sb.toString();
    }

    /** 给管理界面用：{状态, key} 的二维表 */
    public static synchronized String[][] entries() {
        java.util.ArrayList<String[]> list = new java.util.ArrayList<String[]>();
        if (sp != null) {
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                if (!(e.getValue() instanceof Integer)) continue;
                int v = ((Integer) e.getValue()).intValue();
                if (v == UNKNOWN) continue;
                list.add(new String[]{stateName(v), e.getKey()});
            }
        }
        for (Map.Entry<String, Integer> e : SESSION.entrySet()) {
            list.add(new String[]{"once", e.getKey()});
        }
        return list.toArray(new String[list.size()][]);
    }

    public static synchronized void setKey(String k, int v) {
        if (k == null) return;
        if (v == ONCE) {
            SESSION.put(k, Integer.valueOf(ONCE));
            if (sp != null) sp.edit().remove(k).apply();
            return;
        }
        SESSION.remove(k);
        if (sp == null) return;
        if (v == UNKNOWN) sp.edit().remove(k).apply();
        else sp.edit().putInt(k, v).apply();
    }

    public static synchronized void removeKey(String k) {
        SESSION.remove(k);
        if (sp != null) sp.edit().remove(k).apply();
    }

    public static String stateName(int v) {
        if (v == ALLOW) return "allow";
        if (v == DENY) return "deny";
        if (v == ONCE) return "once";
        return "unknown";
    }
}
