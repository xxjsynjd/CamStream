package com.xxjsynjd.remotecam;

import android.content.Context;
import android.util.Base64;

/**
 * 随包编进来的 GNU find（findutils 4.9.0，aarch64 / bionic，只链 libc + libm + libdl）。
 *
 * 为什么不在 APP 进程里直接 exec：targetSdk 30 起，Android 10+ 的 SELinux 不给
 * untrusted_app 执行自己数据目录里的文件，Release 包跑必被拒。所以这个二进制投到
 * Termux 的 $PREFIX/bin/gnu-find，借 Termux 的 UID 跑 —— 跟 camctl 走同一套
 * RUN_COMMAND 通道，不额外要权限。
 *
 * 命令弹窗里的 ":gnu find -name \"*.mp3\" -print" 就落到这里：参数原样透传，
 * 工作目录跟着命令弹窗的当前目录走（cd 过哪就在哪跑）。
 */
final class GnuFind {

    static final String NAME = "gnu-find";

    private GnuFind() {}

    /**
     * 跑一次 GNU find。
     *
     * @param cwd  在哪个目录下跑（命令弹窗的当前目录）
     * @param args 原样透传给 find 的参数，例如 find -name "*.mp3" -print
     * @param why  失败原因回填（可以传 null）
     * @return stdout + stderr（合在一起，跟终端里看到的一样）；null 表示压根没跑起来
     */
    static String run(Context ctx, String cwd, String args, StringBuilder why) {
        byte[] bin;
        try {
            bin = TermuxSetup.readAsset(ctx, "gnu/find");
        } catch (Throwable t) {
            if (why != null) why.append("读不到随包的 GNU find：" + t);
            return null;
        }
        if (bin == null || bin.length < 100000) {
            if (why != null) why.append("随包的 GNU find 不完整（" + (bin == null ? 0 : bin.length) + " 字节）");
            return null;
        }
        String b64 = Base64.encodeToString(bin, Base64.NO_WRAP);

        StringBuilder sb = new StringBuilder();
        /* 体积当版本戳：换版本时大小会变，这里就自动覆盖 Termux 里那份 */
        sb.append("BIN=\"$PREFIX/bin/").append(NAME).append("\"; WANT=").append(bin.length).append("; ");
        sb.append("sz=0; [ -f \"$BIN\" ] && sz=$(wc -c < \"$BIN\" 2>/dev/null || echo 0); ");
        sb.append("if [ \"$sz\" -ne $WANT ]; then base64 -d > \"$BIN.new\" 2>/dev/null "
                + "&& chmod 755 \"$BIN.new\" && mv -f \"$BIN.new\" \"$BIN\"; fi; ");
        sb.append("if [ ! -x \"$BIN\" ]; then echo GNUPUT_NOBIN; exit 3; fi; ");
        sb.append("cd '").append(cwd.replace("'", "'\\''")).append("' || exit 4; ");
        sb.append("\"$BIN\" ").append(args).append(" 2>&1");

        TermuxSetup.R r = TermuxSetup.run(ctx, sb.toString(), b64, 30000L);
        if (!r.reached) {
            if (why != null) {
                why.append(r.note == null || r.note.length() == 0 ? "Termux 没把结果送回来" : r.note);
            }
            return null;
        }
        String out = r.stdout == null ? "" : r.stdout;
        if (out.indexOf("GNUPUT_NOBIN") >= 0) {
            if (why != null) why.append("GNU find 没落进 Termux（$PREFIX/bin/" + NAME + "）");
            return null;
        }
        return out;
    }
}
