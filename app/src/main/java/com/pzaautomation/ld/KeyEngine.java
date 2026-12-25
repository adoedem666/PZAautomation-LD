package com.pzaautomation.ld;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Menekan tombol keyboard lewat root helper:
 * - Walk dan Auto hold: tombol ditekan terus (dilepas saat dimatikan, atau di dalam bunker kalau diatur begitu),
 * - Auto tap: tombol diketuk terus setiap N ms (satu per satu atau bersamaan),
 * - Auto Enter Bunker: pressEnter() dipanggil saat tombol Enter Bunker terlihat.
 */
public final class KeyEngine {

    private final Context ctx;
    private volatile boolean running = false;
    private Thread holdThread, tapThread;
    /** Tombol yang sedang ditahan oleh Walk / Auto hold. */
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

    private static String names(List<Integer> keys) {
        StringBuilder sb = new StringBuilder();
        for (int k : keys) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Keys.name(k));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Walk + Auto hold

    private void holdLoop() {
        while (running) {
            try {
                Root.ensure(ctx);
                SharedPreferences sp = Prefs.get(ctx);
                boolean allowed = sp.getBoolean(Prefs.KEEP_INSIDE, true) || !State.inside;
                boolean root = Root.ok();
                Set<Integer> want = new HashSet<>();

                if (State.walkOn) {
                    List<Integer> k = Prefs.keys(sp, Prefs.WALK_KEYS);
                    if (k.isEmpty()) State.walkStatus = "belum ada tombol";
                    else if (!root) State.walkStatus = "root belum siap";
                    else if (!allowed) State.walkStatus = "dilepas (di dalam bunker)";
                    else {
                        want.addAll(k);
                        State.walkStatus = "menahan " + names(k);
                    }
                }
                if (State.holdOn) {
                    List<Integer> k = Prefs.keys(sp, Prefs.HOLD_KEYS);
                    if (k.isEmpty()) State.holdStatus = "belum ada tombol";
                    else if (!root) State.holdStatus = "root belum siap";
                    else if (!allowed) State.holdStatus = "dilepas (di dalam bunker)";
                    else {
                        want.addAll(k);
                        State.holdStatus = "menahan " + names(k);
                    }
                }

                boolean busy;
                synchronized (held) {
                    if (!root) {
                        held.clear(); // helper mati = semua tombol sudah lepas
                    } else {
                        for (int k : new ArrayList<>(held)) {
                            if (!want.contains(k) && Root.up(k)) held.remove(k);
                        }
                        for (int k : want) {
                            if (!held.contains(k) && Root.down(k)) held.add(k);
                        }
                    }
                    busy = !held.isEmpty();
                }
                // cepat bereaksi saat dipakai; saat semua mati tidur lebih lama, nyala / mati membangunkan langsung
                State.pause(busy || State.walkOn || State.holdOn ? 50 : 500);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(ctx, "tahan tombol", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
    }

    /** Lepas setelah ketukan. Tidak dilepas kalau Walk / Auto hold mulai menahannya selama ketukan itu. */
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

    // ------------------------------------------------------------------ Auto tap

    private void tapLoop() {
        int next = 0;
        while (running) {
            try {
                if (!State.tapOn) {
                    next = 0;
                    State.pause(500); // dibangunkan langsung saat Auto tap dinyalakan
                    continue;
                }
                long start = State.now();
                SharedPreferences sp = Prefs.get(ctx);
                List<Integer> keys = Prefs.keys(sp, Prefs.TAP_KEYS);
                int every = Math.max(10, sp.getInt(Prefs.AT_EVERY, Prefs.D_AT_EVERY));
                int press = Math.max(1, sp.getInt(Prefs.AT_PRESS, Prefs.D_AT_PRESS));
                if (keys.isEmpty()) {
                    State.tapStatus = "belum ada tombol";
                    Thread.sleep(300);
                    continue;
                }
                if (!Root.ok()) {
                    State.tapStatus = "root belum siap";
                    Thread.sleep(300);
                    continue;
                }
                List<Integer> now = new ArrayList<>();
                if (sp.getBoolean(Prefs.AT_ALL, false)) {
                    now.addAll(keys);
                    State.tapStatus = "mengetuk " + names(keys) + " bersamaan";
                } else {
                    if (next >= keys.size()) next = 0;
                    now.add(keys.get(next));
                    State.tapStatus = "mengetuk " + Keys.name(keys.get(next)) + (keys.size() > 1 ? " (bergantian)" : "");
                    next++;
                }
                now.removeIf(this::isHeld); // tombol yang sedang ditahan tidak diketuk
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
                CrashLog.note(ctx, "auto tap", e);
                try { Thread.sleep(300); } catch (InterruptedException ie) { break; }
            }
        }
    }

    // ------------------------------------------------------------------ Auto Enter Bunker

    /** Tekan tombol Enter Bunker sekali (memblokir selama pressMs). */
    public boolean pressEnter(int code, int pressMs) throws InterruptedException {
        if (!Root.ok()) return false;
        if (isHeld(code)) {
            State.log("Tombol " + Keys.name(code) + " sedang ditahan Walk / Auto hold, tidak bisa ditekan untuk Enter");
            return false;
        }
        if (!Root.down(code)) return false;
        lastDownAt = State.now();
        Thread.sleep(Math.max(1, pressMs));
        boolean ok = release(code);
        lastUpAt = State.now();
        return ok;
    }

    /** Waktu (State.now) tombol Enter terakhir turun / dilepas: untuk catatan waktu di log. */
    public volatile long lastDownAt, lastUpAt;

    /** Tekan sekali untuk "Tes tombol". */
    public void testKey(int code) {
        new Thread(() -> {
            try {
                if (!Root.ok()) Root.start(ctx);
                if (Root.down(code)) {
                    Thread.sleep(100);
                    Root.up(code);
                    State.log("Tes tombol " + Keys.name(code) + " ditekan");
                }
            } catch (InterruptedException ignored) { }
        }).start();
    }
}
