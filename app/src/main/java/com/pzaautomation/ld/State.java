package com.pzaautomation.ld;

import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Status bersama antara layar aplikasi, panel melayang, dan layanan latar belakang. */
public final class State {
    private State() { }

    public static volatile boolean enterOn = false, walkOn = false, holdOn = false, tapOn = false;

    public static volatile String enterStatus = "", walkStatus = "", holdStatus = "", tapStatus = "";
    public static volatile int enterPresses = 0, tapCount = 0;

    /** Root helper berjalan dan siap menekan tombol. */
    public static volatile boolean helperOk = false;
    public static volatile String helperInfo = "";
    /** Rekam layar aktif. */
    public static volatile boolean capturing = false;
    /** Tombol merah Exit Bunker terlihat di kotak (= di dalam bunker). */
    public static volatile boolean inside = false;
    public static volatile int greenPct = 0, redPct = 0;
    public static volatile int matchEnter = -1, matchRevive = -1;
    public static volatile boolean isEnter = false;
    public static volatile android.graphics.Bitmap boxPreview = null;
    /** Layar aplikasi terbuka: baru buat gambar pratinjau kotak kalau ada yang melihat. */
    public static volatile boolean previewWanted = false;

    // ------------------------------------------------------------------ bangunkan thread
    private static final Object WAKE = new Object();

    /** Bangunkan thread yang sedang menunggu di pause(): fitur dinyalakan / dimatikan, contoh diminta, dsb. */
    public static void wake() {
        synchronized (WAKE) {
            WAKE.notifyAll();
        }
    }

    /** Tunggu paling lama ms, atau sampai wake() dipanggil (supaya nyala / mati langsung terasa). */
    public static void pause(long ms) throws InterruptedException {
        if (ms <= 0) return;
        synchronized (WAKE) {
            WAKE.wait(ms);
        }
    }

    public static void setEnter(boolean on) {
        if (enterOn == on) return;
        enterOn = on;
        enterStatus = "";
        if (on) enterPresses = 0;
        log("Auto Enter Bunker " + (on ? "nyala" : "mati"));
        wake();
    }

    public static void setWalk(boolean on) {
        if (walkOn == on) return;
        walkOn = on;
        walkStatus = "";
        log("Walk " + (on ? "nyala" : "mati"));
        wake();
    }

    public static void setHold(boolean on) {
        if (holdOn == on) return;
        holdOn = on;
        holdStatus = "";
        log("Auto hold " + (on ? "nyala" : "mati"));
        wake();
    }

    public static void setTap(boolean on) {
        if (tapOn == on) return;
        tapOn = on;
        tapStatus = "";
        if (on) tapCount = 0;
        log("Auto tap " + (on ? "nyala" : "mati"));
        wake();
    }

    public static void stopAll() {
        setEnter(false);
        setWalk(false);
        setHold(false);
        setTap(false);
    }

    public static long now() { return SystemClock.uptimeMillis(); }

    // ------------------------------------------------------------------ catatan
    private static final List<String> LOG = new ArrayList<>();
    private static final SimpleDateFormat TF = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    public static volatile int logVersion = 0;

    public static void log(String msg) {
        synchronized (LOG) {
            LOG.add(TF.format(new Date()) + "  " + msg);
            while (LOG.size() > 200) LOG.remove(0);
            logVersion++;
        }
    }

    public static String logTail(int n) {
        synchronized (LOG) {
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, LOG.size() - n); i < LOG.size(); i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(LOG.get(i));
            }
            return sb.toString();
        }
    }

    public static void clearLog() {
        synchronized (LOG) {
            LOG.clear();
            logVersion++;
        }
    }
}
