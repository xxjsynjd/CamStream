package com.xxjsynjd.remotecam;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 播放队列的两件纯算法：挪一首、删一批。
 * 故意不碰 Android —— 这样能在电脑上拿 JVM 直接把边界情况跑一遍（见 test/QueueOpsTest.java）。
 */
public final class QueueOps {

    private QueueOps() { }

    /** 把 from 处的元素移到 to，原地改 list；返回操作后「当前曲」应该在第几首（cur &lt; 0 原样返回） */
    public static <T> int move(List<T> list, int from, int to, int cur) {
        if (list == null) return cur;
        int n = list.size();
        if (from < 0 || from >= n || to < 0 || to >= n || from == to) return cur;
        T t = list.remove(from);
        list.add(to, t);
        if (cur < 0) return cur;
        if (cur == from) return to;
        if (from < cur && to >= cur) return cur - 1;
        if (from > cur && to <= cur) return cur + 1;
        return cur;
    }

    /**
     * 拖动落点：mids 是每行的中线 y（从上到下），y 是手指/指针的 y。
     * 返回应该插到第几位；落在最后一行下方就是最后一行（-1 = 没有行）。
     */
    public static int dropIndex(float y, float[] mids) {
        int last = -1;
        if (mids == null) return -1;
        for (int i = 0; i < mids.length; i++) {
            if (y < mids[i]) return i;
            last = i;
        }
        return last;
    }

    /**
     * 删一批下标，原地改 list。
     * 返回 {删掉几首, 当前曲是否被删(0/1), 新的当前下标}；
     * 当前曲被删掉时新下标落在原位置的下一首（到头了就是最后一首，删空是 -1）。
     */
    public static <T> int[] remove(List<T> list, List<Integer> idxs, int cur) {
        if (list == null || idxs == null || idxs.isEmpty()) return new int[]{0, 0, cur};
        List<Integer> desc = new ArrayList<Integer>();
        for (Integer i : idxs) {
            if (i != null && i >= 0 && i < list.size()) desc.add(i);
        }
        Collections.sort(desc, Collections.reverseOrder());
        int next = cur;
        boolean curGone = false;
        int removed = 0;
        for (int i : desc) {
            if (i < 0 || i >= list.size()) continue;
            if (i == cur) {
                curGone = true;      /* 原位置删完正是下一首，下标先不用动 */
            } else if (i < cur) {
                next--;
            }
            list.remove(i);
            removed++;
        }
        if (curGone) {
            if (next >= list.size()) next = list.size() - 1;
            if (next < 0) next = -1;
        }
        return new int[]{removed, curGone ? 1 : 0, next};
    }
}
