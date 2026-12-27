package com.pzaautomation.ld;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Presses keys through the root helper:
 * - Walk and Hold: the keys stay down until they are turned off,
 * - Tap: the keys are tapped every N ms (one by one or all together),
 * - Enter: pressEnter() is called when the Enter Bunker button shows.
 */
public final class KeyEngine {

    /** How a status starts when it works (the panel shows it green then). */
    static final String WORKS_HOLD = "Holding ", WORKS_TAP = "Tapping ";

    private final Context ctx;
    private volatile boolean running = false;
    private Thread holdThread, tapThread;
    /** The keys that Walk and Hold keep down. */
    private final Set<Integer> held = new HashSet<>();

    public KeyEngine(Context c) {
        ctx = c.getApplicationContext();
    }

    public void start() {
        if (running) return;
        running = true;
        holdThread = new Thread(this::holdLoop, "keys-hold");
        holdThread.setDaemon(true);
        holdThread.start();
        tapThread = new Thread(this::tapLoop, "keys-tap");
        tapThread.setDaemon(true);
        tapThread.start();
    }

    public void stop() {
        running = false;
        if (holdThread != null) holdThread.interrupt();
        if (tapThread != null) tapThread.interrupt();
        synchronized (held) {
            for (int k : held) Root.up(k);
            held.clear();
        }
    }

    static String names(List<Integer> keys) {
        StringBuilder sb = new StringBuilder();
        for (int k : keys) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Keys.name(k));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Walk and Hold

    private void holdLoop() {
        while (running) {
            try {
                Root.ensure(ctx);
                SharedPreferences sp = Prefs.get(ctx);
                boolean root = Root.ok();
                Set<Integer> want = new HashSet<>();

                if (State.walkOn) {
                    List<Integer> k = Prefs.keys(sp, Prefs.WALK_KEYS);
                    if (k.isEmpty()) State.walkStatus = "No key yet";
                    else if (!root) State.walkStatus = "Root isn't ready";
                    else {
                        want.addAll(k);
                        State.walkStatus = WORKS_HOLD + names(k);
                    }
                }
                if (State.holdOn) {
                    List<Integer> k = Prefs.keys(sp, State.raidKeys ? Prefs.RAID_HOLD : Prefs.HOLD_KEYS);
                    if (k.isEmpty()) State.holdStatus = "No key yet";
                    else if (!root) State.holdStatus = "Root isn't ready";
                    else {
                        want.addAll(k);
                        State.holdStatus = WORKS_HOLD + names(k);
                    }
                }

                boolean busy;
                synchronized (held) {
                    if (!root) {
                        held.clear(); // the helper stopped, so every key is up already
                    } else {
                        for (int k : new ArrayList<>(held)) {
                            if (!want.contains(k) && Root.up(k)) held.remove(k);
                        }
                        for (int k : want) {
                            if (!held.contains(k) && Root.hold(k)) held.add(k);
                        }
                    }
                    busy = !held.isEmpty();
                }
                // (turning something on or off wakes this at once)
                State.pause(busy || State.walkOn || State.holdOn ? 50 : 500);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(ctx, "hold keys", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
    }

    /** Lift a key after a tap, but not when Walk or Hold started holding it during that tap. */
    private boolean release(int k) {
        synchronized (held) {
            return held.contains(k) ? Root.ok() : Root.up(k);
        }
    }

    private boolean isHeld(int k) {
        synchronized (held) {
            return held.contains(k);
        }
    }

    // ------------------------------------------------------------------ Tap

    private void tapLoop() {
        int next = 0;
        while (running) {
            try {
                if (!State.tapOn) {
                    next = 0;
                    State.pause(500); // turning Tap on wakes this at once
                    continue;
                }
                long start = State.now();
                SharedPreferences sp = Prefs.get(ctx);
                boolean raid = State.raidKeys;
                List<Integer> keys = Prefs.keys(sp, raid ? Prefs.RAID_TAP : Prefs.TAP_KEYS);
                int every = Math.max(10, Prefs.num(sp, raid ? Prefs.RAID_TAP_EVERY : Prefs.AT_EVERY, Prefs.D_AT_EVERY));
                int press = Math.max(1, sp.getInt(Prefs.AT_PRESS, Prefs.D_AT_PRESS));
                if (keys.isEmpty()) {
                    State.tapStatus = "No key yet";
                    Thread.sleep(300);
                    continue;
                }
                if (!Root.ok()) {
                    State.tapStatus = "Root isn't ready";
                    Thread.sleep(300);
                    continue;
                }
                List<Integer> now = new ArrayList<>();
                if (Prefs.flag(sp, raid ? Prefs.RAID_TAP_ALL : Prefs.AT_ALL, false)) {
                    now.addAll(keys);
                    State.tapStatus = WORKS_TAP + names(keys) + (keys.size() > 1 ? " together" : "");
                } else {
                    if (next >= keys.size()) next = 0;
                    now.add(keys.get(next));
                    State.tapStatus = WORKS_TAP + names(keys) + (keys.size() > 1 ? " one by one" : "");
                    next++;
                }
                now.removeIf(this::isHeld); // a key that is held isn't tapped
                boolean ok = true;
                for (int k : now) ok &= Root.down(k);
                Thread.sleep(press);
                for (int k : now) release(k);
                if (ok && !now.isEmpty()) State.tapCount++;
                long wait = every - (State.now() - start);
                if (wait > 0) Thread.sleep(wait);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(ctx, "tap keys", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
    }

    // ------------------------------------------------------------------ Enter

    /** Press the Enter Bunker key once (returns after pressMs). */
    public boolean pressEnter(int code, int pressMs) throws InterruptedException {
        if (!Root.ok()) return false;
        if (isHeld(code)) {
            State.log(Keys.name(code) + " is held by Walk or Hold, so Enter can't press it");
            return false;
        }
        if (!Root.down(code)) return false;
        lastDownAt = State.now();
        Thread.sleep(Math.max(1, pressMs));
        boolean ok = release(code);
        lastUpAt = State.now();
        return ok;
    }

    /** When the Enter key last went down and up (State.now), for the log. */
    public volatile long lastDownAt, lastUpAt;

    /** Press a key once, for Raid's weapon upgrade (returns after 100 ms). */
    public boolean press(int code) throws InterruptedException {
        if (!Root.ok() || isHeld(code) || !Root.down(code)) return false;
        try {
            Thread.sleep(100);
        } finally {
            release(code);
        }
        return true;
    }

    /** Press once, for "Test the Enter key". */
    public void testKey(int code) {
        new Thread(() -> {
            try {
                if (!Root.ok()) Root.start(ctx);
                if (Root.down(code)) {
                    Thread.sleep(100);
                    Root.up(code);
                    State.log("Test: pressed " + Keys.name(code));
                }
            } catch (InterruptedException ignored) { }
        }).start();
    }
}
