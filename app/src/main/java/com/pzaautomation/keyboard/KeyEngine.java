package com.pzaautomation.keyboard;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Presses keys through the helper:
 * - Walk and Hold: the keys stay down until they are turned off,
 * - Tap: the keys are tapped every N ms (one by one or all together),
 * - Enter: pressEnter() is called when the Enter Bunker button shows.
 *
 * The keyboard is plugged in when the first thing is turned on, and stays in until the service stops. (Unplugging it earlier
 * doesn't bring the game's touch buttons back, and the game needs a moment again each time.)
 * Keys go to whatever is in front. So as soon as that isn't Roblox anymore, all keys are lifted. They go down again when
 * Roblox is back.
 */
public final class KeyEngine {

    /** How a status starts when it works (the panel shows it green then). */
    static final String WORKS_HOLD = "Holding ", WORKS_TAP = "Tapping ";

    /** After Android has found the keyboard, Roblox gets this long to notice it before the first key is pressed (ms). */
    private static final long SETTLE_MS = 1000;
    /** The first keys that Walk or Hold press on a new keyboard are pressed once more after this (ms), in case they got lost. */
    private static final long AGAIN_MS = 1000;
    /** How often to look which app is in front: while Roblox is, and while it isn't (ms). */
    private static final long LOOK_GAME = 2000, LOOK_AWAY = 500;

    private final Context ctx;
    private volatile boolean running = false;
    private final List<Thread> threads = new ArrayList<>();
    /** The keys that Walk and Hold keep down. */
    private final Set<Integer> held = new HashSet<>();

    public KeyEngine(Context c) {
        ctx = c.getApplicationContext();
    }

    public void start() {
        if (running) return;
        running = true;
        thread("keys-hold", this::holdLoop);
        thread("keys-tap", this::tapLoop);
        thread("keys-front", this::frontLoop);
    }

    private void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
        threads.add(t);
    }

    /** Stop. (The keys are lifted when the helper is stopped after this.) */
    public void stop() {
        running = false;
        for (Thread t : threads) t.interrupt();
        State.inGame = false;
    }

    static String names(List<Integer> keys) {
        StringBuilder sb = new StringBuilder();
        for (int k : keys) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Keys.name(k));
        }
        return sb.toString();
    }

    /** Why no key can be pressed right now, or null when it can. */
    static String blocked() {
        if (!Helper.ok()) return "Shizuku isn't ready";
        if (!State.inGame) return "Waiting for Roblox";
        if (!Helper.ready()) return "Plugging the keyboard in";
        return State.now() - Helper.pluggedAt < SETTLE_MS ? "Getting the keyboard ready" : null;
    }

    // ------------------------------------------------------------------ is Roblox in front?

    /** Look right now. (State.inGame can be up to 2 seconds old.) */
    boolean gameInFront() {
        String w = Helper.focus();
        return w.isEmpty() ? State.inGame : "?".equals(w) ? Helper.ok() : isGame(w);
    }

    private boolean unreadable = false;

    private void frontLoop() {
        while (running) {
            try {
                int gen = State.wakeGen();
                if (!State.needsGame() || !Helper.ok()) {
                    State.inGame = false; // look first when something is turned on again
                    State.idle(gen, 60_000);
                    continue;
                }
                String w = Helper.focus();
                boolean was = State.inGame, now;
                if (w.isEmpty()) {
                    now = was; // between two windows: look again soon
                } else if ("?".equals(w)) {
                    now = Helper.ok();
                    if (now && !unreadable) State.log("Can't see which app is in front, so keys are always pressed");
                    unreadable = true;
                } else {
                    now = isGame(w);
                    unreadable = false;
                }
                if (now != was && State.needsGame()) {
                    State.inGame = now;
                    if (!now) State.leftGame++;
                    if (!w.isEmpty() && !unreadable) {
                        State.log(now ? "Roblox is in front" : "Something else is in front, all keys are up (" + w + ")");
                    }
                    State.wake();
                    continue;
                }
                State.idle(gen, now && !w.isEmpty() ? LOOK_GAME : LOOK_AWAY);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(ctx, "app in front", e);
                try { Thread.sleep(1000); } catch (InterruptedException ie) { break; }
            }
        }
    }

    private boolean isGame(String window) {
        if (window.startsWith("com.roblox.")) return true;
        return !Prefs.get(ctx).getBoolean(Prefs.ONLY_GAME, true) && !window.startsWith(ctx.getPackageName() + "/");
    }

    // ------------------------------------------------------------------ Walk and Hold, and the keyboard itself

    private void holdLoop() {
        long keyboard = 0;  // the keyboard that againAt is about (Helper.pluggedAt)
        long againAt = 0;   // when its first keys are pressed once more, 0 = not needed (yet)
        while (running) {
            try {
                int gen = State.wakeGen();
                if (State.anyOn() && Helper.ok() && !Helper.ready()) {
                    synchronized (held) { held.clear(); } // a new keyboard has no keys down
                    if (!Helper.plug()) {
                        State.idle(gen, 10_000);
                        continue;
                    }
                }
                long now = State.now();

                SharedPreferences sp = Prefs.get(ctx);
                String wait = blocked();
                Set<Integer> want = new HashSet<>();
                if (State.walkOn) State.walkStatus = hold(sp, Prefs.WALK_KEYS, wait, want);
                if (State.holdOn) State.holdStatus = hold(sp, State.raidKeys ? Prefs.RAID_HOLD : Prefs.HOLD_KEYS, wait, want);

                boolean all = true;
                synchronized (held) {
                    if (!Helper.ready()) {
                        held.clear();
                    } else {
                        boolean again = againAt != 0 && now >= againAt;
                        if (again) againAt = 0;
                        if (again && !held.isEmpty() && !want.isEmpty()) {
                            for (int k : new ArrayList<>(held)) {
                                if (Helper.up(k)) held.remove(k);
                            }
                            Thread.sleep(60);
                        }
                        for (int k : new ArrayList<>(held)) {
                            if (want.contains(k)) continue;
                            if (Helper.up(k)) held.remove(k); else all = false;
                        }
                        for (int k : want) {
                            if (held.contains(k)) continue;
                            if (Helper.down(k)) held.add(k); else all = false;
                        }
                        if (keyboard != Helper.pluggedAt && !held.isEmpty()) {
                            keyboard = Helper.pluggedAt;
                            againAt = State.now() + AGAIN_MS;
                        }
                    }
                }
                // (turning something on or off wakes this at once; keys chosen on the panel are seen a bit later)
                boolean soon = !all || wait != null && Helper.ready() && State.inGame; // the keyboard is almost ready
                State.idle(gen, !State.anyOn() ? 60_000 : soon ? 50 : 300);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(ctx, "hold keys", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
    }

    /** Add the keys to want if they can be pressed now. Returns the status. */
    private static String hold(SharedPreferences sp, String listKey, String wait, Set<Integer> want) {
        List<Integer> k = Prefs.keys(sp, listKey);
        if (k.isEmpty()) return "No key yet";
        if (wait != null) return wait;
        want.addAll(k);
        return WORKS_HOLD + names(k);
    }

    /** Lift a key after a tap, but not when Walk or Hold started holding it during that tap. */
    private boolean release(int k) {
        synchronized (held) {
            return held.contains(k) ? Helper.ready() : Helper.up(k);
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
                int gen = State.wakeGen();
                if (!State.tapOn) {
                    next = 0;
                    State.idle(gen, 60_000);
                    continue;
                }
                long start = State.now();
                SharedPreferences sp = Prefs.get(ctx);
                boolean raid = State.raidKeys;
                List<Integer> keys = Prefs.keys(sp, raid ? Prefs.RAID_TAP : Prefs.TAP_KEYS);
                int every = Math.max(10, Prefs.num(sp, raid ? Prefs.RAID_TAP_EVERY : Prefs.AT_EVERY, Prefs.D_AT_EVERY));
                int press = Math.max(1, sp.getInt(Prefs.AT_PRESS, Prefs.D_AT_PRESS));
                String wait = keys.isEmpty() ? "No key yet" : blocked();
                if (wait != null) {
                    State.tapStatus = wait;
                    State.idle(gen, 300);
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
                for (int k : now) ok &= Helper.down(k);
                Thread.sleep(press);
                for (int k : now) release(k);
                if (ok && !now.isEmpty()) State.tapCount++;
                long left = every - (State.now() - start);
                if (left > 0) Thread.sleep(left);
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
        if (blocked() != null) return false;
        if (isHeld(code)) {
            State.log(Keys.name(code) + " is held by Walk or Hold, so Enter can't press it");
            return false;
        }
        if (!Helper.down(code)) return false;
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
        if (blocked() != null || isHeld(code) || !Helper.down(code)) return false;
        try {
            Thread.sleep(100);
        } finally {
            release(code);
        }
        return true;
    }
}
