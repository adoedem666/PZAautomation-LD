package com.pzaautomation.ld;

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

    /** How often Enter got you into a bunker (the colour went away after a press). */
    public static volatile int bunkers = 0;

    // Raid mode (see RaidEngine). While it is on, it turns Hold, Tap and Enter on and off by itself.
    public static volatile boolean raidOn = false;
    public static volatile String raidStatus = "";
    /** Raid is on, but clicking Raid Again doesn't work. */
    public static volatile boolean raidTrouble = false;
    /** The raids since Raid was turned on. */
    public static volatile int raidCount = 0;
    /** Goes up every time Raid is turned on. */
    public static volatile int raidRun = 0;

    // Raid Again (R), looked at about twice a second while Raid is on (MainService does that)
    /** For which raidRun the looks below count. */
    public static volatile int againRun = 0;
    /** Looks in a row that showed Raid Again, and looks in a row that didn't. */
    public static volatile int againSeen = 0, againGone = 0;
    /** Why R can't be looked at, or "". */
    public static volatile String againProblem = "";

    /** The key you pressed after Root.learn(true), 0 = none yet. */
    public static volatile int learnedKey = 0;

    /** The root helper runs and can press keys. */
    public static volatile boolean helperOk = false;
    public static volatile String helperInfo = "";
    /** The screen is being copied. */
    public static volatile boolean capturing = false;
    /** How much of the spot under E has the picked colour (percent). */
    public static volatile int spotPct = 0;
    /** The spot and what is around it, only made while the app is open. */
    public static volatile android.graphics.Bitmap spotPreview = null;
    public static volatile boolean previewWanted = false;

    // ------------------------------------------------------------------ waking threads
    private static final Object WAKE = new Object();

    /** Wake the threads that wait in pause(): something was turned on or off, a colour is wanted, and so on. */
    public static void wake() {
        synchronized (WAKE) {
            WAKE.notifyAll();
        }
    }

    /** Wait at most ms, or until wake() (so turning something on or off works at once). */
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

    public static void setRaid(boolean on) {
        if (raidOn == on) return;
        raidStatus = "";
        raidTrouble = false;
        againProblem = "";
        if (on) {
            raidCount = 0;
            raidRun++;
        }
        raidOn = on;
        log("Raid " + (on ? "on" : "off"));
        wake();
    }

    public static void stopAll() {
        setRaid(false);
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
