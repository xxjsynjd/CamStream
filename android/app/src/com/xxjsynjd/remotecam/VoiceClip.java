package com.xxjsynjd.remotecam;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.MediaPlayer;

/**
 * 内置语音片段：assets/voice/<name>.mp3。
 *
 * 有些说明（TERMUX 权限这类要念命令的）机器音念出来生硬，尤其是命令里的字母和符号，
 * 所以预录成人声放进来，播到就用它顶掉 TTS；没有对应片段时调用方退回 Speak.say。
 */
public final class VoiceClip {

    private static MediaPlayer mp;
    private static String playing;

    private VoiceClip() {}

    /** 播放内置语音；返回 true 表示已经接管播放，调用方不必再走 TTS */
    public static boolean play(Context ctx, String name) {
        if (name == null || name.length() == 0) return false;
        try {
            stop();
            AssetFileDescriptor afd = ctx.getAssets().openFd("voice/" + name + ".mp3");
            MediaPlayer p = new MediaPlayer();
            try {
                p.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            } finally {
                try { afd.close(); } catch (Throwable ignored) {}
            }
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer m) {
                    try { m.release(); } catch (Throwable ignored) {}
                    if (mp == m) { mp = null; playing = null; }
                }
            });
            p.prepare();
            p.start();
            mp = p;
            playing = name;
            DiagLog.log("语音片段开播：" + name);
            return true;
        } catch (Throwable t) {
            DiagLog.log("语音片段不可用（" + name + "）：" + t);
            return false;
        }
    }

    /** 有片段就播（按系统语言挑中文/英文版），都没有返回 false，让调用方退回 TTS */
    public static boolean playOrFallback(Context ctx, String name, String ttsText) {
        if (play(ctx, pick(ctx, name))) return true;
        Speak.say(ctx, ttsText);
        return false;
    }

    /** 中文系统优先 <name>_zh，英文及其他语言用 <name>；对应文件不存在就回落到默认那份 */
    static String pick(Context ctx, String name) {
        try {
            String lang = java.util.Locale.getDefault().getLanguage();
            if (lang != null && lang.toLowerCase(java.util.Locale.ROOT).startsWith("zh")
                    && exists(ctx, name + "_zh")) {
                return name + "_zh";
            }
        } catch (Throwable ignored) {}
        return name;
    }

    static boolean exists(Context ctx, String name) {
        AssetFileDescriptor afd = null;
        try {
            afd = ctx.getAssets().openFd("voice/" + name + ".mp3");
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (afd != null) afd.close(); } catch (Throwable ignored) {}
        }
    }

    public static boolean isPlaying() {
        try {
            return mp != null && mp.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    public static String current() {
        return playing;
    }

    public static void stop() {
        MediaPlayer p = mp;
        mp = null;
        playing = null;
        if (p == null) return;
        try { if (p.isPlaying()) p.stop(); } catch (Throwable ignored) {}
        try { p.release(); } catch (Throwable ignored) {}
    }
}
