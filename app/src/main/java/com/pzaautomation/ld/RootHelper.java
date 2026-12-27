package com.pzaautomation.ld;

import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;

/**
 * A small program that runs as ROOT (through su and app_process), not as part of the app.
 * It reads commands from stdin, one per line:
 *   D <code>   press a key (it stays down until U)
 *   K <code>   the same, for a key that Walk or Hold keeps down
 *   U <code>   lift a key
 *   R          lift all keys
 *   M E|A      how to send keys: E = straight into the keyboard device (/dev/input), A = through Android
 *   C <x> <y>  click there
 *   H <linux>  the hotkey (0 = none) -> answers "HOTKEY" every time you press it
 *   L 1|0      learn: the next key you press is answered with "LEARNED <code>"
 *   P          are you there -> answers "PONG"
 * When stdin closes (the app stopped), it lifts all keys and ends.
 *
 * When you press and release a key that the app holds (W while Walk is on), the game thinks it is up. So this program also
 * reads the keyboards and presses the key again at once (and answers "AGAIN <code>").
 *
 * And when you press or let go of Alt, the game forgets the keys that are down, although nobody lifted them. Then the keys of
 * Walk and Hold are lifted and pressed again (and it answers "ALT").
 */
public final class RootHelper {
    private RootHelper() { }

    // --- way A: through Android (InputManager)
    private static Object im;
    private static Method inject;
    private static int deviceId = KeyCharacterMap.VIRTUAL_KEYBOARD;
    // --- way E: straight into the keyboard device (like a real keyboard)
    private static FileOutputStream ev;
    private static String evPath = "", evName = "";
    private static int evSize = 24;
    /** All keyboard devices: the keys you press yourself come from one of them. */
    private static final List<String> keyboards = new ArrayList<>();

    private static volatile boolean useEv = true;
    /** The keys that are down -> since when. */
    private static final Map<Integer, Long> held = new HashMap<>();
    /** When this program last lifted a key. */
    private static long ownUpAt = -1000;
    /** When this program last pressed a key (Linux code), so its own presses aren't taken for yours. */
    private static final Map<Integer, Long> ownDownAt = new HashMap<>();
    /** The keys that Walk and Hold keep down. */
    private static final Set<Integer> keep = new HashSet<>();

    private static final int ALT_LEFT = 56, ALT_RIGHT = 100;
    /** The game gets this long to deal with Alt before the keys are pressed again (ms). */
    private static final long AFTER_ALT = 80;
    private static final Timer later = new Timer("later", true);
    /** Linux code of the hotkey, 0 = none. */
    private static volatile int hotkey = 0;
    private static long hotkeyAt = -1000;
    private static volatile boolean learning = false;

    public static void main(String[] args) {
        String devName = "?";
        try {
            try { Looper.prepareMainLooper(); } catch (Throwable ignored) { }
            Class<?> imClass = Class.forName("android.hardware.input.InputManager");
            im = imClass.getMethod("getInstance").invoke(null);
            inject = imClass.getMethod("injectInputEvent", InputEvent.class, int.class);
            devName = pickKeyboard();
        } catch (Throwable e) {
            out("ERR android: " + e);
        }
        try {
            openEvdev();
        } catch (Throwable e) {
            out("ERR evdev: " + e);
        }
        if (ev == null && inject == null) {
            out("ERR no way to send keys");
            return;
        }
        useEv = ev != null;
        out("READY " + deviceId + " " + devName + " " + (ev != null ? evPath + " " + evName : "- -"));
        for (String path : keyboards) {
            Thread t = new Thread(() -> watch(path), "watch-" + path);
            t.setDaemon(true);
            t.start();
        }
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    char c = line.charAt(0);
                    if (c == 'P') {
                        out("PONG");
                    } else if (c == 'R') {
                        releaseAll();
                    } else if (c == 'M') {
                        boolean want = line.endsWith("E");
                        if (want != useEv) {
                            releaseAll();
                            useEv = want && ev != null;
                        }
                        out("MODE " + (useEv ? "E" : "A"));
                    } else if (c == 'C') {
                        String[] p = line.split(" ");
                        click(Float.parseFloat(p[1]), Float.parseFloat(p[2]));
                    } else if (c == 'H') {
                        hotkey = Integer.parseInt(line.substring(1).trim());
                    } else if (c == 'L') {
                        learning = line.endsWith("1");
                    } else if (c == 'D' || c == 'K' || c == 'U') {
                        int code = Integer.parseInt(line.substring(1).trim());
                        if (c == 'U') up(code); else down(code, c == 'K');
                    }
                } catch (Throwable e) {
                    out("ERR " + e);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            releaseAll();
        }
    }

    private static synchronized void out(String s) {
        System.out.println(s);
        System.out.flush();
    }

    /** Way A: use the id of a keyboard, so the game takes it for one. */
    private static String pickKeyboard() {
        String fallback = "virtual";
        int fallbackId = KeyCharacterMap.VIRTUAL_KEYBOARD;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC) continue;
            if (!d.isVirtual()) {
                deviceId = id;
                return d.getName().replace(' ', '_');
            }
            fallbackId = id;
            fallback = d.getName().replace(' ', '_');
        }
        deviceId = fallbackId;
        return fallback;
    }

    /**
     * Way E: find the keyboard with the most keys in /proc/bus/input/devices (handler "kbd") and write key events straight
     * into its /dev/input/eventN. Android reads them exactly like a real keyboard.
     */
    private static void openEvdev() throws Exception {
        String bestPath = null, bestName = null;
        int bestBits = -1;
        String name = "", handlers = "", keyBits = "";
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/bus/input/devices"))) {
            String line;
            while (true) {
                line = r.readLine();
                if (line == null || line.trim().isEmpty()) {
                    if (!handlers.isEmpty()) {
                        String evn = null;
                        for (String h : handlers.split(" ")) if (h.startsWith("event")) evn = h;
                        int bits = countBits(keyBits);
                        String n = name.toLowerCase();
                        boolean kbd = (" " + handlers + " ").contains(" kbd ");
                        boolean bad = n.contains("touch") || n.contains("mouse") || n.contains("power") || n.contains("sleep");
                        if (evn != null && kbd && !bad && bits >= 30) keyboards.add("/dev/input/" + evn);
                        if (evn != null && kbd && !bad && bits > bestBits) {
                            bestBits = bits;
                            bestPath = "/dev/input/" + evn;
                            bestName = name;
                        }
                    }
                    name = "";
                    handlers = "";
                    keyBits = "";
                    if (line == null) break;
                    continue;
                }
                if (line.startsWith("N: Name=")) name = line.substring(8).replace("\"", "").trim();
                else if (line.startsWith("H: Handlers=")) handlers = line.substring(12).trim();
                else if (line.startsWith("B: KEY=")) keyBits = line.substring(7).trim();
            }
        }
        if (bestPath == null || bestBits < 30) throw new Exception("no keyboard device found");
        ev = new FileOutputStream(bestPath);
        evPath = bestPath;
        evName = bestName.replace(' ', '_');
        evSize = android.os.Process.is64Bit() ? 24 : 16;
    }

    private static int countBits(String hexWords) {
        int n = 0;
        for (String w : hexWords.split(" ")) {
            try {
                n += Long.bitCount(Long.parseUnsignedLong(w, 16));
            } catch (Exception ignored) { }
        }
        return n;
    }

    /** Two events (key + SYN) in one reused buffer. The time stays 0, the system fills it in. */
    private static byte[] evBuf;
    private static ByteBuffer evBB;

    private static void sendEv(int code, boolean down) throws Exception {
        int lx = Keys.linux(code);
        if (lx <= 0) throw new Exception("key " + code + " has no keyboard code");
        if (evBuf == null) {
            evBuf = new byte[evSize * 2];
            evBB = ByteBuffer.wrap(evBuf).order(ByteOrder.nativeOrder());
        }
        evBB.position(evSize - 8);
        evBB.putShort((short) 1).putShort((short) lx).putInt(down ? 1 : 0); // EV_KEY
        evBB.position(evSize * 2 - 8);
        evBB.putShort((short) 0).putShort((short) 0).putInt(0);            // EV_SYN / SYN_REPORT
        if (down) ownDownAt.put(lx, SystemClock.uptimeMillis());
        // one write, so key and SYN always arrive together
        ev.write(evBuf);
    }

    private static void sendAndroid(int action, int code, long downTime) throws Exception {
        long now = SystemClock.uptimeMillis();
        KeyEvent e = new KeyEvent(downTime, now, action, code, 0, 0, deviceId, Keys.linux(code), 0,
                InputDevice.SOURCE_KEYBOARD);
        inject.invoke(im, e, 0); // 0 = INJECT_INPUT_EVENT_MODE_ASYNC
    }

    // ------------------------------------------------------------------ clicking

    /** Click like "input tap" does: for the game it is a finger, just like a mouse click in LDPlayer. */
    private static void click(float x, float y) throws Exception {
        if (inject == null) throw new Exception("clicking isn't possible");
        int touch = 0;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && d.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                touch = id;
                break;
            }
        }
        final int device = touch;
        final long t = SystemClock.uptimeMillis();
        finger(MotionEvent.ACTION_DOWN, t, x, y, device);
        later.schedule(new TimerTask() {
            @Override public void run() {
                try {
                    finger(MotionEvent.ACTION_UP, t, x, y, device);
                } catch (Throwable e) {
                    out("ERR click: " + e);
                }
            }
        }, 80);
    }

    private static void finger(int action, long downTime, float x, float y, int device) throws Exception {
        MotionEvent e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y,
                action == MotionEvent.ACTION_DOWN ? 1f : 0f, 1f, 0, 1f, 1f, device, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        inject.invoke(im, e, 0);
    }

    // ------------------------------------------------------------------ your keyboard

    /** Read one keyboard. This thread sleeps until a key is pressed or released. */
    private static void watch(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            byte[] b = new byte[evSize * 64];
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.nativeOrder());
            int n;
            while ((n = in.read(b)) > 0) {
                for (int i = 0; i + evSize <= n; i += evSize) {
                    int p = i + evSize - 8; // {type, code, value} are at the end of every event
                    if (bb.getShort(p) == 1) event(bb.getShort(p + 2) & 0xFFFF, bb.getInt(p + 4), path.equals(evPath));
                }
            }
        } catch (Throwable e) {
            out("ERR read " + path + ": " + e);
        }
    }

    /** A key on a keyboard. value: 1 = pressed, 0 = lifted, 2 = repeated. same: the keyboard this program writes into. */
    private static synchronized void event(int linux, int value, boolean same) {
        long now = SystemClock.uptimeMillis();
        if (value == 0) lifted(linux, same);
        if (value > 1) return;
        if (linux == ALT_LEFT || linux == ALT_RIGHT) {
            later.schedule(new TimerTask() {
                @Override public void run() { pressKeptAgain(); }
            }, AFTER_ALT);
        }
        if (value == 0) return;
        Long mine = ownDownAt.get(linux);
        if (same && useEv && mine != null && now - mine < 100) return; // pressed by this program, not by you
        if (learning) {
            int code = Keys.android(linux);
            if (code == 0) return;
            learning = false;
            out("LEARNED " + code);
        } else if (linux == hotkey && now - hotkeyAt > 150) { // (one press can arrive on two keyboards)
            hotkeyAt = now;
            out("HOTKEY");
        }
    }

    /** Lift the keys of Walk and Hold and press them again: the game doesn't know anymore that they are down. */
    private static synchronized void pressKeptAgain() {
        List<Integer> codes = new ArrayList<>();
        // (not Alt itself when Hold presses it: that would start this again and again)
        for (int c : keep) if (held.containsKey(c) && c != KeyEvent.KEYCODE_ALT_LEFT) codes.add(c);
        if (codes.isEmpty()) return;
        try {
            long t = SystemClock.uptimeMillis();
            for (int c : codes) {
                ownUpAt = SystemClock.uptimeMillis();
                if (useEv) sendEv(c, false); else sendAndroid(KeyEvent.ACTION_UP, c, held.get(c));
            }
            SystemClock.sleep(20); // so the game surely sees them up
            for (int c : codes) {
                ownUpAt = SystemClock.uptimeMillis();
                if (useEv) sendEv(c, true); else sendAndroid(KeyEvent.ACTION_DOWN, c, t);
                held.put(c, t);
            }
            out("ALT");
        } catch (Throwable e) {
            out("ERR " + e);
        }
    }

    /**
     * A key went up on a keyboard. When this program lifted it, it isn't in held anymore.
     * same: the keyboard this program writes into, so for the system the key is really up now.
     */
    private static synchronized void lifted(int linux, boolean same) {
        for (int code : held.keySet()) {
            if (Keys.linux(code) != linux) continue;
            try {
                if (!useEv) {
                    sendAndroid(KeyEvent.ACTION_DOWN, code, SystemClock.uptimeMillis());
                } else {
                    if (!same) {
                        ownUpAt = SystemClock.uptimeMillis();
                        sendEv(code, false); // still down on our keyboard, so pressing alone would change nothing
                    }
                    sendEv(code, true); // ignored by the system when it is still down
                }
                // our own lift that is only read now isn't yours
                if (!same || SystemClock.uptimeMillis() - ownUpAt > 50) out("AGAIN " + code);
            } catch (Throwable e) {
                out("ERR " + e);
            }
            return;
        }
    }

    private static synchronized void down(int code, boolean keepIt) throws Exception {
        if (keepIt) keep.add(code);
        if (held.containsKey(code)) return;
        long t = SystemClock.uptimeMillis();
        if (useEv) sendEv(code, true); else sendAndroid(KeyEvent.ACTION_DOWN, code, t);
        held.put(code, t);
    }

    private static synchronized void up(int code) throws Exception {
        Long t = held.remove(code);
        keep.remove(code);
        ownUpAt = SystemClock.uptimeMillis();
        if (useEv) sendEv(code, false);
        else sendAndroid(KeyEvent.ACTION_UP, code, t != null ? t : SystemClock.uptimeMillis());
    }

    private static synchronized void releaseAll() {
        for (int code : new ArrayList<>(held.keySet())) {
            try { up(code); } catch (Throwable ignored) { }
        }
        held.clear();
    }
}
