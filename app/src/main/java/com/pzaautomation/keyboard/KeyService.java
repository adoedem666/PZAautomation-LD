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
 * The cursor is a virtual mouse made the same way. And it can tap once like a finger, for the Raid Again button.
 *
 * (Sending keys through Android's InputManager works without a keyboard, but Roblox ignores those keys.)
 */
public final class KeyService extends Binder {

    static final String DESCRIPTOR = "com.pzaautomation.keyboard.KeyService";
    /** Raised whenever this class changes, so Shizuku starts the new one after an update. */
    static final int VERSION = 4;

    /** What the keyboard is called. The app finds it in Android's list by this name. */
    static final String NAME = "PZAautomation keyboard", MOUSE_NAME = "PZAautomation mouse";

    static final int HELLO = 1, PLUG = 2, UNPLUG = 3, DOWN = 4, UP = 5, RELEASE = 6, FOCUS = 7, TAP = 8;
    static final int MOUSE_PLUG = 9, MOUSE_UNPLUG = 10, MOUSE_MOVE = 11, MOUSE_BUTTON = 12;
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
        if (code < HELLO || code > MOUSE_BUTTON) return super.onTransact(code, data, reply, flags);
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
            case MOUSE_PLUG:
                text = plugMouse();
                ok = text.isEmpty();
                break;
            case MOUSE_UNPLUG: unplugMouse(); break;
            case MOUSE_MOVE: ok = moveMouse(data.readInt(), data.readInt()); break;
            case MOUSE_BUTTON: ok = mouseButton(data.readInt() != 0); break;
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
        try { unplugMouse(); } catch (Throwable ignored) { }
        System.exit(0);
    }

    // ================================================================== the keys that are down

    private final Set<Integer> held = new HashSet<>();

    /** Put the key down or lift it. false = that didn't work. */
    private synchronized boolean key(int code, boolean down) {
        if (keyboard == null) return false;
        if (held.contains(code) == down) return true;
        int usage = Keys.hid(code);
        if (usage == 0) return false;
        set(report, usage, down);
        if (!keyboard.send(report)) return false;
        if (down) held.add(code); else held.remove(code);
        return true;
    }

    private synchronized void releaseAll() {
        for (int code : held.toArray(new Integer[0])) key(code, false);
    }

    // ================================================================== the virtual keyboard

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
    private Device keyboard;
    private final byte[] report = new byte[REPORT_SIZE];

    /** The bit of this key in the report. */
    static void set(byte[] report, int usage, boolean down) {
        int bit = usage >= 0xE0 ? usage - 0xE0 : 8 + usage;
        if (down) report[bit >> 3] |= (byte) (1 << (bit & 7));
        else report[bit >> 3] &= (byte) ~(1 << (bit & 7));
    }

    /** Plug the keyboard in. Android needs a moment to find it: see Helper.plug(). Returns "" or why it isn't possible. */
    private synchronized String plug() {
        unplug();
        Device d = new Device();
        String why = d.plug(NAME, 1, DESCRIPTION);
        if (!why.isEmpty()) return why;
        Arrays.fill(report, (byte) 0);
        keyboard = d;
        return "";
    }

    private synchronized void unplug() {
        releaseAll();
        held.clear();
        if (keyboard != null) keyboard.unplug();
        keyboard = null;
    }

    /** Linux removed a device, and that was not our doing. */
    private synchronized void gone(Device d) {
        if (keyboard == d) {
            keyboard = null;
            held.clear();
        }
        if (mouse == d) mouse = null;
    }

    // ================================================================== the virtual mouse (the cursor)

    /** One byte for the buttons, then how far it moved: x and y, 2 bytes each. */
    static final int MOUSE_REPORT_SIZE = 5;

    static final byte[] MOUSE_DESCRIPTION = bytes(
            0x05, 0x01,             // Generic Desktop
            0x09, 0x02,             // Mouse
            0xA1, 0x01,             // begin
            0x09, 0x01,             //   pointer
            0xA1, 0x00,             //   begin
            0x05, 0x09,             //     buttons
            0x19, 0x01, 0x29, 0x03, //     left, right, middle
            0x15, 0x00, 0x25, 0x01, //     0 or 1
            0x95, 0x03, 0x75, 0x01, 0x81, 0x02, // 3 bits
            0x95, 0x01, 0x75, 0x05, 0x81, 0x01, // 5 bits that are left over
            0x05, 0x01,             //     Generic Desktop
            0x09, 0x30, 0x09, 0x31, //     x and y
            0x16, 0x01, 0x80, 0x26, 0xFF, 0x7F, // -32767 to 32767
            0x75, 0x10, 0x95, 0x02, 0x81, 0x06, // 2 numbers of 16 bits: how far it moved
            0xC0, 0xC0);            // end

    private Device mouse;
    private boolean pressed = false;

    static byte[] mouseReport(boolean left, int dx, int dy) {
        return bytes(left ? 1 : 0, dx & 0xFF, dx >> 8 & 0xFF, dy & 0xFF, dy >> 8 & 0xFF);
    }

    private synchronized String plugMouse() {
        unplugMouse();
        Device d = new Device();
        String why = d.plug(MOUSE_NAME, 2, MOUSE_DESCRIPTION);
        if (why.isEmpty()) mouse = d;
        return why;
    }

    private synchronized void unplugMouse() {
        if (mouse == null) return;
        if (pressed) mouse.send(mouseReport(false, 0, 0));
        pressed = false;
        mouse.unplug();
        mouse = null;
    }

    private synchronized boolean moveMouse(int dx, int dy) {
        dx = Math.max(-32767, Math.min(32767, dx));
        dy = Math.max(-32767, Math.min(32767, dy));
        return mouse != null && mouse.send(mouseReport(pressed, dx, dy));
    }

    private synchronized boolean mouseButton(boolean down) {
        if (mouse == null) return false;
        if (pressed == down) return true;
        if (!mouse.send(mouseReport(down, 0, 0))) return false;
        pressed = down;
        return true;
    }

    // ================================================================== a virtual USB device (/dev/uhid)

    private static final int UHID_DESTROY = 1, UHID_STOP = 3, UHID_CREATE2 = 11, UHID_INPUT2 = 12;
    private static final int UHID_EVENT_SIZE = 4380, BUS_USB = 3;

    static byte[] createMessage(String name, int product, byte[] description) {
        // struct uhid_create2_req: name[128] phys[64] uniq[64] rd_size bus vendor product version country rd_data
        ByteBuffer b = ByteBuffer.allocate(280 + description.length).order(ByteOrder.nativeOrder());
        b.putInt(UHID_CREATE2);
        b.put(name.getBytes(StandardCharsets.US_ASCII));
        b.position(4 + 128 + 64 + 64);
        b.putShort((short) description.length).putShort((short) BUS_USB);
        b.putInt(0x1209).putInt(product).putInt(1).putInt(0); // pid.codes, their numbers for testing
        b.put(description);
        return b.array();
    }

    static byte[] inputMessage(byte[] report) {
        ByteBuffer b = ByteBuffer.allocate(6 + report.length).order(ByteOrder.nativeOrder());
        b.putInt(UHID_INPUT2).putShort((short) report.length).put(report);
        return b.array();
    }

    /** Used with the KeyService locked, except listen(). */
    private final class Device {
        private volatile FileDescriptor fd;

        /** "" or why it isn't possible. */
        String plug(String name, int product, byte[] description) {
            FileDescriptor f = null;
            try {
                f = Os.open("/dev/uhid", OsConstants.O_RDWR, 0);
                byte[] m = createMessage(name, product, description);
                Os.write(f, m, 0, m.length);
            } catch (Exception e) {
                if (f != null) close(f);
                return String.valueOf(e.getMessage());
            }
            fd = f;
            final FileDescriptor mine = f;
            Thread t = new Thread(() -> listen(mine), product == 1 ? "keyboard" : "mouse");
            t.setDaemon(true);
            t.start();
            return "";
        }

        boolean send(byte[] report) {
            FileDescriptor f = fd;
            if (f == null) return false;
            try {
                byte[] m = inputMessage(report);
                Os.write(f, m, 0, m.length);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        void unplug() {
            FileDescriptor f = fd;
            if (f == null) return;
            // the reader still uses the file, so closing it isn't enough: say that the device is gone. The reader closes it.
            byte[] m = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(UHID_DESTROY).array();
            try { Os.write(f, m, 0, m.length); } catch (Exception ignored) { }
            fd = null;
        }

        /** Reads what Linux says about the device, until it is gone. */
        private void listen(FileDescriptor f) {
            byte[] buf = new byte[UHID_EVENT_SIZE];
            try {
                StructPollfd p = new StructPollfd();
                p.fd = f;
                p.events = (short) OsConstants.POLLIN;
                while (fd == f) {
                    if (Os.poll(new StructPollfd[] { p }, 1000) == 0) continue;
                    if (Os.read(f, buf, 0, buf.length) < 4) break;
                    int type = ByteBuffer.wrap(buf).order(ByteOrder.nativeOrder()).getInt();
                    // (UHID_OPEN is no sign that Android uses the device: parts of Linux open it within a few ms)
                    if (type == UHID_STOP) break;
                }
            } catch (Exception ignored) {
            } finally {
                synchronized (KeyService.this) { // (nobody may write into it anymore when it is closed)
                    boolean ours = fd == null;
                    fd = null;
                    close(f);
                    if (!ours) gone(this);
                }
            }
        }
    }

    private static void close(FileDescriptor f) {
        try { Os.close(f); } catch (ErrnoException ignored) { }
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
