package com.xxjsynjd.remotecam;

import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;

/**
 * 歌曲标签：歌名 / 歌手 / 专辑 / 封面图。
 *
 * 只读文件头里的标签块，不解码音频：MP3 走 ID3v2（2.2/2.3/2.4），FLAC 走 VORBIS_COMMENT
 * 与 PICTURE 块。别的容器（m4a/ogg/wav）读不到就返回空标签，界面上照旧只显示文件名 ——
 * 宁可不显示，也不编一个假名字。
 *
 * parse 是纯函数，输入输出都是字节，能在电脑上直接跑测试。
 */
public final class SongTag {

    public String title = "";
    public String artist = "";
    public String album = "";
    /** 封面原图字节（JPEG/PNG），没有就是 null */
    public byte[] cover;
    public String coverMime = "";

    public boolean hasSong() {
        return (title != null && title.length() > 0)
                || (artist != null && artist.length() > 0)
                || (album != null && album.length() > 0);
    }

    public boolean hasCover() {
        return cover != null && cover.length > 0;
    }

    /** 「歌手 - 专辑」，缺一个就只显示另一个，都没有返回空串 */
    public String line() {
        String a = artist == null ? "" : artist.trim();
        String b = album == null ? "" : album.trim();
        if (a.length() > 0 && b.length() > 0) return a + " - " + b;
        return a.length() > 0 ? a : b;
    }

    /* ---------------- 入口 ---------------- */

    /** 读一个文件的标签；读不到返回空标签，不抛异常 */
    public static SongTag read(File f) {
        SongTag t = new SongTag();
        if (f == null || !f.exists() || !f.canRead()) return t;
        try {
            byte[] head = new byte[12];
            FileInputStream in = new FileInputStream(f);
            int n;
            try { n = in.read(head); } finally { in.close(); }
            if (n < 4) return t;
            if (head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
                return readId3(f);
            }
            if (head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') {
                return readFlac(f);
            }
        } catch (Throwable ignored) {
        }
        return t;
    }

    /* ---------------- MP3 / ID3v2 ---------------- */

    private static SongTag readId3(File f) throws Exception {
        SongTag t = new SongTag();
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            long len = r.length();
            byte[] h = new byte[10];
            r.readFully(h);
            int ver = h[3] & 0xff;                    /* 2 / 3 / 4 */
            int flags = h[5] & 0xff;
            int tagSize = syncsafe(h, 6);
            if (tagSize <= 0 || tagSize > 32 * 1024 * 1024) return t;
            int bodyLen = (int) Math.min(tagSize, Math.max(0, len - 10));
            byte[] body = new byte[bodyLen];
            r.readFully(body);

            int p = 0;
            /* 2.3/2.4 有扩展头：跳过 */
            if ((flags & 0x40) != 0 && bodyLen >= 4) {
                int ext = ver >= 4 ? syncsafe(body, 0) : be32(body, 0);
                p += 4 + Math.max(0, ext);
            }
            int frameHead = (ver == 2) ? 6 : 10;
            while (p + frameHead <= bodyLen) {
                String id = new String(body, p, ver == 2 ? 3 : 4, "ISO-8859-1");
                if (id.charAt(0) == 0) break;          /* 补位，标签结束 */
                int size;
                if (ver == 2) {
                    size = ((body[p + 3] & 0xff) << 16) | ((body[p + 4] & 0xff) << 8) | (body[p + 5] & 0xff);
                } else if (ver >= 4) {
                    size = syncsafe(body, p + 4);
                } else {
                    size = be32(body, p + 4);
                }
                int dataAt = p + frameHead;
                if (size <= 0 || dataAt + size > bodyLen) break;
                handleFrame(t, id, body, dataAt, size, ver);
                p = dataAt + size;
            }
        } finally {
            r.close();
        }
        return t;
    }

    private static void handleFrame(SongTag t, String id, byte[] b, int at, int size, int ver) {
        if ("TIT2".equals(id) || "TT2".equals(id)) t.title = text(b, at, size);
        else if ("TPE1".equals(id) || "TP1".equals(id)) t.artist = text(b, at, size);
        else if ("TALB".equals(id) || "TAL".equals(id)) t.album = text(b, at, size);
        else if ("APIC".equals(id) || "PIC".equals(id)) readApic(t, b, at, size, ver);
    }

    /** 文本帧：首字节是编码，后面是正文；尾部补的 0 去掉 */
    private static String text(byte[] b, int at, int size) {
        if (size <= 1) return "";
        int enc = b[at] & 0xff;
        String s = decode(b, at + 1, size - 1, enc);
        int z = s.indexOf('\0');
        if (z >= 0) s = s.substring(0, z);
        return s.trim();
    }

    /** APIC（2.3/2.4）或 PIC（2.2）：enc mime\0 type desc\0 图片数据 */
    private static void readApic(SongTag t, byte[] b, int at, int size, int ver) {
        try {
            int p = at;
            int end = at + size;
            if (p >= end) return;
            int enc = b[p] & 0xff;
            p++;
            String mime;
            if (ver == 2) {                            /* PIC：3 字符格式，如 JPG */
                if (p + 3 > end) return;
                String fmt = new String(b, p, 3, "ISO-8859-1").toUpperCase();
                mime = "PNG".equals(fmt) ? "image/png" : "image/jpeg";
                p += 3;
            } else {
                int z = indexOf(b, p, end, (byte) 0);
                if (z < 0) return;
                mime = new String(b, p, z - p, "ISO-8859-1");
                p = z + 1;
            }
            p++;                                        /* picture type */
            p = skipText(b, p, end, enc);                /* description */
            if (p >= end) return;
            int dataLen = end - p;
            if (dataLen <= 0) return;
            byte[] data = new byte[dataLen];
            System.arraycopy(b, p, data, 0, dataLen);
            /* 只留第一张，且别把几十兆的图塞进内存 */
            if (t.cover == null && dataLen <= 8 * 1024 * 1024) {
                t.cover = data;
                t.coverMime = mime == null ? "" : mime;
            }
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- FLAC ---------------- */

    private static SongTag readFlac(File f) throws Exception {
        SongTag t = new SongTag();
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            r.seek(4);
            long len = r.length();
            while (r.getFilePointer() + 4 <= len) {
                int h0 = r.readUnsignedByte();
                boolean last = (h0 & 0x80) != 0;
                int type = h0 & 0x7f;
                int blen = (r.readUnsignedByte() << 16) | (r.readUnsignedByte() << 8) | r.readUnsignedByte();
                if (blen < 0 || r.getFilePointer() + blen > len) break;
                byte[] body = new byte[blen];
                r.readFully(body);
                if (type == 4) readVorbis(t, body);
                else if (type == 6) readFlacPicture(t, body);
                if (last) break;
            }
        } finally {
            r.close();
        }
        return t;
    }

    /** VORBIS_COMMENT：全是小端 */
    private static void readVorbis(SongTag t, byte[] b) {
        try {
            int p = 0;
            int vlen = le32(b, p); p += 4 + vlen;
            if (p + 4 > b.length) return;
            int count = le32(b, p); p += 4;
            for (int i = 0; i < count && p + 4 <= b.length; i++) {
                int l = le32(b, p); p += 4;
                if (l < 0 || p + l > b.length) break;
                String kv = new String(b, p, l, "UTF-8");
                p += l;
                int eq = kv.indexOf('=');
                if (eq <= 0) continue;
                String k = kv.substring(0, eq).toUpperCase();
                String v = kv.substring(eq + 1).trim();
                if (v.length() == 0) continue;
                if ("TITLE".equals(k) && t.title.length() == 0) t.title = v;
                else if ("ARTIST".equals(k) && t.artist.length() == 0) t.artist = v;
                else if ("ALBUM".equals(k) && t.album.length() == 0) t.album = v;
            }
        } catch (Throwable ignored) {
        }
    }

    /** PICTURE 块：类型 4 + 长度 4 + mime + 描述 + 尺寸 + 数据，全大端 */
    private static void readFlacPicture(SongTag t, byte[] b) {
        try {
            int p = 4;                                  /* picture type */
            int mlen = be32(b, p); p += 4;
            if (mlen < 0 || p + mlen > b.length) return;
            String mime = new String(b, p, mlen, "ISO-8859-1");
            p += mlen;
            int dlen = be32(b, p); p += 4;
            if (dlen < 0 || p + dlen > b.length) return;
            p += dlen;
            p += 16;                                    /* w/h/depth/colors */
            if (p + 4 > b.length) return;
            int dataLen = be32(b, p); p += 4;
            if (dataLen <= 0 || p + dataLen > b.length) return;
            if (t.cover == null && dataLen <= 8 * 1024 * 1024) {
                byte[] data = new byte[dataLen];
                System.arraycopy(b, p, data, 0, dataLen);
                t.cover = data;
                t.coverMime = mime;
            }
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 小工具 ---------------- */

    private static String decode(byte[] b, int at, int len, int enc) {
        try {
            if (enc == 0) return new String(b, at, len, "ISO-8859-1");
            if (enc == 1) return new String(b, at, len, "UTF-16");
            if (enc == 2) return new String(b, at, len, "UTF-16BE");
            return new String(b, at, len, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 跳过一段以 0 结尾的文本（0 = 单字节结束；1/2 = 双字节结束） */
    private static int skipText(byte[] b, int p, int end, int enc) {
        if (enc == 1 || enc == 2) {
            while (p + 1 < end) {
                if (b[p] == 0 && b[p + 1] == 0) return p + 2;
                p += 2;
            }
            return end;
        }
        while (p < end) {
            if (b[p] == 0) return p + 1;
            p++;
        }
        return end;
    }

    private static int indexOf(byte[] b, int from, int end, byte v) {
        for (int i = from; i < end; i++) if (b[i] == v) return i;
        return -1;
    }

    private static int syncsafe(byte[] b, int at) {
        if (at + 4 > b.length) return 0;
        return ((b[at] & 0x7f) << 21) | ((b[at + 1] & 0x7f) << 14)
                | ((b[at + 2] & 0x7f) << 7) | (b[at + 3] & 0x7f);
    }

    private static int be32(byte[] b, int at) {
        if (at + 4 > b.length) return 0;
        return ((b[at] & 0xff) << 24) | ((b[at + 1] & 0xff) << 16)
                | ((b[at + 2] & 0xff) << 8) | (b[at + 3] & 0xff);
    }

    private static int le32(byte[] b, int at) {
        if (at + 4 > b.length) return 0;
        return ((b[at + 3] & 0xff) << 24) | ((b[at + 2] & 0xff) << 16)
                | ((b[at + 1] & 0xff) << 8) | (b[at] & 0xff);
    }
}
