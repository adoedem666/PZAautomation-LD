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

    /** How often Enter got you into a bunker (the colour went away after a press). */
    public static volatile int bunkers = 0;

    /** Hold and Tap use the keys of Raid (true) or those of Normal. Set before they are turned on. */
    public static volatile boolean raidKeys = false;

    // Raid mode (see RaidEngine). While it is on, it turns Hold, Tap and Enter on and off by itself.
    public static volatile boolean raidOn = false;
    public static volatile String raidStatus = "";
    /** What Raid is doing: 0 = nothing yet, 1 = Raid Again and waiting, 2 = walking, 3 = fighting (and upgrading). */
    public static volatile int raidStep = 0;
    /** The first step of this round (it can start later when you were in a raid already). */
    public static volatile int raidFrom = 1;
    /** Upgrading: presses in this round, or -1 while it waits for the first bunker. */
    public static volatile int raidUps = -1;
    /** Raid doesn't know where you are and asks. Your answer: 1 = where the raid starts, 2 = in the middle, 0 = none yet. */
    public static volatile boolean raidAsks = false;
    public static volatile int raidAnswer = 0;
    /** Raid is on, but something doesn't work: raidStatus says what. */
    public static volatile boolean raidTrouble = false;
    /** The raids since Raid was turned on. */
    public static volatile int raidCount = 0;
    /** Goes up every time Raid is turned on. */
    public static volatile int raidRun = 0;

    // Raid Again (R), looked at about twice a second while Raid is on (MainService does that)
    /** For which raidRun the looks below count. */
    public static volatile int againRun = 0;
    /** Looks in a row that showed Raid Again (green), Ready 1/3 (yellow), or neither. */
    public static volatile int againSeen = 0, readySeen = 0, againGone = 0;
    /** All looks since Raid was turned on. */
    public static volatile int againLooks = 0;
    /** Why R can't be looked at, or "". */
    public static volatile String againProblem = "";

    /** "Test walk" is running. */
    public static volatile boolean raidTest = false;
    /** Goes up every time you leave the game while something is on. */
    public static volatile int leftGame = 0;

    /** The cursor and its touchpad are on. It has nothing to do with the keys: nothing else turns it off, only you and ✕. */
    public static volatile boolean cursorOn = false;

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

    /** The cursor's touchpad is only shown over Roblox, so for the cursor too someone has to look what is in front. */
    public static boolean needsGame() { return anyOn() || cursorOn; }

    /** Something is on. */
    public static boolean anyOn() { return enterOn || walkOn || holdOn || tapOn || raidOn || raidTest; }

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

    /** Sleep at most ms, or until the next wake(). */
    public static void pause(long ms) throws InterruptedException { idle(wakeGen(), ms); }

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

    public static void setRaid(boolean on) {
        if (raidOn == on) return;
        raidStatus = "";
        raidTrouble = raidAsks = false;
        raidStep = raidAnswer = 0;
        raidFrom = 1;
        raidUps = -1;
        againProblem = "";
        if (on) {
            raidCount = 0;
            raidRun++;
        }
        raidOn = on;
        log("Raid " + (on ? "on" : "off"));
        wake();
    }

    /** Your answer to "Where are you now?": 1 = where the raid starts, 2 = in the middle. */
    public static void answerRaid(int where) {
        raidAnswer = where;
        wake();
    }

    public static void setCursor(boolean on) {
        if (cursorOn == on) return;
        cursorOn = on;
        log("Cursor " + (on ? "on" : "off"));
        wake();
    }

    /** Everything but the cursor. */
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
