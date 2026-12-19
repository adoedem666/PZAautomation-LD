package com.pzaautomation.ld;

import android.content.Context;

import java.io.PrintWriter;
import java.io.StringWriter;

/** Mencatat error / crash supaya bisa disalin dari aplikasi dan dikirim untuk diperbaiki. */
public final class CrashLog {
    private CrashLog() { }

    public static final String LAST_CRASH = "last_crash";
    public static final String LAST_CRASH_AT = "last_crash_at";
    public static final String LAST_ERROR = "last_error";

    private static boolean installed = false;

    public static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                Prefs.get(app).edit()
                        .putString(LAST_CRASH, "Thread: " + t.getName() + "\n" + trace(e))
                        .putLong(LAST_CRASH_AT, System.currentTimeMillis())
                        .commit();
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    /** Waktu terakhir error dari tiap tempat dicatat. */
    private static final java.util.Map<String, Long> lastNote = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long NOTE_EVERY_MS = 10_000;

    public static void note(Context c, String where, Throwable e) {
        // error yang sama berulang (misalnya tiap 300 ms) tidak menulis ulang file pengaturan terus-menerus
        long now = android.os.SystemClock.uptimeMillis();
        Long prev = lastNote.get(where);
        if (prev != null && now - prev < NOTE_EVERY_MS) return;
        lastNote.put(where, now);
        try {
            Prefs.get(c).edit().putString(LAST_ERROR, where + ": " + trace(e)).apply();
        } catch (Throwable ignored) { }
    }

    public static void clear(Context c) {
        Prefs.get(c).edit().remove(LAST_CRASH).remove(LAST_CRASH_AT).remove(LAST_ERROR).apply();
    }

    public static String trace(Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String s = sw.toString();
        return s.length() > 3000 ? s.substring(0, 3000) : s;
    }
}
