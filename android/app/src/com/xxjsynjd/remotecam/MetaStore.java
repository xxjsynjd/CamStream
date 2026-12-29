package com.xxjsynjd.remotecam;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 元数据的缓存与探测：内存 + 落盘，后台单线程逐个跑内置 FFmpeg 的 -i（只读头，不解码）。
 * 界面永远不阻塞在探测上 —— 拿不到就先显示文件名，探完了再刷。
 */
public final class MetaStore {

    private static final Map<String, Meta> CACHE = new HashMap<String, Meta>();
    private static final List<String> PENDING = new ArrayList<String>();
    private static ExecutorService POOL;
    private static boolean loaded;

    private MetaStore() { }

    private static synchronized ExecutorService pool() {
        if (POOL == null) POOL = Executors.newSingleThreadExecutor();
        return POOL;
    }

    /** 缓存键：路径 + 大小 + 修改时间（换了文件自动失效） */
    private static String keyOf(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
    }

    /** 已缓存的直接给；没有就返回 null（不阻塞界面） */
    public static synchronized Meta cached(File f) {
        return f == null ? null : CACHE.get(keyOf(f));
    }

    /** 后台把这一批里还没探过的探一遍；每探几首回调一次（调用方自己节流刷新） */
    public static void prefetch(final Context ctx, final List<File> files, final Runnable onEach) {
        if (ctx == null || files == null || files.isEmpty()) return;
        loadDisk(ctx);
        final List<File> todo = new ArrayList<File>();
        synchronized (MetaStore.class) {
            for (File f : files) {
                if (f == null || !f.isFile()) continue;
                String k = keyOf(f);
                if (CACHE.containsKey(k) || PENDING.contains(k)) continue;
                PENDING.add(k);
                todo.add(f);
            }
        }
        if (todo.isEmpty()) return;
        pool().execute(new Runnable() {
            @Override public void run() {
                int done = 0;
                for (File f : todo) {
                    Meta m = probe(ctx, f);
                    synchronized (MetaStore.class) {
                        CACHE.put(keyOf(f), m);
                        PENDING.remove(keyOf(f));
                    }
                    done++;
                    if (onEach != null && done % 4 == 0) onEach.run();
                }
                saveDisk(ctx);
                if (onEach != null) onEach.run();
            }
        });
    }

    /** 阻塞探测一首 */
    public static Meta probe(Context ctx, File f) {
        Meta none = new Meta();
        String bin = Ffmpeg.path(ctx);
        if (bin == null || f == null) return none;
        Process pr = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(bin, "-hide_banner", "-nostdin",
                    "-i", f.getAbsolutePath());
            pb.redirectErrorStream(true);
            pr = pb.start();
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String line;
            long deadline = System.currentTimeMillis() + 8000L;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 20000) break;
                if (System.currentTimeMillis() > deadline) break;
            }
            pr.waitFor();
            return Meta.parse(sb.toString());
        } catch (Throwable t) {
            DiagLog.log("FFprobe 失败：" + f.getName() + " " + t);
            return none;
        } finally {
            if (pr != null) try { pr.destroy(); } catch (Throwable ignored) { }
        }
    }

    private static File cacheFile(Context ctx) {
        return new File(ctx.getFilesDir(), "plmeta.txt");
    }

    private static void loadDisk(Context ctx) {
        synchronized (MetaStore.class) {
            if (loaded) return;
            loaded = true;
            File f = cacheFile(ctx);
            if (!f.isFile()) return;
            BufferedReader r = null;
            try {
                r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) {
                    String[] p = line.split("\t");
                    if (p.length < 8) continue;
                    Meta m = new Meta();
                    m.durMs = Long.parseLong(p[3]);
                    m.kbps = Integer.parseInt(p[4]);
                    m.codec = p[5];
                    m.sampleRate = Integer.parseInt(p[6]);
                    m.channels = Integer.parseInt(p[7]);
                    m.ok = true;
                    CACHE.put(p[0] + "|" + p[1] + "|" + p[2], m);
                }
            } catch (Throwable t) {
                DiagLog.log("元数据缓存读失败：" + t);
            } finally {
                if (r != null) try { r.close(); } catch (Throwable ignored) { }
            }
        }
    }

    private static void saveDisk(Context ctx) {
        synchronized (MetaStore.class) {
            File f = cacheFile(ctx);
            OutputStreamWriter w = null;
            try {
                w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
                for (Map.Entry<String, Meta> e : CACHE.entrySet()) {
                    String[] k = e.getKey().split("\\|");
                    if (k.length < 3) continue;
                    Meta m = e.getValue();
                    if (m == null || !m.ok) continue;
                    w.write(k[0] + "\t" + k[1] + "\t" + k[2] + "\t" + m.durMs + "\t"
                            + m.kbps + "\t" + m.codec + "\t" + m.sampleRate + "\t"
                            + m.channels + "\n");
                }
            } catch (Throwable t) {
                DiagLog.log("元数据缓存写失败：" + t);
            } finally {
                if (w != null) try { w.close(); } catch (Throwable ignored) { }
            }
        }
    }
}
