import com.xxjsynjd.remotecam.DropAim;

/** 主机自测：拖动落点白线的判定（纯算法，不依赖 Android）。java DropAimTest */
public class DropAimTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, Object got, Object want) {
        if (want.equals(got)) {
            pass++;
        } else {
            fail++;
            System.out.println("  FAIL " + name + "  得到=" + got + "  期望=" + want);
        }
    }

    /** 三行，每行 100 高：0-100 / 100-200 / 200-300 */
    private static final int[] TOPS = { 0, 100, 200 };
    private static final int[] BOTS = { 100, 200, 300 };

    private static void aim(String name, float y, int wantInsert, float wantEdge) {
        float[] r = DropAim.aim(y, TOPS, BOTS);
        check(name + " 插位", (int) r[0], wantInsert);
        check(name + " 线位", r[1], wantEdge);
    }

    /** MainActivity 里那段「插位 → 真实落点」的算法，原样搬来验边界 */
    private static int dropTo(int from, int insertReal) {
        return insertReal > from ? insertReal - 1 : insertReal;
    }

    public static void main(String[] a) {
        System.out.println("DropAimTest");

        aim("首行上方", -5f, 0, 0f);
        aim("首行上半", 10f, 0, 0f);
        aim("首行正中", 50f, 1, 100f);      /* 正好中线：算下半，插到第 1 行前 */
        aim("首行下半", 60f, 1, 100f);
        aim("二行上沿", 100f, 1, 100f);
        aim("二行下半", 199f, 2, 200f);
        aim("末行下半", 250f, 3, 300f);
        aim("全部行下方", 999f, 3, 300f);

        float[] empty = DropAim.aim(50f, new int[0], new int[0]);
        check("空列表 插位", (int) empty[0], 0);
        check("空列表 线位", empty[1], 0f);

        /* 拖动落点：5 首，拖第 4 首（下标 3） */
        int from = 3;
        check("拖到最前", dropTo(from, 0), 0);
        check("插到自己原位（前）", dropTo(from, 3), 3);
        check("插到自己原位（后）", dropTo(from, 4), 3);
        check("拖到末尾", dropTo(from, 5), 4);
        check("本来就在最后，再拖到末尾", dropTo(4, 5), 4);
        check("往前拖一格", dropTo(3, 2), 2);

        System.out.println("通过 " + pass + "，失败 " + fail);
        if (fail > 0) System.exit(1);
    }
}
