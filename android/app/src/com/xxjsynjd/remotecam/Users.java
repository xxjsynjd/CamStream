package com.xxjsynjd.remotecam;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 账号体系。
 *
 * 规则：
 *   - 只有 APP 自己（本机界面）能建号；远端只能登录，不能注册。
 *   - 默认带一个管理员 Administrator（首次启动创建，初始密码 admin），有 R 标记。
 *   - 一个账号一份摄像头配置（前后摄、分辨率、质量、模式、方向、帧率都算在里面），
 *     登录成功就把这份配置应用到设备上；改配置也写回自己的那份。
 *   - 登录换一次性令牌（12 小时），所有要权限的接口认 X-Cam-Token。
 *
 * 存储：files/users.json，密码只存 PBKDF2(salt, password) 的十六进制，不落明文。
 */
public class Users {

    private static final String TAG = "CamStream";
    public static final String ADMIN = "Administrator";
    /** 初始密码：首次创建 Administrator 时用它，之后可在 APP 里改 */
    public static final String ADMIN_INIT_PASS = "admin";

    private static final long TTL_MS = 12L * 3600L * 1000L;
    private static final int ITER = 40000;

    private final File file;
    private JSONObject db;
    /** token -> {用户名, 到期毫秒} */
    private final Map<String, String> tokUser = new HashMap<String, String>();
    private final Map<String, Long> tokExp = new HashMap<String, Long>();

    public Users(Context ctx) {
        file = new File(ctx.getFilesDir(), "users.json");
        load();
        ensureAdmin();
    }

    /* ---------------- 存取 ---------------- */

    private void load() {
        db = null;
        try {
            if (!file.exists()) {
                db = new JSONObject();
                db.put("ver", 1);
                db.put("users", new JSONArray());
                return;
            }
            byte[] buf = new byte[(int) file.length()];
            FileInputStream in = new FileInputStream(file);
            int n = in.read(buf);
            in.close();
            if (n <= 0) throw new Exception("empty");
            db = new JSONObject(new String(buf, 0, n, "UTF-8"));
            if (!db.has("users")) db.put("users", new JSONArray());
        } catch (Throwable t) {
            Log.w(TAG, "users.json 读取失败，按空库处理: " + t);
            try {
                db = new JSONObject();
                db.put("ver", 1);
                db.put("users", new JSONArray());
            } catch (Throwable ignored) {
            }
        }
    }

    private void save() {
        try {
            FileOutputStream out = new FileOutputStream(file);
            out.write(db.toString(2).getBytes("UTF-8"));
            out.flush();
            out.close();
            try {
                file.setReadable(true, false);
                file.setWritable(true, true);
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.w(TAG, "users.json 写入失败: " + t);
        }
    }

    private JSONArray arr() {
        try {
            return db.getJSONArray("users");
        } catch (Throwable t) {
            JSONArray a = new JSONArray();
            try {
                db.put("users", a);
            } catch (Throwable ignored) {
            }
            return a;
        }
    }

    private JSONObject find(String name) {
        if (name == null) return null;
        JSONArray a = arr();
        for (int i = 0; i < a.length(); i++) {
            JSONObject u = a.optJSONObject(i);
            if (u != null && name.equals(u.optString("n"))) return u;
        }
        return null;
    }

    public boolean has(String name) {
        return find(name) != null;
    }

    private void ensureAdmin() {
        if (find(ADMIN) != null) return;
        try {
            JSONObject u = new JSONObject();
            u.put("n", ADMIN);
            u.put("r", "admin");
            saltHashInto(u, ADMIN_INIT_PASS);
            u.put("p", new JSONObject());
            u.put("c", System.currentTimeMillis());
            arr().put(u);
            save();
            DiagLog.log("已创建默认管理员 " + ADMIN + "（初始密码 " + ADMIN_INIT_PASS + "，请尽快改）");
        } catch (Throwable t) {
            Log.w(TAG, "创建管理员失败: " + t);
        }
    }

    /* ---------------- 口令 ---------------- */

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xFF;
            if (v < 16) sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }

    private static byte[] unhex(String s) {
        int n = s.length() / 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++)
            b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    private static byte[] pbkdf2(String pass, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(pass.toCharArray(), salt, ITER, 256);
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return f.generateSecret(spec).getEncoded();
        } catch (Throwable t) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                md.update(salt);
                return md.digest(pass.getBytes("UTF-8"));
            } catch (Throwable t2) {
                return new byte[32];
            }
        }
    }

    private void saltHashInto(JSONObject u, String pass) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        u.put("s", hex(salt));
        u.put("h", hex(pbkdf2(pass, salt)));
    }

    private boolean verify(JSONObject u, String pass) {
        if (u == null || pass == null) return false;
        try {
            String s = u.optString("s", "");
            String h = u.optString("h", "");
            if (s.length() == 0 || h.length() == 0) return false;
            String got = hex(pbkdf2(pass, unhex(s)));
            if (got.length() != h.length()) return false;
            int d = 0;
            for (int i = 0; i < got.length(); i++) d |= got.charAt(i) ^ h.charAt(i);
            return d == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /* ---------------- 会话 ---------------- */

    private static String newToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return hex(b);
    }

    /** 登录：成功返回令牌，失败返回 null */
    public synchronized String login(String name, String pass) {
        JSONObject u = find(name);
        if (u == null || !verify(u, pass)) return null;
        String t = newToken();
        tokUser.put(t, name);
        tokExp.put(t, System.currentTimeMillis() + TTL_MS);
        try {
            u.put("last", System.currentTimeMillis());
            save();
        } catch (Throwable ignored) {
        }
        DiagLog.log("登录成功：" + name + "（角色 " + u.optString("r", "user") + "）");
        return t;
    }

    /** 令牌换用户名：过期/不存在返回 null */
    public synchronized String userOf(String token) {
        if (token == null || token.length() == 0) return null;
        String n = tokUser.get(token);
        if (n == null) return null;
        Long e = tokExp.get(token);
        if (e == null || e < System.currentTimeMillis()) {
            tokUser.remove(token);
            tokExp.remove(token);
            return null;
        }
        /* 用一次续一次，别让录一半的流因为令牌到期断掉 */
        tokExp.put(token, System.currentTimeMillis() + TTL_MS);
        return n;
    }

    public synchronized void logout(String token) {
        if (token == null) return;
        tokUser.remove(token);
        tokExp.remove(token);
    }

    public synchronized void dropSessions(String name) {
        List<String> kill = new ArrayList<String>();
        for (Iterator<Map.Entry<String, String>> it = tokUser.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, String> e = it.next();
            if (e.getValue() == null ? name == null : e.getValue().equals(name)) kill.add(e.getKey());
        }
        for (int i = 0; i < kill.size(); i++) logout(kill.get(i));
    }

    public boolean isAdmin(String name) {
        JSONObject u = find(name);
        return u != null && "admin".equals(u.optString("r", "user"));
    }

    /* ---------------- 账号管理（只给 APP 与管理员用） ---------------- */

    public synchronized JSONArray list() {
        JSONArray out = new JSONArray();
        JSONArray a = arr();
        for (int i = 0; i < a.length(); i++) {
            JSONObject u = a.optJSONObject(i);
            if (u == null) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("n", u.optString("n"));
                o.put("r", u.optString("r", "user"));
                o.put("last", u.optLong("last", 0));
                out.put(o);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 新增账号：名字只允许字母数字下划线和中文，长度 1~24 */
    public synchronized String add(String name, String pass, boolean admin) {
        String n = name == null ? "" : name.trim();
        if (n.length() == 0 || n.length() > 24) return "{\"ok\":false,\"error\":\"bad name\"}";
        if (!n.matches("[0-9A-Za-z_.\\-\\u4e00-\\u9fa5]+"))
            return "{\"ok\":false,\"error\":\"name charset\"}";
        if (pass == null || pass.length() < 4)
            return "{\"ok\":false,\"error\":\"password too short (>=4)\"}";
        if (find(n) != null) return "{\"ok\":false,\"error\":\"exists\"}";
        try {
            JSONObject u = new JSONObject();
            u.put("n", n);
            u.put("r", admin ? "admin" : "user");
            saltHashInto(u, pass);
            u.put("p", new JSONObject());
            u.put("c", System.currentTimeMillis());
            arr().put(u);
            save();
            DiagLog.log("新增账号：" + n + (admin ? "（管理员）" : ""));
            return "{\"ok\":true}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"write failed\"}";
        }
    }

    /** 删除账号：Administrator 动不了 */
    public synchronized String remove(String name) {
        if (ADMIN.equals(name)) return "{\"ok\":false,\"error\":\"builtin admin\"}";
        JSONArray a = arr();
        for (int i = 0; i < a.length(); i++) {
            JSONObject u = a.optJSONObject(i);
            if (u != null && name != null && name.equals(u.optString("n"))) {
                a.remove(i);
                save();
                dropSessions(name);
                DiagLog.log("已删除账号：" + name);
                return "{\"ok\":true}";
            }
        }
        return "{\"ok\":false,\"error\":\"no such user\"}";
    }

    /** 改密码（管理员重置，或本人改自己的） */
    public synchronized String passwd(String name, String newPass) {
        if (newPass == null || newPass.length() < 4)
            return "{\"ok\":false,\"error\":\"password too short (>=4)\"}";
        JSONObject u = find(name);
        if (u == null) return "{\"ok\":false,\"error\":\"no such user\"}";
        try {
            saltHashInto(u, newPass);
            save();
            dropSessions(name);
            DiagLog.log("已重设密码：" + name);
            return "{\"ok\":true}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"write failed\"}";
        }
    }

    /* ---------------- 每账号一份摄像头配置 ---------------- */

    public synchronized JSONObject profile(String name) {
        JSONObject u = find(name);
        JSONObject p = u == null ? null : u.optJSONObject("p");
        return p == null ? new JSONObject() : p;
    }

    public synchronized void saveProfile(String name, JSONObject p) {
        JSONObject u = find(name);
        if (u == null) return;
        try {
            u.put("p", p == null ? new JSONObject() : p);
            save();
        } catch (Throwable ignored) {
        }
    }
}
