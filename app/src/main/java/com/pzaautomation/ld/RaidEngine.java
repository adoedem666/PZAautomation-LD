package com.pzaautomation.ld;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.List;

/**
 * Raid mode. One round:
 * 1. Raid Again shows (R): everything off, click it, wait until it is gone,
 * 2. wait a moment (the new raid is loading),
 * 3. walk to the middle: hold one key for a set time. No skills until then,
 * 4. turn on what is ticked: Hold, Tap, Enter,
 * 5. after the first bunker press the upgrade key a few times,
 * 6. until Raid Again shows again.
 *
 * The only thing it reads from the screen is the colour under R (MainService looks at it). The rest is time.
 */
final class RaidEngine {

    /** This many looks in a row must agree, so a flicker doesn't count. */
    private static final int SURE = 2;
    /** Raid Again is still there this long after the click: click again (ms). */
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
        boolean again = firstLook(run);
        if (!again) State.raidCount = 1; // you are in a raid already, standing where it starts
        while (true) {
            if (again) {
                clickAgain(run);
                again = waitForRaid(run);
                if (again) continue;
            }
            again = walk(run);
            if (again) continue;
            fight(run);
            again = true;
        }
    }

    /** Is Raid Again showing when Raid is turned on? */
    private boolean firstLook(int run) throws InterruptedException, Off {
        while (true) {
            check(run);
            if (seen(run)) return true;
            if (State.againRun == run && State.againGone >= 1) return false;
            if (!State.againProblem.isEmpty()) State.raidStatus = State.againProblem;
            State.pause(100);
        }
    }

    private void clickAgain(int run) throws InterruptedException, Off {
        int clicks = 0;
        rest(run, KEYS_UP_MS);
        while (true) {
            SharedPreferences sp = Prefs.get(ctx);
            int[] at = Prefs.R.at(sp);
            if (at == null || !Root.click(at[0], at[1])) {
                State.raidTrouble = true;
                State.raidStatus = at == null ? "R isn't placed yet" : "Root isn't ready";
                rest(run, 1000);
                continue;
            }
            clicks++;
            State.log(clicks == 1 ? "Raid Again seen, clicked" : "Raid Again is still there, clicked again (" + clicks + "x)");
            State.raidTrouble = clicks >= STUCK_CLICKS;
            State.raidStatus = State.raidTrouble ? "Raid Again doesn't go away. Check R" : "Clicked Raid Again";
            long until = State.now() + CLICK_AGAIN_MS;
            while (State.now() < until || !seen(run)) {
                check(run);
                if (State.againGone >= SURE) {
                    State.raidTrouble = false;
                    State.raidCount++;
                    return;
                }
                State.pause(100);
            }
        }
    }

    /** The new raid is loading. True = Raid Again is showing again. */
    private boolean waitForRaid(int run) throws InterruptedException, Off {
        SharedPreferences sp = Prefs.get(ctx);
        long from = State.now();
        while (true) {
            check(run);
            if (seen(run)) return true;
            long left = from + Prefs.num(sp, Prefs.RAID_WAIT, Prefs.D_RAID_WAIT) - State.now();
            if (left <= 0) return false;
            State.raidStatus = "Raid " + State.raidCount + " \u00B7 waiting " + (left + 999) / 1000 + " s";
            State.pause(Math.min(100, left));
        }
    }

    /** Hold the key for the set time. run = -1: only a test. True = Raid Again is showing. */
    private boolean walk(int run) throws InterruptedException, Off {
        SharedPreferences sp = Prefs.get(ctx);
        int key = Prefs.num(sp, Prefs.RAID_WALK_KEY, Prefs.D_RAID_WALK_KEY);
        int ms = Prefs.num(sp, Prefs.RAID_WALK, Prefs.D_RAID_WALK);
        if (ms <= 0) return false;
        String what = Keys.name(key) + " for " + Prefs.seconds(ms);
        while (!Root.hold(key)) {
            State.raidStatus = "Root isn't ready";
            rest(run, 500);
        }
        long from = State.now();
        try {
            if (run >= 0) State.raidStatus = "Raid " + State.raidCount + " \u00B7 walking, " + what;
            while (true) {
                check(run);
                if (run >= 0 && seen(run)) return true;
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

    /** In the middle: everything that is ticked, and the weapon. Returns when Raid Again shows. */
    private void fight(int run) throws InterruptedException, Off {
        SharedPreferences sp = Prefs.get(ctx);
        int bunkers = State.bunkers;
        boolean enter = Prefs.ticked(sp, 0);
        String doing = plan(sp);
        check(run);
        if (Prefs.ticked(sp, 2) && !Prefs.keys(sp, Prefs.HOLD_KEYS).isEmpty()) State.setHold(true);
        if (Prefs.ticked(sp, 3) && !Prefs.keys(sp, Prefs.TAP_KEYS).isEmpty()) State.setTap(true);
        if (enter) State.setEnter(true);
        try {
            int done = 0;
            long next = enter ? -1 : State.now(); // with Enter: only once you were in the first bunker
            while (true) {
                check(run);
                if (seen(run)) return;
                int times = Prefs.num(sp, Prefs.UP_TIMES, Prefs.D_UP_TIMES);
                int key = Prefs.num(sp, Prefs.UP_KEY, Prefs.D_UP_KEY);
                if (next < 0 && State.bunkers != bunkers) next = State.now();
                if (done < times && next >= 0 && State.now() >= next) {
                    next = State.now() + Prefs.num(sp, Prefs.UP_EVERY, Prefs.D_UP_EVERY);
                    done++;
                    State.log("Raid " + State.raidCount + ": " + Keys.name(key) + " " + done + " of " + times
                            + (keys.press(key) ? "" : " could not be pressed"));
                }
                State.raidStatus = "Raid " + State.raidCount + (doing.isEmpty() ? "" : " \u00B7 " + doing)
                        + (times == 0 ? "" : " \u00B7 " + Keys.name(key) + " " + Math.min(done, times) + " of " + times);
                State.pause(100);
            }
        } finally {
            skillsOff();
        }
    }

    // ------------------------------------------------------------------ small things

    /** What Raid does in the middle: "Hold Q · Enter F". Empty = nothing is ticked. */
    static String plan(SharedPreferences sp) {
        StringBuilder sb = new StringBuilder();
        List<Integer> hold = Prefs.keys(sp, Prefs.HOLD_KEYS), tap = Prefs.keys(sp, Prefs.TAP_KEYS);
        if (Prefs.ticked(sp, 2) && !hold.isEmpty()) sb.append("Hold ").append(KeyEngine.names(hold));
        if (Prefs.ticked(sp, 3) && !tap.isEmpty()) {
            sb.append(sb.length() > 0 ? " \u00B7 " : "").append("Tap ").append(KeyEngine.names(tap));
        }
        if (Prefs.ticked(sp, 0)) {
            sb.append(sb.length() > 0 ? " \u00B7 " : "").append("Enter ")
                    .append(Keys.name(sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY)));
        }
        return sb.toString();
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

    private static boolean seen(int run) {
        return State.againRun == run && State.againSeen >= SURE;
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
