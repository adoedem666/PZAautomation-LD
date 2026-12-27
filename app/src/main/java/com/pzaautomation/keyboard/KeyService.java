package com.pzaautomation.keyboard;

import android.content.Context;
import android.hardware.input.InputManager;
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
import android.view.MotionEvent;

import java.io.FileDescriptor;
import java.io.InterruptedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The helper. It does NOT run inside the app: Shizuku starts it in a process of its own, with the rights of "adb shell".
 * Only that process may make a virtual keyboard. The app talks to it through {@link Helper}.
 *
 * The keyboard is made with /dev/uhid, the same way scrcpy does it (--keyboard=uhid): for Android it is a keyboard that was
 * just plugged in. Linux removes it, and lifts all its keys, as soon as this process ends for whatever reason. And this
 * process ends when the app does. So no key can stay pressed.
 *
 * It can also tap once like a finger, for the Raid Again button.
 *
 * (Sending keys through Android's InputManager works without a keyboard, but Roblox ignores those keys.)
 */
public final class KeyService extends Binder {

    static final String DESCRIPTOR = "com.pzaautomation.keyboard.KeyService";
    /** Raised whenever this class changes, so Shizuku starts the new one after an update. */
    static final int VERSION = 3;

    /** What the keyboard is called. The app finds it in Android's list by this name. */
    static final String NAME = "PZAautomation keyboard";

    static final int HELLO = 1, PLUG = 2, UNPLUG = 3, DOWN = 4, UP = 5, RELEASE = 6, FOCUS = 7, TAP = 8;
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
        if (code < HELLO || code > TAP) return super.onTransact(code, data, reply, flags);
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
            case PLUG:
                text = plug();
                ok = text.isEmpty();
                break;
            case UNPLUG: unplug(); break;
            case DOWN: ok = key(data.readInt(), true); break;
            case UP: ok = key(data.readInt(), false); break;
            case RELEASE: releaseAll(); break;
            case FOCUS: text = focus(); break;
            case TAP:
                text = tap(data.readInt(), data.readInt());
                ok = text.isEmpty();
                break;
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

    private final Set<Integer> held = new HashSet<>();

    /** Put the key down or lift it. false = that didn't work. */
    private synchronized boolean key(int code, boolean down) {
        if (fd == null) return false;
        if (held.contains(code) == down) return true;
        int usage = Keys.hid(code);
        if (usage == 0) return false;
        set(report, usage, down);
        try {
            writeReport();
        } catch (Exception e) {
            return false;
        }
        if (down) held.add(code); else held.remove(code);
        return true;
    }

    private synchronized void releaseAll() {
        for (int code : held.toArray(new Integer[0])) key(code, false);
    }

    // ================================================================== the virtual keyboard

    private static final int UHID_DESTROY = 1, UHID_STOP = 3, UHID_CREATE2 = 11, UHID_INPUT2 = 12;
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
    private final byte[] report = new byte[REPORT_SIZE];

    /** The bit of this key in the report. */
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

    /** Plug the keyboard in. Android needs a moment to find it: see Helper.plug(). Returns "" or why it isn't possible. */
    private synchronized String plug() {
        unplug();
        FileDescriptor f = null;
        try {
            f = Os.open("/dev/uhid", OsConstants.O_RDWR, 0);
            byte[] m = createMessage(NAME);
            Os.write(f, m, 0, m.length);
        } catch (Exception e) {
            if (f != null) close(f);
            return String.valueOf(e.getMessage());
        }
        Arrays.fill(report, (byte) 0);
        fd = f;
        final FileDescriptor mine = f;
        Thread t = new Thread(() -> listen(mine), "keyboard");
        t.setDaemon(true);
        t.start();
        return "";
    }

    private synchronized void unplug() {
        releaseAll();
        held.clear();
        if (fd == null) return;
        // the reader still uses the file, so closing it isn't enough: say that the keyboard is gone. The reader closes it.
        byte[] m = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(UHID_DESTROY).array();
        try { Os.write(fd, m, 0, m.length); } catch (Exception ignored) { }
        fd = null;
    }

    private static void close(FileDescriptor f) {
        try { Os.close(f); } catch (ErrnoException ignored) { }
    }

    /** Reads what Linux says about the keyboard, until it is gone. */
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
                // (UHID_OPEN is no sign that Android uses the keyboard: parts of Linux open it within a few ms)
                if (type == UHID_STOP) break;
            }
        } catch (Exception ignored) {
        } finally {
            close(f);
            synchronized (this) {
                if (fd == f) { // not our doing
                    fd = null;
                    held.clear();
                }
            }
        }
    }

    // ================================================================== a tap

    /** How long the tap presses (ms). */
    private static final int TAP_MS = 80;

    /** Tap there like a finger (screen position). "" = done, or why it didn't work. */
    private static String tap(int x, int y) {
        try {
            Object im;
            Method inject;
            try { // since Android 14
                Class<?> c = Class.forName("android.hardware.input.InputManagerGlobal");
                im = c.getMethod("getInstance").invoke(null);
                inject = c.getMethod("injectInputEvent", InputEvent.class, int.class);
            } catch (ReflectiveOperationException e) {
                im = InputManager.class.getMethod("getInstance").invoke(null);
                inject = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);
            }
            long t = SystemClock.uptimeMillis();
            if (!finger(im, inject, MotionEvent.ACTION_DOWN, t, x, y)) return "Android refused it";
            SystemClock.sleep(TAP_MS);
            finger(im, inject, MotionEvent.ACTION_UP, t, x, y);
            return "";
        } catch (Throwable e) {
            Throwable why = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            if (why instanceof SecurityException) return String.valueOf(why.getMessage());
            return tapCommand(x, y, why);
        }
    }

    private static boolean finger(Object im, Method inject, int action, long downTime, int x, int y) throws Exception {
        MotionEvent e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y,
                action == MotionEvent.ACTION_DOWN ? 1f : 0f, 1f, 0, 1f, 1f, 0, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            return Boolean.TRUE.equals(inject.invoke(im, e, 0));
        } finally {
            e.recycle();
        }
    }

    /** The slower way, with Android's own command: "input swipe" from the spot to the same spot is a tap that lasts a moment. */
    private static String tapCommand(int x, int y, Throwable why) {
        try {
            String px = String.valueOf(x), py = String.valueOf(y);
            java.lang.Process p = new ProcessBuilder("/system/bin/input", "swipe", px, py, px, py, String.valueOf(TAP_MS))
                    .redirectErrorStream(true).start();
            p.getOutputStream().close();
            if (!p.waitFor(5, TimeUnit.SECONDS)) {
                p.destroy();
                return "no answer";
            }
            return p.exitValue() == 0 ? "" : "input ended with " + p.exitValue() + " (" + why + ")";
        } catch (Exception e) {
            return e + " (" + why + ")";
        }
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
