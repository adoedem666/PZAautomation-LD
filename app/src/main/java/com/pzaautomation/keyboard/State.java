package com.pzaautomation.keyboard;

import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** What is on and what is going on, shared by the app, the panel and the service. */
public final class State {
    private State() { }

    public static volatile boolean enterOn = false, walkOn = false, holdOn = false, tapOn = false;

    public static volatile String enterStatus = "", walkStatus = "", holdStatus = "", tapStatus = "";
    public static volatile int enterPresses = 0, tapCount = 0;
    /** Enter is on but can't work: E isn't placed for this screen size, or it never sees its colour go away. */
    public static volatile boolean enterTrouble = false;

    /** The helper runs (see Helper). */
    public static volatile boolean helperOk = false;
    /** The screen is being copied. */
    public static volatile boolean capturing = false;
    /** How much of the spot under E has the picked colour (percent). */
    public static volatile int spotPct = 0;
    /** The spot and what is around it, only made while the app is open. */
    public static volatile android.graphics.Bitmap spotPreview = null;
    public static volatile boolean previewWanted = false;

    /** Roblox gets the keys right now. false = another app or window is in front, so nothing is pressed. */
    public static volatile boolean inGame = false;

    /** Something is on. */
    public static boolean anyOn() { return enterOn || walkOn || holdOn || tapOn; }

    // ------------------------------------------------------------------ sleeping and waking
    // Background threads sleep while there is nothing to do and are woken the moment something changes.
    // Use:  int g = State.wakeGen();  if (nothing to do) { State.idle(g, ms); continue; }
    // (wakeGen is read BEFORE checking, so a wake() in between is never missed.)
    private static final Object WAKE = new Object();
    private static int wakeGen = 0;

    public static int wakeGen() {
        synchronized (WAKE) {
            return wakeGen;
        }
    }

    /** Something was turned on or off, a color is wanted, and so on. */
    public static void wake() {
        synchronized (WAKE) {
            wakeGen++;
            WAKE.notifyAll();
        }
    }

    /** Sleep until wake() (counted from when gen was read), at most ms. */
    public static void idle(int gen, long ms) throws InterruptedException {
        if (ms <= 0) return;
        synchronized (WAKE) {
            if (wakeGen == gen) WAKE.wait(ms);
        }
    }

    public static void setEnter(boolean on) {
        if (enterOn == on) return;
        enterOn = on;
        enterStatus = "";
        enterTrouble = false;
        if (on) enterPresses = 0;
        log("Enter " + (on ? "on" : "off"));
        wake();
    }

    public static void setWalk(boolean on) {
        if (walkOn == on) return;
        walkOn = on;
        walkStatus = "";
        log("Walk " + (on ? "on" : "off"));
        wake();
    }

    public static void setHold(boolean on) {
        if (holdOn == on) return;
        holdOn = on;
        holdStatus = "";
        log("Hold " + (on ? "on" : "off"));
        wake();
    }

    public static void setTap(boolean on) {
        if (tapOn == on) return;
        tapOn = on;
        tapStatus = "";
        if (on) tapCount = 0;
        log("Tap " + (on ? "on" : "off"));
        wake();
    }

    public static void stopAll() {
        setEnter(false);
        setWalk(false);
        setHold(false);
        setTap(false);
    }

    public static long now() { return SystemClock.uptimeMillis(); }

    // ------------------------------------------------------------------ log
    static final int LOG_LINES = 300;
    private static final List<String> LOG = new ArrayList<>();
    private static final SimpleDateFormat TF = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    public static volatile int logVersion = 0;

    public static void log(String msg) {
        synchronized (LOG) {
            LOG.add(TF.format(new Date()) + "  " + msg);
            while (LOG.size() > LOG_LINES) LOG.remove(0);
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
