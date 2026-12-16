package com.xxjsynjd.remotecam;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

/**
 * M3U / M3U8 播放列表（Audacious 用的就是这个格式）。
 *
 * 读写都很朴素：一行一个文件，`#` 开头的都是注释/扩展标记（#EXTM3U、#EXTINF）。
 * Audacious 的 m3u8 是 UTF-8，路径通常是绝对路径；也兼容 file:// 前缀和相对路径。
 */
public final class M3u {

    private M3u() { }

    /** 解析播放列表：返回真实存在且非空的文件；相对路径按 baseDir 解析 */
    public static List<File> parse(Reader r, File baseDir) throws IOException {
        List<File> out = new ArrayList<File>();
        BufferedReader br = new BufferedReader(r);
        String line;
        while ((line = br.readLine()) != null) {
            String s = line.trim();
            if (s.length() == 0) continue;
            if (s.charAt(0) == '#') continue;          /* #EXTM3U / #EXTINF / #PLAYLIST */
            File f = resolve(s, baseDir);
            if (f == null || !f.isFile() || f.length() == 0) {
                /* 从电脑（Audacious）导出的 m3u8 里是那台机器的绝对路径，
                   到手机上必然不存在。退一步：按同名文件在当前曲库目录里找，
                   这样跨设备搬播放列表也能用。 */
                String base = decoded(s);
                int sl = base.lastIndexOf('/');
                if (sl >= 0) base = base.substring(sl + 1);
                if (baseDir != null && base.length() > 0) {
                    File alt = new File(baseDir, base);
                    if (alt.isFile() && alt.length() > 0) f = alt;
                }
            }
            if (f != null && f.isFile() && f.length() > 0) out.add(f);
        }
        return out;
    }

    /** 去掉 file:// 前缀并做 URL 解码 */
    private static String decoded(String s) {
        if (s.startsWith("file://")) s = s.substring(7);
        try {
            return java.net.URLDecoder.decode(s, "UTF-8");
        } catch (Throwable ignored) {
            return s;
        }
    }

    private static File resolve(String s, File baseDir) {
        s = decoded(s);
        File f = new File(s);
        if (!f.isAbsolute() && baseDir != null) f = new File(baseDir, s);
        return f;
    }

    /** 生成 m3u8 文本；时长未知写 -1，Audacious / VLC 都能接受 */
    public static String build(List<File> tracks) {
        StringBuilder sb = new StringBuilder(tracks.size() * 96 + 16);
        sb.append("#EXTM3U\n");
        for (File f : tracks) {
            sb.append("#EXTINF:-1,").append(f.getName()).append('\n');
            sb.append(f.getAbsolutePath()).append('\n');
        }
        return sb.toString();
    }

    public static void write(Writer w, List<File> tracks) throws IOException {
        w.write(build(tracks));
    }
}
