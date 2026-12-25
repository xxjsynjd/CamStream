package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.widget.Toast;

/**
 * 权限申请前的用途告知。
 *
 * 各渠道（vivo / 华为 / 应用宝）的隐私合规要求是同一条：**在弹出系统权限申请框之前，
 * 必须同步告知用户「这个权限用来做什么、数据去了哪里」**，不能让系统弹窗当第一句话。
 *
 * 这里的做法：先弹一条 Toast 说明用途，紧接着调 requestPermissions 让系统弹框，
 * 两者同时出现，用户看得到用途再决定给不给。
 */
public final class PermAsk {

    private PermAsk() { }

    /** 是否已获得该权限；低于 6.0 的系统没有运行时权限，一律当作已授予 */
    public static boolean granted(Activity a, String perm) {
        try {
            return a.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 说明用途 + 申请权限。
     *
     * @param a     宿主 Activity
     * @param perm  权限名
     * @param tip   用途说明（Toast 文案，一两句话即可，太长会被截断）
     * @param code  请求码，结果仍回到宿主原来的 onRequestPermissionsResult
     */
    public static void ask(Activity a, String perm, String tip, int code) {
        if (a == null) return;
        if (!granted(a, perm)) {
            /* 未授予才提示，已经给过的直接走原路径不打扰 */
            try {
                Toast.makeText(a, tip, Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                DiagLog.log("权限：Toast 失败 " + t);
            }
        }
        try {
            a.requestPermissions(new String[]{perm}, code);
        } catch (Throwable t) {
            DiagLog.log("权限：请求 " + perm + " 失败 " + t);
        }
    }
}
