package com.xxjsynjd.remotecam;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * 全局提示器：同一时刻只留一条 Toast，并且可以随时把它撤掉。
 *
 * <p>清理安装包、检查更新这类流程原来一条条 {@code Toast.makeText(...).show()}，
 * 连点几下就排成一摞，进度框弹出来还被压在下面。统一走这里之后：
 * <ul>
 *   <li>新提示自动顶掉旧提示，不再排队；</li>
 *   <li>{@link #kill()} / {@link #killNow()} 能立刻撤掉当前这条；</li>
 *   <li>弹等待框、离开页面时顺手 kill，屏上不留残影。</li>
 * </ul>
 *
 * <p>注意：只能撤掉本 APP 自己弹的提示。别的应用弹的 Toast 由 SystemUI 绘制，
 * 普通应用既没有它的窗口也没有移除权限，动不了。
 */
public final class Toaster {

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static Toast cur;

    private Toaster() {}

    /** 短提示（约 2 秒） */
    public static void show(Context ctx, CharSequence text) {
        show(ctx, text, false);
    }

    /**
     * 弹一条提示，先撤掉上一条。
     *
     * @param ctx   任意 Context（内部取 applicationContext，不会泄漏 Activity）
     * @param text  文案
     * @param longDur true 用 LENGTH_LONG（约 3.5 秒）
     */
    public static void show(final Context ctx, final CharSequence text, final boolean longDur) {
        if (ctx == null || text == null) return;
        final Context app = ctx.getApplicationContext();
        H.post(new Runnable() {
            @Override public void run() {
                killNow();
                try {
                    Toast t = Toast.makeText(app, text, longDur ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT);
                    cur = t;
                    t.show();
                } catch (Throwable t) {
                    cur = null;
                    DiagLog.log("提示弹不出来：" + t);
                }
            }
        });
    }

    /** 立刻撤掉当前提示，必须在主线程调用 */
    public static void killNow() {
        if (cur != null) {
            try { cur.cancel(); } catch (Throwable ignored) {}
            cur = null;
        }
    }

    /** 任意线程可用：排到主线程把当前提示撤掉 */
    public static void kill() {
        H.post(new Runnable() {
            @Override public void run() { killNow(); }
        });
    }

    /** 当前是否有一条提示还挂在屏上 */
    public static boolean showing() {
        return cur != null;
    }
}
