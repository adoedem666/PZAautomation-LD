package com.pzaautomation.ld;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Raid mode. One round:
 * 1. Raid Again shows (green, R): everything off, click it. With friends it turns yellow then ("Ready 1/3"): wait, don't click.
 *    The button is gone: the raid starts. Wait a moment,
 * 2. walk to the middle: hold one key for a set time. No skills until then,
 * 3. fight: Hold, Tap and Enter, as chosen for Raid,
 * 4. after the first bunker press the upgrade key a few times,
 * and again when Raid Again shows.
 *
 * The only thing it reads from the screen is the colour under R (MainService looks at it). The rest is time.
 */
final class RaidEngine {

    /** This many looks in a row must agree, so a flicker doesn't count. */
    private static final int SURE = 2;
    /** So many looks in a row must show yellow to end a fight: something yellow may fly by. */
    private static final int SURE_READY = 5;
    /** Raid Again is still green this long after the click: click again (ms). */
    private static final int CLICK_AGAIN_MS = 4000;
    /** After this many clicks that did nothing, R is probably not on the button. */
    private static final int STUCK_CLICKS = 3;
    /** Time for the keys to go up before the click (ms). */
    private static final int KEYS_UP_MS = 250;

    /** Raid was turned off, or off and on again. */
    private static final class Off extends Exception {
        private static final long serialVersionUID = 1;
        Off() { super(null, null, false, false); }
    }

    private final Context ctx;
    private final KeyEngine keys;
    private volatile boolean running = false;
    private Thread thread;
    /** "Test": walk once, without a raid. */
    private volatile boolean testing = false;

    RaidEngine(Context c, KeyEngine k) {
        ctx = c.getApplicationContext();
        keys = k;
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "raid");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        testing = false;
        if (thread != null) thread.interrupt();
    }

    boolean isTesting() { return testing; }

    /** Walk once to try the time, or stop that walk. */
    void test() {
        testing = !testing;
        State.wake();
    }

    private void loop() {
        while (running) {
            try {
                if (testing) {
                    try {
                        walk(-1);
                    } catch (Off ignored) {
                    } finally {
                        testing = false;
                    }
                } else if (State.raidOn) {
                    int run = State.raidRun;
                    try {
                        rounds(run);
                    } catch (Off ignored) {
                    } finally {
                        skillsOff();
                    }
                } else {
                    State.pause(500); // turning Raid on wakes this at once
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(ctx, "raid", e);
                try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
            }
        }
    }

    // ------------------------------------------------------------------ one round

    private void rounds(int run) throws InterruptedException, Off {
        skillsOff();
        State.raidStatus = "Looking for Raid Again";
        int from = whereAreYou(run);
        while (true) {
            State.raidFrom = from;
            if (from == 1) {
                clickAgain(run);
                if (waitForStart(run)) continue; // the button is back
            }
            if (from <= 2 && walk(run)) {
                from = 1;
                continue;
            }
            fight(run);
            from = 1;
        }
    }

    /** The step to start with: 1 when Raid Again (or Ready) is showing, or else what you answer. */
    private int whereAreYou(int run) throws InterruptedException, Off {
        try {
            while (true) {
                check(run);
                if (button(run)) return 1;
                if (State.raidAnswer > 0) {
                    State.raidCount = 1; // you are in a raid already
                    return State.raidAnswer == 1 ? 2 : 3;
                }
                boolean ask = State.againRun == run && State.againGone >= 1;
                if (ask && !State.raidAsks) State.raidStatus = "Where are you now?";
                State.raidAsks = ask;
                State.pause(100);
            }
        } finally {
            State.raidAsks = false;
        }
    }

    /** Click Raid Again, and wait until the button is gone: then the raid starts. */
    private void clickAgain(int run) throws InterruptedException, Off {
        State.raidStep = 1;
        State.raidUps = -1;
        State.raidStatus = "Raid Again is showing";
        rest(run, KEYS_UP_MS);
        int clicks = 0;
        boolean ready = false;
        long clickedAt = 0;
        while (true) {
            check(run);
            if (State.againGone >= SURE) {
                State.raidTrouble = false;
                State.raidCount++;
                return;
            }
            if (State.readySeen >= 1) {
                // your friends have to press it too
                State.raidTrouble = false;
                State.raidStatus = "Waiting for the others";
                if (!ready) State.log("Ready, waiting for the others");
                ready = true;
            } else if (State.againSeen >= SURE && (clicks == 0 || State.now() - clickedAt >= CLICK_AGAIN_MS)) {
                int[] at = Prefs.R.at(Prefs.get(ctx));
                if (at == null || !Root.click(at[0], at[1])) {
                    State.raidTrouble = true;
                    State.raidStatus = at == null ? "Set the spot of Raid Again first" : "Root isn't ready";
                    rest(run, 1000);
                    continue;
                }
                clicks++;
                clickedAt = State.now();
                ready = false;
                State.log(clicks == 1 ? "Raid Again seen, clicked" : "Raid Again is still green, clicked again (" + clicks + "x)");
                State.raidTrouble = clicks >= STUCK_CLICKS;
                State.raidStatus = State.raidTrouble ? "The click doesn't work. Check the spot of Raid Again" : "Clicked Raid Again";
            }
            State.pause(100);
        }
    }

    /** The raid is starting. True = the button is back. */
    private boolean waitForStart(int run) throws InterruptedException, Off {
        SharedPreferences sp = Prefs.get(ctx);
        long from = State.now();
        while (true) {
            check(run);
            if (button(run)) return true;
            long left = from + Prefs.num(sp, Prefs.RAID_WAIT, Prefs.D_RAID_WAIT) - State.now();
            if (left <= 0) return false;
            State.raidStatus = "Walks in " + (left + 999) / 1000 + " s";
            State.pause(Math.min(100, left));
        }
    }

    /** Hold the key for the set time. run = -1: only a test. True = the button is showing. */
    private boolean walk(int run) throws InterruptedException, Off {
        SharedPreferences sp = Prefs.get(ctx);
        int key = Prefs.num(sp, Prefs.RAID_WALK_KEY, Prefs.D_RAID_WALK_KEY);
        int ms = Prefs.num(sp, Prefs.RAID_WALK, Prefs.D_RAID_WALK);
        if (ms <= 0) return false;
        String what = Keys.name(key) + " for " + Prefs.seconds(ms);
        if (run >= 0) State.raidStep = 2;
        while (!Root.hold(key)) {
            State.raidStatus = "Root isn't ready";
            rest(run, 500);
        }
        long from = State.now();
        try {
            if (run >= 0) State.raidStatus = "Walking to the middle";
            while (true) {
                check(run);
                if (run >= 0 && button(run)) return true;
                long left = from + ms - State.now();
                if (left <= 0) break;
                State.pause(Math.min(100, left));
            }
        } finally {
            Root.up(key);
        }
        State.log((run < 0 ? "Test: walked " : "Raid " + State.raidCount + ": walked ") + what);
        return false;
    }

    /** In the middle: Hold, Tap, Enter and the weapon. Returns when Raid Again shows. */
    private void fight(int run) throws InterruptedException, Off {
        SharedPreferences sp = Prefs.get(ctx);
        int bunkers = State.bunkers;
        boolean enter = Prefs.flag(sp, Prefs.RAID_ENTER, true);
        check(run);
        State.raidStep = 3;
        State.raidStatus = "Fighting";
        State.raidUps = enter ? -1 : 0;
        State.raidKeys = true;
        if (!Prefs.keys(sp, Prefs.RAID_HOLD).isEmpty()) State.setHold(true);
        if (!Prefs.keys(sp, Prefs.RAID_TAP).isEmpty()) State.setTap(true);
        if (enter) State.setEnter(true);
        try {
            int done = 0;
            long next = enter ? -1 : State.now(); // with Enter: only once you were in the first bunker
            while (true) {
                check(run);
                if (State.againRun == run && (State.againSeen >= SURE || State.readySeen >= SURE_READY)) return;
                int times = Prefs.num(sp, Prefs.UP_TIMES, Prefs.D_UP_TIMES);
                int key = Prefs.num(sp, Prefs.UP_KEY, Prefs.D_UP_KEY);
                if (next < 0 && State.bunkers != bunkers) next = State.now();
                if (next >= 0) State.raidUps = Math.min(done, times);
                if (done < times && next >= 0 && State.now() >= next) {
                    next = State.now() + Prefs.num(sp, Prefs.UP_EVERY, Prefs.D_UP_EVERY);
                    done++;
                    State.log("Raid " + State.raidCount + ": " + Keys.name(key) + " " + done + " of " + times
                            + (keys.press(key) ? "" : " could not be pressed"));
                    State.raidUps = done;
                }
                State.pause(100);
            }
        } finally {
            skillsOff();
        }
    }

    // ------------------------------------------------------------------ small things

    /** What Raid does in the middle: "Hold Q \u00B7 Enter F". Empty = nothing is chosen. */
    static String plan(SharedPreferences sp) {
        List<String> out = new ArrayList<>();
        List<Integer> hold = Prefs.keys(sp, Prefs.RAID_HOLD), tap = Prefs.keys(sp, Prefs.RAID_TAP);
        if (!hold.isEmpty()) out.add("Hold " + KeyEngine.names(hold));
        if (!tap.isEmpty()) out.add("Tap " + KeyEngine.names(tap));
        if (Prefs.flag(sp, Prefs.RAID_ENTER, true)) out.add("Enter " + Keys.name(sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY)));
        return String.join(" \u00B7 ", out);
    }

    private static void skillsOff() {
        State.setEnter(false);
        State.setHold(false);
        State.setTap(false);
        State.setWalk(false);
    }

    private void check(int run) throws Off {
        if (!running || (run < 0 ? !testing : !State.raidOn || State.raidRun != run)) throw new Off();
    }

    /** The button is showing: Raid Again or Ready. */
    private static boolean button(int run) {
        return State.againRun == run && (State.againSeen >= SURE || State.readySeen >= SURE);
    }

    private void rest(int run, long ms) throws InterruptedException, Off {
        long until = State.now() + ms;
        while (true) {
            check(run);
            long left = until - State.now();
            if (left <= 0) return;
            State.pause(Math.min(100, left));
        }
    }
}
