package com.xxjsynjd.remotecam;

/**
 * 一首曲子的播放参数：时长、码率、编码、采样率、声道。
 * 数据全部来自内置 FFmpeg 的探针输出（-i 只读文件头，不解码），不猜、不编。
 *
 * 解析部分（parse）是纯函数，能在电脑上拿真 ffmpeg 的输出直接跑测试。
 */
public final class Meta {

    public long durMs;
    public int kbps;
    public String codec = "";
    public int sampleRate;
    public int channels;
    public boolean ok;

    /** 02:31 / 1:02:31 */
    public static String fmtTime(long ms) {
        if (ms <= 0) return "--:--";
        long total = ms / 1000L;
        long h = total / 3600L;
        long m = (total % 3600L) / 60L;
        long s = total % 60L;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
        return String.format("%02d:%02d", m, s);
    }

    /** 44.1 kHz / 48 kHz */
    public static String fmtRate(int hz) {
        if (hz <= 0) return "";
        if (hz % 1000 == 0) return (hz / 1000) + " kHz";
        return String.format("%.1f kHz", hz / 1000.0);
    }

    /** stereo / mono / 5.1；认不出的数字声道照实说「3 声道」 */
    public static String fmtCh(int ch) {
        if (ch <= 0) return "";
        if (ch == 1) return "单声道";
        if (ch == 2) return "立体声";
        if (ch == 6) return "5.1";
        if (ch == 8) return "7.1";
        return ch + " 声道";
    }

    /**
     * 从 `ffmpeg -i <file>` 的 stderr 里抠出参数。
     * 认不出的字段留空/0，界面上就不显示那一段。
     */
    public static Meta parse(String out) {
        Meta m = new Meta();
        if (out == null) return m;
        String codecName = "";
        for (String raw : out.split("\n")) {
            String s = raw.trim();
            if (s.startsWith("Duration:")) {
                /* Duration: 00:03:45.12, start: 0.025057, bitrate: 320 kb/s */
                int c = s.indexOf(':');
                if (c >= 0) {
                    String t = s.substring(c + 1).trim();
                    int comma = t.indexOf(',');
                    if (comma >= 0) t = t.substring(0, comma).trim();
                    m.durMs = parseHms(t);
                }
                int b = s.indexOf("bitrate:");
                if (b >= 0) {
                    String rest = s.substring(b + 8).trim();
                    int sp = indexOfNonDigit(rest);
                    try {
                        m.kbps = Integer.parseInt(rest.substring(0, sp).trim());
                    } catch (Throwable ignored) { }
                }
            } else if (s.startsWith("Stream #") && s.indexOf("Audio:") > 0) {
                String a = s.substring(s.indexOf("Audio:") + 6).trim();
                /* mp3, 44100 Hz, stereo, fltp, 320 kb/s */
                String[] parts = a.split(",");
                if (parts.length > 0) {
                    codecName = parts[0].trim();
                    int sp2 = codecName.indexOf(' ');
                    if (sp2 > 0) codecName = codecName.substring(0, sp2);
                }
                for (int i = 1; i < parts.length; i++) {
                    String p = parts[i].trim();
                    if (p.endsWith("Hz")) {
                        String n = p.substring(0, p.length() - 2).trim();
                        try {
                            m.sampleRate = Integer.parseInt(n);
                        } catch (Throwable ignored) { }
                    } else if (p.equals("mono")) {
                        m.channels = 1;
                    } else if (p.equals("stereo")) {
                        m.channels = 2;
                    } else if (p.equals("5.1") || p.equals("5.1(side)")) {
                        m.channels = 6;
                    } else if (p.equals("7.1")) {
                        m.channels = 8;
                    } else if (p.endsWith("channels") || p.endsWith("channel")) {
                        String n = p.split(" ")[0];
                        try {
                            m.channels = Integer.parseInt(n);
                        } catch (Throwable ignored) { }
                    } else if (p.endsWith("kb/s") && m.kbps == 0) {
                        /* 某些容器没有 Duration 里的 bitrate，用流上的 */
                        String n = p.substring(0, p.length() - 4).trim();
                        try {
                            m.kbps = Integer.parseInt(n);
                        } catch (Throwable ignored) { }
                    }
                }
            }
        }
        m.codec = codecName;
        m.ok = m.durMs > 0 || m.sampleRate > 0 || m.kbps > 0;
        return m;
    }

    private static int indexOfNonDigit(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                if (i == 0) return s.length();
                return i;
            }
        }
        return s.length();
    }

    /** 00:03:45.12 / 03:45 → 毫秒；认不出返回 0 */
    public static long parseHms(String t) {
        if (t == null) return 0;
        String[] p = t.trim().split(":");
        try {
            if (p.length == 3) {
                return (long) ((Double.parseDouble(p[0]) * 3600
                        + Double.parseDouble(p[1]) * 60
                        + Double.parseDouble(p[2])) * 1000);
            }
            if (p.length == 2) {
                return (long) ((Double.parseDouble(p[0]) * 60
                        + Double.parseDouble(p[1])) * 1000);
            }
            return (long) (Double.parseDouble(p[0]) * 1000);
        } catch (Throwable e) {
            return 0;
        }
    }

    /** 一行摘要：02:31 · 320 kbps · MP3 · 44.1 kHz · 立体声 */
    public String summary(boolean withCodec) {
        StringBuilder sb = new StringBuilder();
        if (durMs > 0) sb.append(fmtTime(durMs));
        if (kbps > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(kbps).append(" kbps");
        }
        if (withCodec && codec.length() > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(codec.toUpperCase());
        }
        if (sampleRate > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(fmtRate(sampleRate));
        }
        if (channels > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(fmtCh(channels));
        }
        return sb.toString();
    }
}
