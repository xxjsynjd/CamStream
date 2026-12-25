package com.xxjsynjd.remotecam;

import android.app.Activity;
import android.content.pm.PackageManager;

/**
 * 权限申请前的用途说明。
 *
 * 各渠道（vivo / 华为 / 应用宝）的隐私合规要求都是同一条：**在弹出系统权限申请框之前，
 * 必须先用应用自己的界面向用户说明「为什么要这个权限、用在什么地方、数据去了哪里」**，
 * 不能直接调 requestPermissions 让系统弹窗当第一句话。
 *
 * 这里统一走「应用自绘说明弹窗 →（用户点同意）→ 系统权限弹窗」的两段式，
 * 也就是审核示例里说的「双弹窗」。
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
     * 申请权限（带用途说明）。
     *
     * @param a     宿主 Activity
     * @param perm  权限名
     * @param title 说明标题
     * @param body  用途说明正文
     * @param code  请求码，结果仍回到宿主原来的 onRequestPermissionsResult
     */
    public static void ask(final Activity a, final String perm,
                           String title, String body, final int code) {
        if (a == null) return;
        if (granted(a, perm)) {
            /* 已经有了就直接走原路径，不再打扰 */
            try {
                a.requestPermissions(new String[]{perm}, code);
            } catch (Throwable t) {
                DiagLog.log("权限：请求 " + perm + " 失败 " + t);
            }
            return;
        }
        try {
            new android.app.AlertDialog.Builder(a)
                    .setTitle(title)
                    .setMessage(body)
                    .setCancelable(false)
                    .setPositiveButton(L.t("permAgree"), new android.content.DialogInterface.OnClickListener() {
                        @Override public void onClick(android.content.DialogInterface d, int w) {
                            DiagLog.log("权限：用户同意用途说明，申请 " + perm);
                            try {
                                a.requestPermissions(new String[]{perm}, code);
                            } catch (Throwable t) {
                                DiagLog.log("权限：请求 " + perm + " 失败 " + t);
                            }
                        }
                    })
                    .setNegativeButton(L.t("cancel"), new android.content.DialogInterface.OnClickListener() {
                        @Override public void onClick(android.content.DialogInterface d, int w) {
                            DiagLog.log("权限：用户在说明弹窗里取消 " + perm);
                        }
                    })
                    .show();
        } catch (Throwable t) {
            /* 弹窗起不来也不能卡住功能：退回直接申请 */
            DiagLog.log("权限：说明弹窗失败，直接申请 " + perm + " " + t);
            try {
                a.requestPermissions(new String[]{perm}, code);
            } catch (Throwable ignored) { }
        }
    }
}
