package com.xxjsynjd.remotecam;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 命令弹窗的解析与扫描。用户在播放列表页点 >_ 图标，弹一个输入框，敲一行命令就能
 * 批量递归把某个类型的东西从任意目录拉进当前场景（"加壳"）。
 *
 * 语法：
 *   cd  [目录]    切当前目录（cd .. 退一层，cd - 回上一个，cd 空 = /sdcard）
 *   pwd           看当前目录
 *   ls   [目录]   列目录内容（目录名带 /）
 *   add  [类型] <目录...> [-d N | --flat]
 *   scan [类型] <目录...> [-d N | --flat]
 *   help
 *
 * 类型：audio / video / all（默认），或直接写后缀 mp3,flac,mp4 —— 写什么就只挑什么。
 * 目录：不以 / 开头的按 /sdcard/ 解析（"Music" = /sdcard/Music）。
 * 递归：默认一直往子目录走（最多 8 层）；-d N 指定层数；--flat 只看当前这一层。
 */
public final class CmdBar {

    public static final String[] AUDIO_EXT = {
            ".mp3", ".m4a", ".aac", ".wav", ".ogg", ".oga", ".flac", ".opus"
    };
    public static final String[] VIDEO_EXT = {
            ".mp4", ".m4v", ".mkv", ".webm", ".3gp", ".ts"
    };

    /** 一次扫描最多收这么多，防止手滑把整块盘塞进播放列表 */
    public static final int MAX_FILES = 5000;

    private CmdBar() { }

    /** 解析出来的一条命令 */
    public static final class Cmd {
        public String name = "";                 /* add / scan / help */
        public final List<String> exts = new ArrayList<String>();
        public final List<String> dirs = new ArrayList<String>();
        public int depth = 8;                    /* 0 = 只看当前目录 */
        public String arg = "";                  /* cd/ls 的路径参数；cd - 记作 "-" */
        public String error;                     /* 非 null 就是解析失败的原因 */

        public boolean isAdd() { return "add".equals(name); }
        public boolean isScan() { return "scan".equals(name); }
        public boolean isHelp() { return "help".equals(name); }
        public boolean isCd() { return "cd".equals(name); }
        public boolean isPwd() { return "pwd".equals(name); }
        public boolean isLs() { return "ls".equals(name); }
        /** gnu：这一条整串交给随包编进来的 GNU find 跑，参数原样透传 */
        public boolean isGnu() { return "gnu".equals(name); }
    }

    /** 头一个词是不是 gnu（大小写都认） */
    private static boolean looksLikeGnu(String line) {
        if (line == null) return false;
        String t = line.trim();
        if (t.length() < 3) return false;
        String h = t.substring(0, 3);
        if (!h.equalsIgnoreCase("gnu")) return false;
        return t.length() == 3 || Character.isWhitespace(t.charAt(3));
    }

    public static Cmd parse(String line) {
        Cmd c = new Cmd();
        if (line == null) { c.error = "空命令"; return c; }
        /* 两边的提示都写成 ":gnu …"，冒号只是「这是命令」的标记，解析时统一剥掉，
           否则 ":gnu find -name …" 会因为带 -name 被下面的 find 分流吃掉，变成搜索 */
        String raw = line.trim();
        if (raw.startsWith(":")) raw = raw.substring(1).trim();
        if (raw.length() == 0) { c.error = "空命令"; return c; }

        /* gnu 先分流：gnu find -name "*.mp3" -print 整串交给真正的 GNU find */
        if (looksLikeGnu(raw)) {
            c.name = "gnu";
            c.arg = raw.length() > 3 ? raw.substring(3).trim() : "";
            if (c.arg.length() == 0) c.error = "gnu 后面要跟参数，例如 gnu find . -name \"*.mp3\" -print";
            return c;
        }
        /* find 那套写法（-name "*.mp3" -exec add {} \;）再分流，其余走 add/scan 语法 */
        if (looksLikeFind(raw)) return parseFind(raw);
        String[] tk = raw.split("\\s+");
        if (tk.length == 0 || tk[0].length() == 0) { c.error = "空命令"; return c; }

        String head = tk[0].toLowerCase(Locale.ROOT);
        /* Termux 那几条最基本的目录切换命令，先在这里吃掉 */
        if (head.equals("cd") || head.equals("chdir")) {
            c.name = "cd";
            c.arg = joinArgs(tk, 1);
            return c;
        }
        if (head.equals("pwd")) { c.name = "pwd"; return c; }
        if (head.equals("ls") || head.equals("ll") || head.equals("dir")) {
            c.name = "ls";
            String a = joinArgs(tk, 1);
            if (a.equals("-l") || a.equals("-a") || a.equals("-la") || a.equals("-al")
                    || a.equals("-l -a") || a.equals("-a -l")) a = "";
            if (a.startsWith("-")) a = a.replaceFirst("^-[a-zA-Z]+\\s*", "");
            c.arg = a;
            return c;
        }
        if (head.equals("help") || head.equals("?") || head.equals("-h")) {
            c.name = "help";
            return c;
        }
        if (!head.equals("add") && !head.equals("scan") && !head.equals("find")) {
            c.error = head;
            return c;
        }
        /* 光写一个 find（或 find .）不算命令：那样会退化成「扫全部」，看着像莫名其妙搜了一堆 */
        if (head.equals("find") && tk.length <= 2
                && (tk.length == 1 || tk[1].equals("."))) {
            c.error = "find 后面要跟条件，例如 find -name \"*.mp3\"；要真 find 用 gnu find";
            return c;
        }
        c.name = head.equals("find") ? "scan" : head;

        int i = 1;
        /* 第二个词是类型还是一个目录：认得类型就吃，不认就当目录 */
        if (i < tk.length && isTypeToken(tk[i])) {
            addExts(c, tk[i]);
            i++;
        } else {
            addAllMedia(c);
        }
        for (; i < tk.length; i++) {
            String t = tk[i];
            if (t.equals("--flat") || t.equals("-f")) { c.depth = 0; continue; }
            if (t.equals("-r") || t.equals("--rec")) { continue; }   /* 默认就递归 */
            if ((t.equals("-d") || t.equals("--depth")) && i + 1 < tk.length) {
                try {
                    int d = Integer.parseInt(tk[++i]);
                    c.depth = Math.max(0, Math.min(d, 8));
                } catch (Throwable ignored) {
                    c.error = "-d 后面要跟层数";
                    return c;
                }
                continue;
            }
            if (t.startsWith("-")) {                  /* 不认识的开关，别当成目录去扫 */
                c.error = "不认识这个参数：" + t;
                return c;
            }
            c.dirs.add(t);
        }
        if (c.dirs.isEmpty()) c.dirs.add("");     /* 空目录 = 当前曲库目录，由调用方填 */
        if (c.exts.isEmpty()) addAllMedia(c);
        return c;
    }

    /** 把第 n 个词之后的参数拼回去（路径里带空格也不至于被切断） */
    private static String joinArgs(String[] tk, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < tk.length; i++) {
            if (b.length() > 0) b.append(' ');
            b.append(tk[i]);
        }
        return b.toString();
    }

    /** /sdcard（不存在就退 /storage/emulated/0） */
    public static String home() {
        if (new File("/sdcard").isDirectory()) return "/sdcard";
        if (new File("/storage/emulated/0").isDirectory()) return "/storage/emulated/0";
        return "/sdcard";
    }

    /** 路径美化：能规范化就规范化，别在界面上漏出 /sdcard/Music/../Music 这种 */
    public static String norm(File f) {
        if (f == null) return "";
        try {
            String p = f.getCanonicalPath();
            return p == null || p.length() == 0 ? f.getAbsolutePath() : p;
        } catch (Throwable t) {
            return f.getAbsolutePath();
        }
    }

    /** 列目录：子目录带结尾 /，返回 null 表示读不了 */
    public static List<String> lsList(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        List<String> out = new ArrayList<String>();
        Arrays.sort(fs, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : fs) out.add(f.isDirectory() ? f.getName() + "/" : f.getName());
        return out;
    }

    /** 是不是 Termux 里那条 find 的写法 */
    private static boolean looksLikeFind(String line) {
        return line.indexOf("-name") >= 0 || line.indexOf("-iname") >= 0;
    }

    /**
     * 定位 -exec 段：[i] -exec 词起点，[s] 命令第一个字符，[c] 命令结束（结束符前），[e] 结束符末尾。
     * 引号里的 ; 不算结束符；\; 算。
     */
    private static int[] execSpan(String line) {
        int i = line.indexOf("-exec");
        while (i >= 0) {
            boolean okL = i == 0 || !Character.isJavaIdentifierPart(line.charAt(i - 1));
            boolean okR = i + 5 >= line.length() || !Character.isJavaIdentifierPart(line.charAt(i + 5));
            if (okL && okR) break;
            i = line.indexOf("-exec", i + 5);
        }
        if (i < 0) return null;
        int s = i + 5;
        int j = s;
        boolean inq = false;
        char q = 0;
        while (j < line.length()) {
            char ch = line.charAt(j);
            if (inq) {
                if (ch == q) inq = false;
                j++;
                continue;
            }
            if (ch == '"' || ch == '\'') { inq = true; q = ch; j++; continue; }
            if (ch == '\\') {
                if (j + 1 < line.length() && line.charAt(j + 1) == ';') return new int[]{i, s, j, j + 2};
                j += 2;
                continue;
            }
            if (ch == ';') return new int[]{i, s, j, j + 1};
            if (ch == '+' && j > s && Character.isWhitespace(line.charAt(j - 1))) {
                return new int[]{i, s, j, j + 1};
            }
            j++;
        }
        return null;
    }

    /** -exec 后面那段命令，原样（引号保留）；没有 -exec 返回 null */
    public static String execBody(String line) {
        int[] sp = execSpan(line);
        return sp == null ? null : line.substring(sp[1], sp[2]).trim();
    }

    /** 去掉 -exec … ; 整段后的 find 参数；末尾保证有 -print，方便把命中列出来 */
    public static String dropExec(String line) {
        int[] sp = execSpan(line);
        if (sp == null) return line;
        String out = (line.substring(0, sp[0]) + " " + line.substring(sp[3])).trim();
        out = out.replaceAll("\\s+", " ");
        if (out.indexOf("-print") < 0) out = out + " -print";
        return out;
    }

    /** 拼成 shell 里安全的一个词 */
    public static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** 这条 find 里的 -exec 是不是「真执行外部命令」，而不是 APP 自己的 add 动作 */
    public static boolean hasRealExec(String line) {
        if (line == null) return false;
        String[] tk = tokenize(line);
        for (int i = 0; i < tk.length; i++) {
            if (!"-exec".equals(tk[i])) continue;
            if (i + 1 >= tk.length) return true;   /* 少参数也照真执行，报错交给 GNU find 说 */
            String w = tk[i + 1];
            int sl = w.lastIndexOf('/');
            if (sl >= 0) w = w.substring(sl + 1);
            return !"add".equalsIgnoreCase(w);
        }
        return false;
    }

    /** 去掉开头那个 gnu / find 词，剩下的就是 GNU find 的参数 */
    public static String findArgs(String line) {
        String a = line == null ? "" : line.trim();
        if (a.regionMatches(true, 0, "gnu", 0, 3)) a = a.substring(3).trim();
        else if (a.regionMatches(true, 0, "find", 0, 4)) a = a.substring(4).trim();
        return a;
    }

    /** find -name "*.mp3" -o -name "*.flac" -maxdepth 3 -exec add {} \; → Cmd */
    private static Cmd parseFind(String line) {
        Cmd c = new Cmd();
        c.name = "add";
        String[] tk = tokenize(line);
        for (int i = 0; i < tk.length; i++) {
            String t = tk[i];
            if ("find".equalsIgnoreCase(t) || ".".equals(t)) continue;
            if ("-name".equals(t) || "-iname".equals(t)) {
                if (i + 1 >= tk.length) { c.error = "-name 后面要跟一个通配符"; return c; }
                String g = tk[++i];
                String ext = globExt(g);
                if (ext == null) { c.error = "只认 *.后缀 这种写法：" + g; return c; }
                c.exts.add(ext);
            } else if ("-maxdepth".equals(t)) {
                if (i + 1 >= tk.length) { c.error = "-maxdepth 后面要跟层数"; return c; }
                try {
                    c.depth = Math.max(0, Math.min(Integer.parseInt(tk[++i]), 8));
                } catch (Throwable e) {
                    c.error = "-maxdepth 后面要跟层数";
                    return c;
                }
            } else if ("-type".equals(t)) {
                if (i + 1 >= tk.length) { c.error = "-type 后面要跟 f"; return c; }
                i++;                                   /* 只认文件，值不参与筛选 */
            } else if ("-exec".equals(t)) {
                while (i + 1 < tk.length && !";".equals(tk[i + 1])) i++;
                if (i + 1 >= tk.length) { c.error = "-exec 后面少了 ;"; return c; }
                i++;
            } else if ("-o".equals(t) || "-or".equals(t) || "-a".equals(t) || "-and".equals(t)
                    || "-print".equals(t) || "-print0".equals(t)) {
                /* 逻辑连接不改变「这些类型的都要」 */
            } else if (!t.startsWith("-")) {
                c.dirs.add(t);
            } else {
                c.error = t;
                return c;
            }
        }
        if (c.exts.isEmpty()) { c.error = "-name 后面要跟一个通配符"; return c; }
        if (c.dirs.isEmpty()) c.dirs.add("");          /* 空目录 = 当前曲库目录 */
        return c;
    }

    /** "*.mp3" → ".mp3"；认不出就 null（只支持整扩展名通配） */
    private static String globExt(String g) {
        String s = g.toLowerCase(Locale.ROOT);
        if (!s.startsWith("*.")) return null;
        String ext = s.substring(1);
        if (ext.length() < 2 || ext.indexOf('*') >= 0 || ext.indexOf('?') >= 0) return null;
        return ext;
    }

    /** 切词：双引号算一个词，反斜杠转义下一个字符（\; 这种） */
    private static String[] tokenize(String s) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean q = false, has = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (q) {
                if (ch == '"') q = false;
                else if (ch == '\\' && i + 1 < s.length()) cur.append(s.charAt(++i));
                else cur.append(ch);
                continue;
            }
            if (ch == '"') { q = true; has = true; continue; }
            if (ch == '\\' && i + 1 < s.length()) { cur.append(s.charAt(++i)); has = true; continue; }
            if (ch == ' ' || ch == '\t') {
                if (has || cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
                continue;
            }
            cur.append(ch);
        }
        if (has || cur.length() > 0) out.add(cur.toString());
        return out.toArray(new String[0]);
    }

    private static boolean isTypeToken(String s) {
        String t = s.toLowerCase(Locale.ROOT);
        /* 只认 audio/video/all —— music、movie 不认，手机上 Music/Movies 本身就是常见目录名，
           认了就变成"类型"而把目录吃掉 */
        if (t.equals("audio") || t.equals("video") || t.equals("all")) return true;
        /* 后缀清单：mp3,flac 这种一定算；单个 mp3 只有在同名的东西不是已存在目录时才算 */
        if (t.indexOf(',') >= 0) {
            for (String p : t.split(",")) {
                String q = p.startsWith(".") ? p.substring(1) : p;
                if (q.length() == 0 || q.length() > 5) return false;
            }
            return true;
        }
        return isExtWord(t) && !pathExists(t);
    }

    private static boolean isExtWord(String t) {
        String q = t.startsWith(".") ? t.substring(1) : t;
        if (q.length() == 0 || q.length() > 5) return false;
        for (String e : AUDIO_EXT) if (e.substring(1).equals(q)) return true;
        for (String e : VIDEO_EXT) if (e.substring(1).equals(q)) return true;
        return false;
    }

    private static boolean pathExists(String t) {
        if (t.startsWith("/")) return new File(t).exists();
        return new File("/sdcard/" + t).exists() || new File("/storage/emulated/0/" + t).exists();
    }

    private static void addExts(Cmd c, String spec) {
        String t = spec.toLowerCase(Locale.ROOT);
        if (t.equals("audio")) {
            c.exts.addAll(Arrays.asList(AUDIO_EXT));
        } else if (t.equals("video")) {
            c.exts.addAll(Arrays.asList(VIDEO_EXT));
        } else if (t.equals("all")) {
            addAllMedia(c);
        } else {
            for (String p : t.split(",")) {
                String q = p.trim();
                if (q.length() == 0) continue;
                c.exts.add(q.startsWith(".") ? q : "." + q);
            }
        }
    }

    private static void addAllMedia(Cmd c) {
        c.exts.addAll(Arrays.asList(AUDIO_EXT));
        c.exts.addAll(Arrays.asList(VIDEO_EXT));
    }

    /** 老老实实按 /sdcard 打底的老行为（没有 cwd 时用） */
    public static File resolve(String p) {
        return resolve(p, null);
    }

    /**
     * 按当前目录解析：/ 开头原样；~ 展开；其余接在 cwd 后面（像 Termux 那样）。
     * cwd 为空时退回 /sdcard，找不到再试 /storage/emulated/0。
     */
    public static File resolve(String p, String cwd) {
        String s = p == null ? "" : p.trim();
        String base = (cwd == null || cwd.trim().length() == 0) ? home() : cwd.trim();
        if (s.length() == 0) return new File(base);
        if (s.equals("~")) return new File(home());
        if (s.startsWith("~/")) return new File(home() + s.substring(1));
        if (s.startsWith("/")) return new File(s);
        File a = new File(base, s);
        if (a.exists() || base.equals(home())) return a;
        File b = new File(home(), s);
        return b.exists() ? b : a;
    }

    /** 递归扫目录，按后缀清单过滤；返回按路径排序的结果 */
    public static List<String> scan(Cmd c, File dir, List<String> out) {
        if (out == null) out = new ArrayList<String>();
        if (dir == null || !dir.exists()) return out;
        walk(dir, c.depth, c.exts, out);
        java.util.Collections.sort(out, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                return a.compareToIgnoreCase(b);
            }
        });
        return out;
    }

    private static void walk(File d, int depthLeft, List<String> exts, List<String> out) {
        if (d == null || out.size() >= MAX_FILES) return;
        File[] fs = d.listFiles();
        if (fs == null) return;
        Arrays.sort(fs, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : fs) {
            if (out.size() >= MAX_FILES) return;
            if (f.isDirectory()) {
                if (depthLeft > 0) walk(f, depthLeft - 1, exts, out);
                continue;
            }
            String n = f.getName().toLowerCase(Locale.ROOT);
            for (String e : exts) {
                if (n.endsWith(e)) {
                    if (f.length() > 0) out.add(f.getAbsolutePath());
                    break;
                }
            }
        }
    }

    /** 帮助正文（弹窗里当提示用） */
    public static String help() {
        return "路径不写 / 开头就按当前目录算（cd 切）\n\n"
                + "pwd                      看现在在哪\n"
                + "cd Music                 进 Music（cd .. 退一层，cd - 回上一个，cd 空回 /sdcard）\n"
                + "ls                       列当前目录（目录名带 /）\n"
                + "ls DCIM                  列别的目录\n\n"
                + "add audio Music          把 Music 里所有音频递归加进当前场景\n"
                + "add video DCIM/Camera    所有视频\n"
                + "add all Movies           音频 + 视频\n"
                + "add mp3,flac Music       只挑这几种后缀，随便写\n"
                + "add Music                不写类型 = 全部音视频\n"
                + "scan audio Music         只扫不加，先看能扫到多少\n"
                + "add audio Music -d 3     递归层数（默认 8 层）\n"
                + "add audio Music --flat   只看这一层，不进子目录\n"
                + "find -name \"*.mp3\"       也行：Termux 那条 find 的写法，-exec add {} \\; 可以照抄\n"
                + "find -name \"*.mp3\" -o -name \"*.flac\" -maxdepth 3\n\n"
                + "gnu find -name \"*.mp3\" -print   跑随包的真 GNU find（参数原样透传，\n"
                + "gnu find . -newermt \"2025-12-01\"  -newermt / -size / -regex 这些都认）\n"
                + "  写 :gnu … 也一样，前面的冒号会被忽略\n"
                + "help                     看这段\n\n"
                + "一次最多收 " + MAX_FILES + " 个文件；同名的重复项会按你选的处理。";
    }
}
