package com.xxjsynjd.remotecam;

/**
 * 输出端 PCM 转换：把内部 48 kHz / 立体声 / 16bit 交错的数据，
 * 按设置转成目标采样率与声道（单线性插值降采样 + 立体声下混）。
 * 目标就是 48 kHz 立体声时完全透传，不改一个字节。
 */
public final class PcmOut {

    private final int dstRate;
    private final int dstCh;
    private final boolean pass;
    private short[] last;      /* 上一块最后一帧，跨块插值用 */
    private double pos;        /* 下一个输出样本的相位（帧为单位） */

    public PcmOut(int rate, int ch) {
        dstRate = rate <= 0 ? Pcm.RATE : rate;
        dstCh = (ch == 1 || ch == 2) ? ch : Pcm.CH;
        pass = (dstRate == Pcm.RATE && dstCh == Pcm.CH);
    }

    public boolean passthrough() {
        return pass;
    }

    /** in 是交错 short，len 为 short 个数；返回转换后的交错 short（可能为 null） */
    public short[] convert(short[] in, int len) {
        if (in == null || len <= 0) return null;
        int n = len / Pcm.CH;
        if (n <= 0) return null;

        short[] src = new short[n * dstCh];
        if (dstCh == 2) {
            System.arraycopy(in, 0, src, 0, n * 2);
        } else {
            for (int i = 0; i < n; i++) {
                int l = in[i * 2], r = in[i * 2 + 1];
                src[i] = (short) ((l + r) >> 1);
            }
        }
        if (pass) return src;

        if (last == null || last.length != dstCh) {
            last = new short[dstCh];
            System.arraycopy(src, 0, last, 0, dstCh);
        }
        int m = n + 1;
        short[] seq = new short[m * dstCh];
        System.arraycopy(last, 0, seq, 0, dstCh);
        System.arraycopy(src, 0, seq, dstCh, n * dstCh);

        double step = (double) Pcm.RATE / dstRate;
        int cap = (int) (m / step + 4) * dstCh;
        short[] out = new short[cap];
        int o = 0;
        double p = pos;
        while (p < n && o + dstCh <= cap) {
            int i0 = (int) p;
            double f = p - i0;
            int i1 = (i0 + 1 < m) ? i0 + 1 : i0;
            for (int c = 0; c < dstCh; c++) {
                double a = seq[i0 * dstCh + c], b = seq[i1 * dstCh + c];
                int v = (int) (a + (b - a) * f + 0.5);
                out[o + c] = (short) (v > 32767 ? 32767 : (v < -32768 ? -32768 : v));
            }
            o += dstCh;
            p += step;
        }
        pos = p - n;
        if (pos < 0) pos = 0;
        System.arraycopy(src, (n - 1) * dstCh, last, 0, dstCh);
        if (o <= 0) return null;
        short[] res = new short[o];
        System.arraycopy(out, 0, res, 0, o);
        return res;
    }
}
