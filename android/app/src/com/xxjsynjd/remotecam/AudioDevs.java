package com.xxjsynjd.remotecam;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.AudioManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/**
 * 音频设备枚举与识别（对应 OBS「全局音频设备」那几行下拉）。
 *
 * 设备的 id 在重启后可能变，所以存的是 "id|type|名字" 三段：
 * 先按 id 认，认不出再按名字认，都对不上就回落到默认设备。
 */
public final class AudioDevs {

    /** 下拉里的「已禁用」 */
    public static final String OFF = "";
    /** 下拉里的「默认设备」 */
    public static final String DEFAULT = "default";

    private AudioDevs() { }

    /** 可用输入设备（麦克风、耳机麦、USB 声卡……） */
    public static List<AudioDeviceInfo> inputs(Context c) {
        return list(c, AudioManager.GET_DEVICES_INPUTS);
    }

    /** 可用输出设备（扬声器、耳机、蓝牙、USB 声卡……） */
    public static List<AudioDeviceInfo> outputs(Context c) {
        return list(c, AudioManager.GET_DEVICES_OUTPUTS);
    }

    private static List<AudioDeviceInfo> list(Context c, int flag) {
        List<AudioDeviceInfo> out = new ArrayList<AudioDeviceInfo>();
        if (c == null) return out;
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return out;
            for (AudioDeviceInfo d : am.getDevices(flag)) {
                if (d == null) continue;
                if (d.getType() == AudioDeviceInfo.TYPE_UNKNOWN) continue;
                if (d.getType() == 0 /* TYPE_NONE */) continue;
                if (flag == AudioManager.GET_DEVICES_INPUTS && !d.isSource()) continue;
                if (flag == AudioManager.GET_DEVICES_OUTPUTS && !d.isSink()) continue;
                out.add(d);
            }
        } catch (Throwable t) {
            DiagLog.log("音频设备：枚举失败 " + t);
        }
        return out;
    }

    /** 走 3.5mm / AUX 口的有线输出：耳麦、耳机、模拟 Line、AUX line */
    public static boolean isAuxOut(int type) {
        return type == 3   /* WIRED_HEADSET */
                || type == 4  /* WIRED_HEADPHONES */
                || type == 5  /* LINE_ANALOG */
                || type == 19 /* AUX_LINE */;
    }

    /** USB 声卡 / USB-C 耳机这类外接数字音频，同样算「插了线的」 */
    public static boolean isUsbOut(int type) {
        return type == 11  /* USB_DEVICE */
                || type == 12 /* USB_ACCESSORY */
                || type == 13 /* DOCK */
                || type == 22 /* USB_HEADSET */;
    }

    /** 蓝牙输出：A2DP 音乐、SCO 通话、BLE、助听器 */
    public static boolean isBtOut(int type) {
        return type == 7   /* BLUETOOTH_SCO */
                || type == 8  /* BLUETOOTH_A2DP */
                || type == 23 /* HEARING_AID */
                || type == 26 /* BLE_HEADSET */
                || type == 27 /* BLE_SPEAKER */
                || type == 30 /* BLE_BROADCAST */;
    }

    /** 下拉里给设备加的类别标签：内置 / AUX / USB / 蓝牙 / 其他（只是标个类，不做筛选） */
    public static String shortTag(int type) {
        if (type == 1 || type == 2 || type == 25) return "内置";
        if (isAuxOut(type)) return "AUX";
        if (isUsbOut(type)) return "USB";
        if (isBtOut(type)) return "蓝牙";
        return "其他";
    }

    public static String typeName(int type) {        switch (type) {
            case 1: return "Built-in earpiece";
            case 2: return "Built-in speaker";
            case 3: return "Wired headset";
            case 4: return "Wired headphones";
            case 5: return "Line analog";
            case 6: return "Line digital";
            case 7: return "Bluetooth SCO";
            case 8: return "Bluetooth A2DP";
            case 9: return "HDMI";
            case 10: return "HDMI ARC";
            case 11: return "USB device";
            case 12: return "USB accessory";
            case 13: return "Dock";
            case 14: return "FM";
            case 15: return "Built-in mic";
            case 16: return "FM tuner";
            case 17: return "TV tuner";
            case 18: return "Telephony";
            case 19: return "Aux line";
            case 20: return "IP";
            case 21: return "Bus";
            case 22: return "USB headset";
            case 23: return "USB headset";
            case 24: return "Hearing aid";
            case 25: return "Built-in speaker (safe)";
            case 26: return "Remote submix";
            default: return "Type " + type;
        }
    }

    /** 设备存档串：id|type|名字 */
    public static String token(AudioDeviceInfo d) {
        if (d == null) return DEFAULT;
        String name = String.valueOf(d.getProductName());
        name = name.replace('|', '/');
        return d.getId() + "|" + d.getType() + "|" + name;
    }

    /** 下拉里显示的文字 */
    public static String label(AudioDeviceInfo d) {
        if (d == null) return "—";
        String n = String.valueOf(d.getProductName()).trim();
        String t = typeName(d.getType());
        if (n.length() == 0 || n.equalsIgnoreCase("null")) return t;
        return t + " · " + n;
    }

    /** 从存档串里取名字（第 3 段） */
    public static String nameOf(String token) {
        if (token == null) return null;
        String[] p = token.split("\\|", 3);
        return p.length >= 3 ? p[2] : null;
    }

    /** 把存档串解回设备；找不到返回 null，表示用系统默认 */
    public static AudioDeviceInfo resolve(List<AudioDeviceInfo> pool, String token) {
        if (pool == null || token == null || token.length() == 0 || DEFAULT.equals(token))
            return null;
        int wantId = -1;
        try {
            String[] p = token.split("\\|", 3);
            wantId = Integer.parseInt(p[0]);
        } catch (Throwable ignored) { }
        if (wantId > 0) {
            for (AudioDeviceInfo d : pool) if (d.getId() == wantId) return d;
        }
        String wantName = nameOf(token);
        if (wantName != null) {
            for (AudioDeviceInfo d : pool) {
                if (wantName.equals(String.valueOf(d.getProductName()))) return d;
            }
        }
        return null;
    }

    /**
     * 给 AudioRecord / AudioTrack 指定设备；API 23 以下没有这个接口，直接放过。
     * 返回 true 表示真的下发了。
     */
    public static boolean prefer(Object target, AudioDeviceInfo d) {
        if (d == null || target == null) return false;
        if (Build.VERSION.SDK_INT < 23) {
            DiagLog.log("音频设备：系统低于 6.0，无法指定设备（" + label(d) + "）");
            return false;
        }
        try {
            if (target instanceof AudioTrack) {
                return ((AudioTrack) target).setPreferredDevice(d);
            }
            if (target instanceof AudioRecord) {
                return ((AudioRecord) target).setPreferredDevice(d);
            }
        } catch (Throwable t) {
            DiagLog.log("音频设备：指定失败 " + t);
        }
        return false;
    }
}
