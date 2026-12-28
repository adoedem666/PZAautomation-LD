package com.pzaautomation.keyboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The main service (in the foreground, with a notification):
 * - the helper and KeyEngine (Walk, Hold, Tap),
 * - a small copy of the screen and Enter: press F when the picked colour shows up under E,
 * - Raid mode (RaidEngine), and looking for the Raid Again button under R,
 * - the panel, the small bar, the key chooser and the markers E and R.
 */
public class MainService extends Service {

    public static final String EXTRA_CODE = "code", EXTRA_DATA = "data", EXTRA_START_ENTER = "start_enter",
            EXTRA_START_RAID = "start_raid";
    public static final String ACTION_STOP = "com.pzaautomation.keyboard.STOP";
    public static final String ACTION_SHOW = "com.pzaautomation.keyboard.SHOW";
    private static final String CHANNEL = "main";
    /** Longest side of the copy of the screen. Colours need little detail, and copying is the heaviest thing the app does. */
    private static final int MAX_SIDE = 480;
    /** Size of the spot (dp). The marker E has a window of about this size. */
    private static final int SPOT_DP = 10;
    /** This much of the spot must have the picked colour (percent). */
    static final int NEED_PCT = 60;
    /** How far red, green and blue may each be from the picked colour. */
    private static final int NEAR = 40;
    /** Press again only after this many NEW pictures that still show the colour. */
    private static final int FRESH_PICTURES = 2;
    /**
     * The colour is gone when this many pictures in a row don't show it, for at least this long. One picture can be a
     * flicker, and a second F would take you out of the bunker again.
     */
    private static final int GONE_PICTURES = 2, GONE_MS = 100;
    /** Pictures from this soon after a press can't mean "gone": the game needs longer than this to let you in. */
    private static final int AFTER_PRESS_MS = 200;
    /** After this many presses without the colour ever going away, E is probably not on the button. */
    private static final int STUCK_PRESSES = 5;
    private static final String SET_E = "Enter Bunker spot";
    /** Time between two looks at Raid Again (ms). Its screen stays for half a minute, so there is no hurry. */
    private static final int AGAIN_EVERY = 400;

    public static volatile MainService instance;

    final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private KeyEngine keys;
    private RaidEngine raid;
    private volatile boolean alive = false;

    // ================================================================== start and stop

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displayListener, main);
        Prefs.get(this).registerOnSharedPreferenceChangeListener(prefListener);
        instance = this;
        alive = true;
        frameThread = new android.os.HandlerThread("frames");
        frameThread.start();
        frameHandler = new Handler(frameThread.getLooper());
        keys = new KeyEngine(this);
        keys.start();
        raid = new RaidEngine(this, keys);
        raid.start();
        engine = new Thread(this::engineLoop, "enter-bunker");
        engine.setDaemon(true);
        engine.start();
        Helper.connect(this);
        State.log("PZAautomationKeyboard started");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground(intent != null && intent.hasExtra(EXTRA_DATA));
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopEverything();
            return START_NOT_STICKY;
        }
        if (intent != null && intent.hasExtra(EXTRA_DATA) && projection == null) {
            startCapture(intent);
        }
        if (intent != null && intent.getBooleanExtra(EXTRA_START_ENTER, false) && State.capturing) {
            State.setEnter(true);
        }
        setAsking(false);
        if (intent != null && intent.getBooleanExtra(EXTRA_START_RAID, false) && State.capturing
                && Prefs.get(this).getBoolean(Prefs.RAID_MODE, false)) {
            State.setRaid(true);
        }
        // (not after you answered the question, or the small bar would open into the big panel)
        if (panel == null || intent == null || !intent.hasExtra(EXTRA_DATA)) showPanel();
        return START_NOT_STICKY;
    }

    private void startAsForeground(boolean withCapture) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "PZAautomationKeyboard", NotificationManager.IMPORTANCE_LOW));
        PendingIntent piPanel = PendingIntent.getService(this, 1,
                new Intent(this, MainService.class).setAction(ACTION_SHOW),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent piStop = PendingIntent.getService(this, 2,
                new Intent(this, MainService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Icon ic = Icon.createWithResource(this, android.R.drawable.ic_menu_view);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("PZAautomationKeyboard is running")
                .setContentText("Tap to show the panel")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .setContentIntent(piPanel)
                .addAction(new Notification.Action.Builder(ic, "Show panel", piPanel).build())
                .addAction(new Notification.Action.Builder(ic, "Stop everything", piStop).build())
                .build();
        // Android 14 and up: "copies the screen" may only be said once you allowed it. Without it this is the "special use" kind.
        boolean capture = withCapture || projection != null;
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    | (capture ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION : 0));
        } else if (capture) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    /** Turn everything off, lift the keys, close the panel, stop the service. */
    public void stopEverything() {
        State.stopAll();
        State.setCursor(false);
        main.post(this::removeAllOverlays);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        alive = false;
        State.stopAll();
        State.setCursor(false);
        try {
            ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displayListener);
            Prefs.get(this).unregisterOnSharedPreferenceChangeListener(prefListener);
        } catch (Exception ignored) { }
        if (engine != null) engine.interrupt();
        if (raid != null) raid.stop();
        if (keys != null) keys.stop();
        Helper.disconnect();
        stopCapture();
        if (frameThread != null) frameThread.quitSafely();
        main.post(this::removeAllOverlays);
        instance = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        State.log("PZAautomationKeyboard stopped");
        super.onDestroy();
    }

    void toast(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    private void toastShort(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show());
    }

    // ================================================================== copying the screen

    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private Thread engine;
    private int realW, realH, capW, capH, dpi;
    /** The spot in the capture reaches this far from its middle (pixels). */
    private int spotHalf = 2;
    private boolean paused = false;

    private void startCapture(Intent intent) {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            projection = mpm.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data);
            if (projection == null) return;
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() {
                    main.post(() -> {
                        stopCapture();
                        State.log("Screen capture stopped");
                        if (alive) startAsForeground(false);
                        if (State.raidOn) {
                            State.setRaid(false);
                            toast("Screen capture stopped, so Raid is off now.");
                        } else if (State.enterOn) {
                            State.setEnter(false);
                            toast("Screen capture stopped, so Enter is off now.");
                        }
                    });
                }
            }, main);
            synchronized (this) {
                computeSizes();
                reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
                reader.setOnImageAvailableListener(frameListener, frameHandler);
                vd = projection.createVirtualDisplay("pza-keyboard", capW, capH, dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
                paused = false;
            }
            State.capturing = true;
            State.log("Screen capture on");
            State.wake();
        } catch (Exception e) {
            State.log("Screen capture failed: " + e.getMessage());
            toast("Screen capture could not start: " + e.getMessage());
            stopCapture();
        }
    }

    private synchronized void stopCapture() {
        State.capturing = false;
        try { if (vd != null) vd.release(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        vd = null;
        reader = null;
        projection = null;
    }

    // The screen size is remembered. Read again when the display changed.
    private final Object sizeLock = new Object();
    private int dispW, dispH;
    private volatile boolean displayChanged = true;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) { }
        @Override public void onDisplayChanged(int id) {
            if (id == Display.DEFAULT_DISPLAY) displayChanged = true;
        }
    };

    private void readDisplay() {
        synchronized (sizeLock) {
            if (!displayChanged && dispW > 0) return;
            displayChanged = false; // before reading, so a change during reading is noticed next time
            DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
            Point p = new Point();
            dm.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(p);
            dispW = p.x;
            dispH = p.y;
        }
    }

    Point realSize() {
        readDisplay();
        synchronized (sizeLock) {
            return new Point(dispW, dispH);
        }
    }

    private void computeSizes() {
        Point p = realSize();
        realW = p.x;
        realH = p.y;
        float s = Math.min(1f, (float) MAX_SIDE / Math.max(realW, realH));
        capW = Math.max(2, (Math.round(realW * s) / 2) * 2);
        capH = Math.max(2, (Math.round(realH * s) / 2) * 2);
        dpi = Math.max(80, Math.round(getResources().getDisplayMetrics().densityDpi * s));
        spotHalf = Math.max(2, Math.round((dp(SPOT_DP) * s - 1) / 2));
    }

    private synchronized void checkSize() {
        if (vd == null) return;
        readDisplay();
        int w, h;
        synchronized (sizeLock) {
            w = dispW;
            h = dispH;
        }
        if (w == realW && h == realH) return;
        computeSizes();
        ImageReader old = reader;
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(frameListener, frameHandler);
        vd.resize(capW, capH, dpi);
        vd.setSurface(paused ? null : reader.getSurface());
        try { old.close(); } catch (Exception ignored) { }
    }

    private synchronized void setPaused(boolean p) {
        if (p == paused || vd == null || reader == null) return;
        paused = p;
        try { vd.setSurface(p ? null : reader.getSurface()); } catch (Exception ignored) { }
        if (!p) {
            try {
                Image old = reader.acquireLatestImage();
                if (old != null) old.close();
            } catch (Exception ignored) { }
        }
    }

    // a new picture from the screen wakes the engine right away
    private final Object frameLock = new Object();
    private boolean frameReady = false;
    private android.os.HandlerThread frameThread;
    private Handler frameHandler;
    private final ImageReader.OnImageAvailableListener frameListener = r -> {
        synchronized (frameLock) {
            frameReady = true;
            frameLock.notifyAll();
        }
    };

    /** Wait for a new picture, at most ms. */
    private void waitFrame(long ms) throws InterruptedException {
        synchronized (frameLock) {
            if (!frameReady) frameLock.wait(ms);
            frameReady = false;
        }
    }

    private Image acquire() {
        ImageReader r;
        synchronized (this) { r = reader; }
        if (r == null) return null;
        try {
            return r.acquireLatestImage();
        } catch (Exception e) {
            return null;
        }
    }

    // ================================================================== settings for the engine

    /** The settings the engine needs for every picture. Only read again when a setting changed. */
    private static final class Cfg {
        int version;
        int checkMs, waitMs, pressMs, retryMs, key;
        boolean flip;
        Watched enter, again;
    }

    /** A spot (E or R) with its settings. */
    private static final class Watched {
        final int[] at; // {x, y} on the screen, null = not placed
        final int sw, sh, color;

        Watched(SharedPreferences sp, Prefs.Spot s) {
            at = s.at(sp);
            sw = sp.getInt(s.sw, -1);
            sh = sp.getInt(s.sh, -1);
            color = s.colorOf(sp);
        }
    }

    private volatile Cfg cfg;
    private volatile int cfgVersion = 0;
    // kept in a field: SharedPreferences only holds listeners weakly
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (p, k) -> cfgVersion++;

    private Cfg cfg() {
        int v = cfgVersion; // read before loading, so a change during loading makes it load again
        Cfg c = cfg;
        if (c != null && c.version == v) return c;
        SharedPreferences sp = Prefs.get(this);
        c = new Cfg();
        c.version = v;
        c.checkMs = Math.max(0, sp.getInt(Prefs.CHECK_MS, Prefs.D_CHECK_MS));
        c.waitMs = Math.max(0, sp.getInt(Prefs.ENTER_WAIT, Prefs.D_ENTER_WAIT));
        c.pressMs = Math.max(1, sp.getInt(Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS));
        c.retryMs = Math.max(400, sp.getInt(Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY));
        c.key = sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY);
        c.flip = sp.getBoolean(Prefs.FLIP, false);
        c.enter = new Watched(sp, Prefs.E);
        c.again = new Watched(sp, Prefs.R);
        cfg = c;
        return c;
    }

    // ================================================================== the spot under E or R

    private final Rect spotRect = new Rect(), againRect = new Rect(); // reused (engine thread only)

    /** The spot in the capture (written into r), or null when its marker isn't placed for this screen size. */
    private Rect spotInCapture(Watched w, Rect r) {
        if (w.at == null || w.sw != realW || w.sh != realH) return null;
        int x = Math.round((w.at[0] + 0.5f) * capW / realW - 0.5f), y = Math.round((w.at[1] + 0.5f) * capH / realH - 0.5f);
        r.set(x - spotHalf, y - spotHalf, x + spotHalf + 1, y + spotHalf + 1);
        return r.intersect(0, 0, capW, capH) ? r : null;
    }

    private int[] px = new int[0];

    /** The colours of one part of the picture (0xRRGGBB). The result is reused. */
    private int[] read(Image img, Rect in, boolean flip) {
        int w = img.getWidth(), h = img.getHeight(), cw = in.width(), ch = in.height();
        if (px.length < cw * ch) px = new int[cw * ch];
        Image.Plane pl = img.getPlanes()[0];
        ByteBuffer buf = pl.getBuffer();
        int rs = pl.getRowStride(), ps = pl.getPixelStride();
        for (int y = 0, i = 0; y < ch; y++) {
            int sy = in.top + y, row = (flip ? h - 1 - sy : sy) * rs;
            for (int x = 0; x < cw; x++) {
                int sx = in.left + x, o = row + (flip ? w - 1 - sx : sx) * ps;
                px[i++] = (buf.get(o) & 0xFF) << 16 | (buf.get(o + 1) & 0xFF) << 8 | buf.get(o + 2) & 0xFF;
            }
        }
        return px;
    }

    private static boolean near(int a, int b) {
        return Math.abs((a >> 16) - (b >> 16)) <= NEAR && Math.abs((a >> 8 & 0xFF) - (b >> 8 & 0xFF)) <= NEAR
                && Math.abs((a & 0xFF) - (b & 0xFF)) <= NEAR;
    }

    /** How much of p[0..n) has this colour (percent). */
    private static int share(int[] p, int n, int color) {
        int hit = 0;
        for (int i = 0; i < n; i++) if (near(p[i], color)) hit++;
        return n == 0 ? 0 : hit * 100 / n;
    }

    /** The middle colour of p[0..n): a bit of a white letter or an edge doesn't change it. */
    private static int middle(int[] p, int n) {
        int out = 0;
        int[] v = new int[n];
        for (int shift = 16; shift >= 0; shift -= 8) {
            for (int i = 0; i < n; i++) v[i] = p[i] >> shift & 0xFF;
            Arrays.sort(v);
            out |= v[n / 2] << shift;
        }
        return out;
    }

    static String hex(int color) { return String.format(Locale.US, "#%06X", color & 0xFFFFFF); }

    /** The spot and what is around it, with a white line around the spot. */
    private Bitmap preview(Image img, Rect spot, boolean flip) {
        Rect r = new Rect(spot.left - 24, spot.top - 12, spot.right + 24, spot.bottom + 12);
        if (!r.intersect(0, 0, img.getWidth(), img.getHeight())) return null;
        int w = r.width(), h = r.height();
        int[] p = Arrays.copyOf(read(img, r, flip), w * h);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sx = r.left + x, sy = r.top + y;
                boolean inX = sx >= spot.left - 1 && sx <= spot.right, inY = sy >= spot.top - 1 && sy <= spot.bottom;
                boolean edge = inX && inY
                        && (sx == spot.left - 1 || sx == spot.right || sy == spot.top - 1 || sy == spot.bottom);
                p[y * w + x] = 0xFF000000 | (edge ? 0xFFFFFF : p[y * w + x]);
            }
        }
        return Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888);
    }

    // ================================================================== picking the colour

    /** Whose colour is picked: E or R. */
    private volatile Prefs.Spot pickFor = Prefs.E;
    /** The colour under E or R is wanted (done by the engine thread, as soon as the screen is being copied). */
    public static volatile boolean pickReq = false;
    /** The colour is being picked right now. */
    public static volatile boolean pickBusy = false;

    private void pickColor() throws InterruptedException {
        Cfg c = cfg();
        Prefs.Spot who = pickFor;
        setPaused(false);
        checkSize();
        Rect spot = spotInCapture(who == Prefs.R ? c.again : c.enter, spotRect);
        if (spot == null) {
            toast(who.letter + " isn't placed for this screen size. Drag it onto the " + who.button + " button, then pick again.");
            return;
        }
        Image old = acquire();
        if (old != null) old.close();

        // wait until the spot keeps the same colour for a moment, so it isn't picked while the button is still popping up
        int color = -1, n = spot.width() * spot.height();
        long since = 0, lastPicture = State.now(), until = State.now() + 3000;
        boolean steady = false, mixed = false;
        while (!steady && State.now() < until) {
            Thread.sleep(30);
            Image img = acquire();
            long now = State.now();
            if (img == null) {
                steady = color >= 0 && now - lastPicture >= 300; // no new picture: nothing on the screen is moving
                continue;
            }
            lastPicture = now;
            int mid, same;
            try {
                int[] p = read(img, spot, c.flip);
                mid = middle(p, n);
                same = share(p, n, mid);
            } finally {
                img.close();
            }
            mixed = same < NEED_PCT;
            if (mixed) {
                color = -1;
            } else if (color >= 0 && near(mid, color)) {
                steady = now - since >= 200;
            } else {
                color = mid;
                since = now;
            }
        }
        if (!steady) {
            toast(mixed ? "More than one color under " + who.letter + ". Move it to plain green, not on a letter, and pick again."
                    : color < 0 ? "No new picture from the screen yet. Try again."
                    : "The color under " + who.letter + " kept changing. Pick again while " + who.button + " is showing.");
            return;
        }
        Prefs.get(this).edit().putInt(who.color, color).apply();
        State.log("Color picked for " + who.letter + ": " + hex(color));
        int red = color >> 16, green = color >> 8 & 0xFF, blue = color & 0xFF;
        toast(green >= 140 && green - red >= 60 && green - blue >= 60
                ? "Color saved. " + (who == Prefs.R ? "Raid clicks there" : "Enter presses the key") + " when it sees this color under "
                        + who.letter + "."
                : "Color saved, but it isn't bright green. If " + who.button + " wasn't showing under " + who.letter
                        + ", pick again.");
    }

    // ================================================================== Raid Again (R)

    private long nextAgainAt = 0, pictureAt = 0;
    /** What the last picture showed under R, and whether there was one since Raid was turned on. */
    private boolean againNow, readyNow, againKnown;

    /** Raid is on: look at R when it is time. im = the newest picture, null = nothing new. (Engine thread.) */
    private void lookForAgain(Image im, Cfg c, long now) {
        int run = State.raidRun;
        if (State.againRun != run) {
            State.againSeen = State.readySeen = State.againGone = State.againLooks = 0;
            State.againRun = run;
            againKnown = false;
            nextAgainAt = 0;
        }
        if (im != null) pictureAt = now;
        if (now < nextAgainAt) return;
        Rect r = spotInCapture(c.again, againRect);
        if (r == null) {
            State.againSeen = State.readySeen = State.againGone = 0;
            State.againProblem = c.again.at == null ? "Set the spot of Raid Again first" : "New screen size: set Raid Again's spot again";
            return;
        }
        State.againProblem = "";
        if (im != null) {
            int n = r.width() * r.height();
            int[] p = read(im, r, c.flip);
            againNow = share(p, n, c.again.color) >= NEED_PCT;
            readyNow = !againNow && share(p, n, Prefs.READY_COLOR) >= NEED_PCT;
            againKnown = true;
        } else if (!againKnown || now - pictureAt < 300) {
            return; // the next picture comes soon. Only when nothing moves on the screen, the last one still counts
        }
        nextAgainAt = now + AGAIN_EVERY;
        State.againSeen = againNow ? State.againSeen + 1 : 0;
        State.readySeen = readyNow ? State.readySeen + 1 : 0;
        State.againGone = againNow || readyNow ? 0 : State.againGone + 1;
        State.againLooks++;
    }

    // ================================================================== Enter

    /**
     * The colour shows up under E -> wait a moment (the game ignores a key that comes too early) -> press the key ONCE.
     * The colour is gone            -> you are in, or the bunker broke: ready for the next one.
     * It doesn't go away            -> the press probably didn't work: press again after "Press again after".
     */
    private void engineLoop() {
        boolean color = false;            // the last picture shows the colour
        boolean armed = true;             // the next time the colour shows up, the key is pressed
        int fresh = 0;                    // new pictures since the press that still show the colour
        int gone = 0;                     // pictures in a row without it, not counting the ones right after a press
        int presses = 0, goneColor = 0;
        long seenAt = 0, colorAt = 0;     // when the colour showed up, and when it was last seen
        long lostAt = 0, goneAt = 0;      // first picture without it: really the first (for the log), and the first that counts
        long pressAt = 0, lastPreview = 0;
        long fpsFrom = State.now();
        int fpsCount = 0, fps = 0, lagMs = -1;
        while (alive) {
            long start = State.now();
            int gen = State.wakeGen();    // read before looking at the switches (see State.idle)
            Cfg c = cfg();
            long soon = -1;               // the key is due in this many ms
            boolean watching = false;
            try {
                if (pickReq && State.capturing) {
                    pickBusy = true; // set before pickReq is cleared, so it never looks finished too early
                    pickReq = false;
                    try {
                        pickColor();
                    } finally {
                        pickBusy = false;
                    }
                    continue;
                }
                boolean raidOn = State.raidOn;
                if (!State.capturing || !State.enterOn) {
                    color = false;
                    armed = true;
                    gone = presses = 0;
                    seenAt = lostAt = 0;
                    State.spotPct = 0;
                    if (!State.capturing || !raidOn) {
                        setPaused(true); // the screen is only copied while Enter or Raid is on
                        State.idle(gen, 60_000); // turning Enter on, picking a colour and the start of the capture wake this at once
                        continue;
                    }
                    // Raid is on without Enter: a picture now and then is enough
                    setPaused(false);
                    checkSize();
                    Image im = acquire();
                    try {
                        lookForAgain(im, c, start);
                    } finally {
                        if (im != null) im.close();
                    }
                    State.idle(gen, Math.max(30, nextAgainAt - State.now()));
                    continue;
                }
                setPaused(false);
                checkSize();
                Rect spot = spotInCapture(c.enter, spotRect);
                if (spot == null) {
                    State.enterTrouble = true;
                    State.enterStatus = c.enter.at == null ? "E isn't placed yet" : "Place E again (new screen size)";
                    if (raidOn) {
                        Image im = acquire();
                        try {
                            lookForAgain(im, c, start);
                        } finally {
                            if (im != null) im.close();
                        }
                    }
                    State.idle(gen, 300);
                    continue;
                }

                watching = true;
                Image im = acquire();
                long now = State.now();
                if (im != null) {
                    // how old the picture is (when the system says so)
                    long ts = im.getTimestamp();
                    long lag = ts > 0 ? (System.nanoTime() - ts) / 1_000_000L : -1;
                    lagMs = lag >= 0 && lag < 5000 ? (int) lag : -1;
                    long takenAt = now - Math.max(0, lagMs);
                    fpsCount++;
                    if (now - fpsFrom >= 1000) {
                        fps = (int) (fpsCount * 1000L / (now - fpsFrom));
                        fpsCount = 0;
                        fpsFrom = now;
                    }
                    try {
                        int n = spot.width() * spot.height();
                        int[] p = read(im, spot, c.flip);
                        int pct = share(p, n, c.enter.color);
                        State.spotPct = pct;
                        color = pct >= NEED_PCT;
                        if (color) {
                            colorAt = now;
                            if (seenAt == 0) seenAt = now;
                            gone = 0;
                            lostAt = 0;
                            if (!armed && takenAt > pressAt) fresh++;
                        } else if (armed) {
                            // a short flicker while waiting doesn't start the wait again
                            if (seenAt != 0 && now - colorAt > GONE_MS) seenAt = 0;
                        } else {
                            if (lostAt == 0) {
                                lostAt = now;
                                goneColor = middle(p, n);
                            }
                            if (takenAt > pressAt + AFTER_PRESS_MS && gone++ == 0) goneAt = now;
                        }
                        if (State.previewWanted && now - lastPreview > 1000) {
                            lastPreview = now;
                            State.spotPreview = preview(im, spot, c.flip);
                        }
                        if (raidOn) lookForAgain(im, c, now);
                    } finally {
                        im.close();
                    }
                } else if (raidOn) {
                    lookForAgain(null, c, now);
                }

                if (!color) {
                    // (a screen that stands still sends no new pictures, so one is enough after a while)
                    if (!armed && gone > 0 && now - goneAt >= (gone >= GONE_PICTURES ? GONE_MS : 250)) {
                        State.log("Color gone +" + (lostAt - seenAt) + " ms after it showed \u00B7 now " + hex(goneColor)
                                + " \u00B7 " + Keys.name(c.key) + " " + presses + "x");
                        if (presses > 0) State.bunkers++;
                        armed = true;
                        presses = 0;
                        seenAt = lostAt = 0;
                    }
                    if (armed) {
                        State.enterTrouble = false;
                        State.enterStatus = "Looking for the color";
                    }
                } else {
                    boolean first = armed;
                    long left = first ? c.waitMs - (now - seenAt) : c.retryMs - (now - pressAt);
                    String wait = KeyEngine.blocked();
                    if (wait != null) {
                        soon = 100;
                        State.enterStatus = wait;
                    } else if (left > 0) {
                        soon = left;
                        if (first) State.enterStatus = "Color seen, waiting a moment";
                    } else if (first || fresh >= FRESH_PICTURES) {
                        String key = Keys.name(c.key);
                        boolean ok = keys.pressEnter(c.key, c.pressMs);
                        if (ok) {
                            State.enterPresses++;
                            presses++;
                        }
                        String line = first ? "Color seen (" + State.spotPct + "%)" : "Color still there, pressed again";
                        line += ok ? " \u00B7 " + key + " down +" + (keys.lastDownAt - seenAt) + " ms, up +"
                                + (keys.lastUpAt - seenAt) + " ms"
                                : " \u00B7 " + key + " could not be pressed";
                        if (first && lagMs >= 0) line += " \u00B7 picture " + lagMs + " ms old";
                        if (first && fps > 0) line += " \u00B7 " + fps + " fps";
                        State.log(line);
                        armed = false;
                        fresh = gone = 0;
                        lostAt = 0;
                        pressAt = State.now();
                        State.enterTrouble = presses >= STUCK_PRESSES;
                        State.enterStatus = State.enterTrouble ? "The color never goes away. Check E" : "Pressed " + key;
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "watch E", e);
                try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
            }
            if (!watching) continue;
            try {
                // at least checkMs between two looks, then look as soon as there is a new picture or the key is due
                long wait = c.checkMs - (State.now() - start);
                if (soon > 0) wait = Math.min(wait, soon);
                if (wait > 0) Thread.sleep(wait);
                waitFrame(soon > 0 ? Math.max(1, Math.min(250, soon - (State.now() - start))) : 250);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    // ================================================================== turning things on and off

    private void toggleEnter() {
        if (State.enterOn) {
            State.setEnter(false);
            updatePanel();
            return;
        }
        if (Prefs.E.at(Prefs.get(this)) == null) {
            toast("Enter needs its spot. Tap \"" + SET_E + "\" and drag E onto the Enter Bunker button.");
            return;
        }
        if (!State.capturing) {
            openLaunch(LaunchActivity.EXTRA_START_ENTER);
            return;
        }
        State.setEnter(true);
        updatePanel();
    }

    /** The invisible screen that shows Android's question about screen capture. */
    private void openLaunch(String extra) {
        try {
            startActivity(new Intent(this, LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(extra, true));
        } catch (Exception e) {
            toast("Android's question about screen capture can't be opened: " + e.getMessage());
        }
    }

    private void toggleList(int i) {
        String listKey = LIST_KEYS[i];
        boolean on = isOn(i);
        if (!on && Prefs.keys(Prefs.get(this), listKey).isEmpty()) {
            toast(NAMES[i] + " has no key yet. Tap [+] on its card to choose one.");
            return;
        }
        if (!on) State.raidKeys = false; // the keys of Normal
        if (i == 1) State.setWalk(!on);
        else if (i == 2) State.setHold(!on);
        else State.setTap(!on);
        updatePanel();
    }

    private void toggleRaid() {
        if (State.raidOn) {
            State.setRaid(false);
            updatePanel();
            return;
        }
        SharedPreferences sp = Prefs.get(this);
        int missing = missingStep(sp);
        if (missing > 0) {
            // show where it has to be set
            if (minimized) restorePanel();
            openStep = missing;
            updatePanel();
            toastShort(missing == 1 ? "First set the spot of Raid Again (step 1)."
                    : RaidEngine.plan(sp).isEmpty() ? "First choose what to do in the middle (step 3)."
                    : "First set the spot of Enter Bunker, or turn Enter off (step 3).");
            return;
        }
        if (raid.isTesting()) raid.test(); // stop the test walk
        if (!State.capturing) {
            openLaunch(LaunchActivity.EXTRA_START_RAID);
            return;
        }
        openStep = 0; // so you see all the steps
        State.setRaid(true);
        updatePanel();
    }

    /** The step that isn't ready for a raid yet, or 0. */
    private int missingStep(SharedPreferences sp) {
        if (!placed(sp, Prefs.R)) return 1;
        if (RaidEngine.plan(sp).isEmpty()) return 3;
        return Prefs.flag(sp, Prefs.RAID_ENTER, true) && !placed(sp, Prefs.E) ? 3 : 0;
    }

    /** Is this spot placed for the current screen size? */
    private boolean placed(SharedPreferences sp, Prefs.Spot s) {
        Point real = realSize();
        return s.at(sp) != null && sp.getInt(s.sw, -1) == real.x && sp.getInt(s.sh, -1) == real.y;
    }

    /** Normal or Raid. Everything is turned off first. */
    private void setRaidMode(boolean raidMode) {
        SharedPreferences sp = Prefs.get(this);
        if (sp.getBoolean(Prefs.RAID_MODE, false) == raidMode) return;
        hidePicker();
        allOff();
        sp.edit().putBoolean(Prefs.RAID_MODE, raidMode).apply();
        State.log((raidMode ? "Raid" : "Normal") + " mode");
        updatePanel();
        panel.post(() -> keepOnScreen(panel, panelLp));
    }

    private void setPreset(int p) {
        SharedPreferences sp = Prefs.get(this);
        String which = sp.getBoolean(Prefs.RAID_MODE, false) ? Prefs.RAID_PRESET : Prefs.PRESET;
        if (Prefs.preset(sp, which) == p) return;
        hidePicker();
        allOff();
        sp.edit().putInt(which, p).apply();
        State.log((which.equals(Prefs.PRESET) ? "Preset " : "Raid preset ") + p);
        updatePanel();
    }

    private void allOff() {
        if (raid.isTesting()) raid.test();
        State.stopAll();
    }

    // ================================================================== small helpers for the screens

    private static final int BG_PANEL = 0xF2161616, BTN = 0xFF3A3A3A, BTN_GREEN = 0xFF2E7D32;
    private static final int CARD_OFF = 0xFF262626, CARD_ON = 0xFF1E5E2A, CARD_WAIT = 0xFF7A4508;
    private static final int TXT_SEC = 0xFFB0B0B0, KEY_BG = 0xFFECEFF1, KEY_FG = 0xFF202124;
    private static final int ENTER_UI = 0xE0A65F00;
    private static final int TAB_ON = 0xFF3D5AFE, TAB_BG = 0xFF0F0F0F, START = 0xFF3B3E45;
    private static final int CLOSE_IDLE = 0xFF5D2020, CLOSE_ARMED = 0xFFD32F2F, IN_USE = 0xFF2E7D32;
    private static final long CLOSE_CONFIRM_MS = 3000;
    /** Smallest height of buttons that are used often (dp): the keys on the cards, [+], and the small bar. */
    private static final int KEY_TARGET = 38, MINI_H = 42;
    private long closeArmedAt = 0;
    /** 0 = Enter, 1 = Walk, 2 = Hold, 3 = Tap. */
    static final String[] NAMES = { "Enter", "Walk", "Hold", "Tap" };
    private static final String[] LIST_KEYS = { null, Prefs.WALK_KEYS, Prefs.HOLD_KEYS, Prefs.TAP_KEYS };
    /** The colour of a step's number and of a line that needs your attention. */
    private static final int NUM_BG = 0xFF474747, NEEDS = 0xFFFFB74D, SOFT = 0xFFCFCFCF, HINT = 0xFF8E8E8E;

    private static boolean isOn(int i) {
        return i == 0 ? State.enterOn : (i == 1 ? State.walkOn : (i == 2 ? State.holdOn : State.tapOn));
    }

    private static String status(int i) {
        return i == 0 ? State.enterStatus : (i == 1 ? State.walkStatus : (i == 2 ? State.holdStatus : State.tapStatus));
    }

    /** 0 = off, 1 = works, 2 = on, but it can't work right now. */
    private static int level(int i) {
        if (!isOn(i)) return 0;
        if (KeyEngine.blocked() != null) return 2;
        if (i == 0) return State.capturing && !State.enterTrouble ? 1 : 2;
        String s = status(i);
        return s.startsWith(KeyEngine.WORKS_HOLD) || s.startsWith(KeyEngine.WORKS_TAP) ? 1 : 2;
    }

    /** The same for Raid. */
    private static int raidLevel() {
        if (!State.raidOn) return 0;
        return KeyEngine.blocked() == null && State.capturing && !State.raidTrouble && !State.raidAsks && State.againProblem.isEmpty()
                && !(State.enterOn && State.enterTrouble) ? 1 : 2;
    }

    int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    WindowManager.LayoutParams overlayParams(int x, int y, int w, int h) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                w, h,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        // the whole screen counts, also next to the camera and under bars, so x and y are always real screen positions
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        return lp;
    }

    boolean addWindow(View v, WindowManager.LayoutParams lp) {
        try {
            wm.addView(v, lp);
            return true;
        } catch (Exception e) {
            toast("The panel can't be shown over the game. Allow \"Display over other apps\" for PZAautomationKeyboard.");
            return false;
        }
    }

    /** The panel or the small bar. Android also tells it when you touch anywhere else (not where). */
    private final class PanelLayout extends LinearLayout {
        PanelLayout() { super(MainService.this); }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                // (Android only tells the place when it was a window of this app)
                if (cursor == null || !cursor.covers(e.getRawX(), e.getRawY())) touchedOutside();
                return true;
            }
            return super.dispatchTouchEvent(e);
        }
    }

    private boolean lookPending = false;

    /**
     * You may have opened the notifications or another app: look soon if Roblox is still in front (KeyEngine). Without this a
     * quick look at the notifications could go unnoticed, and then the game would think that all keys are up.
     */
    private void touchedOutside() {
        if (lookPending || !State.needsGame()) return;
        lookPending = true;
        main.postDelayed(State::wake, 120); // it may take a moment until the other window is there
        main.postDelayed(() -> {
            lookPending = false;
            State.wake();
        }, 450);
    }

    // ---- Android's screen capture question

    private boolean asking = false;
    private final Runnable askingOver = () -> setAsking(false);

    /** Android's question is shown or answered. The panel would cover it, so it is hidden meanwhile. */
    void setAsking(boolean on) {
        main.removeCallbacks(askingOver);
        if (on) main.postDelayed(askingOver, 60_000); // you left without answering: don't stay hidden forever
        asking = on;
        applyAsking();
    }

    private void applyAsking() {
        int v = asking ? View.GONE : View.VISIBLE;
        if (panel != null) panel.setVisibility(v);
        if (mini != null) mini.setVisibility(v);
        showCursor();
    }

    // ---- the cursor

    private CursorPad cursor;
    /** The mouse is being plugged in or out. */
    private boolean cursorBusy = false;
    /** The buttons for it: on the panel and on the small bar. */
    private GlyphView cursorBtn, cursorMini;

    private GlyphView cursorButton(float sizeDp) {
        GlyphView b = new GlyphView(this, GlyphView.CURSOR, Color.WHITE, cursorColor(), sizeDp);
        b.setContentDescription("Cursor on or off");
        b.setOnClickListener(v -> { haptic(v); toggleCursor(); });
        return b;
    }

    private int cursorColor() { return !State.cursorOn ? BTN : State.inGame ? BTN_GREEN : 0xFFB26A00; }

    private void toggleCursor() {
        if (cursorBusy) return;
        final boolean on = !State.cursorOn;
        if (on && Build.VERSION.SDK_INT < CursorPad.MIN_SDK) {
            toast("The cursor needs Android 14 or newer. This phone has Android " + Build.VERSION.RELEASE + ".");
            return;
        }
        if (on && !Helper.ok()) {
            toast(helperText(Helper.step(this)));
            return;
        }
        cursorBusy = true;
        if (!on) State.setCursor(false);
        new Thread(() -> {
            boolean ok = true;
            if (on) ok = Helper.plugMouse();
            else Helper.unplugMouse();
            final boolean done = ok;
            main.post(() -> {
                cursorBusy = false;
                if (!alive) return; // \u2715 meanwhile
                if (done) State.setCursor(on);
                else toast("This phone doesn't allow the virtual mouse. The log says why.");
                updatePanel();
            });
        }, "cursor").start();
        updatePanel();
    }

    /** The touchpad is there while the cursor is on and Roblox is in front, but not while you place E or R. */
    private void showCursor() {
        boolean on = State.cursorOn && State.inGame && !asking && marker == null && !picking;
        if (on && cursor == null) cursor = new CursorPad(this, wm);
        if (cursor != null) {
            cursor.show(on);
            cursor.makeRoom(minimized || panelHiddenForEdit ? null : panel, panelLp);
        }
        int color = cursorColor();
        if (cursorBtn != null) cursorBtn.setBgColor(color);
        if (cursorMini != null) cursorMini.setBgColor(color);
    }

    /** The phone was turned: keep everything on the screen. */
    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        displayChanged = true;
        main.post(() -> {
            updateScrollCap();
            if (panel != null && !minimized && !panelHiddenForEdit) panel.post(() -> keepOnScreen(panel, panelLp));
            if (mini != null) mini.post(() -> keepOnScreen(mini, lpMini));
            if (cursor != null) cursor.keepOnScreen();
        });
    }

    void removeWindow(View v) {
        if (v == null || wm == null) return;
        try { wm.removeView(v); } catch (Exception ignored) { }
    }

    GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    TextView chip(String text, float sp, int bg, int fg) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(sp);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(7), dp(10), dp(7));
        b.setBackground(rounded(bg, 8));
        b.setClickable(true);
        return b;
    }

    private TextView keyBadge(String text) {
        TextView b = chip(text, 13, KEY_BG, KEY_FG);
        b.setMinWidth(dp(34));
        b.setPadding(dp(7), dp(3), dp(7), dp(3));
        GradientDrawable d = rounded(KEY_BG, 6);
        d.setStroke(dp(1), 0xFF90A4AE);
        b.setBackground(d);
        return b;
    }

    TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    LinearLayout.LayoutParams fill(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    LinearLayout.LayoutParams weight(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    LinearLayout.LayoutParams wrap(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    static void haptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
    }

    void keepOnScreen(View v, WindowManager.LayoutParams lp) {
        if (v == null || lp == null || wm == null || v.getWidth() == 0) return;
        Point real = realSize();
        int nx = Math.max(0, Math.min(lp.x, real.x - v.getWidth()));
        int ny = Math.max(0, Math.min(lp.y, real.y - v.getHeight()));
        if (nx != lp.x || ny != lp.y) {
            lp.x = nx;
            lp.y = ny;
            try { wm.updateViewLayout(v, lp); } catch (Exception ignored) { }
        }
    }

    void makeDraggable(View handle, final View window, final WindowManager.LayoutParams lp, final Runnable onDrop) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = lp.x;
                        startY = lp.y;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.x = startX + Math.round(e.getRawX() - downX);
                        lp.y = startY + Math.round(e.getRawY() - downY);
                        try { wm.updateViewLayout(window, lp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (onDrop != null) window.post(onDrop);
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    // ================================================================== panel

    /** A ScrollView with a height limit (so the panel is never taller than the screen). */
    static final class CappedScroll extends android.widget.ScrollView {
        int maxPx = 0;

        CappedScroll(android.content.Context c) { super(c); }

        @Override
        protected void onMeasure(int w, int h) {
            if (maxPx > 0) h = View.MeasureSpec.makeMeasureSpec(maxPx, View.MeasureSpec.AT_MOST);
            super.onMeasure(w, h);
        }
    }

    private CappedScroll bodyScroll;

    /** The height that is left below the title. */
    private void updateScrollCap() {
        if (bodyScroll == null) return;
        int cap = Math.max(dp(120), realSize().y - dp(16 + 46 + 16));
        if (cap != bodyScroll.maxPx) {
            bodyScroll.maxPx = cap;
            bodyScroll.requestLayout();
        }
    }

    private LinearLayout panel, timesBox, normalBox, raidBox, raidCard, askBox;
    private WindowManager.LayoutParams panelLp;
    private TextView title, helperLine, modeChip, lastLog;
    private TextView tabNormal, tabRaid, raidTitle, raidSt;
    private final TextView[] presetChip = new TextView[Prefs.PRESETS];
    private int shownRaid = -1, shownPreset = 0;
    /** 0 = Normal, 1 = Raid, -1 = has to be drawn again. */
    private int shownTab = -1;
    private final LinearLayout[] cardBox = new LinearLayout[4], keyRow = new LinearLayout[4];

    /** One of the four steps of Raid: its line, and what opens below it. */
    private static final class Step {
        LinearLayout box, more;
        TextView num, name, line;
        GlyphView arrow;
        int shown = -1; // how it is drawn: 0 = normal, 1 = busy, 2 = done
    }

    /** steps[1] to steps[4]. */
    private final Step[] steps = new Step[5];
    /** The step that is open, 0 = none. */
    private int openStep = 0;
    private LinearLayout raidHold, raidTap, tapEveryRow, upEveryRow, spotERow;
    private TextView setR, setE, testChip, walkKeyChip, upKeyChip, raidEnterKey, raidTapMode;
    private GlyphView enterSwitch, timesArrow;
    private String shownRaidHold, shownRaidTap;
    private final TextView[] cardTitle = new TextView[4], cardSt = new TextView[4];
    private final int[] shownLevel = { -1, -1, -1, -1 };
    private final String[] shownKeys = new String[4];
    private int shownMode = -1;
    private final List<Object[]> adjusters = new ArrayList<>();

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            try {
                updatePanel();
            } catch (Throwable e) {
                CrashLog.note(MainService.this, "panel", e);
            }
            if (panel != null) main.postDelayed(this, 300);
        }
    };

    public void showPanel() {
        main.post(() -> {
            if (wm == null) return;
            if (panel != null) {
                if (minimized) restorePanel();
                return;
            }
            buildPanel();
            SharedPreferences sp = Prefs.get(this);
            panelLp = overlayParams(sp.getInt(Prefs.PANEL_X, dp(12)), sp.getInt(Prefs.PANEL_Y, dp(24)),
                    dp(330), ViewGroup.LayoutParams.WRAP_CONTENT);
            panelLp.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            applyAsking();
            makeDraggable(title, panel, panelLp, () -> { keepOnScreen(panel, panelLp); savePanelPos(); });
            if (!addWindow(panel, panelLp)) {
                panel = null;
                return;
            }
            panel.post(() -> keepOnScreen(panel, panelLp));
            main.post(refresher);
            if (sp.getBoolean(Prefs.PANEL_MIN, false)) minimizePanel();
        });
    }

    /** A card: name and status on the left (tap = on / off), its keys on the right (tap = change). */
    private LinearLayout card(int i) {
        LinearLayout c = row();
        c.setPadding(dp(12), dp(5), dp(6), dp(5));
        c.setBackground(rounded(CARD_OFF, 10));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setMinimumHeight(dp(KEY_TARGET));
        left.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(14, Color.WHITE, true);
        t.setSingleLine(true);
        TextView s = text(11, 0xFFE0E0E0, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(t);
        left.addView(s, fill(1));
        left.setClickable(true);
        left.setOnClickListener(v -> {
            haptic(v);
            if (i == 0) toggleEnter(); else toggleList(i);
        });
        c.addView(left, weight(0));
        LinearLayout kr = row();
        c.addView(kr, wrap(6));
        cardBox[i] = c;
        cardTitle[i] = t;
        cardSt[i] = s;
        keyRow[i] = kr;
        shownKeys[i] = null;
        return c;
    }

    /** Fill in the keys on the card again when they changed. */
    private void refreshKeys(int i) {
        SharedPreferences sp = Prefs.get(this);
        if (i > 0) {
            shownKeys[i] = fillKeys(keyRow[i], LIST_KEYS[i], NAMES[i], shownKeys[i]);
            return;
        }
        String sig = String.valueOf(sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY));
        if (sig.equals(shownKeys[0])) return;
        shownKeys[0] = sig;
        keyRow[0].removeAllViews();
        keyRow[0].addView(enterKeyChip());
    }

    private TextView enterKeyChip() {
        return keyChip("The key that enters the bunker", "Enter key", Prefs.ENTER_KEY, Prefs.D_ENTER_KEY);
    }

    /** The keys of one list (tap = change) and [+]. shown = what was drawn last. Returns what is drawn now. */
    private String fillKeys(LinearLayout kr, String listKey, String name, String shown) {
        List<Integer> list = Prefs.keys(Prefs.get(this), listKey);
        String sig = list.toString();
        if (sig.equals(shown)) return shown;
        kr.removeAllViews();
        for (int j = 0; j < list.size(); j++) {
            final int idx = j;
            TextView b = keyBadge(Keys.name(list.get(j)));
            if (list.size() > 3) { // many keys: a little smaller, so the name on the left still fits
                b.setTextSize(12);
                b.setPadding(dp(4), dp(3), dp(4), dp(3));
            }
            b.setMinHeight(dp(KEY_TARGET));
            b.setOnClickListener(v -> {
                haptic(v);
                List<Integer> now = Prefs.keys(Prefs.get(this), listKey);
                if (idx >= now.size()) return;
                showPicker(name + ": change or remove " + Keys.name(now.get(idx)), true, now, k -> {
                    List<Integer> cur = Prefs.keys(Prefs.get(this), listKey);
                    if (idx >= cur.size()) return;
                    if (k < 0) cur.remove(idx);
                    else if (cur.get(idx) == k) return; // the same key: nothing changes
                    else if (cur.contains(k)) {
                        toastShort(Keys.name(k) + " is already in " + name + ".");
                        return;
                    } else cur.set(idx, k);
                    Prefs.setKeys(Prefs.get(this), listKey, cur);
                    State.log(name + " keys: " + (cur.isEmpty() ? "none" : KeyEngine.names(cur)));
                });
            });
            kr.addView(b, wrap(j == 0 ? 0 : 4));
        }
        if (list.size() < Prefs.maxKeys(listKey)) {
            TextView add = chip("+", 14, BTN, Color.WHITE);
            add.setPadding(dp(12), dp(3), dp(12), dp(3));
            add.setMinHeight(dp(KEY_TARGET));
            add.setMinWidth(dp(KEY_TARGET));
            add.setContentDescription(name + ": add a key");
            add.setOnClickListener(v -> {
                haptic(v);
                showPicker(name + ": add a key", false, Prefs.keys(Prefs.get(this), listKey), k -> {
                    List<Integer> cur = Prefs.keys(Prefs.get(this), listKey);
                    if (cur.contains(k)) {
                        toastShort(Keys.name(k) + " is already in " + name + ".");
                        return;
                    }
                    if (cur.size() >= Prefs.maxKeys(listKey)) return;
                    cur.add(k);
                    Prefs.setKeys(Prefs.get(this), listKey, cur);
                    State.log(name + ": added " + Keys.name(k));
                });
            });
            kr.addView(add, wrap(list.isEmpty() ? 0 : 4));
        }
        return sig;
    }

    /** How a value is written: ms, s (saved as ms) or x (a number). */
    static String show(int v, String unit) {
        return "s".equals(unit) ? Prefs.seconds(v) : "x".equals(unit) ? String.valueOf(v) : "%".equals(unit) ? v + "%" : v + " " + unit;
    }

    private void adjustRow(LinearLayout parent, String label, String key, int def, int[] steps) {
        adjustRow(parent, label, key, def, steps, "ms");
    }

    private LinearLayout adjustRow(LinearLayout parent, String label, String key, int def, int[] steps, String unit) {
        LinearLayout r = row();
        TextView l = text(12, TXT_SEC, false);
        l.setText(label);
        TextView val = text(13, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(60));
        val.setText(show(Prefs.num(Prefs.get(this), key, def), unit));
        r.addView(l, weight(0));
        r.addView(stepButton("\u2212", -1, val, label, key, def, steps, unit), wrap(4));
        r.addView(val, wrap(0));
        r.addView(stepButton("+", 1, val, label, key, def, steps, unit), wrap(0));
        parent.addView(r, fill(4));
        adjusters.add(new Object[] { val, key, def, unit });
        return r;
    }

    /** \u2212 or +. Hold it down to go on quickly. */
    TextView stepButton(String sign, int dir, TextView val, String label, String key, int def, int[] steps, String unit) {
        TextView b = chip(sign, 16, BTN, Color.WHITE);
        b.setMinWidth(dp(42));
        b.setMinHeight(dp(36));
        b.setPadding(dp(8), dp(4), dp(8), dp(4));
        b.setContentDescription(label + (dir > 0 ? ": more" : ": less"));
        b.setOnClickListener(v -> {
            haptic(v);
            if (change(dir, val, key, def, steps, unit)) logValue(label, key, def, unit);
        });
        b.setOnLongClickListener(v -> {
            haptic(v);
            v.post(new Runnable() {
                @Override public void run() {
                    if (v.isPressed() && v.isAttachedToWindow() && change(dir, val, key, def, steps, unit)) v.postDelayed(this, 90);
                    else logValue(label, key, def, unit);
                }
            });
            return true;
        });
        return b;
    }

    private boolean change(int dir, TextView val, String key, int def, int[] steps, String unit) {
        SharedPreferences sp = Prefs.get(this);
        int cur = Prefs.num(sp, key, def), next = Prefs.step(steps, cur, dir);
        if (next == cur) return false;
        sp.edit().putInt(Prefs.slot(sp, key), next).apply();
        val.setText(show(next, unit));
        return true;
    }

    private void logValue(String label, String key, int def, String unit) {
        State.log(label + ": " + show(Prefs.num(Prefs.get(this), key, def), unit));
    }

    /** One key that can be changed. name = how the log calls it. */
    private TextView keyChip(String heading, String name, String key, int def) {
        TextView b = keyBadge(Keys.name(Prefs.num(Prefs.get(this), key, def)));
        b.setMinHeight(dp(KEY_TARGET));
        b.setOnClickListener(v -> {
            haptic(v);
            int now = Prefs.num(Prefs.get(this), key, def);
            showPicker(heading, false, java.util.Collections.singletonList(now), k -> {
                SharedPreferences sp = Prefs.get(this);
                sp.edit().putInt(Prefs.slot(sp, key), k).apply();
                State.log(name + ": " + Keys.name(k));
            });
        });
        return b;
    }

    /** Normal | Raid and the presets, in one line: a phone held sideways isn't high. */
    private void addModeAndPresets(LinearLayout parent) {
        LinearLayout r = row();
        LinearLayout tabs = row();
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabs.setBackground(rounded(TAB_BG, 10));
        tabNormal = chip("Normal", 13, TAB_BG, TXT_SEC);
        tabRaid = chip("Raid", 13, TAB_BG, TXT_SEC);
        for (TextView t : new TextView[] { tabNormal, tabRaid }) {
            t.setPadding(dp(4), dp(6), dp(4), dp(6));
            t.setMinHeight(dp(34));
            tabs.addView(t, weight(0));
        }
        tabNormal.setOnClickListener(v -> { haptic(v); setRaidMode(false); });
        tabRaid.setOnClickListener(v -> { haptic(v); setRaidMode(true); });
        r.addView(tabs, weight(0));
        TextView name = text(11, TXT_SEC, false);
        name.setText("Preset");
        r.addView(name, wrap(8));
        for (int i = 0; i < Prefs.PRESETS; i++) {
            final int p = i + 1;
            TextView b = chip(String.valueOf(p), 13, CARD_OFF, TXT_SEC);
            b.setPadding(0, 0, 0, 0);
            b.setMinWidth(dp(36));
            b.setMinHeight(dp(38));
            b.setContentDescription("Preset " + p);
            b.setOnClickListener(v -> { haptic(v); setPreset(p); });
            presetChip[i] = b;
            r.addView(b, wrap(i == 0 ? 6 : 4));
        }
        parent.addView(r, fill(0));
    }

    /** Raid mode: one big button, and the four steps in the order they happen. Tap a step to change it. */
    private void buildRaid(LinearLayout body) {
        raidCard = row();
        raidCard.setPadding(dp(12), dp(6), dp(8), dp(6));
        raidCard.setClickable(true);
        raidCard.setOnClickListener(v -> { haptic(v); toggleRaid(); });
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        raidTitle = text(16, Color.WHITE, true);
        raidSt = text(12, 0xFFE0E0E0, false);
        raidSt.setMaxLines(2);
        raidSt.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(raidTitle);
        left.addView(raidSt, fill(1));
        raidCard.addView(left, weight(0));
        body.addView(raidCard, fill(6));

        askBox = new LinearLayout(this);
        askBox.setOrientation(LinearLayout.VERTICAL);
        askBox.setPadding(dp(10), dp(8), dp(10), dp(10));
        GradientDrawable d = rounded(CARD_OFF, 10);
        d.setStroke(dp(1), NEEDS);
        askBox.setBackground(d);
        fillAsk(askBox);
        askBox.setVisibility(View.GONE);
        body.addView(askBox, fill(4));

        LinearLayout more = step(body, 1);
        setR = smallChip("");
        setR.setOnClickListener(v -> { haptic(v); startEdit(Prefs.R); });
        detail(more, "Where the button is", setR);
        adjustRow(more, "Wait before walking", Prefs.RAID_WAIT, Prefs.D_RAID_WAIT, Prefs.RAID_WAIT_STEPS, "s");

        more = step(body, 2);
        testChip = smallChip("Test walk");
        testChip.setOnClickListener(v -> {
            haptic(v);
            if (State.raidOn) toastShort("Turn Raid off first.");
            else if (!State.helperOk) toastShort("Shizuku isn't ready.");
            else raid.test();
            updatePanel();
        });
        walkKeyChip = keyChip("The key that walks to the middle", "Walk to the middle", Prefs.RAID_WALK_KEY, Prefs.D_RAID_WALK_KEY);
        detail(more, "Key", testChip, walkKeyChip);
        adjustRow(more, "Walk for", Prefs.RAID_WALK, Prefs.D_RAID_WALK, Prefs.RAID_WALK_STEPS, "s");

        more = step(body, 3);
        raidHold = row();
        detail(more, "Hold", raidHold);
        raidTap = row();
        detail(more, "Tap", raidTap);
        tapEveryRow = adjustRow(more, "Tap every", Prefs.RAID_TAP_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS, "ms");
        raidTapMode = smallChip("");
        raidTapMode.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean all = !Prefs.flag(sp, Prefs.RAID_TAP_ALL, false);
            sp.edit().putBoolean(Prefs.slot(sp, Prefs.RAID_TAP_ALL), all).apply();
            State.log("Raid Tap: " + (all ? "all keys together" : "one by one"));
            updatePanel();
        });
        more.addView(raidTapMode, fill(4));
        setE = smallChip("");
        setE.setOnClickListener(v -> { haptic(v); startEdit(Prefs.E); });
        raidEnterKey = enterKeyChip();
        enterSwitch = new GlyphView(this, GlyphView.SWITCH, Color.WHITE, BTN, 38);
        enterSwitch.setContentDescription("Use Enter in raids");
        enterSwitch.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean on = !Prefs.flag(sp, Prefs.RAID_ENTER, true);
            sp.edit().putBoolean(Prefs.slot(sp, Prefs.RAID_ENTER), on).apply();
            State.log("Enter in raids: " + (on ? "on" : "off"));
            updatePanel();
        });
        detail(more, "Enter Bunker", raidEnterKey, enterSwitch);
        spotERow = detail(more, "Where that button is", setE);

        more = step(body, 4);
        upKeyChip = keyChip("The key that upgrades the weapon", "Upgrade weapon", Prefs.UP_KEY, Prefs.D_UP_KEY);
        detail(more, "Key", upKeyChip);
        adjustRow(more, "How many times", Prefs.UP_TIMES, Prefs.D_UP_TIMES, Prefs.UP_TIMES_STEPS, "x");
        upEveryRow = adjustRow(more, "How often", Prefs.UP_EVERY, Prefs.D_UP_EVERY, Prefs.UP_EVERY_STEPS, "s");
    }

    private static final String[] STEP_NAMES = { null, "Click Raid Again", "Walk to the middle", "Fight in the middle",
            "Upgrade weapon" };

    /** One step: number, name, its settings in one line, and an arrow. Returns the part that opens. */
    private LinearLayout step(LinearLayout parent, int n) {
        Step s = steps[n] = new Step();
        s.box = new LinearLayout(this);
        s.box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = row();
        head.setPadding(dp(10), dp(4), dp(6), dp(4));
        head.setClickable(true);
        head.setOnClickListener(v -> {
            haptic(v);
            openStep = openStep == n ? 0 : n;
            updatePanel();
            panel.post(() -> {
                keepOnScreen(panel, panelLp);
                // bring what opened into view when the panel has to scroll
                if (openStep == n && bodyScroll != null) bodyScroll.requestChildRectangleOnScreen(raidBox,
                        new Rect(0, s.box.getTop(), 1, s.box.getBottom()), false);
            });
        });
        s.num = text(12, Color.WHITE, true);
        s.num.setGravity(Gravity.CENTER);
        head.addView(s.num, new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        s.name = text(13.5f, Color.WHITE, true);
        s.name.setText(STEP_NAMES[n]);
        s.line = text(11.5f, SOFT, false);
        s.line.setSingleLine(true);
        s.line.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(s.name);
        mid.addView(s.line, fill(0));
        head.addView(mid, weight(10));
        s.arrow = new GlyphView(this, GlyphView.OPEN, TXT_SEC, 0x00000000, 28);
        s.arrow.setClickable(false); // the whole line is the button
        head.addView(s.arrow, wrap(2));
        s.box.addView(head);
        s.more = new LinearLayout(this);
        s.more.setOrientation(LinearLayout.VERTICAL);
        s.more.setPadding(dp(42), 0, dp(6), dp(7));
        s.more.setVisibility(View.GONE);
        s.box.addView(s.more);
        parent.addView(s.box, fill(4));
        return s.more;
    }

    /** A line inside a step: a name on the left, buttons on the right. */
    private LinearLayout detail(LinearLayout parent, String name, View... right) {
        LinearLayout r = row();
        TextView t = text(12, TXT_SEC, false);
        t.setText(name);
        t.setSingleLine(true);
        r.addView(t, weight(0));
        for (View v : right) r.addView(v, wrap(5));
        parent.addView(r, fill(4));
        return r;
    }

    private TextView smallChip(String s) {
        TextView b = chip(s, 13, BTN, Color.WHITE);
        b.setMinHeight(dp(KEY_TARGET));
        b.setPadding(dp(12), dp(3), dp(11), dp(3));
        return b;
    }

    /** "Where are you now?" with its two answers (on the panel, and below the small bar). */
    private void fillAsk(LinearLayout box) {
        TextView q = text(13, Color.WHITE, true);
        q.setText("Where are you now?");
        box.addView(q);
        LinearLayout r = row();
        TextView h = smallChip("On the H"), m = smallChip("In the middle");
        h.setOnClickListener(v -> { haptic(v); State.answerRaid(1); });
        m.setOnClickListener(v -> { haptic(v); State.answerRaid(2); });
        r.addView(h, weight(0));
        r.addView(m, weight(6));
        box.addView(r, fill(6));
    }

    private void buildPanel() {
        redrawAll();
        adjusters.clear();
        panel = new PanelLayout();
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(6), dp(10), dp(10));
        panel.setBackground(rounded(BG_PANEL, 14));

        LinearLayout head = row();
        title = text(12.5f, TXT_SEC, false);
        title.setSingleLine(true);
        title.setMinHeight(dp(40));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setText("\u2630 PZAautomationKeyboard");
        title.setPadding(dp(2), dp(6), dp(6), dp(6));
        GlyphView min = new GlyphView(this, GlyphView.MIN, Color.WHITE, BTN, 40);
        min.setOnClickListener(v -> { haptic(v); minimizePanel(); });
        GlyphView close = new GlyphView(this, GlyphView.CLOSE, Color.WHITE, CLOSE_IDLE, 40);
        // ✕ needs two taps (within 3 seconds), so missing — by a bit doesn't stop everything
        close.setOnClickListener(v -> {
            haptic(v);
            long now = State.now();
            if (now - closeArmedAt > CLOSE_CONFIRM_MS) {
                closeArmedAt = now;
                close.setBgColor(CLOSE_ARMED);
                toastShort("Tap \u2715 again to stop everything.");
                close.postDelayed(() -> {
                    if (State.now() - closeArmedAt >= CLOSE_CONFIRM_MS) close.setBgColor(CLOSE_IDLE);
                }, CLOSE_CONFIRM_MS);
                return;
            }
            closeArmedAt = 0;
            toast("Everything is stopped. Open the app and tap Start to use it again.");
            stopEverything();
        });
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cursorBtn = cursorButton(40);
        head.addView(cursorBtn, wrap(2));
        head.addView(min, wrap(8));
        head.addView(close, wrap(10));
        panel.addView(head);

        // the part below the title scrolls when it is taller than the screen
        bodyScroll = new CappedScroll(this);
        bodyScroll.setVerticalFadingEdgeEnabled(true); // shows that there is more
        bodyScroll.setFadingEdgeLength(dp(14));
        bodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        bodyScroll.addView(body);
        panel.addView(bodyScroll, fill(0));
        updateScrollCap();

        helperLine = text(12, 0xFFFFB74D, false);
        helperLine.setVisibility(View.GONE);
        body.addView(helperLine, fill(0));
        addModeAndPresets(body);

        raidBox = new LinearLayout(this);
        raidBox.setOrientation(LinearLayout.VERTICAL);
        buildRaid(raidBox);
        body.addView(raidBox, fill(0));

        normalBox = new LinearLayout(this);
        normalBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(normalBox, fill(0));
        for (int i = 0; i < 4; i++) normalBox.addView(card(i), fill(i == 0 ? 6 : 4));

        LinearLayout th = row();
        th.setPadding(dp(12), dp(2), dp(6), dp(2));
        th.setBackground(rounded(CARD_OFF, 10));
        TextView tn = text(14, Color.WHITE, true);
        tn.setText("Times");
        th.addView(tn, weight(0));
        timesArrow = new GlyphView(this, GlyphView.OPEN, TXT_SEC, 0x00000000, 36);
        timesArrow.setClickable(false); // the whole line is the button
        th.addView(timesArrow);
        th.setClickable(true);
        th.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean open = !sp.getBoolean(Prefs.PANEL_TIMES, false);
            sp.edit().putBoolean(Prefs.PANEL_TIMES, open).apply();
            applyTimesOpen(open);
            panel.post(() -> keepOnScreen(panel, panelLp));
        });
        normalBox.addView(th, fill(6));
        timesBox = new LinearLayout(this);
        timesBox.setOrientation(LinearLayout.VERTICAL);
        adjustRow(timesBox, "Enter: wait before key", Prefs.ENTER_WAIT, Prefs.D_ENTER_WAIT, Prefs.ENTER_WAIT_STEPS);
        adjustRow(timesBox, "Enter: press length", Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS, Prefs.ENTER_PRESS_STEPS);
        adjustRow(timesBox, "Enter: press again after", Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY, Prefs.ENTER_RETRY_STEPS);
        adjustRow(timesBox, "Tap: every", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS);
        adjustRow(timesBox, "Tap: press length", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS);
        modeChip = chip("", 12, BTN, Color.WHITE);
        modeChip.setMinHeight(dp(36));
        modeChip.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean all = !sp.getBoolean(Prefs.AT_ALL, false);
            sp.edit().putBoolean(Prefs.AT_ALL, all).apply();
            State.log("Tap: " + (all ? "all keys together" : "one by one"));
            updatePanel();
        });
        timesBox.addView(modeChip, fill(6));
        normalBox.addView(timesBox, fill(0));
        applyTimesOpen(Prefs.get(this).getBoolean(Prefs.PANEL_TIMES, false));

        TextView pos = chip(SET_E, 13, BTN, Color.WHITE);
        pos.setMinHeight(dp(40));
        pos.setOnClickListener(v -> { haptic(v); startEdit(Prefs.E); });
        normalBox.addView(pos, fill(8));

        lastLog = text(10, HINT, false);
        lastLog.setSingleLine(true);
        lastLog.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(lastLog, fill(6));
    }

    /** The next updatePanel() draws everything again. */
    private void redrawAll() {
        Arrays.fill(shownLevel, -1);
        Arrays.fill(shownKeys, null);
        shownMode = shownRaid = shownTab = -1;
        shownPreset = 0;
        shownRaidHold = shownRaidTap = null;
        for (Step s : steps) if (s != null) s.shown = -1;
    }

    private void applyTimesOpen(boolean open) {
        timesBox.setVisibility(open ? View.VISIBLE : View.GONE);
        timesArrow.setTicked(open); // points up when it is open
    }

    private void savePanelPos() {
        WindowManager.LayoutParams lp = minimized && lpMini != null ? lpMini : panelLp;
        if (lp == null) return;
        Prefs.get(this).edit().putInt(Prefs.PANEL_X, lp.x).putInt(Prefs.PANEL_Y, lp.y).apply();
    }

    private void removeAllOverlays() {
        if (cursor != null) cursor.show(false);
        cursorBtn = cursorMini = null;
        hidePicker();
        hideMarker();
        hideToolbar();
        removeWindow(mini);
        mini = null;
        updateAsk();
        minimized = false;
        if (panel != null && !panelHiddenForEdit) removeWindow(panel);
        panelHiddenForEdit = false;
        panel = null;
    }

    private void updatePanel() {
        if (panel == null) return;
        showCursor();
        int[] lv = new int[4];
        for (int i = 0; i < 4; i++) lv[i] = level(i);
        if (minimized) {
            updateMini(lv);
            return;
        }
        if (panelHiddenForEdit) return;
        updateScrollCap();

        String rl = helperText(Helper.step(this));
        helperLine.setVisibility(rl.isEmpty() ? View.GONE : View.VISIBLE);
        setIf(helperLine, rl);

        SharedPreferences sp = Prefs.get(this);
        boolean raidMode = sp.getBoolean(Prefs.RAID_MODE, false);
        if (shownTab != (raidMode ? 1 : 0)) {
            shownTab = raidMode ? 1 : 0;
            normalBox.setVisibility(raidMode ? View.GONE : View.VISIBLE);
            raidBox.setVisibility(raidMode ? View.VISIBLE : View.GONE);
            tabNormal.setBackground(rounded(raidMode ? TAB_BG : TAB_ON, 8));
            tabNormal.setTextColor(raidMode ? TXT_SEC : Color.WHITE);
            tabRaid.setBackground(rounded(raidMode ? TAB_ON : TAB_BG, 8));
            tabRaid.setTextColor(raidMode ? Color.WHITE : TXT_SEC);
        }
        int preset = Prefs.preset(sp, raidMode ? Prefs.RAID_PRESET : Prefs.PRESET);
        if (preset != shownPreset) {
            shownPreset = preset;
            for (int i = 0; i < Prefs.PRESETS; i++) {
                boolean on = i == preset - 1;
                presetChip[i].setBackground(rounded(on ? KEY_BG : CARD_OFF, 8));
                presetChip[i].setTextColor(on ? KEY_FG : TXT_SEC);
            }
        }
        for (Object[] a : adjusters) {
            setIf((TextView) a[0], show(Prefs.num(sp, (String) a[1], (Integer) a[2]), (String) a[3]));
        }
        String l = State.logTail(1);
        setIf(lastLog, l);
        lastLog.setVisibility(l.isEmpty() ? View.GONE : View.VISIBLE);
        if (raidMode) {
            updateRaid(sp);
            return;
        }

        for (int i = 0; i < 4; i++) {
            if (lv[i] != shownLevel[i]) {
                shownLevel[i] = lv[i];
                cardBox[i].setBackground(rounded(lv[i] == 1 ? CARD_ON : (lv[i] == 2 ? CARD_WAIT : CARD_OFF), 10));
            }
            setIf(cardTitle[i], NAMES[i] + "  " + (isOn(i) ? "ON" : "OFF"));
            String st;
            if (!isOn(i)) st = "Tap to turn on";
            else if (i == 0 && !State.capturing) st = "Waiting for screen capture";
            else if (i == 0) st = State.enterStatus + " \u00B7 " + State.enterPresses + "x";
            else if (i == 3) st = State.tapStatus + " \u00B7 " + State.tapCount + "x";
            else st = status(i);
            setIf(cardSt[i], st);
            refreshKeys(i);
        }

        int mode = sp.getBoolean(Prefs.AT_ALL, false) ? 1 : 0;
        if (mode != shownMode) {
            shownMode = mode;
            modeChip.setText(mode == 1 ? "Tap: all keys together" : "Tap: one by one");
        }
    }

    private void updateRaid(SharedPreferences sp) {
        int lv = raidLevel();
        if (lv != shownRaid) {
            shownRaid = lv;
            raidCard.setBackground(rounded(lv == 1 ? CARD_ON : (lv == 2 ? CARD_WAIT : START), 10));
        }
        setIf(raidTitle, "Raid  " + (State.raidOn ? "ON" : "OFF"));
        int missing = missingStep(sp);
        setIf(raidSt, raidText(missing));
        askBox.setVisibility(State.raidAsks ? View.VISIBLE : View.GONE);

        // the lines of the steps: what is set, or what is happening now
        boolean on = State.raidOn && !State.raidAsks, enter = Prefs.flag(sp, Prefs.RAID_ENTER, true);
        int now = on ? State.raidStep : 0;
        String plan = RaidEngine.plan(sp);
        int times = Prefs.num(sp, Prefs.UP_TIMES, Prefs.D_UP_TIMES), ups = State.raidUps;
        String up = Keys.name(Prefs.num(sp, Prefs.UP_KEY, Prefs.D_UP_KEY));

        boolean noR = !placed(sp, Prefs.R), noE = enter && !placed(sp, Prefs.E);
        showStep(1, now, noR ? "Set its spot first" : now == 1 && !State.raidStatus.isEmpty() ? State.raidStatus
                : "Then wait " + Prefs.seconds(Prefs.num(sp, Prefs.RAID_WAIT, Prefs.D_RAID_WAIT)), noR);
        showStep(2, now, (!raid.isTesting() ? "" : KeyEngine.blocked() != null ? KeyEngine.blocked() + ": " : "Testing: ") + Keys.name(Prefs.num(sp, Prefs.RAID_WALK_KEY, Prefs.D_RAID_WALK_KEY))
                + " for " + Prefs.seconds(Prefs.num(sp, Prefs.RAID_WALK, Prefs.D_RAID_WALK)), false);
        showStep(3, now, plan.isEmpty() ? "Choose what to do here" : noE ? "Set the spot of Enter Bunker" : plan
                + (now == 3 && enter ? " " + State.enterPresses + "x" : ""), plan.isEmpty() || noE);
        showStep(4, now, times == 0 ? "Off" : now == 3 && ups < 0 ? up + ", after the first bunker"
                : now == 3 ? up + ", " + Math.min(ups, times) + " of " + times + " done"
                : up + ", " + (times == 1 ? "once" : times + " times, every "
                        + Prefs.seconds(Prefs.num(sp, Prefs.UP_EVERY, Prefs.D_UP_EVERY))), false);

        if (openStep == 1) {
            setIf(setR, noR ? "Set" : "Change");
            setR.setTextColor(noR ? NEEDS : Color.WHITE);
        } else if (openStep == 2) {
            setIf(testChip, raid.isTesting() ? "Stop" : "Test walk");
            setIf(walkKeyChip, Keys.name(Prefs.num(sp, Prefs.RAID_WALK_KEY, Prefs.D_RAID_WALK_KEY)));
        } else if (openStep == 3) {
            shownRaidHold = fillKeys(raidHold, Prefs.RAID_HOLD, "Raid Hold", shownRaidHold);
            shownRaidTap = fillKeys(raidTap, Prefs.RAID_TAP, "Raid Tap", shownRaidTap);
            int taps = Prefs.keys(sp, Prefs.RAID_TAP).size();
            tapEveryRow.setVisibility(taps > 0 ? View.VISIBLE : View.GONE);
            raidTapMode.setVisibility(taps > 1 ? View.VISIBLE : View.GONE);
            setIf(raidTapMode, Prefs.flag(sp, Prefs.RAID_TAP_ALL, false) ? "Tap: all keys together" : "Tap: one by one");
            enterSwitch.setTicked(enter);
            setIf(raidEnterKey, Keys.name(sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY)));
            setIf(setE, noE ? "Set" : "Change");
            setE.setTextColor(noE ? NEEDS : Color.WHITE);
            spotERow.setVisibility(enter ? View.VISIBLE : View.GONE);
            raidEnterKey.setVisibility(enter ? View.VISIBLE : View.GONE);
        } else if (openStep == 4) {
            setIf(upKeyChip, up);
            upEveryRow.setVisibility(times > 1 ? View.VISIBLE : View.GONE);
        }
    }

    /** Draw one step. now = the step Raid is doing (0 = none). needs = this step has to be set up first. */
    private void showStep(int n, int now, String line, boolean needs) {
        Step s = steps[n];
        int look;
        if (n == 4) {
            int times = Prefs.num(Prefs.get(this), Prefs.UP_TIMES, Prefs.D_UP_TIMES);
            look = now != 3 || times == 0 || State.raidUps < 0 ? 0 : State.raidUps < times ? 1 : 2;
        } else {
            look = now == n || n == 2 && raid.isTesting() ? 1 : now > n && n >= State.raidFrom ? 2 : 0;
        }
        if (look != s.shown) {
            s.shown = look;
            s.box.setBackground(rounded(look == 1 ? CARD_ON : CARD_OFF, 10));
            s.num.setText(look == 2 ? "\u2713" : String.valueOf(n));
            s.num.setBackground(rounded(look == 1 ? Color.WHITE : look == 2 ? BTN_GREEN : NUM_BG, 11));
            s.num.setTextColor(look == 1 ? CARD_ON : Color.WHITE);
        }
        setIf(s.line, line);
        s.line.setTextColor(needs ? NEEDS : look == 1 ? Color.WHITE : SOFT);
        boolean open = openStep == n;
        s.more.setVisibility(open ? View.VISIBLE : View.GONE);
        s.arrow.setTicked(open); // points up when it is open
    }

    /** The line on the Raid button. */
    private String raidText(int missing) {
        if (!State.raidOn) return missing > 0 ? "Set up step " + missing + " first" : "Tap to start";
        if (State.raidStep == 0) return State.raidStatus; // it isn't sure yet, and says why
        String wait = KeyEngine.blocked();
        if (wait != null) return wait;
        if (!State.capturing) return "Waiting for screen capture";
        if (!State.againProblem.isEmpty()) return State.againProblem;
        if (State.raidAsks) return "Answer below to go on";
        if (State.enterOn && State.enterTrouble) return "Enter: " + State.enterStatus;
        return (State.raidCount > 0 && State.raidStep > 1 ? "Raid " + State.raidCount + " \u00B7 " : "") + State.raidStatus;
    }

    /** What is missing before keys can be pressed, or "". */
    private static String helperText(int step) {
        switch (step) {
            case Helper.NOT_INSTALLED: return "Shizuku isn't installed. Open the app for the setup.";
            case Helper.NOT_RUNNING: return "Shizuku isn't started. Open Shizuku and tap Start.";
            case Helper.NOT_ALLOWED: return "Shizuku hasn't allowed this app yet. Open the app.";
            case Helper.STARTING: return "Starting the helper...";
            default: return "";
        }
    }

    // ================================================================== the small bar

    private static final int RAID = 4;
    private LinearLayout mini;
    private WindowManager.LayoutParams lpMini;
    /** Enter, Walk, Hold, Tap. In Raid mode there is only one: Raid. */
    private final TextView[] miniBtn = new TextView[5];
    private final int[] miniShown = { -1, -1, -1, -1, -1 };
    private boolean minimized = false;

    private void minimizePanel() {
        if (panel == null || minimized) return;
        if (marker != null) endEdit();
        hidePicker();
        removeWindow(panel);
        minimized = true;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, true).apply();

        mini = new PanelLayout();
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setPadding(dp(4), dp(4), dp(4), dp(4));
        mini.setBackground(rounded(BG_PANEL, MINI_H / 2f + 4)); // round ends
        GlyphView grip = new GlyphView(this, GlyphView.GRIP, TXT_SEC, 0x00000000, MINI_H);
        mini.addView(grip);
        Arrays.fill(miniBtn, null);
        boolean raidMode = Prefs.get(this).getBoolean(Prefs.RAID_MODE, false);
        for (int i = raidMode ? RAID : 0; i < (raidMode ? RAID + 1 : RAID); i++) {
            final int k = i;
            TextView b = chip(i == RAID ? "Raid" : NAMES[i], 14, CARD_OFF, Color.WHITE);
            b.setPadding(dp(i == RAID ? 18 : 12), 0, dp(i == RAID ? 18 : 12), 0);
            b.setBackground(rounded(CARD_OFF, MINI_H / 2f)); // pill
            b.setMinHeight(dp(MINI_H));
            b.setHeight(dp(MINI_H));
            b.setOnClickListener(v -> {
                haptic(v);
                if (k == RAID) toggleRaid(); else if (k == 0) toggleEnter(); else toggleList(k);
            });
            miniBtn[i] = b;
            mini.addView(b, wrap(i == 0 || i == RAID ? 2 : 4));
        }
        cursorMini = cursorButton(MINI_H);
        cursorMini.setRound(true);
        mini.addView(cursorMini, wrap(4));
        GlyphView open = new GlyphView(this, GlyphView.OPEN, Color.WHITE, BTN, MINI_H);
        open.setRound(true);
        open.setOnClickListener(v -> { haptic(v); restorePanel(); });
        mini.addView(open, wrap(4));
        Arrays.fill(miniShown, -1);

        lpMini = overlayParams(panelLp.x, panelLp.y, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpMini.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        applyAsking();
        makeDraggable(grip, mini, lpMini, () -> { keepOnScreen(mini, lpMini); savePanelPos(); });
        if (!addWindow(mini, lpMini)) {
            mini = null;
            minimized = false;
            addWindow(panel, panelLp);
            return;
        }
        mini.post(() -> keepOnScreen(mini, lpMini));
        int[] lv = new int[4];
        for (int i = 0; i < 4; i++) lv[i] = level(i);
        updateMini(lv);
    }

    private LinearLayout ask;

    /** The question below the small bar, only while Raid asks. */
    private void updateAsk() {
        boolean want = mini != null && State.raidAsks;
        if (!want) {
            removeWindow(ask);
            ask = null;
            return;
        }
        if (ask != null || mini.getHeight() == 0) return;
        ask = new LinearLayout(this);
        ask.setOrientation(LinearLayout.VERTICAL);
        ask.setPadding(dp(12), dp(9), dp(12), dp(12));
        GradientDrawable d = rounded(BG_PANEL, 14);
        d.setStroke(dp(1), NEEDS);
        ask.setBackground(d);
        fillAsk(ask);
        int gap = dp(6), y = lpMini.y + mini.getHeight() + gap, high = dp(90);
        if (y + high > realSize().y) y = lpMini.y - high - gap; // no room below
        WindowManager.LayoutParams lp = overlayParams(lpMini.x, y, dp(250), ViewGroup.LayoutParams.WRAP_CONTENT);
        final LinearLayout a = ask;
        if (addWindow(a, lp)) a.post(() -> keepOnScreen(a, lp));
        else ask = null;
    }

    private void updateMini(int[] lv) {
        updateAsk();
        if (mini == null) return;
        for (int i = 0; i <= RAID; i++) {
            if (miniBtn[i] == null) continue;
            int now = i == RAID ? raidLevel() : lv[i];
            if (now == miniShown[i]) continue;
            miniShown[i] = now;
            miniBtn[i].setBackground(rounded(now == 1 ? BTN_GREEN : (now == 2 ? 0xFFB26A00 : CARD_OFF), MINI_H / 2f));
            miniBtn[i].setTextColor(now == 0 ? 0xFF9E9E9E : Color.WHITE);
        }
    }

    private void restorePanel() {
        if (!minimized) return;
        if (mini != null && lpMini != null) {
            panelLp.x = lpMini.x;
            panelLp.y = lpMini.y;
        }
        removeWindow(mini);
        mini = null;
        updateAsk();
        minimized = false;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, false).apply();
        savePanelPos();
        addWindow(panel, panelLp);
        panel.post(() -> keepOnScreen(panel, panelLp));
        redrawAll();
        updatePanel();
    }

    // ================================================================== choosing a key

    interface KeyPick { void picked(int code); }

    private LinearLayout picker;

    /** A small keyboard on the screen. allowRemove: show "Remove". inUse: the keys this feature uses already (green). */
    private void showPicker(String heading, boolean allowRemove, java.util.Collection<Integer> inUse, KeyPick cb) {
        hidePicker();
        picker = new LinearLayout(this);
        picker.setOrientation(LinearLayout.VERTICAL);
        picker.setPadding(dp(12), dp(8), dp(12), dp(12));
        picker.setBackground(rounded(0xF71B1B1B, 14));

        LinearLayout head = row();
        TextView h = text(14, Color.WHITE, true);
        h.setText("\u2630  " + heading);
        h.setPadding(0, dp(6), dp(10), dp(6));
        head.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (allowRemove) {
            TextView rm = chip("Remove", 13, 0xFF5D2020, Color.WHITE);
            rm.setOnClickListener(v -> { haptic(v); hidePicker(); cb.picked(-1); updatePanel(); });
            head.addView(rm, wrap(6));
        }
        TextView cancel = chip("Cancel", 13, BTN, Color.WHITE);
        cancel.setOnClickListener(v -> { haptic(v); hidePicker(); });
        head.addView(cancel, wrap(6));
        picker.addView(head);

        SharedPreferences sp = Prefs.get(this);
        for (int[] kRow : Keys.ROWS) {
            LinearLayout r = row();
            r.setGravity(Gravity.CENTER);
            for (int code : kRow) {
                String n = Keys.name(code);
                TextView b = keyBadge(n);
                b.setMinWidth(dp(n.length() > 2 ? 58 : 42));
                b.setMinHeight(dp(KEY_TARGET));
                if (inUse.contains(code)) {
                    GradientDrawable d = rounded(IN_USE, 6);
                    d.setStroke(dp(1), 0xFF81C784);
                    b.setBackground(d);
                    b.setTextColor(Color.WHITE);
                }
                b.setOnClickListener(v -> {
                    haptic(v);
                    hidePicker();
                    cb.picked(code);
                    updatePanel();
                });
                r.addView(b, wrap(4));
            }
            picker.addView(r, fill(5));
        }
        TextView note = text(10, TXT_SEC, false);
        note.setText("Green = already used here.");
        picker.addView(note, fill(8));

        WindowManager.LayoutParams lp = overlayParams(0, 0, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        makeDraggable(h, picker, lp, null);
        if (!addWindow(picker, lp)) picker = null;
    }

    private void hidePicker() {
        removeWindow(picker);
        picker = null;
    }

    // ================================================================== placing E and R

    /** The spot whose marker is shown now. */
    private Prefs.Spot placing = Prefs.E;
    private SpotMarker marker;
    private WindowManager.LayoutParams markerLp;
    private boolean panelHiddenForEdit = false;
    private LinearLayout toolbar;
    private TextView tbPick;
    /** Where the toolbar was dragged to (it is hidden while a colour is picked). -1 = not dragged yet. */
    private int tbX = -1, tbY = -1;
    /** Enter was on before: it is turned on again after Done. */
    private boolean enterWasOn = false;
    private boolean picking = false;

    private void startEdit(Prefs.Spot spot) {
        if (marker != null || picking) return;
        if (Prefs.get(this).getBoolean(Prefs.RAID_MODE, false)) allOff(); // Raid stays off afterwards: turning it on makes you walk
        placing = spot;
        enterWasOn = State.enterOn;
        State.setEnter(false); // no key presses while you are placing E
        hidePicker();
        if (panel != null && !minimized && !panelHiddenForEdit) {
            removeWindow(panel);
            panelHiddenForEdit = true;
        }
        showMarker();
        showToolbar();
    }

    private void endEdit() {
        hideMarker();
        hideToolbar();
        if (panelHiddenForEdit && panel != null) addWindow(panel, panelLp);
        panelHiddenForEdit = false;
        redrawAll();
        boolean restore = enterWasOn;
        enterWasOn = false;
        if (restore && !State.enterOn) toggleEnter();
        toast(restore && State.enterOn ? "Saved. Enter is on again." : "Saved");
        updatePanel();
    }

    private void showToolbar() {
        if (toolbar != null) return;
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(12), dp(8), dp(12), dp(10));
        toolbar.setBackground(rounded(BG_PANEL, 12));
        LinearLayout r1 = row();
        TextView tt = text(13, Color.WHITE, true);
        tt.setText("\u2630  " + placing.button + " (" + placing.letter + ")");
        tt.setPadding(0, dp(8), dp(10), dp(8));
        tbPick = chip("Pick color", 13, BTN, Color.WHITE);
        tbPick.setCompoundDrawablePadding(dp(6));
        tbPick.setOnClickListener(v -> { haptic(v); pickColorFromEdit(); });
        GradientDrawable swatch = rounded(0xFF000000 | placing.colorOf(Prefs.get(this)), 3);
        swatch.setStroke(dp(1), Color.WHITE);
        swatch.setSize(dp(16), dp(16));
        tbPick.setCompoundDrawablesWithIntrinsicBounds(swatch, null, null, null);
        TextView done = chip("Done", 13, BTN_GREEN, Color.WHITE);
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        r1.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(tbPick, wrap(6));
        r1.addView(done, wrap(6));
        toolbar.addView(r1);
        TextView hint = text(12, TXT_SEC, false);
        hint.setText("Drag " + placing.letter + " onto plain green of the " + placing.button + " button, not on a letter."
                + (placing == Prefs.R ? " Use the lower half: after a win the button sits a little lower." : "")
                + "\nNothing happens in the game? Tap Pick color while the green button is showing.");
        toolbar.addView(hint, fill(4));
        Point real = realSize();
        int w = Math.min(dp(340), real.x - dp(16));
        final WindowManager.LayoutParams lp = overlayParams(tbX >= 0 ? tbX : (real.x - w) / 2, tbY >= 0 ? tbY : dp(8),
                w, ViewGroup.LayoutParams.WRAP_CONTENT);
        final LinearLayout tb = toolbar;
        makeDraggable(tt, tb, lp, () -> { keepOnScreen(tb, lp); tbX = lp.x; tbY = lp.y; });
        if (!addWindow(tb, lp)) toolbar = null;
    }

    private void hideToolbar() {
        removeWindow(toolbar);
        toolbar = null;
    }

    /** The marker and the toolbar are hidden for a moment, or they would be in the picture. */
    private void pickColorFromEdit() {
        if (picking || marker == null) return;
        picking = true;
        pickFor = placing;
        hideMarker(); // also saves it, so the color is picked where it is now
        hideToolbar();
        main.postDelayed(() -> {
            boolean wasCapturing = State.capturing;
            pickReq = true;
            State.wake();
            if (!wasCapturing) openLaunch(LaunchActivity.EXTRA_CAPTURE);
            final long until = State.now() + (wasCapturing ? 6000 : 60000);
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    if ((pickReq || pickBusy) && State.now() < until) {
                        main.postDelayed(this, 100);
                        return;
                    }
                    pickReq = false; // took too long: don't pick later
                    picking = false;
                    if (panel != null && marker == null && alive) {
                        showMarker();
                        showToolbar();
                    }
                }
            }, 150);
        }, 250); // time for the screen to be drawn without the marker
    }

    /**
     * E or R: a ring with a little window in the middle, because it matters exactly what is under it. The window is about as big
     * as the spot that is watched.
     */
    private final class SpotMarker extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path ring = new Path();

        SpotMarker() {
            super(MainService.this);
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12, getResources().getDisplayMetrics()));
            setContentDescription(placing.letter + ": the spot on the " + placing.button + " button");
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float m = getWidth() / 2f, line = dp(3), out = m - line / 2, in = dp(SPOT_DP) * 0.75f;
            ring.reset();
            ring.setFillType(Path.FillType.EVEN_ODD);
            ring.addCircle(m, m, out, Path.Direction.CW);
            ring.addCircle(m, m, in, Path.Direction.CW);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(ENTER_UI);
            canvas.drawPath(ring, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(line);
            canvas.drawCircle(m, m, out, paint);
            paint.setStrokeWidth(dp(1.5f));
            canvas.drawCircle(m, m, in, paint);
            paint.setStyle(Paint.Style.FILL);
            // the letter in the middle of the ring, above the window
            canvas.drawText(placing.letter, m, (line + m - in) / 2 - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }

    private void showMarker() {
        if (marker != null) return;
        SharedPreferences sp = Prefs.get(this);
        Point real = realSize();
        int size = dp(50);
        int[] spot = placing.at(sp);
        boolean known = spot != null && sp.getInt(placing.sw, -1) == real.x && sp.getInt(placing.sh, -1) == real.y;
        // not placed for this screen size: start where the button usually appears
        // (the window with Raid Again is in the middle of the screen, also on a wide phone)
        float startX = placing == Prefs.R ? real.x / 2f + (placing.startX - 0.5f) * real.y * 16 / 9 : real.x * placing.startX;
        int x = known ? sp.getInt(placing.mx, spot[0] - size / 2) : Math.round(startX) - size / 2;
        int y = known ? sp.getInt(placing.my, spot[1] - size / 2) : Math.round(real.y * placing.startY) - size / 2;
        markerLp = overlayParams(Math.max(0, Math.min(real.x - size, x)), Math.max(0, Math.min(real.y - size, y)), size, size);
        marker = new SpotMarker();
        makeDraggable(marker, marker, markerLp, this::saveMarker);
        if (addWindow(marker, markerLp)) marker.post(this::saveMarker);
        else marker = null;
    }

    private void hideMarker() {
        if (marker == null) return;
        saveMarker();
        removeWindow(marker);
        marker = null;
    }

    private void saveMarker() {
        if (marker == null || marker.getWidth() == 0) return;
        int[] loc = new int[2];
        marker.getLocationOnScreen(loc);
        Point real = realSize();
        Prefs.get(this).edit()
                .putInt(placing.x, loc[0] + marker.getWidth() / 2)
                .putInt(placing.y, loc[1] + marker.getHeight() / 2)
                .putInt(placing.mx, markerLp.x)
                .putInt(placing.my, markerLp.y)
                .putInt(placing.sw, real.x)
                .putInt(placing.sh, real.y)
                .apply();
    }

}
