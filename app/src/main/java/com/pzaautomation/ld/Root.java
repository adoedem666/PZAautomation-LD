package com.pzaautomation.ld;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Sambungan ke RootHelper (berjalan dengan root di dalam emulator).
 * Saat mulai juga memberi izin rekam layar dan tampil-di-atas untuk aplikasi ini (appops), jadi tidak ada dialog izin.
 */
public final class Root {
    private Root() { }

    private static Process proc;
    private static volatile OutputStream os;
    private static volatile long lastFail = 0;
    /** Helper pernah berhasil jalan: hanya kalau begitu dicoba hidupkan lagi otomatis (tidak memunculkan izin root berulang). */
    private static volatile boolean everOk = false;

    public static boolean ok() { return State.helperOk && os != null; }

    /** Mulai root helper (memblokir sampai siap, maks. 20 detik). Jangan dipanggil dari thread utama. */
    public static synchronized boolean start(Context c) {
        if (ok()) return true;
        stopQuietly();
        State.helperInfo = "meminta root...";
        try {
            String pkg = c.getPackageName();
            String apk = c.getApplicationInfo().sourceDir;
            proc = Runtime.getRuntime().exec("su");
            os = proc.getOutputStream();
            // satu penanda per proses su: proses lama yang berhenti belakangan tidak bisa membangunkan start() yang baru
            final CountDownLatch ready = new CountDownLatch(1);
            final Process p = proc;
            Thread rd = new Thread(() -> readOut(p, ready), "root-out");
            rd.setDaemon(true);
            rd.start();
            Thread er = new Thread(() -> readErr(p), "root-err");
            er.setDaemon(true);
            er.start();
            Thread w = new Thread(() -> watch(p, ready), "root-watch");
            w.setDaemon(true);
            w.start();
            String cmd = "appops set " + pkg + " PROJECT_MEDIA allow\n"
                    + "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow\n"
                    + "export CLASSPATH='" + apk + "'\n"
                    + "exec app_process /system/bin " + RootHelper.class.getName() + "\n";
            os.write(cmd.getBytes());
            os.flush();
            boolean got = ready.await(20, TimeUnit.SECONDS) && State.helperOk;
            if (got) {
                setMode(Prefs.get(c).getBoolean(Prefs.KEY_DIRECT, true));
            } else {
                State.helperInfo = "root ditolak / tidak tersedia";
                State.log("Root tidak tersedia. Nyalakan root di pengaturan LDPlayer lalu izinkan.");
                stopQuietly();
                lastFail = State.now();
            }
            return got;
        } catch (Throwable e) {
            State.helperInfo = "root tidak tersedia";
            State.log("Root gagal: " + e.getMessage());
            stopQuietly();
            lastFail = State.now();
            return false;
        }
    }

    /** Coba hidupkan lagi kalau mati setelah pernah jalan (paling sering tiap 5 detik). */
    public static void ensure(Context c) {
        if (ok() || !everOk || State.now() - lastFail < 5000) return;
        start(c);
    }

    private static void readOut(Process p, CountDownLatch ready) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("READY")) {
                    State.helperOk = true;
                    everOk = true;
                    String[] parts = line.split(" ");
                    String andr = parts.length > 2 ? parts[2] + " (id " + parts[1] + ")" : "?";
                    String evdev = parts.length > 4 && !"-".equals(parts[3]) ? parts[4] + " (" + parts[3] + ")" : "tidak ada";
                    directOk = parts.length > 4 && !"-".equals(parts[3]);
                    State.helperInfo = "siap";
                    State.log("Root helper siap. Langsung: " + evdev + ". Lewat Android: " + andr);
                    ready.countDown();
                } else if (line.startsWith("MODE")) {
                    boolean e = line.endsWith("E");
                    State.helperInfo = "siap, " + (e ? "langsung ke keyboard" : "lewat Android");
                    State.log("Cara kirim tombol: " + (e ? "langsung ke perangkat keyboard" : "lewat Android"));
                } else if (line.startsWith("AGAIN")) {
                    pressedAgain(line.substring(5).trim());
                } else if (line.startsWith("ERR")) {
                    State.log("Root helper: " + line);
                    if (!State.helperOk) ready.countDown();
                }
            }
        } catch (Throwable ignored) { }
    }

    private static long againLogAt = -10_000;

    /** Kamu melepas tombol yang sedang ditahan, dan helper sudah menekannya lagi. Dicatat paling sering tiap 3 detik. */
    private static void pressedAgain(String code) {
        long now = State.now();
        if (now - againLogAt < 3000) return;
        againLogAt = now;
        try {
            State.log("Kamu melepas " + Keys.name(Integer.parseInt(code)) + " di keyboard, ditekan lagi");
        } catch (NumberFormatException ignored) { }
    }

    private static void readErr(Process p) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream()))) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) {
                if (n++ < 20 && !line.trim().isEmpty()) State.log("root: " + line.trim());
            }
        } catch (Throwable ignored) { }
    }

    private static void watch(Process p, CountDownLatch ready) {
        try {
            p.waitFor();
        } catch (InterruptedException ignored) { }
        // Bangunkan start() DULU. start() memegang kunci Root.class selama menunggu, jadi kalau ini dilakukan
        // setelah blok synchronized di bawah, su yang ditolak membuat start() menunggu penuh 20 detik.
        ready.countDown();
        synchronized (Root.class) {
            if (p == proc) {
                if (State.helperOk) State.log("Root helper berhenti");
                State.helperOk = false;
                State.helperInfo = "berhenti";
                os = null;
                proc = null;
                lastFail = State.now();
            }
        }
    }

    private static synchronized boolean send(String line) {
        if (os == null) return false;
        try {
            os.write((line + "\n").getBytes());
            os.flush();
            return true;
        } catch (Throwable e) {
            State.helperOk = false;
            State.helperInfo = "terputus";
            os = null;
            lastFail = State.now();
            return false;
        }
    }

    /** Perangkat keyboard untuk cara "langsung" ditemukan. */
    public static volatile boolean directOk = false;

    /** true = langsung ke perangkat keyboard, false = lewat Android. */
    public static void setMode(boolean direct) {
        if (ok()) send("M " + (direct ? "E" : "A"));
    }

    public static boolean down(int code) { return ok() && send("D " + code); }

    public static boolean up(int code) { return ok() && send("U " + code); }

    public static void releaseAll() { if (ok()) send("R"); }

    public static synchronized void stop() {
        releaseAll();
        stopQuietly();
    }

    private static synchronized void stopQuietly() {
        State.helperOk = false;
        try { if (os != null) os.close(); } catch (Throwable ignored) { }
        os = null;
        final Process p = proc;
        proc = null;
        if (p != null) {
            // beri waktu helper melepas tombol sebelum dimatikan
            new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                try { p.destroy(); } catch (Throwable ignored) { }
            }).start();
        }
    }
}
