import com.xxjsynjd.remotecam.DropAim;

/**
 * 拖动落点：ListView 的「可见行索引」和 adapter 的「数据位置」是两个坐标系。
 *
 * getChildAt(k) 的 k 是屏幕上第几行（0 = 当前第一个可见行），
 * 而 realIndex(i) 要的是数据里的第几行。列表滚过 first 行之后两者差 first，
 * 漏掉这一步，落点就永远比白线偏 first 首：滚 1 行差 1 首，滚 2 行差 2 首。
 * 这里把 DropAim.adapterPos 的换算在主机上跑一遍。
 */
public class DragScrollTest {

    static int pass = 0, fail = 0;

    static void eq(String what, int want, int got) {
        if (want == got) { pass++; }
        else { fail++; System.out.println("  FAIL " + what + "  期望 " + want + "  实际 " + got); }
    }

    public static void main(String[] args) {
        final int rowH = 60, visible = 6, total = 20;

        int[] tops = new int[visible];
        int[] bots = new int[visible];
        for (int k = 0; k < visible; k++) {
            tops[k] = k * rowH;
            bots[k] = tops[k] + rowH;
        }

        /* 手指落在可见第 3 行的下四分之一，越过中线，DropAim 给出可见口径插位 3 */
        float y = 2 * rowH + rowH * 0.75f;
        float[] aim = DropAim.aim(y, tops, bots);
        int insertVisible = (int) aim[0];
        eq("可见口径插位", 3, insertVisible);

        System.out.println("== 旧算法（把可见索引直接当数据位置）==");
        System.out.println("滚到第几行 | 落点 | 应有落点 | 偏差");
        for (int first = 0; first <= 4; first++) {
            int wrong = insertVisible;
            int right = insertVisible + first;
            System.out.println(String.format("  %-9d| %-4d | %-8d | %s",
                    first, wrong, right, right == wrong ? "0" : ("往上偏 " + (right - wrong) + " 首")));
        }
        System.out.println();

        System.out.println("== 新算法 DropAim.adapterPos ==");
        for (int first = 0; first <= 4; first++) {
            for (int ins = 0; ins <= visible; ins++) {
                eq("first=" + first + " insert=" + ins,
                        Math.min(ins + first, total), DropAim.adapterPos(ins, first, total));
            }
        }

        /* 边界：越界一律收到末尾，负数插位返回 -1 */
        eq("滚到底 insert=可见行数", total, DropAim.adapterPos(visible, total - visible, total));
        eq("滚过末尾仍收在末尾", total, DropAim.adapterPos(4, 18, total));
        eq("空列表", 0, DropAim.adapterPos(0, 0, 0));
        eq("无插位", -1, DropAim.adapterPos(-1, 3, total));
        eq("first 为负按 0 算", 3, DropAim.adapterPos(3, -5, total));

        System.out.println();
        System.out.println("通过 " + pass + "，失败 " + fail);
        if (fail > 0) System.exit(1);
    }
}
