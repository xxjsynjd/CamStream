import com.xxjsynjd.remotecam.QueueOps;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 主机自测：QueueOps 的边界情况，不依赖 Android。java QueueOpsTest */
public class QueueOpsTest {

    private static int pass = 0;
    private static int fail = 0;

    private static List<String> q(String... s) {
        return new ArrayList<String>(Arrays.asList(s));
    }

    private static void check(String name, Object got, Object want) {
        if (want.equals(got)) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + "：得到 " + got + "，期望 " + want);
        }
    }

    private static void checkList(String name, List<?> got, List<?> want) {
        if (want.equals(got)) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + "：得到 " + got + "，期望 " + want);
        }
    }

    public static void main(String[] a) {
        /* ---------- 挪一首 ---------- */
        List<String> l = q("A", "B", "C", "D");
        check("move 0→2 cur=0", QueueOps.move(l, 0, 2, 0), Integer.valueOf(2));
        checkList("move 0→2 队列", l, q("B", "C", "A", "D"));

        l = q("A", "B", "C", "D");
        check("move 3→0 cur=3", QueueOps.move(l, 3, 0, 3), Integer.valueOf(0));
        checkList("move 3→0 队列", l, q("D", "A", "B", "C"));

        /* 当前曲在中间，被前方的东西跨过去：下标 -1 */
        l = q("A", "B", "C", "D");
        check("move 0→3 cur=2", QueueOps.move(l, 0, 3, 2), Integer.valueOf(1));
        checkList("move 0→3 队列", l, q("B", "C", "D", "A"));

        /* 当前曲在中间，被后方的家伙插到前面：下标 +1 */
        l = q("A", "B", "C", "D");
        check("move 3→1 cur=2", QueueOps.move(l, 3, 1, 2), Integer.valueOf(3));
        checkList("move 3→1 队列", l, q("A", "D", "B", "C"));

        /* 当前曲不受影响 */
        l = q("A", "B", "C", "D");
        check("move 1→2 cur=0", QueueOps.move(l, 1, 2, 0), Integer.valueOf(0));

        /* 非法/空动作 */
        l = q("A", "B");
        check("move from==to", QueueOps.move(l, 1, 1, 1), Integer.valueOf(1));
        checkList("move from==to 队列不变", l, q("A", "B"));
        check("move 越界", QueueOps.move(l, 5, 0, 1), Integer.valueOf(1));
        check("move 空表", QueueOps.move(q(), 0, 0, -1), Integer.valueOf(-1));
        check("move cur=-1", QueueOps.move(q("A", "B"), 0, 1, -1), Integer.valueOf(-1));

        /* 两首互换 */
        l = q("A", "B");
        check("move 0→1 cur=0", QueueOps.move(l, 0, 1, 0), Integer.valueOf(1));
        checkList("move 0→1 队列", l, q("B", "A"));

        /* ---------- 删一批 ---------- */
        l = q("A", "B", "C", "D", "E");
        int[] r = QueueOps.remove(l, Arrays.asList(3), 1);
        checkList("删 3", l, q("A", "B", "C", "E"));
        check("删 3 数量", Integer.valueOf(r[0]), Integer.valueOf(1));
        check("删 3 当前没删", Integer.valueOf(r[1]), Integer.valueOf(0));
        check("删 3 当前不动", Integer.valueOf(r[2]), Integer.valueOf(1));

        /* 删当前前面的：当前下标往前挪 */
        l = q("A", "B", "C", "D", "E");
        r = QueueOps.remove(l, Arrays.asList(0, 1), 3);
        checkList("删 0,1", l, q("C", "D", "E"));
        check("删 0,1 当前挪到 1", Integer.valueOf(r[2]), Integer.valueOf(1));
        check("删 0,1 当前没删", Integer.valueOf(r[1]), Integer.valueOf(0));

        /* 删当前曲：落到原位置的下一首 */
        l = q("A", "B", "C", "D", "E");
        r = QueueOps.remove(l, Arrays.asList(2), 2);
        checkList("删当前 2", l, q("A", "B", "D", "E"));
        check("删当前 标记", Integer.valueOf(r[1]), Integer.valueOf(1));
        check("删当前 新下标指向下一首(2)", Integer.valueOf(r[2]), Integer.valueOf(2));

        /* 删当前 + 后面一首：位置不变，仍是下一首 */
        l = q("A", "B", "C", "D", "E");
        r = QueueOps.remove(l, Arrays.asList(2, 3), 2);
        checkList("删当前+后一首", l, q("A", "B", "E"));
        check("删当前+后 新下标(2)", Integer.valueOf(r[2]), Integer.valueOf(2));

        /* 删当前 + 前面：下标往前 */
        l = q("A", "B", "C", "D", "E");
        r = QueueOps.remove(l, Arrays.asList(1, 3), 3);
        checkList("删 1,3", l, q("A", "C", "E"));
        check("删 1,3 新下标(2)", Integer.valueOf(r[2]), Integer.valueOf(2));

        /* 删末尾当前：落到最后一首 */
        l = q("A", "B", "C");
        r = QueueOps.remove(l, Arrays.asList(2), 2);
        checkList("删末尾当前", l, q("A", "B"));
        check("删末尾当前 新下标(1)", Integer.valueOf(r[2]), Integer.valueOf(1));

        /* 全删：-1 */
        l = q("A", "B");
        r = QueueOps.remove(l, Arrays.asList(0, 1), 1);
        checkList("全删", l, q());
        check("全删 新下标(-1)", Integer.valueOf(r[2]), Integer.valueOf(-1));
        check("全删 数量", Integer.valueOf(r[0]), Integer.valueOf(2));

        /* 乱序输入 + 重复下标 + 越界：都按去重语义安全处理 */
        l = q("A", "B", "C");
        r = QueueOps.remove(l, Arrays.asList(2, 0, 2, 99, -1), 1);
        checkList("乱序删", l, q("B"));
        check("乱序删 数量(2)", Integer.valueOf(r[0]), Integer.valueOf(2));

        /* 空 / null */
        l = q("A");
        r = QueueOps.remove(l, new ArrayList<Integer>(), 0);
        check("空删 数量", Integer.valueOf(r[0]), Integer.valueOf(0));
        checkList("空删 队列不变", l, q("A"));

        /* 删一个不存在的下标 */
        l = q("A", "B");
        r = QueueOps.remove(l, Arrays.asList(9), 0);
        check("越界删 数量", Integer.valueOf(r[0]), Integer.valueOf(0));
        checkList("越界删 队列不变", l, q("A", "B"));

        /* ---------- 拖动落点 ---------- */
        float[] mids = {20f, 60f, 100f};
        check("落点 在首行上方(0)", Integer.valueOf(QueueOps.dropIndex(0f, mids)), Integer.valueOf(0));
        check("落点 首行中线之上(19)", Integer.valueOf(QueueOps.dropIndex(19f, mids)), Integer.valueOf(0));
        check("落点 首行中线正好(20)", Integer.valueOf(QueueOps.dropIndex(20f, mids)), Integer.valueOf(1));
        check("落点 第二行中部(70)", Integer.valueOf(QueueOps.dropIndex(70f, mids)), Integer.valueOf(2));
        check("落点 末行下方(200)", Integer.valueOf(QueueOps.dropIndex(200f, mids)), Integer.valueOf(2));
        check("落点 没有行", Integer.valueOf(QueueOps.dropIndex(50f, new float[0])), Integer.valueOf(-1));
        check("落点 负 y", Integer.valueOf(QueueOps.dropIndex(-10f, mids)), Integer.valueOf(0));

        /* 落点 + 移动 串起来：把第 0 行拖到最后一行下面 = 挪到末尾 */
        List<String> src = q("mic", "player", "player2");
        int dst = QueueOps.dropIndex(200f, new float[]{20f, 60f, 100f});
        QueueOps.move(src, 0, dst, 0);
        checkList("拖源到末尾", src, q("player", "player2", "mic"));

        /* 把最后一行拖到首行上方 = 挪到最前 */
        src = q("mic", "player", "player2");
        dst = QueueOps.dropIndex(0f, new float[]{20f, 60f, 100f});
        QueueOps.move(src, 2, dst, -1);
        checkList("拖源到最前", src, q("player2", "mic", "player"));

        System.out.println();
        System.out.println("通过 " + pass + " 项，失败 " + fail + " 项");
        if (fail > 0) System.exit(1);
    }
}
