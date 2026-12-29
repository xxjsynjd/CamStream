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

    /**
     * 可见行里的插位换成 adapter 的数据位置。
     *
     * getChildAt(k) 的 k 是「屏幕上第几行」（0 = 当前第一个可见行），
     * 而 realIndex() 要的是「数据里第几行」。列表滚过 firstVisible 行之后，
     * 两者差的正是这个数——漏掉它，落点会永远比白线偏 firstVisible 首：
     * 滚 1 行差 1 首（上一首），滚 2 行差 2 首（上上首）。
     *
     * @param insertVisible 可见行口径的插位，0..可见行数
     * @param firstVisible  playList.getFirstVisiblePosition()
     * @param count         playAdapter.getCount()
     * @return 数据位置；到底或越界时返回 count（表示插到末尾之后）
     */
    public static int adapterPos(int insertVisible, int firstVisible, int count) {
        if (insertVisible < 0) return -1;
        int pos = insertVisible + Math.max(0, firstVisible);
        return pos >= count ? count : pos;
    }
}
