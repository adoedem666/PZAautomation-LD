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
 * - the panel, the small bar, the key chooser and the marker E.
 */
public class MainService extends Service {

    public static final String EXTRA_CODE = "code", EXTRA_DATA = "data", EXTRA_START_ENTER = "start_enter";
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
    private static final String SET_E = "Place E / color";

    public static volatile MainService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private KeyEngine keys;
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
                        if (State.enterOn) {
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
        int checkMs, waitMs, pressMs, retryMs, key, color;
        boolean flip;
        int[] spot; // E: {x, y} on the screen, null = not placed
        int spotSW, spotSH;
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
        c.color = Prefs.enterColor(sp);
        c.flip = sp.getBoolean(Prefs.FLIP, false);
        c.spot = Prefs.enterSpot(sp);
        c.spotSW = sp.getInt(Prefs.ENTER_SW, -1);
        c.spotSH = sp.getInt(Prefs.ENTER_SH, -1);
        cfg = c;
        return c;
    }

    // ================================================================== the spot under E

    private final Rect spotRect = new Rect(); // reused (engine thread only)

    /** The spot in the capture, or null when E isn't placed for this screen size. */
    private Rect spotInCapture(Cfg c) {
        if (c.spot == null || c.spotSW != realW || c.spotSH != realH) return null;
        int x = Math.round((c.spot[0] + 0.5f) * capW / realW - 0.5f), y = Math.round((c.spot[1] + 0.5f) * capH / realH - 0.5f);
        Rect r = spotRect;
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

    /** The colour under E is wanted (done by the engine thread, as soon as the screen is being copied). */
    public static volatile boolean pickReq = false;
    /** The colour is being picked right now. */
    public static volatile boolean pickBusy = false;

    private void pickColor() throws InterruptedException {
        Cfg c = cfg();
        setPaused(false);
        checkSize();
        Rect spot = spotInCapture(c);
        if (spot == null) {
            toast("E isn't placed for this screen size. Drag it onto the Enter Bunker button, then pick again.");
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
            toast(mixed ? "More than one color under E. Move it to plain green, not on a letter, and pick again."
                    : color < 0 ? "No new picture from the screen yet. Try again."
                    : "The color under E kept changing. Pick again while Enter Bunker is showing.");
            return;
        }
        Prefs.get(this).edit().putInt(Prefs.ENTER_COLOR, color).apply();
        State.log("Color picked: " + hex(color));
        int red = color >> 16, green = color >> 8 & 0xFF, blue = color & 0xFF;
        toast(green >= 140 && green - red >= 60 && green - blue >= 60
                ? "Color saved. Enter presses the key when it sees this color under E."
                : "Color saved, but it isn't bright green. If Enter Bunker wasn't showing under E, pick again.");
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
                if (!State.capturing || !State.enterOn) {
                    setPaused(true); // the screen is only copied while Enter is on
                    color = false;
                    armed = true;
                    gone = presses = 0;
                    seenAt = lostAt = 0;
                    State.spotPct = 0;
                    State.idle(gen, 60_000); // turning Enter on, picking a colour and the start of the capture wake this at once
                    continue;
                }
                setPaused(false);
                checkSize();
                Rect spot = spotInCapture(c);
                if (spot == null) {
                    State.enterTrouble = true;
                    State.enterStatus = c.spot == null ? "E isn't placed yet" : "Place E again (new screen size)";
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
                        int pct = share(p, n, c.color);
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
                    } finally {
                        im.close();
                    }
                }

                if (!color) {
                    // (a screen that stands still sends no new pictures, so one is enough after a while)
                    if (!armed && gone > 0 && now - goneAt >= (gone >= GONE_PICTURES ? GONE_MS : 250)) {
                        State.log("Color gone +" + (lostAt - seenAt) + " ms after it showed \u00B7 now " + hex(goneColor)
                                + " \u00B7 " + Keys.name(c.key) + " " + presses + "x");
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
        if (Prefs.enterSpot(Prefs.get(this)) == null) {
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
        if (i == 1) State.setWalk(!on);
        else if (i == 2) State.setHold(!on);
        else State.setTap(!on);
        updatePanel();
    }

    // ================================================================== small helpers for the screens

    private static final int BG_PANEL = 0xF2161616, BTN = 0xFF3A3A3A, BTN_GREEN = 0xFF2E7D32;
    private static final int CARD_OFF = 0xFF262626, CARD_ON = 0xFF1E5E2A, CARD_WAIT = 0xFF7A4508;
    private static final int TXT_SEC = 0xFFB0B0B0, KEY_BG = 0xFFECEFF1, KEY_FG = 0xFF202124;
    private static final int ENTER_UI = 0xE0A65F00;
    private static final int CLOSE_IDLE = 0xFF5D2020, CLOSE_ARMED = 0xFFD32F2F, IN_USE = 0xFF2E7D32;
    private static final long CLOSE_CONFIRM_MS = 3000;
    /** Smallest height of buttons that are used often (dp): the keys on the cards, [+], and the small bar. */
    private static final int KEY_TARGET = 38, MINI_H = 42;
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
        if (KeyEngine.blocked() != null) return 2;
        if (i == 0) return State.capturing && !State.enterTrouble ? 1 : 2;
        String s = status(i);
        return s.startsWith(KeyEngine.WORKS_HOLD) || s.startsWith(KeyEngine.WORKS_TAP) ? 1 : 2;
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
        // the whole screen counts, also next to the camera and under bars, so x and y are always real screen positions
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        return lp;
    }

    private boolean addWindow(View v, WindowManager.LayoutParams lp) {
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
                touchedOutside();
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
        if (lookPending || !State.anyOn()) return;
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
        });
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
        TextView b = chip(text, 13, KEY_BG, KEY_FG);
        b.setMinWidth(dp(34));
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
        int cap = Math.max(dp(120), realSize().y - dp(16 + 46 + 16));
        if (cap != bodyScroll.maxPx) {
            bodyScroll.maxPx = cap;
            bodyScroll.requestLayout();
        }
    }

    private LinearLayout panel, timesBox;
    private WindowManager.LayoutParams panelLp;
    private TextView title, helperLine, timesHead, modeChip, lastLog;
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
        c.setPadding(dp(10), dp(5), dp(6), dp(5));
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
        c.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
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

    private void adjustRow(LinearLayout parent, String label, String key, int def, int[] steps) {
        LinearLayout r = row();
        TextView l = text(12, TXT_SEC, false);
        l.setText(label);
        TextView minus = chip("\u2212", 16, BTN, Color.WHITE);
        minus.setMinWidth(dp(42));
        minus.setMinHeight(dp(36));
        minus.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView plus = chip("+", 16, BTN, Color.WHITE);
        plus.setMinWidth(dp(42));
        plus.setMinHeight(dp(36));
        plus.setPadding(dp(8), dp(4), dp(8), dp(4));
        TextView val = text(13, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(66));
        View.OnClickListener step = v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            int cur = sp.getInt(key, def);
            int next = Prefs.step(steps, cur, v == plus ? 1 : -1);
            if (next == cur) return;
            sp.edit().putInt(key, next).apply();
            val.setText(next + " ms");
            State.log(label + ": " + next + " ms");
        };
        minus.setOnClickListener(step);
        plus.setOnClickListener(step);
        val.setText(Prefs.get(this).getInt(key, def) + " ms");
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(minus, wrap(4));
        r.addView(val, wrap(0));
        r.addView(plus, wrap(0));
        parent.addView(r, fill(4));
        adjusters.add(new Object[] { val, key, def });
    }

    private void buildPanel() {
        Arrays.fill(shownLevel, -1);
        shownMode = -1;
        adjusters.clear();
        panel = new PanelLayout();
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(6), dp(10), dp(10));
        panel.setBackground(rounded(BG_PANEL, 14));

        LinearLayout head = row();
        title = text(13, TXT_SEC, false);
        title.setMinHeight(dp(40));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setText("\u2630  PZAautomationKeyboard");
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
        head.addView(min, wrap(0));
        head.addView(close, wrap(14));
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

        for (int i = 0; i < 4; i++) body.addView(card(i), fill(i == 0 ? 2 : 4));

        timesHead = chip("", 12, 0xFF222222, TXT_SEC);
        timesHead.setMinHeight(dp(36));
        timesHead.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        timesHead.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean open = !sp.getBoolean(Prefs.PANEL_TIMES, false);
            sp.edit().putBoolean(Prefs.PANEL_TIMES, open).apply();
            applyTimesOpen(open);
            panel.post(() -> keepOnScreen(panel, panelLp));
        });
        body.addView(timesHead, fill(8));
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
        body.addView(timesBox, fill(0));
        applyTimesOpen(Prefs.get(this).getBoolean(Prefs.PANEL_TIMES, false));

        TextView pos = chip(SET_E, 13, BTN, Color.WHITE);
        pos.setMinHeight(dp(40));
        pos.setOnClickListener(v -> { haptic(v); startEdit(); });
        body.addView(pos, fill(8));

        lastLog = text(10, 0xFF8E8E8E, false);
        lastLog.setSingleLine(true);
        lastLog.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(lastLog, fill(6));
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

        String rl = helperText(Helper.step(this));
        helperLine.setVisibility(rl.isEmpty() ? View.GONE : View.VISIBLE);
        setIf(helperLine, rl);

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

        SharedPreferences sp = Prefs.get(this);
        int mode = sp.getBoolean(Prefs.AT_ALL, false) ? 1 : 0;
        if (mode != shownMode) {
            shownMode = mode;
            modeChip.setText(mode == 1 ? "Tap: all keys together" : "Tap: one by one");
        }
        for (Object[] a : adjusters) setIf((TextView) a[0], sp.getInt((String) a[1], (Integer) a[2]) + " ms");
        String l = State.logTail(1);
        setIf(lastLog, l.isEmpty() ? "-" : l);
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

    private LinearLayout mini;
    private WindowManager.LayoutParams lpMini;
    private final TextView[] miniBtn = new TextView[4];
    private final int[] miniShown = { -1, -1, -1, -1 };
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
        for (int i = 0; i < 4; i++) {
            final int k = i;
            TextView b = chip(NAMES[i], 14, CARD_OFF, Color.WHITE);
            b.setPadding(dp(12), 0, dp(12), 0);
            b.setBackground(rounded(CARD_OFF, MINI_H / 2f)); // pill
            b.setMinHeight(dp(MINI_H));
            b.setHeight(dp(MINI_H));
            b.setOnClickListener(v -> {
                haptic(v);
                if (k == 0) toggleEnter(); else toggleList(k);
            });
            miniBtn[i] = b;
            mini.addView(b, wrap(i == 0 ? 2 : 4));
        }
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

    private void updateMini(int[] lv) {
        if (mini == null) return;
        for (int i = 0; i < 4; i++) {
            if (lv[i] == miniShown[i]) continue;
            miniShown[i] = lv[i];
            miniBtn[i].setBackground(rounded(lv[i] == 1 ? BTN_GREEN : (lv[i] == 2 ? 0xFFB26A00 : CARD_OFF), MINI_H / 2f));
            miniBtn[i].setTextColor(lv[i] == 0 ? 0xFF9E9E9E : Color.WHITE);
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
        Arrays.fill(shownLevel, -1);
        Arrays.fill(shownKeys, null);
        shownMode = -1;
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

    // ================================================================== placing E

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
        Arrays.fill(shownLevel, -1);
        Arrays.fill(shownKeys, null);
        shownMode = -1;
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
        tt.setText("\u2630  Place E");
        tt.setPadding(0, dp(8), dp(10), dp(8));
        tbPick = chip("Pick color", 13, BTN, Color.WHITE);
        tbPick.setCompoundDrawablePadding(dp(6));
        tbPick.setOnClickListener(v -> { haptic(v); pickColorFromEdit(); });
        GradientDrawable swatch = rounded(0xFF000000 | Prefs.enterColor(Prefs.get(this)), 3);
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
        hint.setText("Drag E so its little window is on plain green of the Enter Bunker button, not on a letter.\n"
                + "The green is set already. If Enter doesn't react, tap Pick color while Enter Bunker is showing.");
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

    /** E and the toolbar are hidden for a moment, or they would be in the picture. */
    private void pickColorFromEdit() {
        if (picking || marker == null) return;
        picking = true;
        hideMarker(); // also saves E, so the color is picked where it is now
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
        }, 250); // time for the screen to be drawn without E
    }

    /**
     * E: a ring with a little window in the middle, because it matters exactly what is under it. The window is about as big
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
            setContentDescription("E: the spot on the Enter Bunker button");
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
            canvas.drawText("E", m, (line + m - in) / 2 - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }

    private void showMarker() {
        if (marker != null) return;
        SharedPreferences sp = Prefs.get(this);
        Point real = realSize();
        int size = dp(50);
        int[] spot = Prefs.enterSpot(sp);
        boolean known = spot != null && sp.getInt(Prefs.ENTER_SW, -1) == real.x && sp.getInt(Prefs.ENTER_SH, -1) == real.y;
        // not placed for this screen size: start at the bottom centre, where the button usually appears
        int x = known ? sp.getInt(Prefs.ENTER_MX, spot[0] - size / 2) : real.x * 2 / 5 - size / 2;
        int y = known ? sp.getInt(Prefs.ENTER_MY, spot[1] - size / 2) : real.y * 3 / 4 - size / 2;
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
                .putInt(Prefs.ENTER_X, loc[0] + marker.getWidth() / 2)
                .putInt(Prefs.ENTER_Y, loc[1] + marker.getHeight() / 2)
                .putInt(Prefs.ENTER_MX, markerLp.x)
                .putInt(Prefs.ENTER_MY, markerLp.y)
                .putInt(Prefs.ENTER_SW, real.x)
                .putInt(Prefs.ENTER_SH, real.y)
                .apply();
    }

}
