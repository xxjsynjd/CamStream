package com.xxjsynjd.remotecam;

/**
 * 拖动排序的落点判定：手指的 y 落在哪两行之间。
 *
 * 不碰 Android —— 这样能在主机上直接把边界情况跑一遍（见 test/DropAimTest.java）。
 * 返回 {插位, 白线该摆的 y}：插位 0..行数，含义是「插到第几行之前」，
 * 行数表示插到最后一行后面。
 */
public final class DropAim {

    private DropAim() {
    }

    public static float[] aim(float y, int[] tops, int[] bots) {
        int n = tops == null ? 0 : tops.length;
        if (bots == null || bots.length < n) n = 0;
        for (int k = 0; k < n; k++) {
            int top = tops[k];
            int bot = bots[k];
            if (y < top) return new float[]{ k, top };
            if (y <= bot) {
                boolean before = (y - top) < (bot - top) / 2f;
                return new float[]{ before ? k : k + 1, before ? top : bot };
            }
        }
        /* 比所有行都靠下：贴最后一行下沿，等于放到末尾 */
        if (n == 0) return new float[]{ 0, 0 };
        int bottom = bots[n - 1];
        for (int k = n - 1; k >= 0; k--) {
            if (bots[k] > bottom) bottom = bots[k];
        }
        return new float[]{ n, bottom };
    }
}
