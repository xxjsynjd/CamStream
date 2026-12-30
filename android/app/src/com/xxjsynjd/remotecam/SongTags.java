package com.xxjsynjd.remotecam;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.File;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 歌曲标签与封面的小缓存。
 *
 * 标签要读文件头、封面要解码位图，两样都不能挂在 UI 线程上：列表滚动时排序都靠它，
 * 一旦同步读盘，滑一下就掉帧。这里统一走两条后台线程，读好丢进 LRU，读不到就记成空标签，
 * 免得同一个文件反复读。
 */
public final class SongTags {

    private static final LruCache<String, SongTag> TAGS = new LruCache<String, SongTag>(64) {
        @Override protected int sizeOf(String k, SongTag v) { return 1; }
    };

    /* sizeOf 按 4KB 一格算，4096 格 ≈ 16MB：整张封面放得下十来张，翻页不来回解码 */
    private static final LruCache<String, Bitmap> COVERS = new LruCache<String, Bitmap>(4096) {
        @Override protected int sizeOf(String k, Bitmap b) {
            return b == null ? 1 : Math.max(1, b.getByteCount() / 4096);
        }
    };

    /* 缩略图按 1KB 一格算，512 格 ≈ 512KB */
    private static final LruCache<String, Bitmap> THUMBS = new LruCache<String, Bitmap>(512) {
        @Override protected int sizeOf(String k, Bitmap b) {
            return b == null ? 1 : Math.max(1, b.getByteCount() / 1024);
        }
    };

    private static final HashSet<String> BUSY = new HashSet<String>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);

    private SongTags() { }

    /** 已经有结果的标签；没读过返回 null（调用方去 request） */
    public static SongTag get(String path) {
        if (path == null) return null;
        return TAGS.get(path);
    }

    /** 排队读标签；读完在后台线程回调，调用方自己切回 UI */
    public static void request(final String path, final Runnable done) {
        if (path == null) return;
        synchronized (BUSY) {
            if (BUSY.contains(path)) return;
            BUSY.add(path);
        }
        POOL.execute(new Runnable() {
            @Override public void run() {
                SongTag t;
                try {
                    t = SongTag.read(new File(path));
                } catch (Throwable th) {
                    t = new SongTag();
                }
                TAGS.put(path, t);
                synchronized (BUSY) { BUSY.remove(path); }
                if (done != null) done.run();
            }
        });
    }

    /** 原图（给网页 / OBS 用）；没缓存就从标签里解一张 */
    public static Bitmap cover(String path) {
        if (path == null) return null;
        Bitmap b = COVERS.get(path);
        if (b != null) return b;
        SongTag t = TAGS.get(path);
        if (t == null || !t.hasCover()) return null;
        try {
            b = BitmapFactory.decodeByteArray(t.cover, 0, t.cover.length);
        } catch (Throwable th) {
            b = null;
        }
        if (b != null) COVERS.put(path, b);
        return b;
    }

    /** 列表里的小图：按 dp 收一遍，别把整张大图塞进每一行 */
    public static Bitmap thumb(String path, int px) {
        if (path == null || px <= 0) return null;
        String key = path + "@" + px;
        Bitmap b = THUMBS.get(key);
        if (b != null) return b;
        Bitmap big = cover(path);
        if (big == null) return null;
        try {
            b = Bitmap.createScaledBitmap(big, px, px, true);
        } catch (Throwable th) {
            b = null;
        }
        if (b != null) THUMBS.put(key, b);
        return b;
    }

    public static void clear() {
        TAGS.evictAll();
        COVERS.evictAll();
        THUMBS.evictAll();
    }
}
