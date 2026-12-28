package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 随包编进来的 GNU find（findutils 4.9.0，aarch64 / bionic，只链 libc + libm + libdl）。
 *
 * 就跑在 APP 自己进程里，不经过 Termux：二进制伪装成 APK 的
 * lib/arm64-v8a/libgnufind.so，安装后落在 ApplicationInfo.nativeLibraryDir ——
 * 那个目录只读且可执行。Android 10 起可写数据目录不准 exec（W^X），所以不能像
 * 桌面 Linux 那样直接扔 files/ 里跑；这条路跟内置 ffmpeg 用的是同一招。
 *
 * 命令弹窗里的 ":gnu find -name \"*.mp3\" -print" 就落到这里：参数按 shell 的
 * 引号规则拆成 argv（不引 shell），工作目录跟着命令弹窗的当前目录走（cd 过哪就在哪跑）。
 */
final class GnuFind {

    static final String LIB = "libgnufind.so";

    private static String binPath;
    private static boolean probed;

    private GnuFind() { }

    /** 可执行文件路径；安装包里没带就返回 null */
    static synchronized String path(Context c) {
        if (probed) return binPath;
        probed = true;
        if (c == null) return null;
        try {
            String dir = c.getApplicationInfo().nativeLibraryDir;
            if (dir != null) {
                File f = new File(dir, LIB);
                if (f.isFile() && f.canExecute()) binPath = f.getAbsolutePath();
                else DiagLog.log("GNU find 不可执行：" + f + " isFile=" + f.isFile()
                        + " canExec=" + f.canExecute());
            }
        } catch (Throwable t) {
            DiagLog.log("GNU find 探测失败：" + t);
        }
        return binPath;
    }

    /**
     * 跑一次 GNU find，输出（stdout+stderr 合在一起）原样返回。
     *
     * @param cwd  在哪个目录下跑（命令弹窗的当前目录）
     * @param args 透传给 find 的参数，例如 find . -name "*.mp3" -print
     * @param why  失败原因回填（可以传 null）
     * @return 输出文本；null 表示压根没跑起来
     */
    static String run(Context c, String cwd, String args, StringBuilder why) {
        String p = path(c);
        if (p == null) {
            if (why != null) why.append("安装包里没带 GNU find（nativeLibraryDir 下没有 " + LIB + "）");
            return null;
        }
        List<String> cmd = new ArrayList<String>();
        cmd.add(p);
        List<String> av = splitArgs(args == null ? "" : args);
        /* 允许照 Termux 的习惯写成 "find -name …" / "gnu find …"：真 find 不接受把
           find 当搜索起点，所以开头那个 find / gnu 词在这儿剥掉 */
        while (!av.isEmpty()
                && ("find".equalsIgnoreCase(av.get(0)) || "gnu".equalsIgnoreCase(av.get(0)))) {
            av.remove(0);
        }
        cmd.addAll(av);
        if (cmd.size() == 1) {
            if (why != null) why.append("gnu 后面要跟参数，例如 gnu find . -name \"*.mp3\" -print");
            return null;
        }
        File wd = cwd == null ? null : new File(cwd);
        Process pr;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            if (wd != null && wd.isDirectory()) pb.directory(wd);
            pr = pb.start();
        } catch (Throwable t) {
            if (why != null) why.append("执行失败：" + t);
            DiagLog.log("GNU find 启动失败：" + t);
            return null;
        }

        final java.io.InputStream in = pr.getInputStream();
        final StringBuilder sb = new StringBuilder();
        Thread rd = new Thread(new Runnable() {
            @Override public void run() {
                byte[] buf = new byte[8192];
                try {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (sb.length() < 4 * 1024 * 1024) sb.append(new String(buf, 0, n, "UTF-8"));
                    }
                } catch (Throwable ignored) { }
            }
        }, "gnu-find-out");
        rd.setDaemon(true);
        rd.start();

        /* exitValue 抛 IllegalThreadStateException = 还没退，轮询到 20 秒就掐 */
        long deadline = System.currentTimeMillis() + 20000L;
        int rc;
        while (true) {
            try {
                rc = pr.exitValue();
                break;
            } catch (IllegalThreadStateException e) {
                if (System.currentTimeMillis() > deadline) {
                    pr.destroy();
                    rc = -2;
                    break;
                }
                try { Thread.sleep(40); } catch (InterruptedException ignored) { }
            }
        }
        try { rd.join(500); } catch (InterruptedException ignored) { }
        String out = sb.toString();
        if (rc == -2) out = out + "\n（跑了 20 秒还没完，已掐断）";
        if (rc != 0) DiagLog.log("GNU find 退出码 " + rc + "："
                + out.substring(0, Math.min(200, out.length())));
        return out;
    }

    /**
     * 按 shell 的引号规则拆参数：'…'、"…"、反斜杠转义都认。
     * 只拆不执行 —— APP 里没有 shell，也不打算起一个。
     */
    static List<String> splitArgs(String s) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean has = false;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (quote == 0) {
                if (ch == '\'' || ch == '"') { quote = ch; has = true; }
                else if (ch == '\\' && i + 1 < s.length()) { cur.append(s.charAt(++i)); has = true; }
                else if (Character.isWhitespace(ch)) {
                    if (has) { out.add(cur.toString()); cur.setLength(0); has = false; }
                } else { cur.append(ch); has = true; }
            } else {
                if (ch == quote) quote = 0;
                else if (ch == '\\' && quote == '"' && i + 1 < s.length()) cur.append(s.charAt(++i));
                else cur.append(ch);
            }
        }
        if (has) out.add(cur.toString());
        return out;
    }
}
