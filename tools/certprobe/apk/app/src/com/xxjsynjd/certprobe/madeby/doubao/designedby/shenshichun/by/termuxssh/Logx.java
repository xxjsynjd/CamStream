package com.xxjsynjd.certprobe.madeby.doubao.designedby.shenshichun.by.termuxssh;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;

import java.util.ArrayList;
import java.util.List;

/** 日志：界面用、跨 Service 用，统一走这里，避免每处各写一套 */
final class Logx {

    interface Sink {
        void onLine(String line);
    }

    private static Context app;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final List<Sink> sinks = new ArrayList<Sink>();
    private static final List<String> history = new ArrayList<String>();
    private static final int MAX = 400;

    private Logx() {}

    static void init(Context c) {
        app = c.getApplicationContext();
    }

    static Context app() {
        return app;
    }

    static void addSink(Sink s) {
        synchronized (history) {
            if (!sinks.contains(s)) sinks.add(s);
            for (String line : history) s.onLine(line);
        }
    }

    static void removeSink(Sink s) {
        synchronized (history) {
            sinks.remove(s);
        }
    }

    static void dump() {
        final List<String> copy;
        synchronized (history) {
            copy = new ArrayList<String>(history);
        }
        UI.post(new Runnable() {
            @Override public void run() {
                synchronized (sinks) {
                    for (Sink s : new ArrayList<Sink>(sinks)) {
                        for (String line : copy) s.onLine(line);
                    }
                }
            }
        });
    }

    static void i(String msg) { line("· ", msg); }
    static void ok(String msg) { line("✔ ", msg); }
    static void w(String msg) { line("! ", msg); }
    static void e(String msg) { line("✘ ", msg); }

    private static void line(String tag, String msg) {
        String ts = DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        final String s = ts + " " + tag + msg;
        android.util.Log.i("CertProbe", s);
        synchronized (history) {
            history.add(s);
            if (history.size() > MAX) history.remove(0);
        }
        UI.post(new Runnable() {
            @Override public void run() {
                synchronized (sinks) {
                    for (Sink k : new ArrayList<Sink>(sinks)) k.onLine(s);
                }
            }
        });
    }
}
