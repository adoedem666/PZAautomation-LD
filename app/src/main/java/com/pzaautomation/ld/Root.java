package com.pzaautomation.ld;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The connection to RootHelper (which runs as root inside the emulator). Starting it also allows screen capture and drawing
 * over other apps for this app (appops), so Android doesn't ask.
 */
public final class Root {
    private Root() { }

    private static Process proc;
    private static volatile OutputStream os;
    private static volatile long lastFail = 0;
    /** The helper has worked before: only then it is restarted by itself (so the root question doesn't come again and again). */
    private static volatile boolean everOk = false;

    public static boolean ok() { return State.helperOk && os != null; }

    /** Start the root helper (waits until it is ready, at most 20 seconds). Not on the main thread. */
    public static synchronized boolean start(Context c) {
        if (ok()) return true;
        stopQuietly();
        State.helperInfo = "asking for root...";
        try {
            String pkg = c.getPackageName();
            String apk = c.getApplicationInfo().sourceDir;
            proc = Runtime.getRuntime().exec("su");
            os = proc.getOutputStream();
            // one latch per su process, so an old process that stops later can't wake a new start()
            final CountDownLatch ready = new CountDownLatch(1);
            final Process p = proc;
            Thread rd = new Thread(() -> readOut(p, ready), "root-out");
            rd.setDaemon(true);
            rd.start();
            Thread er = new Thread(() -> readErr(p), "root-err");
            er.setDaemon(true);
            er.start();
            Thread w = new Thread(() -> watch(p, ready), "root-watch");
            w.setDaemon(true);
            w.start();
            String cmd = "appops set " + pkg + " PROJECT_MEDIA allow\n"
                    + "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow\n"
                    + "export CLASSPATH='" + apk + "'\n"
                    + "exec app_process /system/bin " + RootHelper.class.getName() + "\n";
            os.write(cmd.getBytes());
            os.flush();
            boolean got = ready.await(20, TimeUnit.SECONDS) && State.helperOk;
            if (got) {
                setMode(Prefs.get(c).getBoolean(Prefs.KEY_DIRECT, true));
                setHotkey(Prefs.get(c));
            } else {
                State.helperInfo = "not available or refused";
                State.log("Root isn't available. Turn on root in LDPlayer's settings and allow it.");
                stopQuietly();
                lastFail = State.now();
            }
            return got;
        } catch (Throwable e) {
            State.helperInfo = "not available";
            State.log("Root failed: " + e.getMessage());
            stopQuietly();
            lastFail = State.now();
            return false;
        }
    }

    /** Restart it when it stopped after it had worked (every 5 seconds at most). */
    public static void ensure(Context c) {
        if (ok() || !everOk || State.now() - lastFail < 5000) return;
        start(c);
    }

    private static void readOut(Process p, CountDownLatch ready) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("READY")) {
                    State.helperOk = true;
                    everOk = true;
                    String[] parts = line.split(" ");
                    String andr = parts.length > 2 ? parts[2] + " (id " + parts[1] + ")" : "?";
                    String evdev = parts.length > 4 && !"-".equals(parts[3]) ? parts[4] + " (" + parts[3] + ")" : "none";
                    directOk = parts.length > 4 && !"-".equals(parts[3]);
                    State.helperInfo = "ready";
                    State.log("Root is ready. Keyboard: " + evdev + ". Through Android: " + andr);
                    ready.countDown();
                } else if (line.startsWith("MODE")) {
                    boolean e = line.endsWith("E");
                    State.helperInfo = "ready, " + (e ? "straight into the keyboard" : "through Android");
                    State.log("Keys are sent " + (e ? "straight into the keyboard" : "through Android"));
                } else if (line.startsWith("AGAIN")) {
                    pressedAgain(line.substring(5).trim());
                } else if (line.equals("ALT")) {
                    State.log("Alt: the keys of Walk and Hold were pressed again");
                } else if (line.equals("HOTKEY")) {
                    MainService s = MainService.instance;
                    if (s != null) s.onHotkey();
                } else if (line.startsWith("LEARNED")) {
                    try {
                        State.learnedKey = Integer.parseInt(line.substring(7).trim());
                    } catch (NumberFormatException ignored) { }
                } else if (line.startsWith("ERR")) {
                    State.log("Root helper: " + line);
                    if (!State.helperOk) ready.countDown();
                }
            }
        } catch (Throwable ignored) { }
    }

    private static long againLogAt = -10_000;

    /** You let go of a key that the app holds, and the helper pressed it again. Logged every 3 seconds at most. */
    private static void pressedAgain(String code) {
        long now = State.now();
        if (now - againLogAt < 3000) return;
        againLogAt = now;
        try {
            State.log("You let go of " + Keys.name(Integer.parseInt(code)) + " on the keyboard, pressed again");
        } catch (NumberFormatException ignored) { }
    }

    private static void readErr(Process p) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream()))) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) {
                if (n++ < 20 && !line.trim().isEmpty()) State.log("root: " + line.trim());
            }
        } catch (Throwable ignored) { }
    }

    private static void watch(Process p, CountDownLatch ready) {
        try {
            p.waitFor();
        } catch (InterruptedException ignored) { }
        // Wake start() FIRST: it holds the lock of Root.class while it waits, so after the synchronized block below a
        // refused su would make it wait the full 20 seconds.
        ready.countDown();
        synchronized (Root.class) {
            if (p == proc) {
                if (State.helperOk) State.log("Root stopped");
                State.helperOk = false;
                State.helperInfo = "stopped";
                os = null;
                proc = null;
                lastFail = State.now();
            }
        }
    }

    private static synchronized boolean send(String line) {
        if (os == null) return false;
        try {
            os.write((line + "\n").getBytes());
            os.flush();
            return true;
        } catch (Throwable e) {
            State.helperOk = false;
            State.helperInfo = "connection lost";
            os = null;
            lastFail = State.now();
            return false;
        }
    }

    /** A keyboard device to write into was found. */
    public static volatile boolean directOk = false;

    /** true = straight into the keyboard device, false = through Android. */
    public static void setMode(boolean direct) {
        if (ok()) send("M " + (direct ? "E" : "A"));
    }

    /** Tell the helper which key is the hotkey. */
    public static void setHotkey(SharedPreferences sp) {
        if (ok()) send("H " + (sp.getBoolean(Prefs.HOTKEY_ON, true) ? Keys.linux(sp.getInt(Prefs.HOTKEY, Prefs.D_HOTKEY)) : 0));
    }

    /** The next key you press is put into State.learnedKey (or stop waiting for it). */
    public static boolean learn(boolean on) { return ok() && send("L " + (on ? 1 : 0)); }

    /** Click there (screen position). */
    public static boolean click(int x, int y) { return ok() && send("C " + x + " " + y); }

    public static boolean down(int code) { return ok() && send("D " + code); }

    /** Press a key that stays down for Walk or Hold: it is pressed again after Alt. */
    public static boolean hold(int code) { return ok() && send("K " + code); }

    public static boolean up(int code) { return ok() && send("U " + code); }

    public static void releaseAll() { if (ok()) send("R"); }

    public static synchronized void stop() {
        releaseAll();
        stopQuietly();
    }

    private static synchronized void stopQuietly() {
        State.helperOk = false;
        try { if (os != null) os.close(); } catch (Throwable ignored) { }
        os = null;
        final Process p = proc;
        proc = null;
        if (p != null) {
            // give the helper time to lift its keys
            new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                try { p.destroy(); } catch (Throwable ignored) { }
            }).start();
        }
    }
}
