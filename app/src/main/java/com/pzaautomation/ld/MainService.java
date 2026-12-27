package com.pzaautomation.ld;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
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
 * - the root helper and KeyEngine (Walk, Hold, Tap),
 * - a small copy of the screen and Enter: press F when the picked colour shows up under E,
 * - Raid mode (RaidEngine), and looking for the Raid Again button under R,
 * - the panel, the small bar, the key chooser and the markers E and R.
 */
public class MainService extends Service {

    public static final String EXTRA_CODE = "code", EXTRA_DATA = "data", EXTRA_START_ENTER = "start_enter",
            EXTRA_START_RAID = "start_raid";
    public static final String ACTION_STOP = "com.pzaautomation.ld.STOP";
    public static final String ACTION_SHOW = "com.pzaautomation.ld.SHOW";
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
    private static final String SET_E = "Place E / color", SET_RAID = "Set up";
    /** Time between two looks at Raid Again (ms). Its screen stays for half a minute, so there is no hurry. */
    private static final int AGAIN_EVERY = 400;

    public static volatile MainService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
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
        new Thread(() -> Root.start(this)).start();
        State.log("PZAautomation LD started");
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
        if (intent != null && intent.getBooleanExtra(EXTRA_START_RAID, false) && State.capturing
                && Prefs.get(this).getBoolean(Prefs.RAID_MODE, false)) {
            State.setRaid(true);
        }
        showPanel();
        return START_NOT_STICKY;
    }

    private void startAsForeground(boolean withCapture) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "PZAautomation LD", NotificationManager.IMPORTANCE_LOW));
        PendingIntent piPanel = PendingIntent.getService(this, 1,
                new Intent(this, MainService.class).setAction(ACTION_SHOW),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent piStop = PendingIntent.getService(this, 2,
                new Intent(this, MainService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Icon ic = Icon.createWithResource(this, android.R.drawable.ic_menu_view);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("PZAautomation LD is running")
                .setContentText("Tap to show the panel")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .setContentIntent(piPanel)
                .addAction(new Notification.Action.Builder(ic, "Show panel", piPanel).build())
                .addAction(new Notification.Action.Builder(ic, "Stop everything", piStop).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29 && (withCapture || projection != null)) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    /** Turn everything off, lift the keys, close the panel, stop the service. */
    public void stopEverything() {
        State.stopAll();
        main.post(this::removeAllOverlays);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        alive = false;
        State.stopAll();
        try {
            ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displayListener);
            Prefs.get(this).unregisterOnSharedPreferenceChangeListener(prefListener);
        } catch (Exception ignored) { }
        if (engine != null) engine.interrupt();
        if (raid != null) raid.stop();
        if (keys != null) keys.stop();
        Root.stop();
        stopCapture();
        if (frameThread != null) frameThread.quitSafely();
        main.post(this::removeAllOverlays);
        instance = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        State.log("PZAautomation LD stopped");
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
                vd = projection.createVirtualDisplay("pza-ld", capW, capH, dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
                paused = false;
            }
            State.capturing = true;
            State.log("Screen capture on");
            State.wake();
        } catch (Exception e) {
            State.log("Screen capture failed: " + e.getMessage());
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

    // The screen size is remembered, because Android 9 asks the system every time. Read again when the display changed.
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

    private Point realSize() {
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
    private boolean againNow, againKnown;

    /** Raid is on: look at R when it is time. im = the newest picture, null = nothing new. (Engine thread.) */
    private void lookForAgain(Image im, Cfg c, long now) {
        int run = State.raidRun;
        if (State.againRun != run) {
            State.againSeen = State.againGone = 0;
            State.againRun = run;
            againKnown = false;
            nextAgainAt = 0;
        }
        if (im != null) pictureAt = now;
        if (now < nextAgainAt) return;
        Rect r = spotInCapture(c.again, againRect);
        if (r == null) {
            State.againSeen = State.againGone = 0;
            State.againProblem = c.again.at == null ? "R isn't placed yet" : "Place R again (new screen size)";
            return;
        }
        State.againProblem = "";
        if (im != null) {
            int n = r.width() * r.height();
            againNow = share(read(im, r, c.flip), n, c.again.color) >= NEED_PCT;
            againKnown = true;
        } else if (!againKnown || now - pictureAt < 300) {
            return; // the next picture comes soon. Only when nothing moves on the screen, the last one still counts
        }
        nextAgainAt = now + AGAIN_EVERY;
        if (againNow) {
            State.againGone = 0;
            State.againSeen++;
        } else {
            State.againSeen = 0;
            State.againGone++;
        }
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
                        State.pause(500); // turning Enter on, picking a colour and the start of the capture wake this at once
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
                    State.pause(Math.max(30, nextAgainAt - State.now()));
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
                    State.pause(300);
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
                    if (left > 0) {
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
            startActivity(new Intent(this, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(LaunchActivity.EXTRA_START_ENTER, true));
            return;
        }
        State.setEnter(true);
        updatePanel();
    }

    private void toggleList(int i) {
        String listKey = LIST_KEYS[i];
        boolean on = isOn(i);
        if (!on && Prefs.keys(Prefs.get(this), listKey).isEmpty()) {
            toast(NAMES[i] + " has no key yet. Tap [+] on its card to choose one.");
            return;
        }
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
        if (Prefs.R.at(sp) == null) {
            toast("Raid needs to know where Raid Again is. Tap \"" + SET_RAID + "\" and drag R onto that button.");
            return;
        }
        if (Prefs.ticked(sp, 0) && Prefs.E.at(sp) == null) {
            toast("Enter is ticked, but its spot is missing. Tap \"" + SET_RAID + "\" and drag E onto the Enter Bunker button.");
            return;
        }
        if (RaidEngine.plan(sp).isEmpty()) {
            toast("Nothing to do in the middle yet. In Normal mode, tick Hold, Tap or Enter and choose their keys.");
            return;
        }
        if (raid.isTesting()) raid.test(); // stop the test walk
        if (!State.capturing) {
            startActivity(new Intent(this, LaunchActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(LaunchActivity.EXTRA_START_RAID, true));
            return;
        }
        State.setRaid(true);
        updatePanel();
    }

    /** You pressed the hotkey: everything ticked on, or off when one of them is on. In Raid mode: Raid on or off. */
    void onHotkey() {
        main.post(() -> {
            if (!alive || panel == null || marker != null || picking) return; // not while E or R is being placed
            SharedPreferences sp = Prefs.get(this);
            State.log("Hotkey " + Keys.name(sp.getInt(Prefs.HOTKEY, Prefs.D_HOTKEY)));
            if (sp.getBoolean(Prefs.RAID_MODE, false)) {
                toggleRaid();
                return;
            }
            boolean any = false, on = false;
            for (int i = 0; i < 4; i++) {
                if (!Prefs.ticked(sp, i)) continue;
                any = true;
                on |= isOn(i);
            }
            if (!any) {
                toastShort("Nothing is ticked for the hotkey.");
                return;
            }
            // Enter comes last: it may have to ask for the screen capture first
            for (int i = 3; i >= 0; i--) {
                if (!Prefs.ticked(sp, i) || isOn(i) != on) continue;
                if (i > 0 && !on && Prefs.keys(sp, LIST_KEYS[i]).isEmpty()) continue; // ticked, but it has no key
                if (i == 0) toggleEnter(); else toggleList(i);
            }
        });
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
        if (Prefs.preset(sp) == p) return;
        hidePicker();
        allOff();
        sp.edit().putInt(Prefs.PRESET, p).apply();
        State.log("Preset " + p);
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
    private static final int TAB_ON = 0xFF3D5AFE, TAB_BG = 0xFF0F0F0F;
    private static final int CLOSE_IDLE = 0xFF5D2020, CLOSE_ARMED = 0xFFD32F2F, IN_USE = 0xFF2E7D32;
    private static final long CLOSE_CONFIRM_MS = 3000;
    /** Smallest height of buttons that are used often (dp): the keys on the cards, [+], and the small bar. */
    private static final int KEY_TARGET = 32, MINI_H = 34;
    private long closeArmedAt = 0;
    /** 0 = Enter, 1 = Walk, 2 = Hold, 3 = Tap. */
    static final String[] NAMES = { "Enter", "Walk", "Hold", "Tap" };
    private static final String[] LIST_KEYS = { null, Prefs.WALK_KEYS, Prefs.HOLD_KEYS, Prefs.TAP_KEYS };

    private static boolean isOn(int i) {
        return i == 0 ? State.enterOn : (i == 1 ? State.walkOn : (i == 2 ? State.holdOn : State.tapOn));
    }

    private static String status(int i) {
        return i == 0 ? State.enterStatus : (i == 1 ? State.walkStatus : (i == 2 ? State.holdStatus : State.tapStatus));
    }

    /** 0 = off, 1 = works, 2 = on, but it can't work right now. */
    private static int level(int i) {
        if (!isOn(i)) return 0;
        if (!State.helperOk) return 2;
        if (i == 0) return State.capturing && !State.enterTrouble ? 1 : 2;
        String s = status(i);
        return s.startsWith(KeyEngine.WORKS_HOLD) || s.startsWith(KeyEngine.WORKS_TAP) ? 1 : 2;
    }

    /** The same for Raid. */
    private static int raidLevel() {
        if (!State.raidOn) return 0;
        return State.helperOk && State.capturing && !State.raidTrouble && State.againProblem.isEmpty()
                && !(State.enterOn && State.enterTrouble) ? 1 : 2;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private WindowManager.LayoutParams overlayParams(int x, int y, int w, int h) {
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
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    private boolean addWindow(View v, WindowManager.LayoutParams lp) {
        try {
            wm.addView(v, lp);
            return true;
        } catch (Exception e) {
            toast("The panel can't be shown over the game. Allow \"Display over other apps\" for PZAautomation LD.");
            return false;
        }
    }

    private void removeWindow(View v) {
        if (v == null || wm == null) return;
        try { wm.removeView(v); } catch (Exception ignored) { }
    }

    private GradientDrawable rounded(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView chip(String text, float sp, int bg, int fg) {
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
        TextView b = chip(text, 12, KEY_BG, KEY_FG);
        b.setMinWidth(dp(30));
        b.setPadding(dp(7), dp(3), dp(7), dp(3));
        GradientDrawable d = rounded(KEY_BG, 6);
        d.setStroke(dp(1), 0xFF90A4AE);
        b.setBackground(d);
        return b;
    }

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LinearLayout.LayoutParams fill(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams weight(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrap(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private static void setIf(TextView t, String s) {
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private static void haptic(View v) {
        try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
    }

    private void keepOnScreen(View v, WindowManager.LayoutParams lp) {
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

    private void makeDraggable(View handle, final View window, final WindowManager.LayoutParams lp, final Runnable onDrop) {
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
        int cap = Math.max(dp(120), realSize().y - dp(16 + 44 + 16));
        if (cap != bodyScroll.maxPx) {
            bodyScroll.maxPx = cap;
            bodyScroll.requestLayout();
        }
    }

    private LinearLayout panel, timesBox, normalBox, raidBox, raidCard;
    private WindowManager.LayoutParams panelLp;
    private TextView title, rootLine, timesHead, modeChip, lastLog;
    private TextView tabNormal, tabRaid, tickHint, raidTitle, raidSt, raidKey, setupSt, testChip, walkKeyChip, upKeyChip;
    private final TextView[] presetChip = new TextView[Prefs.PRESETS];
    private final GlyphView[] tick = new GlyphView[4];
    private int shownRaid = -1, shownPreset = 0;
    /** 0 = Normal, 1 = Raid, -1 = has to be drawn again. */
    private int shownTab = -1;
    private final LinearLayout[] cardBox = new LinearLayout[4], keyRow = new LinearLayout[4];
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
                    dp(320), ViewGroup.LayoutParams.WRAP_CONTENT);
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
        c.setPadding(dp(2), dp(5), dp(6), dp(5));
        c.setBackground(rounded(CARD_OFF, 10));
        GlyphView tk = new GlyphView(this, GlyphView.TICK, Color.WHITE, 0x00000000, 32);
        tk.setContentDescription(NAMES[i] + ": use with the hotkey");
        tk.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean on = !Prefs.ticked(sp, i);
            Prefs.setTicked(sp, i, on);
            tk.setTicked(on);
            State.log(NAMES[i] + (on ? ": ticked" : ": not ticked"));
        });
        c.addView(tk);
        tick[i] = tk;
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(12, Color.WHITE, true);
        t.setSingleLine(true);
        TextView s = text(10, 0xFFE0E0E0, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(t);
        left.addView(s, fill(1));
        left.setClickable(true);
        left.setOnClickListener(v -> {
            haptic(v);
            if (i == 0) toggleEnter(); else toggleList(i);
        });
        c.addView(left, weight(2));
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
        String sig;
        List<Integer> list = null;
        if (i == 0) {
            sig = String.valueOf(sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY));
        } else {
            list = Prefs.keys(sp, LIST_KEYS[i]);
            sig = list.toString();
        }
        if (sig.equals(shownKeys[i])) return;
        shownKeys[i] = sig;
        LinearLayout kr = keyRow[i];
        kr.removeAllViews();
        if (i == 0) {
            int code = sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY);
            TextView b = keyBadge(Keys.name(code));
            b.setMinHeight(dp(KEY_TARGET));
            b.setOnClickListener(v -> {
                haptic(v);
                showPicker("The key that enters the bunker", false, java.util.Collections.singletonList(code), k -> {
                    if (isHotkey(k)) return;
                    Prefs.get(this).edit().putInt(Prefs.ENTER_KEY, k).apply();
                    State.log("Enter key: " + Keys.name(k));
                });
            });
            kr.addView(b);
            return;
        }
        final String listKey = LIST_KEYS[i];
        for (int j = 0; j < list.size(); j++) {
            final int idx = j;
            TextView b = keyBadge(Keys.name(list.get(j)));
            b.setMinHeight(dp(KEY_TARGET));
            b.setOnClickListener(v -> {
                haptic(v);
                List<Integer> now = Prefs.keys(Prefs.get(this), listKey);
                if (idx >= now.size()) return;
                showPicker(NAMES[i] + ": change or remove " + Keys.name(now.get(idx)), true, now, k -> {
                    List<Integer> cur = Prefs.keys(Prefs.get(this), listKey);
                    if (idx >= cur.size()) return;
                    if (k >= 0 && isHotkey(k)) return;
                    if (k < 0) cur.remove(idx);
                    else if (cur.get(idx) == k) return; // the same key: nothing changes
                    else if (cur.contains(k)) {
                        toastShort(Keys.name(k) + " is already in " + NAMES[i] + ".");
                        return;
                    } else cur.set(idx, k);
                    Prefs.setKeys(Prefs.get(this), listKey, cur);
                    State.log(NAMES[i] + " keys: " + cur.size());
                });
            });
            kr.addView(b, wrap(j == 0 ? 0 : 4));
        }
        if (list.size() < Prefs.maxKeys(listKey)) {
            TextView add = chip("+", 14, BTN, Color.WHITE);
            add.setPadding(dp(11), dp(3), dp(11), dp(3));
            add.setMinHeight(dp(KEY_TARGET));
            add.setMinWidth(dp(KEY_TARGET));
            add.setOnClickListener(v -> {
                haptic(v);
                showPicker(NAMES[i] + ": add a key", false, Prefs.keys(Prefs.get(this), listKey), k -> {
                    if (isHotkey(k)) return;
                    List<Integer> cur = Prefs.keys(Prefs.get(this), listKey);
                    if (cur.contains(k)) {
                        toastShort(Keys.name(k) + " is already in " + NAMES[i] + ".");
                        return;
                    }
                    if (cur.size() >= Prefs.maxKeys(listKey)) return;
                    cur.add(k);
                    Prefs.setKeys(Prefs.get(this), listKey, cur);
                    State.log(NAMES[i] + ": added " + Keys.name(k));
                });
            });
            kr.addView(add, wrap(list.isEmpty() ? 0 : 4));
        }
    }

    /** The hotkey can't also be a key the app presses: while the app holds it, your own press wouldn't arrive. */
    private boolean isHotkey(int k) {
        SharedPreferences sp = Prefs.get(this);
        if (!sp.getBoolean(Prefs.HOTKEY_ON, true) || sp.getInt(Prefs.HOTKEY, Prefs.D_HOTKEY) != k) return false;
        toast(Keys.name(k) + " is your hotkey. Choose another key here, or change the hotkey in the app.");
        return true;
    }

    /** How a value is written: ms, s (saved as ms) or x (a number). */
    private static String show(int v, String unit) {
        return "s".equals(unit) ? Prefs.seconds(v) : "x".equals(unit) ? String.valueOf(v) : v + " " + unit;
    }

    private void adjustRow(LinearLayout parent, String label, String key, int def, int[] steps) {
        adjustRow(parent, label, key, def, steps, "ms");
    }

    private void adjustRow(LinearLayout parent, String label, String key, int def, int[] steps, String unit) {
        LinearLayout r = row();
        TextView l = text(11, TXT_SEC, false);
        l.setText(label);
        TextView minus = chip("\u2212", 14, BTN, Color.WHITE);
        minus.setMinWidth(dp(40));
        minus.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView plus = chip("+", 14, BTN, Color.WHITE);
        plus.setMinWidth(dp(40));
        plus.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView val = text(12, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(66));
        View.OnClickListener step = v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            int cur = Prefs.num(sp, key, def);
            int next = Prefs.step(steps, cur, v == plus ? 1 : -1);
            if (next == cur) return;
            sp.edit().putInt(Prefs.slot(sp, key), next).apply();
            val.setText(show(next, unit));
            State.log(label + ": " + show(next, unit));
        };
        minus.setOnClickListener(step);
        plus.setOnClickListener(step);
        val.setText(show(Prefs.num(Prefs.get(this), key, def), unit));
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(minus, wrap(4));
        r.addView(val, wrap(0));
        r.addView(plus, wrap(0));
        parent.addView(r, fill(4));
        adjusters.add(new Object[] { val, key, def, unit });
    }

    /** One key that can be changed (the key for walking to the middle, and the one for the weapon). */
    private TextView keyChip(String heading, String key, int def) {
        TextView b = keyBadge(Keys.name(Prefs.num(Prefs.get(this), key, def)));
        b.setMinHeight(dp(KEY_TARGET));
        b.setOnClickListener(v -> {
            haptic(v);
            int now = Prefs.num(Prefs.get(this), key, def);
            showPicker(heading, false, java.util.Collections.singletonList(now), k -> {
                if (isHotkey(k)) return;
                SharedPreferences sp = Prefs.get(this);
                sp.edit().putInt(Prefs.slot(sp, key), k).apply();
                State.log(heading + ": " + Keys.name(k));
            });
        });
        return b;
    }

    /** Normal | Raid, and below it the presets. */
    private void addModeAndPresets(LinearLayout parent) {
        LinearLayout tabs = row();
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabs.setBackground(rounded(TAB_BG, 10));
        tabNormal = chip("Normal", 12, TAB_BG, TXT_SEC);
        tabRaid = chip("Raid", 12, TAB_BG, TXT_SEC);
        tabNormal.setOnClickListener(v -> { haptic(v); setRaidMode(false); });
        tabRaid.setOnClickListener(v -> { haptic(v); setRaidMode(true); });
        tabs.addView(tabNormal, weight(0));
        tabs.addView(tabRaid, weight(0));
        parent.addView(tabs, fill(2));

        LinearLayout pr = row();
        TextView l = text(11, TXT_SEC, false);
        l.setText("Preset");
        l.setMinWidth(dp(46));
        pr.addView(l);
        for (int i = 0; i < Prefs.PRESETS; i++) {
            final int p = i + 1;
            TextView b = chip(String.valueOf(p), 12, CARD_OFF, TXT_SEC);
            b.setPadding(dp(6), dp(6), dp(6), dp(6));
            b.setOnClickListener(v -> { haptic(v); setPreset(p); });
            presetChip[i] = b;
            pr.addView(b, weight(4));
        }
        parent.addView(pr, fill(6));
    }

    /** A grey box with a name on the left and something to tap on the right. */
    private LinearLayout box(LinearLayout parent, String name, View... right) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(10), dp(5), dp(6), dp(6));
        b.setBackground(rounded(CARD_OFF, 10));
        LinearLayout r = row();
        TextView t = text(12, Color.WHITE, true);
        t.setText(name);
        r.addView(t, weight(0));
        for (View v : right) r.addView(v, wrap(6));
        b.addView(r);
        parent.addView(b, fill(4));
        return b;
    }

    /** Raid mode: one big button, walking to the middle, the weapon, and the two spots. */
    private void buildRaid(LinearLayout body) {
        raidCard = new LinearLayout(this);
        raidCard.setOrientation(LinearLayout.VERTICAL);
        raidCard.setPadding(dp(12), dp(9), dp(12), dp(9));
        raidCard.setClickable(true);
        raidCard.setOnClickListener(v -> { haptic(v); toggleRaid(); });
        LinearLayout r = row();
        raidTitle = text(15, Color.WHITE, true);
        raidKey = text(10, 0xFFE0E0E0, true);
        raidKey.setPadding(dp(5), 0, dp(5), 0);
        GradientDrawable d = rounded(0x00000000, 4);
        d.setStroke(dp(1), 0xFF9E9E9E);
        raidKey.setBackground(d);
        r.addView(raidTitle);
        r.addView(raidKey, wrap(8));
        raidCard.addView(r);
        raidSt = text(11, 0xFFE0E0E0, false);
        raidSt.setMaxLines(2);
        raidSt.setEllipsize(TextUtils.TruncateAt.END);
        raidCard.addView(raidSt, fill(2));
        body.addView(raidCard, fill(6));

        testChip = chip("Test", 12, BTN, Color.WHITE);
        testChip.setMinHeight(dp(KEY_TARGET));
        testChip.setPadding(dp(12), dp(3), dp(12), dp(3));
        testChip.setOnClickListener(v -> {
            haptic(v);
            if (State.raidOn) toastShort("Turn Raid off first.");
            else if (!State.helperOk) toastShort("Root isn't ready.");
            else raid.test();
            updatePanel();
        });
        walkKeyChip = keyChip("Walk to the middle", Prefs.RAID_WALK_KEY, Prefs.D_RAID_WALK_KEY);
        LinearLayout walk = box(body, "Walk to the middle", testChip, walkKeyChip);
        adjustRow(walk, "Wait after Raid Again", Prefs.RAID_WAIT, Prefs.D_RAID_WAIT, Prefs.RAID_WAIT_STEPS, "s");
        adjustRow(walk, "Walk for", Prefs.RAID_WALK, Prefs.D_RAID_WALK, Prefs.RAID_WALK_STEPS, "s");

        upKeyChip = keyChip("Upgrade weapon", Prefs.UP_KEY, Prefs.D_UP_KEY);
        LinearLayout up = box(body, "Upgrade weapon", upKeyChip);
        adjustRow(up, "How many times", Prefs.UP_TIMES, Prefs.D_UP_TIMES, Prefs.UP_TIMES_STEPS, "x");
        adjustRow(up, "How often", Prefs.UP_EVERY, Prefs.D_UP_EVERY, Prefs.UP_EVERY_STEPS, "s");

        TextView set = chip(SET_RAID, 12, BTN, Color.WHITE);
        set.setMinHeight(dp(KEY_TARGET));
        set.setOnClickListener(v -> { haptic(v); startEdit(); });
        LinearLayout setup = box(body, "Setup", set);
        setupSt = text(11, TXT_SEC, false);
        setup.addView(setupSt);
    }

    private void buildPanel() {
        redrawAll();
        adjusters.clear();
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(6), dp(10), dp(10));
        panel.setBackground(rounded(BG_PANEL, 14));

        LinearLayout head = row();
        title = text(12, TXT_SEC, false);
        title.setText("\u2630  PZAautomation LD");
        title.setPadding(dp(2), dp(6), dp(6), dp(6));
        GlyphView min = new GlyphView(this, GlyphView.MIN, Color.WHITE, BTN, 34);
        min.setOnClickListener(v -> { haptic(v); minimizePanel(); });
        GlyphView close = new GlyphView(this, GlyphView.CLOSE, Color.WHITE, CLOSE_IDLE, 34);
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
        head.addView(min, wrap(0));
        head.addView(close, wrap(14));
        panel.addView(head);

        // the part below the title scrolls when it is taller than the screen (small LDPlayer resolution)
        bodyScroll = new CappedScroll(this);
        // no scrollbar: on Android 9 it catches mouse clicks at the right edge, and then [+] and + there can't be clicked.
        // Scrolling still works (mouse wheel or dragging).
        bodyScroll.setVerticalScrollBarEnabled(false);
        bodyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        bodyScroll.addView(body);
        panel.addView(bodyScroll, fill(0));
        updateScrollCap();

        rootLine = text(10, 0xFFFFB74D, false);
        rootLine.setVisibility(View.GONE);
        body.addView(rootLine, fill(0));
        addModeAndPresets(body);

        raidBox = new LinearLayout(this);
        raidBox.setOrientation(LinearLayout.VERTICAL);
        buildRaid(raidBox);
        body.addView(raidBox, fill(0));

        normalBox = new LinearLayout(this);
        normalBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(normalBox, fill(0));
        for (int i = 0; i < 4; i++) normalBox.addView(card(i), fill(i == 0 ? 6 : 4));
        tickHint = text(10, 0xFF8E8E8E, false);
        normalBox.addView(tickHint, fill(4));

        timesHead = chip("", 11, 0xFF222222, TXT_SEC);
        timesHead.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        timesHead.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean open = !sp.getBoolean(Prefs.PANEL_TIMES, false);
            sp.edit().putBoolean(Prefs.PANEL_TIMES, open).apply();
            applyTimesOpen(open);
            panel.post(() -> keepOnScreen(panel, panelLp));
        });
        normalBox.addView(timesHead, fill(6));
        timesBox = new LinearLayout(this);
        timesBox.setOrientation(LinearLayout.VERTICAL);
        adjustRow(timesBox, "Enter: wait before key", Prefs.ENTER_WAIT, Prefs.D_ENTER_WAIT, Prefs.ENTER_WAIT_STEPS);
        adjustRow(timesBox, "Enter: press length", Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS, Prefs.ENTER_PRESS_STEPS);
        adjustRow(timesBox, "Enter: press again after", Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY, Prefs.ENTER_RETRY_STEPS);
        adjustRow(timesBox, "Tap: every", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS);
        adjustRow(timesBox, "Tap: press length", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS);
        modeChip = chip("", 11, BTN, Color.WHITE);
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

        TextView pos = chip(SET_E, 12, BTN, Color.WHITE);
        pos.setOnClickListener(v -> { haptic(v); startEdit(); });
        normalBox.addView(pos, fill(8));

        lastLog = text(10, 0xFF8E8E8E, false);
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
    }

    private void applyTimesOpen(boolean open) {
        timesBox.setVisibility(open ? View.VISIBLE : View.GONE);
        timesHead.setText((open ? "\u25BE" : "\u25B8") + "  Times (ms)");
    }

    private void savePanelPos() {
        WindowManager.LayoutParams lp = minimized && lpMini != null ? lpMini : panelLp;
        if (lp == null) return;
        Prefs.get(this).edit().putInt(Prefs.PANEL_X, lp.x).putInt(Prefs.PANEL_Y, lp.y).apply();
    }

    private void removeAllOverlays() {
        hidePicker();
        hideMarker();
        hideToolbar();
        removeWindow(mini);
        mini = null;
        minimized = false;
        if (panel != null && !panelHiddenForEdit) removeWindow(panel);
        panelHiddenForEdit = false;
        panel = null;
    }

    private void updatePanel() {
        if (panel == null) return;
        int[] lv = new int[4];
        for (int i = 0; i < 4; i++) lv[i] = level(i);
        if (minimized) {
            updateMini(lv);
            return;
        }
        if (panelHiddenForEdit) return;
        updateScrollCap();

        String rl = State.helperOk ? "" : "Root: " + (State.helperInfo.isEmpty() ? "not started" : State.helperInfo);
        rootLine.setVisibility(rl.isEmpty() ? View.GONE : View.VISIBLE);
        setIf(rootLine, rl);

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
        int preset = Prefs.preset(sp);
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
        setIf(lastLog, l.isEmpty() ? "-" : l);
        String hot = sp.getBoolean(Prefs.HOTKEY_ON, true) ? Keys.name(sp.getInt(Prefs.HOTKEY, Prefs.D_HOTKEY)) : "";
        if (raidMode) {
            updateRaid(sp, hot);
            return;
        }
        setIf(tickHint, hot.isEmpty() ? "Ticked: Raid uses it. The hotkey is off." : "Ticked: hotkey " + hot + " and Raid use it.");

        for (int i = 0; i < 4; i++) {
            tick[i].setTicked(Prefs.ticked(sp, i));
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

    private void updateRaid(SharedPreferences sp, String hot) {
        int lv = raidLevel();
        if (lv != shownRaid) {
            shownRaid = lv;
            raidCard.setBackground(rounded(lv == 1 ? CARD_ON : (lv == 2 ? CARD_WAIT : CARD_OFF), 10));
        }
        setIf(raidTitle, "Raid  " + (State.raidOn ? "ON" : "OFF"));
        raidKey.setVisibility(hot.isEmpty() ? View.GONE : View.VISIBLE);
        setIf(raidKey, hot);
        setIf(raidSt, raidText(sp));
        setIf(testChip, raid.isTesting() ? "Stop" : "Test");
        setIf(walkKeyChip, Keys.name(Prefs.num(sp, Prefs.RAID_WALK_KEY, Prefs.D_RAID_WALK_KEY)));
        setIf(upKeyChip, Keys.name(Prefs.num(sp, Prefs.UP_KEY, Prefs.D_UP_KEY)));
        setIf(setupSt, "Raid Again " + placed(sp, Prefs.R) + "  \u00B7  Enter Bunker " + placed(sp, Prefs.E));
    }

    /** The line on the Raid card: what it is doing, what is wrong, or what it would do. */
    private String raidText(SharedPreferences sp) {
        String plan = RaidEngine.plan(sp);
        if (!State.raidOn) {
            return plan.isEmpty() ? "Tick Hold, Tap or Enter in Normal mode first" : "In the middle: " + plan;
        }
        if (!State.helperOk) return "Root isn't ready";
        if (!State.capturing) return "Waiting for screen capture";
        if (!State.againProblem.isEmpty()) return State.againProblem;
        if (State.enterOn && State.enterTrouble) return "Enter: " + State.enterStatus;
        return State.raidStatus;
    }

    /** Is this spot placed for the current screen size? */
    private String placed(SharedPreferences sp, Prefs.Spot s) {
        Point real = realSize();
        if (s.at(sp) == null) return "not placed";
        return sp.getInt(s.sw, -1) == real.x && sp.getInt(s.sh, -1) == real.y ? "\u2713" : "place again";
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

        mini = row();
        mini.setPadding(dp(4), dp(4), dp(4), dp(4));
        mini.setBackground(rounded(BG_PANEL, MINI_H / 2f + 4)); // round ends
        GlyphView grip = new GlyphView(this, GlyphView.GRIP, TXT_SEC, 0x00000000, MINI_H);
        mini.addView(grip);
        Arrays.fill(miniBtn, null);
        boolean raidMode = Prefs.get(this).getBoolean(Prefs.RAID_MODE, false);
        for (int i = raidMode ? RAID : 0; i < (raidMode ? RAID + 1 : RAID); i++) {
            final int k = i;
            TextView b = chip(i == RAID ? "Raid" : NAMES[i], 12, CARD_OFF, Color.WHITE);
            b.setPadding(dp(i == RAID ? 16 : 12), 0, dp(i == RAID ? 16 : 12), 0);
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
        GlyphView open = new GlyphView(this, GlyphView.OPEN, Color.WHITE, BTN, MINI_H);
        open.setRound(true);
        open.setOnClickListener(v -> { haptic(v); restorePanel(); });
        mini.addView(open, wrap(4));
        Arrays.fill(miniShown, -1);

        lpMini = overlayParams(panelLp.x, panelLp.y, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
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

    private void updateMini(int[] lv) {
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
        TextView h = text(13, Color.WHITE, true);
        h.setText("\u2630  " + heading);
        h.setPadding(0, dp(6), dp(10), dp(6));
        head.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (allowRemove) {
            TextView rm = chip("Remove", 12, 0xFF5D2020, Color.WHITE);
            rm.setOnClickListener(v -> { haptic(v); hidePicker(); cb.picked(-1); updatePanel(); });
            head.addView(rm, wrap(6));
        }
        TextView cancel = chip("Cancel", 12, BTN, Color.WHITE);
        cancel.setOnClickListener(v -> { haptic(v); hidePicker(); });
        head.addView(cancel, wrap(6));
        picker.addView(head);

        for (int[] kRow : Keys.ROWS) {
            LinearLayout r = row();
            r.setGravity(Gravity.CENTER);
            for (int code : kRow) {
                String n = Keys.name(code);
                TextView b = keyBadge(n);
                b.setMinWidth(dp(n.length() > 2 ? 54 : 36));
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
        note.setText("Green = already used here. The app presses these keys inside LDPlayer, your PC keyboard stays free.");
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

    /** The spot whose marker is shown now. In Raid mode you can switch between R and E, in Normal mode it is E. */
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

    private void startEdit() {
        if (marker != null || picking) return;
        if (Prefs.get(this).getBoolean(Prefs.RAID_MODE, false)) {
            allOff(); // Raid stays off afterwards: turning it on makes you walk
            placing = Prefs.R;
        } else {
            placing = Prefs.E;
        }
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
        boolean raidMode = Prefs.get(this).getBoolean(Prefs.RAID_MODE, false);
        TextView tt = text(13, Color.WHITE, true);
        tt.setText("\u2630  Place " + placing.letter);
        tt.setPadding(0, dp(8), dp(10), dp(8));
        tbPick = chip("Pick color", 12, BTN, Color.WHITE);
        tbPick.setCompoundDrawablePadding(dp(6));
        tbPick.setOnClickListener(v -> { haptic(v); pickColorFromEdit(); });
        GradientDrawable swatch = rounded(0xFF000000 | placing.colorOf(Prefs.get(this)), 3);
        swatch.setStroke(dp(1), Color.WHITE);
        swatch.setSize(dp(16), dp(16));
        tbPick.setCompoundDrawablesWithIntrinsicBounds(swatch, null, null, null);
        TextView done = chip("Done", 12, BTN_GREEN, Color.WHITE);
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        r1.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(tbPick, wrap(6));
        r1.addView(done, wrap(6));
        toolbar.addView(r1);
        if (raidMode) {
            LinearLayout tabs = row();
            tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
            tabs.setBackground(rounded(TAB_BG, 10));
            for (Prefs.Spot s : new Prefs.Spot[] { Prefs.R, Prefs.E }) {
                boolean on = s == placing;
                TextView b = chip(s.letter + "  " + s.button, 12, on ? TAB_ON : TAB_BG, on ? Color.WHITE : TXT_SEC);
                b.setOnClickListener(v -> {
                    haptic(v);
                    if (s == placing || picking) return;
                    hideMarker(); // also saves it
                    hideToolbar();
                    placing = s;
                    showMarker();
                    showToolbar();
                });
                tabs.addView(b, weight(0));
            }
            toolbar.addView(tabs, fill(4));
        }
        TextView hint = text(11, TXT_SEC, false);
        hint.setText("Drag " + placing.letter + " so its little window is on plain green of the " + placing.button
                + " button, not on a letter." + (placing == Prefs.R ? " Raid clicks there." : "")
                + "\nThe green is set already. If " + (placing == Prefs.R ? "Raid" : "Enter")
                + " doesn't react, tap Pick color while " + placing.button + " is showing.");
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
            if (!wasCapturing) startActivity(new Intent(this, LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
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
        int x = known ? sp.getInt(placing.mx, spot[0] - size / 2) : Math.round(real.x * placing.startX) - size / 2;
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

    /** For "Test the Enter key" in the app. */
    public void testKey(int code) {
        keys.testKey(code);
    }
}
