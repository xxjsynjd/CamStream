package com.xxjsynjd.remotecam;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

/**
 * 语音播报：有些说明（比如 termux-change-repo 该选哪个源、为什么选它）光看通知面板容易漏，
 * 直接念出来最省事。TTS 引擎缺失/没装中文语音时静默失败，绝不因为念不出来影响主流程。
 */
public final class Speak {

    private static TextToSpeech tts;
    private static boolean inited;
    private static boolean usable;
    private static String pending;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Speak() {}

    /** 念一段话（后一句顶掉前一句，避免排队念一堆过期内容） */
    public static void say(Context c, String text) {
        if (text == null || text.length() == 0) return;
        final Context app = c.getApplicationContext();
        pending = text;
        MAIN.post(new Runnable() {
            @Override public void run() {
                try {
                    if (tts == null && !inited) {
                        inited = true;
                        tts = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                            @Override public void onInit(int status) {
                                usable = (status == TextToSpeech.SUCCESS) && tts != null;
                                if (usable) {
                                    try {
                                        int r = tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                                        usable = (r != TextToSpeech.LANG_MISSING_DATA
                                                && r != TextToSpeech.LANG_NOT_SUPPORTED);
                                        tts.setSpeechRate(0.95f);
                                    } catch (Throwable t) {
                                        usable = false;
                                        DiagLog.log("TTS 设语言失败：" + t);
                                    }
                                }
                                if (!usable) DiagLog.log("TTS 不可用，跳过语音播报");
                                flush();
                            }
                        });
                    } else {
                        flush();
                    }
                } catch (Throwable t) {
                    DiagLog.log("TTS 启动失败：" + t);
                }
            }
        });
    }

    private static void flush() {
        if (!usable || tts == null || pending == null) return;
        final String s = pending;
        pending = null;
        try {
            tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "camstream-" + System.currentTimeMillis());
        } catch (Throwable t) {
            DiagLog.log("TTS 念不出来：" + t);
        }
    }

    /** 退出时收掉，别让引擎在后台挂着 */
    public static void shutdown() {
        MAIN.post(new Runnable() {
            @Override public void run() {
                try {
                    if (tts != null) { tts.stop(); tts.shutdown(); }
                } catch (Throwable ignored) {}
                tts = null;
                inited = false;
                usable = false;
            }
        });
    }
}
