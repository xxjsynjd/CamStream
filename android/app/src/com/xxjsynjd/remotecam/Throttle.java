package com.xxjsynjd.remotecam;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 失败限速：给会被人拿着字典猛试的入口（网页登录、口令校验、账号登录、配对码）装个刹车。
 *
 * 规则：同一来源前 {@link #FREE} 次失败照常回结果，第 6 次起进入冷却，
 * 冷却从 30 秒开始每次翻倍，最多 5 分钟。成功一次即清零。
 * 只在内存里记，服务重启就忘——重启前后都不影响正常登录。
 */
public final class Throttle {

    /** 前 5 次不拦，第 6 次开始冷却 */
    static final int FREE = 5;
    static final long BASE_MS = 30000L;
    static final long MAX_MS = 300000L;
    static final int MAX_KEYS = 512;

    /** key -> {失败次数, 冷却截止时间} */
    private static final HashMap<String, long[]> M = new HashMap<String, long[]>();

    private Throttle() {
    }

    /** 还要等多少毫秒；0 表示现在可以试 */
    public static synchronized long blockedMs(String key) {
        if (key == null) return 0;
        long[] v = M.get(key);
        if (v == null) return 0;
        long left = v[1] - System.currentTimeMillis();
        return left > 0 ? left : 0;
    }

    public static synchronized void fail(String key) {
        if (key == null) return;
        long[] v = M.get(key);
        if (v == null) {
            if (M.size() >= MAX_KEYS) sweep();
            v = new long[]{0L, 0L};
            M.put(key, v);
        }
        v[0]++;
        if (v[0] > FREE) {
            int step = (int) Math.min(v[0] - FREE - 1, 4);
            long w = BASE_MS << step;
            if (w > MAX_MS) w = MAX_MS;
            v[1] = System.currentTimeMillis() + w;
        }
    }

    public static synchronized void ok(String key) {
        if (key != null) M.remove(key);
    }

    /** 条目太多时清掉已经不在冷却、也没攒够次数的 */
    private static void sweep() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, long[]>> it = M.entrySet().iterator();
        while (it.hasNext()) {
            long[] v = it.next().getValue();
            if (v[1] <= now && v[0] <= FREE) it.remove();
        }
    }
}
