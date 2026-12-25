package com.pzaautomation.ld;

import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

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
import java.util.List;
import java.util.Map;

/**
 * A small program that runs as ROOT (through su and app_process), not as part of the app.
 * It reads commands from stdin, one per line:
 *   D <code>   press a key (it stays down until U)
 *   U <code>   lift a key
 *   R          lift all keys
 *   M E|A      how to send keys: E = straight into the keyboard device (/dev/input), A = through Android
 *   P          are you there -> answers "PONG"
 * When stdin closes (the app stopped), it lifts all keys and ends.
 *
 * When you press and release a key that the app holds (W while Walk is on), the game thinks it is up. So this program also
 * reads the keyboards and presses the key again at once (and answers "AGAIN <code>").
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
                    } else if (c == 'D' || c == 'U') {
                        int code = Integer.parseInt(line.substring(1).trim());
                        if (c == 'D') down(code); else up(code);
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
        // one write, so key and SYN always arrive together
        ev.write(evBuf);
    }

    private static void sendAndroid(int action, int code, long downTime) throws Exception {
        long now = SystemClock.uptimeMillis();
        KeyEvent e = new KeyEvent(downTime, now, action, code, 0, 0, deviceId, Keys.linux(code), 0,
                InputDevice.SOURCE_KEYBOARD);
        inject.invoke(im, e, 0); // 0 = INJECT_INPUT_EVENT_MODE_ASYNC
    }

    /** Read one keyboard. This thread sleeps until a key is pressed or released. */
    private static void watch(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            byte[] b = new byte[evSize * 64];
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.nativeOrder());
            int n;
            while ((n = in.read(b)) > 0) {
                for (int i = 0; i + evSize <= n; i += evSize) {
                    int p = i + evSize - 8; // {type, code, value} are at the end of every event
                    if (bb.getShort(p) == 1 && bb.getInt(p + 4) == 0) lifted(bb.getShort(p + 2) & 0xFFFF, path.equals(evPath));
                }
            }
        } catch (Throwable e) {
            out("ERR read " + path + ": " + e);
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

    private static synchronized void down(int code) throws Exception {
        if (held.containsKey(code)) return;
        long t = SystemClock.uptimeMillis();
        if (useEv) sendEv(code, true); else sendAndroid(KeyEvent.ACTION_DOWN, code, t);
        held.put(code, t);
    }

    private static synchronized void up(int code) throws Exception {
        Long t = held.remove(code);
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
