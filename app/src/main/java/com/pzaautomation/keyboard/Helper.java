package com.pzaautomation.keyboard;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.hardware.input.InputManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.view.InputDevice;

import java.util.HashSet;
import java.util.Set;

import rikka.shizuku.Shizuku;

/** The app's side of the helper: starts {@link KeyService} through Shizuku and tells it which keys to press. */
public final class Helper {
    private Helper() { }

    static final String SHIZUKU = "moe.shizuku.privileged.api";
    /** What is still needed. */
    static final int NOT_INSTALLED = 0, NOT_RUNNING = 1, NOT_ALLOWED = 2, STARTING = 3, READY = 4;

    /** Shizuku starts a helper in about a second. After this long it is tried again. */
    private static final long START_MS = 35_000;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context app;
    private static Shizuku.UserServiceArgs args;
    /** The helper sees that this is gone when the app dies, and then lifts all keys. */
    private static final Binder ALIVE = new Binder();

    private static volatile IBinder svc;
    private static volatile boolean plugged = false;
    /** The app screen or the service needs the helper. */
    private static boolean wanted = false;
    private static long startingSince = 0;

    // ------------------------------------------------------------------ starting and stopping (main thread)

    /** Start the helper as soon as Shizuku runs and allows it, and again if it stops. */
    static void connect(Context c) {
        if (app == null) {
            app = c.getApplicationContext();
            args = new Shizuku.UserServiceArgs(new ComponentName(app.getPackageName(), KeyService.class.getName()))
                    .daemon(false).processNameSuffix("keyboard").tag("keyboard").version(KeyService.VERSION);
            Shizuku.addBinderReceivedListenerSticky(Helper::tryConnect);
            Shizuku.addBinderDeadListener(Helper::lost);
            Shizuku.addRequestPermissionResultListener((code, result) -> {
                if (result == PackageManager.PERMISSION_GRANTED) tryConnect();
                else State.log("Shizuku: this app was not allowed");
            });
        }
        wanted = true;
        tryConnect();
    }

    /** Lift all keys, unplug the keyboard and the mouse, and stop the helper. */
    static void disconnect() {
        wanted = false;
        startingSince = 0;
        final boolean had = svc != null;
        new Thread(() -> {
            unplug();
            unplugMouse();
            svc = null;
            State.helperOk = false;
            if (!had) return;
            try {
                Shizuku.unbindUserService(args, conn, true);
            } catch (Throwable ignored) { } // Shizuku itself is gone, and the helper with it
            main.postDelayed(Helper::tryConnect, 500); // it was needed again meanwhile
        }, "helper-stop").start();
    }

    private static boolean running() {
        try {
            return Shizuku.pingBinder() && !Shizuku.isPreV11();
        } catch (Throwable e) {
            return false;
        }
    }

    private static boolean allowed() {
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable e) {
            return false;
        }
    }

    private static void tryConnect() {
        if (!wanted || ok() || !running() || !allowed()) return;
        long now = State.now();
        if (startingSince != 0 && now - startingSince < START_MS) return;
        startingSince = now;
        try {
            Shizuku.bindUserService(args, conn);
        } catch (Throwable e) {
            startingSince = 0;
            State.log("Shizuku could not start the helper: " + e.getMessage());
            return;
        }
        main.postDelayed(Helper::tryConnect, START_MS + 1000); // in case it never answers
    }

    private static final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            startingSince = 0;
            if (!wanted || binder == null || binder == svc) return;
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(KeyService.DESCRIPTOR);
                data.writeStrongBinder(ALIVE);
                binder.transact(KeyService.HELLO, data, reply, 0);
                reply.readException();
                reply.readInt();
                String uid = reply.readString();
                svc = binder;
                plugged = false;
                State.helperOk = true;
                State.log("The helper is ready (" + ("0".equals(uid) ? "root" : "adb shell") + ")");
                State.wake();
                if (State.cursorOn) new Thread(Helper::plugMouse).start(); // it was on before the helper stopped
            } catch (Throwable e) {
                State.log("The helper doesn't answer: " + e);
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            lost();
        }
    };

    /** The helper is gone, and Linux has lifted all its keys. */
    private static void lost() {
        boolean had = svc != null;
        svc = null;
        plugged = false;
        startingSince = 0;
        State.helperOk = false;
        State.wake();
        if (!wanted || !had) return;
        State.log(running() ? "The helper stopped, starting it again" : "Shizuku stopped, so no keys can be pressed. Start it again");
        main.postDelayed(Helper::tryConnect, 1500);
    }

    /** What is still needed before keys can be pressed. */
    static int step(Context c) {
        if (ok()) return READY;
        if (running()) return allowed() ? STARTING : NOT_ALLOWED;
        try {
            c.getPackageManager().getPackageInfo(SHIZUKU, 0);
            return NOT_RUNNING;
        } catch (PackageManager.NameNotFoundException e) {
            return NOT_INSTALLED;
        }
    }

    /** Shizuku's question "Allow ...?". false = it was refused for good, so it has to be allowed inside Shizuku. */
    static boolean askAllowed() {
        try {
            if (Shizuku.shouldShowRequestPermissionRationale()) return false;
            Shizuku.requestPermission(1);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ keys (any thread)

    static boolean ok() { return svc != null; }

    /** The keyboard is plugged in: keys can be pressed right now. */
    static boolean ready() { return svc != null && plugged; }

    private static final class Answer {
        boolean ok = false;
        String text = "";
    }

    private static Answer call(int code, int... values) {
        Answer a = new Answer();
        IBinder b = svc;
        if (b == null) return a;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(KeyService.DESCRIPTOR);
            for (int v : values) data.writeInt(v);
            if (!b.transact(code, data, reply, 0)) return a;
            reply.readException();
            a.ok = reply.readInt() == 1;
            a.text = reply.readString();
        } catch (Throwable e) { // it just stopped (onServiceDisconnected comes too)
            a.ok = false;
        } finally {
            data.recycle();
            reply.recycle();
        }
        return a;
    }

    private static final Object PLUG = new Object();

    /** Longest time to wait until Android has found the keyboard. */
    private static final long LISTED_MS = 4000;
    /** When Android had found the keyboard (State.now). */
    static volatile long pluggedAt = 0;

    /**
     * Plug the keyboard in, if it isn't yet, and wait until Android lists it. A key pressed before that is lost. (1.0 relied on
     * a signal from Linux that comes after a few ms, long before Android listens. Then the first tap on Hold did nothing.)
     */
    static boolean plug() {
        synchronized (PLUG) {
            if (ready()) return true;
            IBinder helper = svc;
            if (helper == null) return false;
            Set<Integer> before = keyboards(); // one that was just unplugged can still be in the list
            long start = State.now();
            Answer a = call(KeyService.PLUG, 0);
            if (!a.ok) {
                if (svc == helper) State.log("This phone doesn't allow the virtual keyboard: " + a.text);
                return false;
            }
            boolean listed = false;
            while (svc == helper && !listed && State.now() - start < LISTED_MS) {
                Set<Integer> now = keyboards();
                now.removeAll(before);
                listed = !now.isEmpty();
                if (!listed) SystemClock.sleep(20);
            }
            if (svc != helper) return false;
            pluggedAt = State.now();
            plugged = true;
            State.log(listed ? "Keyboard plugged in, Android found it after " + (pluggedAt - start) + " ms"
                    : "Keyboard plugged in, but Android doesn't list it");
            return true;
        }
    }

    /** The ids of our keyboard in Android's list of input devices. */
    private static Set<Integer> keyboards() {
        Set<Integer> found = new HashSet<>();
        try {
            InputManager im = app.getSystemService(InputManager.class);
            for (int id : im.getInputDeviceIds()) {
                InputDevice d = im.getInputDevice(id);
                if (d != null && KeyService.NAME.equals(d.getName())) found.add(id);
            }
        } catch (RuntimeException ignored) { }
        return found;
    }

    /** Lift all keys and unplug the keyboard. */
    static void unplug() {
        synchronized (PLUG) {
            if (!plugged) return;
            plugged = false;
            call(KeyService.UNPLUG, 0);
            State.log("Keyboard unplugged");
        }
    }

    static boolean down(int code) {
        if (!ready()) return false;
        boolean ok = call(KeyService.DOWN, code).ok;
        if (!ok && svc != null) broken();
        return ok;
    }

    static boolean up(int code) { return ready() && call(KeyService.UP, code).ok; }

    /** Tap there like a finger (screen position). Returns after about 100 ms. */
    static boolean tap(int x, int y) {
        Answer a = call(KeyService.TAP, x, y);
        if (!a.ok && svc != null) {
            State.log("The tap was refused: " + a.text);
            if (a.text.contains("INJECT_EVENTS")) {
                State.log("Xiaomi: turn on \"USB debugging (Security settings)\" in Developer options, then start Shizuku again");
            }
        }
        return a.ok;
    }

    // ------------------------------------------------------------------ the cursor

    /** Plug the mouse in: Android shows a cursor. false = this phone doesn't allow it (the log says why). */
    static boolean plugMouse() {
        Answer a = call(KeyService.MOUSE_PLUG);
        if (!a.ok && svc != null) State.log("This phone doesn't allow the virtual mouse: " + a.text);
        return a.ok;
    }

    static void unplugMouse() { if (svc != null) call(KeyService.MOUSE_UNPLUG); }

    /** Move the cursor (pixels). Doesn't wait for the helper, so the finger never waits either. */
    static void moveMouse(int dx, int dy) { send(KeyService.MOUSE_MOVE, dx, dy); }

    /** Press or let go of the left mouse button, where the cursor is. */
    static void mouseButton(boolean down) { send(KeyService.MOUSE_BUTTON, down ? 1 : 0); }

    /** Tell the helper something without waiting for an answer. These arrive in the order they were sent. */
    private static void send(int code, int... values) {
        IBinder b = svc;
        if (b == null) return;
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(KeyService.DESCRIPTOR);
            for (int v : values) data.writeInt(v);
            b.transact(code, data, null, IBinder.FLAG_ONEWAY);
        } catch (Throwable ignored) { // it just stopped (onServiceDisconnected comes too)
        } finally {
            data.recycle();
        }
    }

    // ------------------------------------------------------------------

    /** The keyboard is gone although nobody unplugged it: plug it in again. */
    private static void broken() {
        synchronized (PLUG) {
            if (!plugged) return;
            plugged = false;
            State.log("The keyboard doesn't take keys anymore, plugging it in again");
        }
        State.wake();
    }

    /** The window that gets the keys now, see KeyService.focus(). "?" = can't be read. */
    static String focus() {
        Answer a = call(KeyService.FOCUS, 0);
        return a.ok ? a.text : "?";
    }
}
