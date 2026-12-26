package com.pzaautomation.keyboard;

import android.content.Context;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * The helper. It does NOT run inside the app: Shizuku starts it in a process of its own, with the rights of "adb shell".
 * Only that process may make a virtual keyboard. The app talks to it through {@link Helper}.
 *
 * The keyboard is made with /dev/uhid, the same way scrcpy does it (--keyboard=uhid): for Android it is a keyboard that was
 * just plugged in. Linux removes it, and lifts all its keys, as soon as this process ends for whatever reason. And this
 * process ends when the app does. So no key can stay pressed.
 *
 * If a phone doesn't allow that, the keys are sent through Android's InputManager instead. (That works too, but if this process
 * crashed then, a key could stay down until it is turned off.)
 */
public final class KeyService extends Binder {

    static final String DESCRIPTOR = "com.pzaautomation.keyboard.KeyService";
    /** Raised whenever this class changes, so Shizuku starts the new one after an update. */
    static final int VERSION = 1;

    static final int HELLO = 1, PLUG = 2, UNPLUG = 3, DOWN = 4, UP = 5, RELEASE = 6, FOCUS = 7;
    /** Shizuku's own number for "stop". */
    private static final int DESTROY = 16777115;

    /** The app this belongs to. Nobody else may press keys. -1 = not known (Shizuku before 13). */
    private final int owner;
    /** Kept, because Android forgets linkToDeath when nobody holds this anymore. */
    private IBinder app;

    /** Used by Shizuku before version 13. */
    public KeyService() { owner = -1; }

    /** Used by Shizuku. */
    public KeyService(Context c) { owner = c.getApplicationInfo().uid; }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == DESTROY) {
            quit();
            return true;
        }
        if (code < HELLO || code > FOCUS) return super.onTransact(code, data, reply, flags);
        data.enforceInterface(DESCRIPTOR);
        if (owner != -1 && Binder.getCallingUid() != owner) throw new SecurityException("not your keyboard");
        String text = "";
        boolean ok = true;
        switch (code) {
            case HELLO:
                app = data.readStrongBinder();
                app.linkToDeath(this::quit, 0); // the app is gone: lift everything and stop
                text = String.valueOf(Process.myUid());
                break;
            case PLUG: text = plug(data.readInt() == 1); break;
            case UNPLUG: unplug(); break;
            case DOWN: ok = key(data.readInt(), true); break;
            case UP: ok = key(data.readInt(), false); break;
            case RELEASE: releaseAll(); break;
            case FOCUS: text = focus(); break;
            default: break;
        }
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(ok ? 1 : 0);
            reply.writeString(text);
        }
        return true;
    }

    private void quit() {
        try { unplug(); } catch (Throwable ignored) { }
        System.exit(0);
    }

    // ================================================================== the keys that are down

    /** Key -> since when. */
    private final Map<Integer, Long> held = new HashMap<>();
    /** Through Android instead of the virtual keyboard. */
    private boolean viaAndroid = false;

    /** Put the key down or lift it. false = that didn't work. */
    private synchronized boolean key(int code, boolean down) {
        if (fd == null && !viaAndroid) return false;
        if (held.containsKey(code) == down) return true;
        try {
            long now = SystemClock.uptimeMillis();
            if (viaAndroid) {
                Long since = held.get(code);
                if (!inject(down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, code, since != null ? since : now)) return false;
            } else {
                int usage = Keys.hid(code);
                if (usage == 0) return false;
                set(usage, down);
                writeReport();
            }
            if (down) held.put(code, now); else held.remove(code);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private synchronized void releaseAll() {
        for (int code : held.keySet().toArray(new Integer[0])) key(code, false);
    }

    // ================================================================== the virtual keyboard

    private static final int UHID_DESTROY = 1, UHID_STOP = 3, UHID_OPEN = 4, UHID_CREATE2 = 11, UHID_INPUT2 = 12;
    private static final int UHID_EVENT_SIZE = 4380, BUS_USB = 3;
    /** Number of ordinary keys (HID usages 0 to 101), as on a normal keyboard. */
    private static final int KEYS = 102;
    /** One byte for Ctrl, Shift, Alt..., then one bit for every other key. */
    static final int REPORT_SIZE = 1 + (KEYS + 7) / 8;

    /**
     * What the keyboard looks like (HID report descriptor). Every key has its own bit, so any number of keys can be down at the
     * same time. (The usual kind can hold 6.)
     */
    static final byte[] DESCRIPTION = bytes(
            0x05, 0x01,             // Generic Desktop
            0x09, 0x06,             // Keyboard
            0xA1, 0x01,             // begin
            0x05, 0x07,             //   key codes
            0x15, 0x00, 0x25, 0x01, //   every value is 0 or 1
            0x75, 0x01,             //   and takes 1 bit
            0x19, 0xE0, 0x29, 0xE7, //   left Ctrl ... right GUI
            0x95, 0x08, 0x81, 0x02, //   8 bits
            0x19, 0x00, 0x29, KEYS - 1, // all other keys
            0x95, KEYS, 0x81, 0x02, //   102 bits
            0x95, REPORT_SIZE * 8 - 8 - KEYS, 0x81, 0x01, // bits that are left over
            0xC0);                  // end

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    /** null = not plugged in. */
    private FileDescriptor fd;
    private boolean opened = false;
    private final byte[] report = new byte[REPORT_SIZE];

    /** The bit of this key in the report. */
    private void set(int usage, boolean down) { set(report, usage, down); }

    static void set(byte[] report, int usage, boolean down) {
        int bit = usage >= 0xE0 ? usage - 0xE0 : 8 + usage;
        if (down) report[bit >> 3] |= (byte) (1 << (bit & 7));
        else report[bit >> 3] &= (byte) ~(1 << (bit & 7));
    }

    static byte[] createMessage(String name) {
        // struct uhid_create2_req: name[128] phys[64] uniq[64] rd_size bus vendor product version country rd_data
        ByteBuffer b = ByteBuffer.allocate(280 + DESCRIPTION.length).order(ByteOrder.nativeOrder());
        b.putInt(UHID_CREATE2);
        b.put(name.getBytes(StandardCharsets.US_ASCII));
        b.position(4 + 128 + 64 + 64);
        b.putShort((short) DESCRIPTION.length).putShort((short) BUS_USB);
        b.putInt(0x1209).putInt(0x0001).putInt(1).putInt(0); // pid.codes, their number for testing
        b.put(DESCRIPTION);
        return b.array();
    }

    static byte[] inputMessage(byte[] report) {
        ByteBuffer b = ByteBuffer.allocate(6 + report.length).order(ByteOrder.nativeOrder());
        b.putInt(UHID_INPUT2).putShort((short) report.length).put(report);
        return b.array();
    }

    private void writeReport() throws ErrnoException, InterruptedIOException {
        byte[] m = inputMessage(report);
        Os.write(fd, m, 0, m.length);
    }

    /**
     * Plug the keyboard in and wait until Android uses it. The answer: "K 180" = it took 180 ms, "K -1" = Android didn't say
     * that it uses it, "A why" = keys go through Android.
     */
    private synchronized String plug(boolean keyboard) {
        if (fd != null || viaAndroid) unplug();
        String why = "switched off";
        if (keyboard) {
            FileDescriptor f = null;
            try {
                f = Os.open("/dev/uhid", OsConstants.O_RDWR, 0);
                byte[] m = createMessage("PZAautomation keyboard");
                long start = SystemClock.uptimeMillis();
                Os.write(f, m, 0, m.length);
                java.util.Arrays.fill(report, (byte) 0);
                opened = false;
                fd = f;
                final FileDescriptor mine = f;
                Thread t = new Thread(() -> listen(mine), "keyboard");
                t.setDaemon(true);
                t.start();
                long until = start + 2000, now;
                while (!opened && fd == mine && (now = SystemClock.uptimeMillis()) < until) wait(until - now);
                if (fd != mine) throw new IOException("Android removed it");
                return "K " + (opened ? SystemClock.uptimeMillis() - start : -1);
            } catch (Exception e) {
                why = String.valueOf(e.getMessage());
                if (f != null && fd == null) close(f);
                fd = null;
            }
        }
        try {
            findInject();
            viaAndroid = true;
            return "A " + why;
        } catch (Exception e) {
            return "X " + why + "; " + e;
        }
    }

    private synchronized void unplug() {
        releaseAll();
        held.clear();
        viaAndroid = false;
        if (fd == null) return;
        // the reader still uses the file, so closing it isn't enough: say that the keyboard is gone. The reader closes it.
        byte[] m = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(UHID_DESTROY).array();
        try { Os.write(fd, m, 0, m.length); } catch (Exception ignored) { }
        fd = null;
        notifyAll();
    }

    private static void close(FileDescriptor f) {
        try { Os.close(f); } catch (ErrnoException ignored) { }
    }

    /** What Linux says about the keyboard: OPEN = Android has found it and listens to it. */
    private void listen(FileDescriptor f) {
        byte[] buf = new byte[UHID_EVENT_SIZE];
        try {
            StructPollfd p = new StructPollfd();
            p.fd = f;
            p.events = (short) OsConstants.POLLIN;
            while (true) {
                synchronized (this) {
                    if (fd != f) break;
                }
                if (Os.poll(new StructPollfd[] { p }, 1000) == 0) continue;
                if (Os.read(f, buf, 0, buf.length) < 4) break;
                int type = ByteBuffer.wrap(buf).order(ByteOrder.nativeOrder()).getInt();
                if (type == UHID_OPEN) {
                    synchronized (this) {
                        opened = true;
                        notifyAll();
                    }
                } else if (type == UHID_STOP) {
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            close(f);
            synchronized (this) {
                if (fd == f) { // not our doing
                    fd = null;
                    held.clear();
                    notifyAll();
                }
            }
        }
    }

    // ================================================================== through Android

    private Object im;
    private Method injectMethod;

    private void findInject() throws Exception {
        if (injectMethod != null) return;
        Exception last = null;
        for (String c : new String[] { "android.hardware.input.InputManagerGlobal", "android.hardware.input.InputManager" }) {
            try {
                Class<?> k = Class.forName(c);
                Object o = k.getMethod("getInstance").invoke(null);
                Method m = k.getMethod("injectInputEvent", InputEvent.class, int.class);
                im = o;
                injectMethod = m;
                return;
            } catch (Exception e) {
                last = e;
            }
        }
        throw last;
    }

    private boolean inject(int action, int code, long downTime) throws Exception {
        KeyEvent e = new KeyEvent(downTime, SystemClock.uptimeMillis(), action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
        return Boolean.TRUE.equals(injectMethod.invoke(im, e, 0)); // 0 = don't wait for the game
    }

    // ================================================================== which window gets the keys

    /**
     * The window that has the input focus, like "com.roblox.client/com.roblox.client.ActivityNativeMain" or
     * "NotificationShade". "" = none right now (between two windows), "?" = can't be read.
     *
     * Asked from the window manager, like "adb shell dumpsys window displays". The line is near the start, and reading stops
     * there, so this costs little.
     */
    private static String focus() {
        try {
            IBinder wm = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
                    .invoke(null, "window");
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor in = pipe[0]) {
                try (ParcelFileDescriptor out = pipe[1]) {
                    wm.dumpAsync(out.getFileDescriptor(), new String[] { "displays" });
                }
                return readFocus(in.getFileDescriptor());
            }
        } catch (Throwable e) {
            return "?";
        }
    }

    private static String readFocus(FileDescriptor in) throws Exception {
        FocusFinder found = new FocusFinder();
        byte[] buf = new byte[8192];
        StructPollfd p = new StructPollfd();
        p.fd = in;
        p.events = (short) OsConstants.POLLIN;
        long until = SystemClock.uptimeMillis() + 1500;
        while (found.answer == null) {
            long left = until - SystemClock.uptimeMillis();
            if (left <= 0 || Os.poll(new StructPollfd[] { p }, (int) left) == 0) return "?";
            int n = Os.read(in, buf, 0, buf.length);
            if (n <= 0) break;
            found.add(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
        }
        return found.answer == null ? "?" : found.answer;
    }

    /** Finds the focused window of the phone's own screen in the window manager's text, which comes in pieces. */
    static final class FocusFinder {
        private static final String DISPLAY = "mDisplayId=", FOCUS = "mCurrentFocus=";
        private final StringBuilder rest = new StringBuilder();
        private int display = 0;
        String answer = null;

        void add(String piece) {
            rest.append(piece);
            int nl;
            while (answer == null && (nl = rest.indexOf("\n")) >= 0) {
                line(rest.substring(0, nl));
                rest.delete(0, nl + 1);
            }
        }

        private void line(String s) {
            // "  Display: mDisplayId=0 (organized)". The copy of the screen that Enter uses is a display too.
            int d = s.contains("Display: ") ? s.indexOf(DISPLAY) : -1;
            if (d >= 0) {
                int i = d + DISPLAY.length(), v = 0;
                while (i < s.length() && Character.isDigit(s.charAt(i))) v = v * 10 + s.charAt(i++) - '0';
                display = v;
            }
            int f = s.indexOf(FOCUS);
            if (f < 0 || display != 0) return;
            // "mCurrentFocus=Window{5c2b1f0 u0 com.roblox.client/com.roblox.client.ActivityNativeMain}" or "=null"
            String w = s.substring(f + FOCUS.length()).trim();
            if (!w.startsWith("Window{")) {
                answer = "";
                return;
            }
            int a = w.indexOf(' '), b = a < 0 ? -1 : w.indexOf(' ', a + 1), end = w.lastIndexOf('}');
            answer = b < 0 ? "?" : w.substring(b + 1, end > b ? end : w.length());
        }
    }
}
