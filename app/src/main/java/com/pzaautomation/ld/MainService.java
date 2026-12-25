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
import android.graphics.Color;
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
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Layanan utama PZAautomation LD (berjalan di depan, dengan notifikasi):
 * - root helper + KeyEngine (Walk, Auto hold, Auto tap),
 * - rekam layar kecil + Auto Enter Bunker (tekan F saat tombol / tulisan Enter Bunker terlihat di kotak kuning),
 * - panel melayang, bar kecil, pemilih tombol, dan pengatur kotak.
 */
public class MainService extends Service {

    public static final String EXTRA_CODE = "code", EXTRA_DATA = "data", EXTRA_START_ENTER = "start_enter";
    public static final String ACTION_STOP = "com.pzaautomation.ld.STOP";
    public static final String ACTION_SHOW = "com.pzaautomation.ld.SHOW";
    private static final String CHANNEL = "main";
    private static final int MAX_SIDE = 480;   // cukup untuk melihat warna tombol; lebih kecil = lebih ringan
    private static final int FRESH_FRAMES = 2;
    /**
     * Hijau dianggap hilang (siap untuk bunker berikutnya) setelah sebanyak ini gambar berturut-turut tanpa hijau, selama
     * paling sedikit GONE_MS. Satu gambar saja bisa kedipan, dan F yang kedua akan mengeluarkanmu dari bunker.
     */
    private static final int GONE_FRAMES = 2, GONE_MS = 100;
    /** Gambar secepat ini setelah tekan belum bisa berarti "hilang": game butuh lebih lama untuk memasukkanmu. */
    private static final int AFTER_PRESS_MS = 200;

    public static volatile MainService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private KeyEngine keys;
    private volatile boolean alive = false;

    // ================================================================== siklus hidup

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
        new Thread(() -> Root.start(this)).start();
        State.log("PZAautomation LD aktif");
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
                .setContentTitle("PZAautomation LD aktif")
                .setContentText("Ketuk untuk menampilkan panel")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .setContentIntent(piPanel)
                .addAction(new Notification.Action.Builder(ic, "Tampilkan panel", piPanel).build())
                .addAction(new Notification.Action.Builder(ic, "Stop semua", piStop).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29 && (withCapture || projection != null)) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    /** Stop semua: fitur mati, tombol dilepas, panel ditutup, layanan berhenti. */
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
        Root.stop();
        stopCapture();
        if (frameThread != null) frameThread.quitSafely();
        main.post(this::removeAllOverlays);
        instance = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        State.log("PZAautomation LD berhenti");
        super.onDestroy();
    }

    void toast(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
    }

    private void toastShort(String msg) {
        main.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show());
    }

    // ================================================================== rekam layar

    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private Thread engine;
    private int realW, realH, capW, capH, dpi;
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
                        if (State.enterOn) {
                            State.setEnter(false);
                            toast("Rekam layar berhenti. Auto Enter Bunker dimatikan.");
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
            State.log("Rekam layar aktif");
            State.wake();
        } catch (Exception e) {
            State.log("Gagal merekam layar: " + e.getMessage());
            stopCapture();
        }
    }

    private synchronized void stopCapture() {
        State.capturing = false;
        State.inside = false;
        try { if (vd != null) vd.release(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        try { if (projection != null) projection.stop(); } catch (Exception ignored) { }
        vd = null;
        reader = null;
        projection = null;
    }

    // Ukuran layar disimpan: di Android 9 setiap getRealSize() bertanya ke sistem (tidak di-cache), dan dulu
    // ini dipanggil di setiap gambar. Sekarang hanya dibaca ulang kalau sistem memberi tahu layar berubah.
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
            displayChanged = false; // sebelum membaca: perubahan selama membaca tetap terlihat lain kali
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

    // gambar baru dari layar -> mesin langsung bangun (tidak menunggu jadwal periksa berikutnya)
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

    /** Tunggu sampai ada gambar baru (paling lama ms). */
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

    // ================================================================== isi kotak

    // ================================================================== pengaturan untuk mesin

    /**
     * Pengaturan yang dipakai mesin di setiap gambar. Dibaca sekali lalu disimpan, dan dibaca ulang hanya kalau
     * ada pengaturan yang berubah (dulu: sekitar 12 kali baca + contoh Enter / Revive diurai ulang setiap gambar).
     */
    private static final class Cfg {
        int version;
        int checkMs, minPct, minMatch, retryMs, enterKey, enterPress;
        boolean keepInside, useSamples, flip;
        Object[] refE, refR;
        int boxX, boxY, boxW, boxH, boxSW, boxSH;
    }

    private volatile Cfg cfg;
    private volatile int cfgVersion = 0;
    // disimpan di field: SharedPreferences hanya memegang listener secara lemah
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener = (p, k) -> cfgVersion++;

    private Cfg cfg() {
        int v = cfgVersion; // dibaca sebelum memuat: perubahan selama memuat membuat versi beda, dimuat ulang lagi
        Cfg c = cfg;
        if (c != null && c.version == v) return c;
        SharedPreferences sp = Prefs.get(this);
        c = new Cfg();
        c.version = v;
        c.checkMs = Math.max(0, sp.getInt(Prefs.CHECK_MS, Prefs.D_CHECK_MS));
        c.minPct = Math.max(1, sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT));
        c.minMatch = sp.getInt(Prefs.MIN_MATCH, Prefs.D_MIN_MATCH);
        c.retryMs = Math.max(400, sp.getInt(Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY));
        c.enterKey = sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY);
        c.enterPress = sp.getInt(Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS);
        c.keepInside = sp.getBoolean(Prefs.KEEP_INSIDE, true);
        c.useSamples = sp.getBoolean(Prefs.USE_SAMPLES, false);
        c.flip = sp.getBoolean(Prefs.FLIP, false);
        c.refE = c.useSamples ? Prefs.ref(sp, Prefs.REF_ENTER) : null;
        c.refR = c.useSamples ? Prefs.ref(sp, Prefs.REF_REVIVE) : null;
        c.boxX = sp.getInt(Prefs.BOX_X, 0);
        c.boxY = sp.getInt(Prefs.BOX_Y, 0);
        c.boxW = sp.getInt(Prefs.BOX_W, 0);
        c.boxH = sp.getInt(Prefs.BOX_H, 0);
        c.boxSW = sp.getInt(Prefs.BOX_SW, -1);
        c.boxSH = sp.getInt(Prefs.BOX_SH, -1);
        cfg = c;
        return c;
    }

    private final Rect boxRect = new Rect(); // dipakai ulang (hanya thread mesin)

    private Rect boxInCapture(Cfg c) {
        int w = c.boxW, h = c.boxH;
        if (w < 10 || h < 10) return null;
        if (c.boxSW != realW || c.boxSH != realH) return null;
        float sx = (float) capW / realW, sy = (float) capH / realH;
        int x = c.boxX, y = c.boxY;
        Rect r = boxRect;
        r.set(Math.round(x * sx), Math.round(y * sy), Math.round((x + w) * sx), Math.round((y + h) * sy));
        if (!r.intersect(0, 0, capW, capH) || r.width() < 4 || r.height() < 4) return null;
        return r;
    }

    private int[] pxBuf = new int[0];
    private byte[] rowBuf = new byte[0];
    private int[] colCnt = new int[0], rowCnt = new int[0];
    private int greenPct, redPct;
    private boolean featOk;
    private final byte[] feat = new byte[Prefs.GRID_W * Prefs.GRID_H];
    private final byte[] img = new byte[Prefs.GRID_W * Prefs.GRID_H * 3];
    // dipakai ulang di setiap gambar (dulu dibuat baru setiap gambar = banyak sampah untuk GC)
    private final long[] cellSum = new long[Prefs.GRID_W * Prefs.GRID_H * 3];
    private final int[] cellCnt = new int[Prefs.GRID_W * Prefs.GRID_H];
    private final int[] patTot = new int[Prefs.GRID_W * Prefs.GRID_H];
    private final int[] patNon = new int[Prefs.GRID_W * Prefs.GRID_H];

    private static boolean isGreen(int r, int g, int b) {
        return g >= 140 && g - r >= 60 && g - b >= 60;
    }

    /**
     * Baca kotak. Cepat (full = false): hanya hitung persen hijau / merah, itu saja yang dibutuhkan untuk menekan F.
     * Lengkap (full = true, untuk contoh / pratinjau): juga pola tulisan di tombol hijau, gambar kecil kotak, dan piksel.
     */
    private void scanBox(Image image, Rect c, boolean flip, boolean full) {
        int w = image.getWidth(), h = image.getHeight();
        Image.Plane pl = image.getPlanes()[0];
        ByteBuffer buf = pl.getBuffer().duplicate();
        int rs = pl.getRowStride(), ps = pl.getPixelStride();
        int cw = c.width(), ch = c.height();
        if (rowBuf.length < cw * ps) rowBuf = new byte[cw * ps];
        int rx0 = flip ? w - c.right : c.left;
        if (!full) {
            int green = 0, red = 0;
            for (int y = 0; y < ch; y++) {
                int ry = flip ? h - 1 - (c.top + y) : c.top + y;
                buf.position(ry * rs + rx0 * ps);
                buf.get(rowBuf, 0, cw * ps);
                for (int o = 0, end = cw * ps; o < end; o += ps) {
                    int r = rowBuf[o] & 0xFF, g = rowBuf[o + 1] & 0xFF, b = rowBuf[o + 2] & 0xFF;
                    if (isGreen(r, g, b)) green++;
                    else if (r >= 170 && g <= 80 && b <= 80) red++;
                }
            }
            int total = Math.max(1, cw * ch);
            greenPct = green * 100 / total;
            redPct = red * 100 / total;
            featOk = false;
            return;
        }
        if (pxBuf.length < cw * ch) pxBuf = new int[cw * ch];
        if (colCnt.length < cw) colCnt = new int[cw];
        if (rowCnt.length < ch) rowCnt = new int[ch];
        Arrays.fill(colCnt, 0, cw, 0);
        Arrays.fill(rowCnt, 0, ch, 0);
        final int GW = Prefs.GRID_W, GH = Prefs.GRID_H;
        final long[] sum = cellSum;
        final int[] cnt = cellCnt;
        Arrays.fill(sum, 0);
        Arrays.fill(cnt, 0);
        int green = 0, red = 0;
        for (int y = 0; y < ch; y++) {
            int ry = flip ? h - 1 - (c.top + y) : c.top + y;
            buf.position(ry * rs + rx0 * ps);
            buf.get(rowBuf, 0, cw * ps);
            int gy = y * GH / ch;
            for (int k = 0; k < cw; k++) {
                int o = k * ps;
                int r = rowBuf[o] & 0xFF, g = rowBuf[o + 1] & 0xFF, b = rowBuf[o + 2] & 0xFF;
                int x = flip ? cw - 1 - k : k;
                pxBuf[y * cw + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
                int cell = gy * GW + x * GW / cw;
                sum[cell * 3] += r;
                sum[cell * 3 + 1] += g;
                sum[cell * 3 + 2] += b;
                cnt[cell]++;
                if (isGreen(r, g, b)) {
                    green++;
                    colCnt[x]++;
                    rowCnt[y]++;
                } else if (r >= 170 && g <= 80 && b <= 80) {
                    red++;
                }
            }
        }
        for (int i = 0; i < cnt.length; i++) {
            int n = Math.max(1, cnt[i]);
            img[i * 3] = (byte) (sum[i * 3] / n);
            img[i * 3 + 1] = (byte) (sum[i * 3 + 1] / n);
            img[i * 3 + 2] = (byte) (sum[i * 3 + 2] / n);
        }
        int total = Math.max(1, cw * ch);
        greenPct = green * 100 / total;
        redPct = red * 100 / total;
        featOk = green > 0 && buttonPattern(cw, ch);
    }

    private boolean buttonPattern(int cw, int ch) {
        int maxC = 0, maxR = 0;
        for (int x = 0; x < cw; x++) maxC = Math.max(maxC, colCnt[x]);
        for (int y = 0; y < ch; y++) maxR = Math.max(maxR, rowCnt[y]);
        int tc = Math.max(1, maxC / 4), tr = Math.max(1, maxR / 4);
        int x0 = 0, x1 = cw - 1, y0 = 0, y1 = ch - 1;
        while (x0 < cw && colCnt[x0] < tc) x0++;
        while (x1 > x0 && colCnt[x1] < tc) x1--;
        while (y0 < ch && rowCnt[y0] < tr) y0++;
        while (y1 > y0 && rowCnt[y1] < tr) y1--;
        int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
        if (x0 >= cw || y0 >= ch || bw < 12 || bh < 5) return false;
        final int GW = Prefs.GRID_W, GH = Prefs.GRID_H;
        final int[] tot = patTot, non = patNon;
        Arrays.fill(tot, 0);
        Arrays.fill(non, 0);
        for (int y = y0; y <= y1; y++) {
            int gy = (y - y0) * GH / bh;
            for (int x = x0; x <= x1; x++) {
                int p = pxBuf[y * cw + x];
                int cell = gy * GW + (x - x0) * GW / bw;
                tot[cell]++;
                if (!isGreen((p >> 16) & 0xFF, (p >> 8) & 0xFF, p & 0xFF)) non[cell]++;
            }
        }
        for (int i = 0; i < feat.length; i++) feat[i] = (byte) (tot[i] == 0 ? 0 : Math.min(255, non[i] * 255 / tot[i]));
        return true;
    }

    /** Kemiripan kotak sekarang dengan contoh (-1 kalau contoh tidak ada / tidak bisa dibandingkan). */
    private int matchRef(Object[] ref, int minPct) {
        if (ref == null) return -1;
        if ((char) ref[0] == 'g') {
            if (greenPct < minPct || !featOk) return -1;
            return Prefs.greenSimilarity(feat, (byte[]) ref[1]);
        }
        return Prefs.imageSimilarity(img, (byte[]) ref[1]);
    }

    // ================================================================== simpan contoh

    /** 1 = simpan contoh Enter Bunker, 2 = simpan contoh Revive. Dikerjakan oleh mesin utama. */
    public static volatile int sampleReq = 0;

    private void takeSample(int which) throws InterruptedException {
        String name = which == 1 ? "Enter Bunker" : "Revive";
        SharedPreferences sp = Prefs.get(this);
        Cfg c = cfg();
        setPaused(false);
        checkSize();
        Rect box = boxInCapture(c);
        if (box == null) {
            toast("Atur dulu kotak kuning (Atur kotak).");
            return;
        }
        Image old = acquire();
        if (old != null) old.close();
        Image im = null;
        long until = State.now() + 1500;
        while (State.now() < until && (im = acquire()) == null) Thread.sleep(30);
        if (im == null) {
            toast("Belum ada gambar baru dari layar. Coba lagi.");
            return;
        }
        try {
            scanBox(im, box, c.flip, true);
        } finally {
            im.close();
        }
        int minPct = c.minPct;
        String data;
        String mode;
        if (greenPct >= minPct && featOk) {
            data = "g:" + Prefs.encode(feat);
            mode = "mode hijau";
        } else {
            data = "i:" + Prefs.encode(img);
            mode = "mode gambar (tidak ada tombol hijau terang)";
        }
        sp.edit().putString(which == 1 ? Prefs.REF_ENTER : Prefs.REF_REVIVE, data).apply();
        Object[] other = Prefs.ref(sp, which == 1 ? Prefs.REF_REVIVE : Prefs.REF_ENTER);
        int sim = matchRef(other, minPct);
        String msg = "Contoh " + name + " tersimpan, " + mode + ".";
        if (sim >= 90) {
            msg += " Tapi hampir sama dengan contoh " + (which == 1 ? "Revive" : "Enter") + " (" + sim
                    + "%). Mungkin tombol yang salah: simpan ulang.";
        } else if (sim >= 0) {
            msg += " Mirip contoh " + (which == 1 ? "Revive" : "Enter") + " " + sim + "% (makin kecil makin baik).";
        }
        State.log("Contoh " + name + " disimpan (" + mode + ")");
        toast(msg);
    }

    // ================================================================== mesin Auto Enter Bunker

    private void engineLoop() {
        boolean visible = false, appearancePressed = false, otherLogged = false;
        int freshSincePress = 0, gone = 0; // gambar baru sejak tekan: masih hijau / berturut-turut tanpa hijau
        long lastPressAt = 0, goneAt = 0, lastPreview = 0;
        // catatan waktu (ms): kapan Enter Bunker pertama terlihat, berapa kali F ditekan, gambar per detik
        long seenAt = 0, frameAt = 0, fpsFrom = State.now();
        int pressesNow = 0, fpsCount = 0, fps = 0, lagMs = -1;
        while (alive) {
            long start = State.now();
            Cfg c = cfg(); // pengaturan tersimpan: dibaca ulang hanya kalau ada yang berubah
            int checkMs = c.checkMs;
            boolean waitNewFrame = false;
            try {
                int req = sampleReq;
                if (req != 0 && State.capturing) { // menunggu rekam layar kalau belum aktif
                    sampleReq = 0;
                    takeSample(req);
                    continue;
                }
                // rekam layar hanya jalan kalau perlu: Enter nyala, atau Walk / Hold harus dilepas di dalam bunker
                boolean needWatch = State.enterOn
                        || (!c.keepInside && (State.walkOn || State.holdOn));
                if (!State.capturing || !needWatch) {
                    setPaused(true);
                    State.inside = false;
                    State.isEnter = false;
                    visible = false;
                    appearancePressed = false;
                    gone = 0;
                    seenAt = 0;
                    pressesNow = 0;
                    State.pause(500); // nyala Auto Enter / minta contoh / rekam layar mulai membangunkan langsung
                    continue;
                }
                setPaused(false);
                checkSize();
                Rect box = boxInCapture(c);
                if (box == null) {
                    State.enterStatus = "kotak belum diatur";
                    Thread.sleep(300);
                    continue;
                }
                boolean useSamples = c.useSamples;
                Object[] refE = c.refE, refR = c.refR; // sudah diurai sekali, tidak setiap gambar
                int minPct = c.minPct;
                int minMatch = c.minMatch;

                waitNewFrame = true;
                Image im = acquire();
                if (im != null) {
                    long t0 = State.now();
                    frameAt = t0;
                    // telat gambar = sekarang - waktu gambar dibuat sistem (kalau sistem mengisinya)
                    long ts = im.getTimestamp();
                    long lag = ts > 0 ? (System.nanoTime() - ts) / 1_000_000L : -1;
                    lagMs = lag >= 0 && lag < 5000 ? (int) lag : -1;
                    fpsCount++;
                    if (t0 - fpsFrom >= 1000) {
                        fps = (int) (fpsCount * 1000L / (t0 - fpsFrom));
                        fpsCount = 0;
                        fpsFrom = t0;
                    }
                    boolean preview = State.previewWanted && t0 - lastPreview > 1000;
                    try {
                        scanBox(im, box, c.flip, useSamples || preview);
                    } finally {
                        im.close();
                    }
                    int mE = useSamples ? matchRef(refE, minPct) : -1;
                    int mR = useSamples ? matchRef(refR, minPct) : -1;
                    // cepat (bawaan): tekan begitu kotak cukup hijau terang. Contoh: harus cocok dengan Enter.
                    visible = useSamples ? (mE >= minMatch && (mR < 0 || mE > mR)) : greenPct >= minPct;
                    State.greenPct = greenPct;
                    State.redPct = redPct;
                    State.matchEnter = mE;
                    State.matchRevive = mR;
                    State.isEnter = visible;
                    State.inside = greenPct < minPct && redPct >= minPct;
                    if (visible) {
                        gone = 0;
                        if (appearancePressed) freshSincePress++;
                    } else if (appearancePressed && t0 - Math.max(0, lagMs) > lastPressAt + AFTER_PRESS_MS) {
                        if (gone++ == 0) goneAt = t0;
                    }
                    boolean other = useSamples && !visible && mE >= minMatch - 15 && mR >= 0;
                    if (other && !otherLogged) {
                        State.log("Mirip Revive, tidak ditekan (Enter " + mE + "%, Revive " + mR + "%)");
                        otherLogged = true;
                    } else if (!other) {
                        otherLogged = false;
                    }
                    if (preview) {
                        lastPreview = t0;
                        int cw = box.width(), ch = box.height();
                        State.boxPreview = Bitmap.createBitmap(pxBuf, 0, cw, cw, ch, Bitmap.Config.ARGB_8888);
                    }
                }
                if (!State.enterOn) {
                    // hanya melihat merah untuk "Di bunker: LEPAS" (tidak berputar tanpa jeda)
                    seenAt = 0;
                    pressesNow = 0;
                    appearancePressed = false;
                } else if (useSamples && refE == null) {
                    State.enterStatus = "simpan contoh Enter dulu";
                    Thread.sleep(300);
                    continue;
                } else if (!visible) {
                    // (layar yang diam tidak mengirim gambar baru, jadi setelah 250 ms satu gambar cukup)
                    boolean over = gone > 0 && State.now() - goneAt >= (gone >= GONE_FRAMES ? GONE_MS : 250);
                    if (appearancePressed && over) {
                        State.log((State.inside ? "Masuk bunker (merah terlihat)" : "Enter Bunker hilang")
                                + " +" + (goneAt - seenAt) + " ms setelah terlihat, " + Keys.name(c.enterKey) + " " + pressesNow + "x");
                    }
                    if (!appearancePressed || over) { // siap: yang berikutnya langsung ditekan
                        seenAt = 0;
                        pressesNow = 0;
                        appearancePressed = false;
                        freshSincePress = 0;
                    }
                    State.enterStatus = State.inside ? "di dalam bunker" : "menunggu Enter Bunker";
                } else {
                    if (seenAt == 0) seenAt = frameAt; // gambar pertama yang menunjukkan Enter Bunker
                    long now = State.now();
                    boolean pressNow = !appearancePressed
                            || (now - lastPressAt >= c.retryMs && freshSincePress >= FRESH_FRAMES);
                    if (pressNow) {
                        int code = c.enterKey;
                        int pressMs = c.enterPress;
                        boolean ok = keys.pressEnter(code, pressMs);
                        if (ok) {
                            State.enterPresses++;
                            pressesNow++;
                        }
                        if (!appearancePressed) {
                            String t = ok ? " \u00B7 " + Keys.name(code) + " turun +" + (keys.lastDownAt - seenAt)
                                    + " ms, lepas +" + (keys.lastUpAt - seenAt) + " ms" : "";
                            State.log("Enter Bunker terlihat (" + (useSamples ? "mirip " + State.matchEnter + "%"
                                    : "hijau " + greenPct + "%") + "), tekan " + Keys.name(code)
                                    + (ok ? "" : " (gagal, root?)") + t
                                    + (lagMs >= 0 ? " \u00B7 gambar telat " + lagMs + " ms" : "")
                                    + (fps > 0 ? " \u00B7 " + fps + " fps" : ""));
                        }
                        appearancePressed = true;
                        lastPressAt = State.now();
                        freshSincePress = gone = 0;
                        State.enterStatus = "terlihat, menekan " + Keys.name(code);
                    } else {
                        State.enterStatus = "sudah ditekan, menunggu hijaunya hilang";
                    }
                }
            } catch (InterruptedException e) {
                break;
            } catch (Throwable e) {
                CrashLog.note(this, "lihat Enter Bunker", e);
                if (e instanceof OutOfMemoryError) pxBuf = new int[0];
                try { Thread.sleep(500); } catch (InterruptedException ie) { break; }
            }
            try {
                long wait = checkMs - (State.now() - start);
                if (wait > 0) Thread.sleep(wait);
                // lalu langsung periksa begitu ada gambar baru (tanpa menunggu jadwal); maks. 250 ms
                if (waitNewFrame) waitFrame(250);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    // ================================================================== nyala / mati

    private void toggleEnter() {
        if (State.enterOn) {
            State.setEnter(false);
            updatePanel();
            return;
        }
        SharedPreferences sp = Prefs.get(this);
        if (sp.getInt(Prefs.BOX_W, 0) < 10) {
            toast("Atur dulu kotak kuning di tempat Enter Bunker muncul: \"Atur kotak\".");
            return;
        }
        if (sp.getBoolean(Prefs.USE_SAMPLES, false) && Prefs.ref(sp, Prefs.REF_ENTER) == null) {
            toast("Simpan dulu contohnya: saat Enter Bunker terlihat di kotak kuning, tekan \"Simpan Enter\".");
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
            toast("Belum ada tombol. Ketuk [+] di kartu " + NAMES[i] + " untuk memilih tombol.");
            return;
        }
        if (i == 1) State.setWalk(!on);
        else if (i == 2) State.setHold(!on);
        else State.setTap(!on);
        updatePanel();
    }

    private void saveSample(int which) {
        if (Prefs.get(this).getInt(Prefs.BOX_W, 0) < 10) {
            toast("Atur dulu kotak kuning: \"Atur kotak\".");
            return;
        }
        sampleReq = which;
        State.wake();
        if (!State.capturing) {
            startActivity(new Intent(this, LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    // ================================================================== pembantu tampilan

    private static final int BG_PANEL = 0xF2161616, BTN = 0xFF3A3A3A, BTN_GREEN = 0xFF2E7D32;
    private static final int CARD_OFF = 0xFF262626, CARD_ON = 0xFF1E5E2A, CARD_WAIT = 0xFF7A4508;
    private static final int TXT_SEC = 0xFFB0B0B0, KEY_BG = 0xFFECEFF1, KEY_FG = 0xFF202124;
    private static final int BOX_COLOR = 0xFFFFEB3B;
    private static final int CLOSE_IDLE = 0xFF5D2020, CLOSE_ARMED = 0xFFD32F2F, IN_USE = 0xFF2E7D32;
    private static final long CLOSE_CONFIRM_MS = 3000;
    /** Tinggi minimal tombol yang sering diketuk (dp): tombol keyboard di kartu, [+], dan bar kecil. */
    private static final int KEY_TARGET = 32, MINI_H = 34;
    private long closeArmedAt = 0;
    /** 0 = Enter, 1 = Walk, 2 = Auto hold, 3 = Auto tap. */
    static final String[] NAMES = { "Enter Bunker", "Walk", "Auto hold", "Auto tap" };
    private static final String[] SHORT = { "Enter", "Walk", "Hold", "Tap" };
    private static final String[] LIST_KEYS = { null, Prefs.WALK_KEYS, Prefs.HOLD_KEYS, Prefs.TAP_KEYS };

    private static boolean isOn(int i) {
        return i == 0 ? State.enterOn : (i == 1 ? State.walkOn : (i == 2 ? State.holdOn : State.tapOn));
    }

    private static String status(int i) {
        return i == 0 ? State.enterStatus : (i == 1 ? State.walkStatus : (i == 2 ? State.holdStatus : State.tapStatus));
    }

    /** 0 = mati, 1 = jalan, 2 = menunggu / tidak bisa jalan. */
    private static int level(int i) {
        if (!isOn(i)) return 0;
        if (!State.helperOk) return 2;
        if (i == 0) return State.capturing ? 1 : 2;
        String s = status(i);
        return s.startsWith("menahan") || s.startsWith("mengetuk") ? 1 : 2;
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
            toast("Tidak bisa tampil di atas game. Izinkan \"Tampil di atas aplikasi lain\" untuk PZAautomation LD.");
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

    /** ScrollView yang tingginya dibatasi (supaya panel tidak lebih tinggi dari layar). */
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

    /** Tinggi maksimal isi panel = tinggi layar - judul - sedikit jarak. */
    private void updateScrollCap() {
        if (bodyScroll == null) return;
        int cap = Math.max(dp(120), realSize().y - dp(16 + 44 + 16));
        if (cap != bodyScroll.maxPx) {
            bodyScroll.maxPx = cap;
            bodyScroll.requestLayout();
        }
    }

    private LinearLayout panel, timesBox;
    private WindowManager.LayoutParams panelLp;
    private TextView title, rootLine, timesHead, insideChip, modeChip, lastLog;
    private final LinearLayout[] cardBox = new LinearLayout[4], keyRow = new LinearLayout[4];
    private final TextView[] cardTitle = new TextView[4], cardSt = new TextView[4];
    private final int[] shownLevel = { -1, -1, -1, -1 };
    private final String[] shownKeys = new String[4];
    private int shownInside = -1, shownMode = -1;
    private LinearLayout samplesRow;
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

    /** Kartu fitur: kiri = nama + status (ketuk = nyala / mati), kanan = tombol keyboard (ketuk = ganti). */
    private LinearLayout card(int i) {
        LinearLayout c = row();
        c.setPadding(dp(10), dp(5), dp(6), dp(5));
        c.setBackground(rounded(CARD_OFF, 10));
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

    /** Isi ulang tombol keyboard di kartu kalau berubah. */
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
                showPicker("Tombol untuk masuk bunker", false, java.util.Collections.singletonList(code), k -> {
                    Prefs.get(this).edit().putInt(Prefs.ENTER_KEY, k).apply();
                    State.log("Tombol Enter Bunker: " + Keys.name(k));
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
                showPicker(NAMES[i] + ": ganti / hapus " + Keys.name(now.get(idx)), true, now, k -> {
                    List<Integer> cur = Prefs.keys(Prefs.get(this), listKey);
                    if (idx >= cur.size()) return;
                    if (k < 0) cur.remove(idx);
                    else if (cur.get(idx) == k) return; // tombol yang sama: tidak ada yang berubah
                    else if (cur.contains(k)) {
                        toastShort(Keys.name(k) + " sudah ada di " + NAMES[i] + ".");
                        return;
                    } else cur.set(idx, k);
                    Prefs.setKeys(Prefs.get(this), listKey, cur);
                    State.log(NAMES[i] + ": " + cur.size() + " tombol");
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
                showPicker(NAMES[i] + ": tambah tombol", false, Prefs.keys(Prefs.get(this), listKey), k -> {
                    List<Integer> cur = Prefs.keys(Prefs.get(this), listKey);
                    if (cur.contains(k)) {
                        toastShort(Keys.name(k) + " sudah ada di " + NAMES[i] + ".");
                        return;
                    }
                    if (cur.size() >= Prefs.maxKeys(listKey)) return;
                    cur.add(k);
                    Prefs.setKeys(Prefs.get(this), listKey, cur);
                    State.log(NAMES[i] + ": tambah " + Keys.name(k));
                });
            });
            kr.addView(add, wrap(list.isEmpty() ? 0 : 4));
        }
    }

    private void adjustRow(LinearLayout parent, String label, String key, int def, int[] steps) {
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
        shownInside = -1;
        shownMode = -1;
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
        // ✕ butuh dua ketukan (dalam 3 detik): satu ketukan meleset dari — tidak lagi menghentikan semuanya
        close.setOnClickListener(v -> {
            haptic(v);
            long now = State.now();
            if (now - closeArmedAt > CLOSE_CONFIRM_MS) {
                closeArmedAt = now;
                close.setBgColor(CLOSE_ARMED);
                toastShort("Ketuk \u2715 sekali lagi untuk menghentikan semua.");
                close.postDelayed(() -> {
                    if (State.now() - closeArmedAt >= CLOSE_CONFIRM_MS) close.setBgColor(CLOSE_IDLE);
                }, CLOSE_CONFIRM_MS);
                return;
            }
            closeArmedAt = 0;
            toast("Semua dihentikan. Buka aplikasi dan tekan Mulai untuk memakai lagi.");
            stopEverything();
        });
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(min, wrap(0));
        head.addView(close, wrap(14));
        panel.addView(head);

        // isi di bawah judul bisa digulir kalau lebih tinggi dari layar (resolusi LDPlayer kecil)
        bodyScroll = new CappedScroll(this);
        // tanpa scrollbar: di Android 9 klik mouse (LDPlayer) di tepi kanan ditangkap oleh scrollbar,
        // sehingga tombol [+] dan + di tepi kanan tidak bisa diklik. Gulir tetap bisa (roda mouse / tarik).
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

        for (int i = 0; i < 4; i++) body.addView(card(i), fill(i == 0 ? 2 : 4));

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
        body.addView(timesHead, fill(8));
        timesBox = new LinearLayout(this);
        timesBox.setOrientation(LinearLayout.VERTICAL);
        adjustRow(timesBox, "Enter: lama tekan", Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS, Prefs.ENTER_PRESS_STEPS);
        adjustRow(timesBox, "Enter: tekan lagi setelah", Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY, Prefs.ENTER_RETRY_STEPS);
        adjustRow(timesBox, "Tap: tiap", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS);
        adjustRow(timesBox, "Tap: lama tekan", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS);
        modeChip = chip("", 11, BTN, Color.WHITE);
        modeChip.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean all = !sp.getBoolean(Prefs.AT_ALL, false);
            sp.edit().putBoolean(Prefs.AT_ALL, all).apply();
            State.log("Auto tap: " + (all ? "semua tombol bersamaan" : "satu per satu"));
            updatePanel();
        });
        timesBox.addView(modeChip, fill(6));
        body.addView(timesBox, fill(0));
        applyTimesOpen(Prefs.get(this).getBoolean(Prefs.PANEL_TIMES, false));

        LinearLayout actions = row();
        TextView pos = chip("Atur kotak", 12, 0xFFFFD54F, 0xFF3E2C00);
        pos.setOnClickListener(v -> { haptic(v); startEdit(); });
        insideChip = chip("", 11, BTN, Color.WHITE);
        insideChip.setOnClickListener(v -> {
            haptic(v);
            SharedPreferences sp = Prefs.get(this);
            boolean now = !sp.getBoolean(Prefs.KEEP_INSIDE, true);
            sp.edit().putBoolean(Prefs.KEEP_INSIDE, now).apply();
            State.log("Walk / Hold di dalam bunker: " + (now ? "terus" : "dilepas"));
            updatePanel();
        });
        actions.addView(pos, weight(0));
        actions.addView(insideChip, weight(6));
        body.addView(actions, fill(8));

        LinearLayout samples = row();
        TextView sEnter = chip("Simpan Enter", 11, BTN, Color.WHITE);
        sEnter.setOnClickListener(v -> { haptic(v); saveSample(1); });
        TextView sRevive = chip("Simpan Revive", 11, BTN, Color.WHITE);
        sRevive.setOnClickListener(v -> { haptic(v); saveSample(2); });
        samples.addView(sEnter, weight(0));
        samples.addView(sRevive, weight(6));
        body.addView(samples, fill(6));
        samplesRow = samples;

        lastLog = text(10, 0xFF8E8E8E, false);
        lastLog.setSingleLine(true);
        lastLog.setEllipsize(TextUtils.TruncateAt.END);
        body.addView(lastLog, fill(6));
    }

    private void applyTimesOpen(boolean open) {
        timesBox.setVisibility(open ? View.VISIBLE : View.GONE);
        timesHead.setText((open ? "\u25BE" : "\u25B8") + "  Atur waktu (ms)");
    }

    private void savePanelPos() {
        WindowManager.LayoutParams lp = minimized && lpMini != null ? lpMini : panelLp;
        if (lp == null) return;
        Prefs.get(this).edit().putInt(Prefs.PANEL_X, lp.x).putInt(Prefs.PANEL_Y, lp.y).apply();
    }

    private void removeAllOverlays() {
        hidePicker();
        hideBox();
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

        String rl = State.helperOk ? "" : "Root: " + (State.helperInfo.isEmpty() ? "belum aktif" : State.helperInfo);
        rootLine.setVisibility(rl.isEmpty() ? View.GONE : View.VISIBLE);
        setIf(rootLine, rl);

        for (int i = 0; i < 4; i++) {
            if (lv[i] != shownLevel[i]) {
                shownLevel[i] = lv[i];
                cardBox[i].setBackground(rounded(lv[i] == 1 ? CARD_ON : (lv[i] == 2 ? CARD_WAIT : CARD_OFF), 10));
            }
            setIf(cardTitle[i], NAMES[i] + "  " + (isOn(i) ? "ON" : "OFF"));
            String st;
            if (!isOn(i)) st = "ketuk untuk nyala";
            else if (i == 0 && !State.capturing) st = "menunggu rekam layar";
            else if (i == 0) st = State.enterStatus + " (" + State.enterPresses + "x)";
            else if (i == 3) st = State.tapStatus + " (" + State.tapCount + "x)";
            else st = status(i);
            setIf(cardSt[i], st);
            refreshKeys(i);
        }

        SharedPreferences sp = Prefs.get(this);
        int inside = sp.getBoolean(Prefs.KEEP_INSIDE, true) ? 1 : 0;
        if (inside != shownInside) {
            shownInside = inside;
            insideChip.setText(inside == 1 ? "Di bunker: TERUS" : "Di bunker: LEPAS");
            insideChip.setBackground(rounded(inside == 1 ? BTN_GREEN : BTN, 8));
        }
        int mode = sp.getBoolean(Prefs.AT_ALL, false) ? 1 : 0;
        if (mode != shownMode) {
            shownMode = mode;
            modeChip.setText(mode == 1 ? "Tap: semua tombol BERSAMAAN" : "Tap: tombol SATU PER SATU");
        }
        for (Object[] a : adjusters) setIf((TextView) a[0], sp.getInt((String) a[1], (Integer) a[2]) + " ms");
        int sv = sp.getBoolean(Prefs.USE_SAMPLES, false) ? View.VISIBLE : View.GONE;
        if (samplesRow.getVisibility() != sv) samplesRow.setVisibility(sv);
        String l = State.logTail(1);
        setIf(lastLog, l.isEmpty() ? "-" : l);
    }

    // ================================================================== bar kecil

    private LinearLayout mini;
    private WindowManager.LayoutParams lpMini;
    private final TextView[] miniBtn = new TextView[4];
    private final int[] miniShown = { -1, -1, -1, -1 };
    private boolean minimized = false;

    private void minimizePanel() {
        if (panel == null || minimized) return;
        if (box != null) endEdit();
        hidePicker();
        removeWindow(panel);
        minimized = true;
        Prefs.get(this).edit().putBoolean(Prefs.PANEL_MIN, true).apply();

        mini = row();
        mini.setPadding(dp(4), dp(4), dp(4), dp(4));
        mini.setBackground(rounded(BG_PANEL, MINI_H / 2f + 4)); // bulat penuh di kedua ujung
        GlyphView grip = new GlyphView(this, GlyphView.GRIP, TXT_SEC, 0x00000000, MINI_H);
        mini.addView(grip);
        for (int i = 0; i < 4; i++) {
            final int k = i;
            TextView b = chip(SHORT[i], 12, CARD_OFF, Color.WHITE);
            b.setPadding(dp(12), 0, dp(12), 0);
            b.setBackground(rounded(CARD_OFF, MINI_H / 2f)); // pil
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
        shownInside = -1;
        shownMode = -1;
        updatePanel();
    }

    // ================================================================== pemilih tombol

    interface KeyPick { void picked(int code); }

    private LinearLayout picker;

    /**
     * Keyboard kecil di layar: ketuk tombol yang dipakai. allowRemove = tampilkan "Hapus".
     * inUse = tombol yang sudah dipakai fitur ini (ditandai hijau).
     */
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
            TextView rm = chip("Hapus", 12, 0xFF5D2020, Color.WHITE);
            rm.setOnClickListener(v -> { haptic(v); hidePicker(); cb.picked(-1); updatePanel(); });
            head.addView(rm, wrap(6));
        }
        TextView cancel = chip("Batal", 12, BTN, Color.WHITE);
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
        note.setText("Hijau = sudah dipakai. Tombol dikirim langsung ke Android lewat root, bukan dari keyboard PC Anda.");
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

    // ================================================================== atur kotak

    private FrameLayout box;
    private WindowManager.LayoutParams boxLp;
    private boolean panelHiddenForEdit = false;
    private LinearLayout toolbar;
    /** Auto Enter Bunker menyala sebelum "Atur kotak": dinyalakan lagi setelah Selesai. */
    private boolean enterWasOn = false;

    private void startEdit() {
        if (box != null) return;
        enterWasOn = State.enterOn;
        State.setEnter(false); // jangan menekan saat sedang mengatur
        hidePicker();
        if (panel != null && !minimized && !panelHiddenForEdit) {
            removeWindow(panel);
            panelHiddenForEdit = true;
        }
        Point real = realSize();
        showBox(Prefs.get(this), real.x, real.y);
        showToolbar();
    }

    private void endEdit() {
        hideBox();
        hideToolbar();
        if (panelHiddenForEdit && panel != null) addWindow(panel, panelLp);
        panelHiddenForEdit = false;
        Arrays.fill(shownLevel, -1);
        Arrays.fill(shownKeys, null);
        shownInside = -1;
        shownMode = -1;
        boolean restore = enterWasOn;
        enterWasOn = false;
        if (restore && !State.enterOn) {
            toggleEnter(); // memeriksa kotak / contoh / rekam layar dan memberi tahu kalau ada yang kurang
            toast(State.enterOn ? "Kotak disimpan. Auto Enter Bunker menyala lagi." : "Kotak disimpan");
        } else {
            toast("Kotak disimpan");
        }
        updatePanel();
    }

    private void showToolbar() {
        if (toolbar != null) return;
        toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.VERTICAL);
        toolbar.setPadding(dp(10), dp(6), dp(10), dp(8));
        toolbar.setBackground(rounded(BG_PANEL, 12));
        LinearLayout r1 = row();
        TextView tt = text(12, Color.WHITE, true);
        tt.setText("\u2630  Atur kotak Enter Bunker");
        tt.setPadding(0, dp(6), dp(10), dp(6));
        TextView done = chip("Selesai", 12, BTN_GREEN, Color.WHITE);
        done.setOnClickListener(v -> { haptic(v); endEdit(); });
        r1.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(done, wrap(10));
        toolbar.addView(r1);
        TextView legend = text(10, TXT_SEC, false);
        String help = "Geser kotak kuning ke tempat tombol / tulisan Enter Bunker muncul.\n"
                + "Tarik sudut kanan-bawah untuk ubah ukuran, lalu ketuk Selesai.";
        // "Simpan Enter" hanya ada di panel kalau mencocokkan contoh menyala
        if (Prefs.get(this).getBoolean(Prefs.USE_SAMPLES, false)) {
            help += "\nSetelah itu simpan contohnya (Simpan Enter) saat Enter Bunker terlihat di dalam kotak.";
        }
        legend.setText(help);
        toolbar.addView(legend, fill(4));
        WindowManager.LayoutParams lp = overlayParams(0, dp(8), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        makeDraggable(tt, toolbar, lp, null);
        if (!addWindow(toolbar, lp)) toolbar = null;
    }

    private void hideToolbar() {
        removeWindow(toolbar);
        toolbar = null;
    }

    private void showBox(SharedPreferences sp, int screenW, int screenH) {
        box = new FrameLayout(this);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x22FFEB3B);
        d.setStroke(dp(3), BOX_COLOR);
        box.setBackground(d);
        TextView lbl = text(11, Color.BLACK, true);
        lbl.setText(" Enter Bunker ");
        lbl.setBackgroundColor(BOX_COLOR);
        box.addView(lbl, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
        TextView handle = text(14, Color.BLACK, true);
        handle.setText("\u2198");
        handle.setGravity(Gravity.CENTER);
        handle.setBackgroundColor(BOX_COLOR);
        int hs = dp(34);
        box.addView(handle, new FrameLayout.LayoutParams(hs, hs, Gravity.BOTTOM | Gravity.END));

        boolean same = sp.getInt(Prefs.BOX_SW, -1) == screenW && sp.getInt(Prefs.BOX_SH, -1) == screenH;
        int w = same ? sp.getInt(Prefs.BOX_W, 0) : 0, h = same ? sp.getInt(Prefs.BOX_H, 0) : 0;
        if (w < dp(60) || h < dp(30)) {
            w = screenW / 4;
            h = screenH / 8;
            boxLp = overlayParams((screenW - w) / 2, screenH * 3 / 4 - h / 2, w, h);
        } else {
            boxLp = overlayParams(sp.getInt(Prefs.BOX_MX, 0), sp.getInt(Prefs.BOX_MY, 0), w, h);
        }
        final WindowManager.LayoutParams lp = boxLp;
        final FrameLayout bx = box;
        makeDraggable(bx, bx, lp, this::saveBox);
        final int minW = dp(60), minH = dp(30);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startW, startH;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startW = lp.width;
                        startH = lp.height;
                        downX = e.getRawX();
                        downY = e.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        lp.width = Math.max(minW, startW + Math.round(e.getRawX() - downX));
                        lp.height = Math.max(minH, startH + Math.round(e.getRawY() - downY));
                        try { wm.updateViewLayout(bx, lp); } catch (Exception ignored) { }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        bx.post(MainService.this::saveBox);
                        return true;
                    default:
                        return false;
                }
            }
        });
        if (addWindow(bx, lp)) bx.post(this::saveBox);
        else box = null;
    }

    private void hideBox() {
        if (box != null) {
            saveBox();
            removeWindow(box);
            box = null;
        }
    }

    private void saveBox() {
        if (box == null || box.getWidth() == 0) return;
        int[] loc = new int[2];
        box.getLocationOnScreen(loc);
        Point real = realSize();
        Prefs.get(this).edit()
                .putInt(Prefs.BOX_X, loc[0])
                .putInt(Prefs.BOX_Y, loc[1])
                .putInt(Prefs.BOX_W, box.getWidth())
                .putInt(Prefs.BOX_H, box.getHeight())
                .putInt(Prefs.BOX_MX, boxLp.x)
                .putInt(Prefs.BOX_MY, boxLp.y)
                .putInt(Prefs.BOX_SW, real.x)
                .putInt(Prefs.BOX_SH, real.y)
                .apply();
    }

    /** Dipakai layar aplikasi untuk "Tes tombol". */
    public void testKey(int code) {
        keys.testKey(code);
    }
}
