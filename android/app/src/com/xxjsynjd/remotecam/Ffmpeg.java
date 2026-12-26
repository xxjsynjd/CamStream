package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 内置 FFmpeg 命令行引擎 —— 仿 Termux 的做法，但不带 Linux 用户态。
 *
 * Termux 那边的实现是：terminux-packages 用 NDK 把 ffmpeg 交叉编译成 Android
 * ELF（termux-packages/packages/ffmpeg/build.sh），装进 $PREFIX/bin/ffmpeg，
 * 依赖 $PREFIX/lib 下的动态库；TermuxService/TermuxSession 再用
 * Runtime.exec(executable, env, cwd) 直接跑 bash，环境变量里设好
 * PATH / LD_LIBRARY_PATH / HOME 指向 $PREFIX。
 *
 * 我们是 targetSdk 34 的普通 App，Android 10 起不允许从可写数据目录 exec
 * （W^X），所以同一个二进制换个只读位置放：APK 的 lib/<abi>/libffmpeg.so，
 * 安装后落在 ApplicationInfo.nativeLibraryDir，那个目录只读且可执行。
 * 二进制静态链接，不依赖任何 .so，启动方式仍是 ProcessBuilder。
 */
public final class Ffmpeg {

    private static String binPath;
    private static boolean probed;
    private static String ver = "";

    private Ffmpeg() { }

    /** 可执行文件路径；没有就返回 null */
    public static synchronized String path(Context c) {
        if (probed) return binPath;
        probed = true;
        if (c == null) return null;
        try {
            String dir = c.getApplicationInfo().nativeLibraryDir;
            if (dir != null) {
                File f = new File(dir, "libffmpeg.so");
                if (f.isFile() && f.canExecute()) binPath = f.getAbsolutePath();
            }
        } catch (Throwable t) {
            DiagLog.log("FFmpeg 探测失败：" + t);
        }
        return binPath;
    }

    public static boolean available(Context c) {
        return path(c) != null;
    }

    /** 真能跑起来才算可用：文件在、且 -version 能出东西（防 exec 被拒） */
    public static boolean runnable(Context c) {
        return path(c) != null && !version(c).isEmpty();
    }

    /** -version 第一行；不可用或失败返回空串 */
    public static synchronized String version(Context c) {
        if (!ver.isEmpty()) return ver;
        String p = path(c);
        if (p == null) return "";
        Process pr = null;
        try {
            pr = new ProcessBuilder(p, "-version").redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String line = r.readLine();
            pr.waitFor();
            if (line != null) {
                line = line.trim();
                int cut = line.indexOf(" Copyright");
                if (cut > 0) line = line.substring(0, cut);
                ver = line;
            }
        } catch (Throwable t) {
            DiagLog.log("FFmpeg -version 失败：" + t);
        } finally {
            if (pr != null) try { pr.destroy(); } catch (Throwable ignored) { }
        }
        return ver;
    }

    /**
     * 起一个进程：把 in 解成 48 kHz / 双声道 / s16le 从 stdout 吐出来。
     * opts 是用户在源属性里填的那串 FFmpeg 选项，原样插在 -i 之后。
     */
    public static Process openPcm(Context c, File in, String opts, long seekMs) throws IOException {
        String p = path(c);
        if (p == null) throw new IOException("内置 ffmpeg 不可用");
        List<String> cmd = new ArrayList<String>();
        cmd.add(p);
        cmd.add("-hide_banner");
        cmd.add("-nostdin");
        cmd.add("-loglevel"); cmd.add("info");
        if (seekMs > 0) {
            cmd.add("-ss");
            cmd.add(String.format(Locale.US, "%.3f", seekMs / 1000.0));
        }
        cmd.add("-i");
        cmd.add(in.getAbsolutePath());
        List<String> extra = split(opts);
        cmd.addAll(extra);
        cmd.add("-vn");
        cmd.add("-ac"); cmd.add("2");
        cmd.add("-ar"); cmd.add("48000");
        cmd.add("-f"); cmd.add("s16le");
        cmd.add("-acodec"); cmd.add("pcm_s16le");
        cmd.add("pipe:1");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        File parent = in.getParentFile();
        if (parent != null && parent.isDirectory()) pb.directory(parent);
        return pb.start();
    }

    /** 拼出给人看的一行命令（日志 / 属性页回显用） */
    public static String describe(String opts) {
        StringBuilder b = new StringBuilder("ffmpeg -i <文件>");
        List<String> extra = split(opts);
        for (String a : extra) b.append(' ').append(a);
        b.append(" -vn -ac 2 -ar 48000 -f s16le -");
        return b.toString();
    }

    /** 把 "a b \"c d\"" 拆成参数，支持单双引号与反斜杠转义 */
    public static List<String> split(String s) {
        List<String> out = new ArrayList<String>();
        if (s == null) return out;
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (quote != 0) {
                if (ch == quote) { quote = 0; continue; }
                if (ch == '\\' && i + 1 < s.length()) { cur.append(s.charAt(++i)); continue; }
                cur.append(ch);
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
                started = true;
            } else if (ch == '\\' && i + 1 < s.length()) {
                cur.append(s.charAt(++i));
                started = true;
            } else if (Character.isWhitespace(ch)) {
                if (started || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    started = false;
                }
            } else {
                cur.append(ch);
            }
        }
        if (started || cur.length() > 0) out.add(cur.toString());
        return out;
    }
}
