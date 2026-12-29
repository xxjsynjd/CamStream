import com.xxjsynjd.remotecam.Meta;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * 主机自测：Meta.parse 对着真 ffmpeg 的输出来验（不是编出来的字符串）。
 * 需要本机有 ffmpeg，样例在运行时现生成。
 */
public class MetaTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, Object got, Object want) {
        if (want == null ? got == null : want.equals(got)) pass++;
        else {
            fail++;
            System.out.println("FAIL " + name + "：得到 " + got + "，期望 " + want);
        }
    }

    private static void near(String name, long got, long want, long tol) {
        if (Math.abs(got - want) <= tol) pass++;
        else {
            fail++;
            System.out.println("FAIL " + name + "：得到 " + got + "，期望 " + want + "±" + tol);
        }
    }

    /** 真跑一次 ffmpeg -i，把 stdout+stderr 收回来 */
    private static String ffprobeText(String file) throws Exception {
        ProcessBuilder pb = new ProcessBuilder("ffmpeg", "-hide_banner", "-nostdin", "-i", file);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
        String l;
        while ((l = r.readLine()) != null) sb.append(l).append('\n');
        p.waitFor();
        return sb.toString();
    }

    private static void make(String out, String... args) throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<String>();
        cmd.add("ffmpeg");
        cmd.add("-v");
        cmd.add("error");
        cmd.add("-y");
        for (String a : args) cmd.add(a);
        cmd.add(out);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
        while (r.readLine() != null) { }
        p.waitFor();
    }

    public static void main(String[] a) throws Exception {
        String dir = System.getProperty("java.io.tmpdir") + "/camstream-meta-" + System.nanoTime();
        new java.io.File(dir).mkdirs();

        /* 320k / 44.1k / 立体声 mp3 */
        String mp3 = dir + "/s320.mp3";
        make(mp3, "-f", "lavfi", "-i", "sine=frequency=440:duration=3",
                "-c:a", "libmp3lame", "-b:a", "320k", "-ar", "44100", "-ac", "2");
        String t1 = ffprobeText(mp3);
        Meta m1 = Meta.parse(t1);
        check("mp3 认得出来", Boolean.valueOf(m1.ok), Boolean.valueOf(true));
        near("mp3 时长≈3000ms", m1.durMs, 3000, 120);
        check("mp3 编码", m1.codec, "mp3");
        check("mp3 采样率", Integer.valueOf(m1.sampleRate), Integer.valueOf(44100));
        check("mp3 声道", Integer.valueOf(m1.channels), Integer.valueOf(2));
        check("mp3 码率在 300~340", Boolean.valueOf(m1.kbps >= 300 && m1.kbps <= 340),
                Boolean.valueOf(true));
        check("mp3 摘要里有 kbps", Boolean.valueOf(m1.summary(true).indexOf("kbps") >= 0),
                Boolean.valueOf(true));
        check("mp3 摘要里有 MP3", Boolean.valueOf(m1.summary(true).indexOf("MP3") >= 0),
                Boolean.valueOf(true));

        /* 8k / 单声道 wav：pcm_s16le 带一堆方括号，不能把编码名认错 */
        String wav = dir + "/s8k.wav";
        make(wav, "-f", "lavfi", "-i", "sine=frequency=440:duration=2", "-ar", "8000", "-ac", "1");
        Meta m2 = Meta.parse(ffprobeText(wav));
        check("wav 编码只取到名字", m2.codec, "pcm_s16le");
        check("wav 采样率", Integer.valueOf(m2.sampleRate), Integer.valueOf(8000));
        check("wav 单声道", Integer.valueOf(m2.channels), Integer.valueOf(1));
        near("wav 时长≈2000ms", m2.durMs, 2000, 120);

        /* 容器没写 bitrate（只有流上有）：要能回退过去 */
        Meta m3 = Meta.parse("  Duration: 00:01:30.00, start: 0.0\n"
                + "  Stream #0:0: Audio: aac (LC), 48000 Hz, 5.1, fltp, 256 kb/s\n");
        check("回退到流码率", Integer.valueOf(m3.kbps), Integer.valueOf(256));
        check("5.1 认成 6 声道", Integer.valueOf(m3.channels), Integer.valueOf(6));
        near("1分30秒", m3.durMs, 90000, 10);

        /* 完全没有音频流 / 不是媒体文件 */
        Meta m4 = Meta.parse("not-a-media-file\n");
        check("乱文本 ok=false", Boolean.valueOf(m4.ok), Boolean.valueOf(false));
        check("乱文本 摘要为空", m4.summary(true), "");
        check("null 不炸", Boolean.valueOf(Meta.parse(null).ok), Boolean.valueOf(false));

        /* 时长格式化的边界 */
        check("fmtTime 0", Meta.fmtTime(0), "--:--");
        check("fmtTime 59.9s", Meta.fmtTime(59900), "00:59");
        check("fmtTime 61s", Meta.fmtTime(61000), "01:01");
        check("fmtTime 1h2m3s", Meta.fmtTime(3723000), "1:02:03");
        check("fmtRate 44100", Meta.fmtRate(44100), "44.1 kHz");
        check("fmtRate 48000", Meta.fmtRate(48000), "48 kHz");
        check("fmtRate 0", Meta.fmtRate(0), "");
        check("fmtCh 1", Meta.fmtCh(1), "单声道");
        check("fmtCh 2", Meta.fmtCh(2), "立体声");
        check("fmtCh 6", Meta.fmtCh(6), "5.1");
        check("fmtCh 3", Meta.fmtCh(3), "3 声道");

        /* 时长解析：带小数秒、两位、三位 */
        near("parseHms 00:03:45.12", Meta.parseHms("00:03:45.12"), 225120, 5);
        near("parseHms 03:45", Meta.parseHms("03:45"), 225000, 5);
        near("parseHms 45", Meta.parseHms("45"), 45000, 5);
        check("parseHms 垃圾", Long.valueOf(Meta.parseHms("xx")), Long.valueOf(0));
        check("parseHms null", Long.valueOf(Meta.parseHms(null)), Long.valueOf(0));

        /* 只显示元数据模式：摘要不能空 */
        check("摘要非空", Boolean.valueOf(m1.summary(false).length() > 0), Boolean.valueOf(true));

        System.out.println();
        System.out.println("通过 " + pass + " 项，失败 " + fail + " 项");
        if (fail > 0) System.exit(1);
    }
}
