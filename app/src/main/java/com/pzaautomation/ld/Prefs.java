package com.pzaautomation.ld;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/** Semua pengaturan, disimpan otomatis di perangkat. */
public final class Prefs {
    private Prefs() { }

    public static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences("pza_ld", Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ Auto Enter Bunker
    /** Tombol keyboard untuk masuk bunker. */
    public static final String ENTER_KEY = "enter_key";
    public static final int D_ENTER_KEY = KeyEvent.KEYCODE_F;

    /** Lama tombol ditekan (ms). */
    public static final String ENTER_PRESS = "enter_press";
    public static final int D_ENTER_PRESS = 100;
    public static final int[] ENTER_PRESS_STEPS = { 30, 50, 80, 100, 120, 150, 200, 250, 300, 400, 500 };

    /**
     * Tombolnya masih hijau setelah ditekan, jadi tekanannya mungkin tidak masuk: tekan lagi setelah ini (ms).
     * Bunker baru tidak menunggu ini. Minimal 400: setelah tekan yang berhasil pun tombol masih hijau sebentar.
     * (Sampai 1.3.6 ada jeda tetap setelah setiap tekan, "enter_cooldown".)
     */
    public static final String ENTER_RETRY = "enter_retry";
    public static final int D_ENTER_RETRY = 600;
    public static final int[] ENTER_RETRY_STEPS = { 400, 500, 600, 750, 1000, 1500, 2000 };

    /** Jarak minimal antar pemeriksaan kotak (ms). 0 = periksa setiap gambar baru dari layar (tercepat). */
    public static final String CHECK_MS = "check_ms";
    public static final int D_CHECK_MS = 0;
    public static final int[] CHECK_STEPS = { 0, 16, 30, 50, 80, 100, 150, 200, 300 };

    /** Minimal bagian kotak yang hijau terang (mode hijau, persen). */
    public static final String GREEN_PCT = "green_pct";
    public static final int D_GREEN_PCT = 10;
    public static final int[] GREEN_STEPS = { 3, 5, 8, 10, 15, 20, 30, 40 };

    /**
     * Cocokkan dengan contoh Enter / Revive yang disimpan (lebih lambat, hanya perlu kalau ada tampilan hijau lain
     * di kotak). Mati (bawaan) = tekan begitu kotak cukup hijau terang, di gambar pertama.
     */
    public static final String USE_SAMPLES = "use_samples";

    /** Kemiripan minimal dengan contoh Enter supaya tombol ditekan (persen). */
    public static final String MIN_MATCH = "min_match";
    public static final int D_MIN_MATCH = 75;
    public static final int[] MATCH_STEPS = { 50, 60, 65, 70, 75, 80, 85, 90, 95 };

    /** Gambar rekaman terbalik 180 derajat (jarang). */
    public static final String FLIP = "flip";

    // kotak tempat tombol / tulisan Enter Bunker muncul (koordinat layar)
    public static final String BOX_X = "box_x", BOX_Y = "box_y", BOX_W = "box_w", BOX_H = "box_h";
    public static final String BOX_MX = "box_mx", BOX_MY = "box_my", BOX_SW = "box_sw", BOX_SH = "box_sh";

    // ------------------------------------------------------------------ contoh (Enter vs Revive)
    /**
     * Contoh yang disimpan dari layar. "g:" + pola tulisan di dalam tombol hijau (mode hijau), atau
     * "i:" + gambar kecil seluruh kotak (mode gambar, untuk tampilan yang tidak hijau).
     */
    public static final String REF_ENTER = "ref_enter", REF_REVIVE = "ref_revive";
    public static final int GRID_W = 24, GRID_H = 8;

    public static String encode(byte[] f) {
        StringBuilder sb = new StringBuilder(f.length * 2);
        for (byte b : f) {
            int v = b & 0xFF;
            sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16));
        }
        return sb.toString();
    }

    public static byte[] decodeHex(String s) {
        if (s == null || (s.length() & 1) != 0) return null;
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16), lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** Contoh yang tersimpan: [0] = 'g' atau 'i', [1] = datanya. null kalau belum ada / rusak. */
    public static Object[] ref(SharedPreferences sp, String key) {
        String s = sp.getString(key, null);
        if (s == null || s.length() < 3 || s.charAt(1) != ':') return null;
        char t = s.charAt(0);
        byte[] d = decodeHex(s.substring(2));
        if (d == null) return null;
        if (t == 'g' && d.length == GRID_W * GRID_H) return new Object[] { 'g', d };
        if (t == 'i' && d.length == GRID_W * GRID_H * 3) return new Object[] { 'i', d };
        return null;
    }

    /** Kemiripan pola tulisan di dalam tombol hijau (0..100). Hanya bagian bukan-hijau yang dihitung. */
    public static int greenSimilarity(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return -1;
        long diff = 0, mass = 0;
        for (int i = 0; i < a.length; i++) {
            int x = a[i] & 0xFF, y = b[i] & 0xFF;
            diff += Math.abs(x - y);
            mass += Math.max(x, y);
        }
        if (mass == 0) return 100;
        return (int) Math.max(0, Math.round(100.0 * (1.0 - (double) diff / mass)));
    }

    /** Kemiripan gambar kecil seluruh kotak (0..100): beda rata-rata 0 = 100%, beda 64 atau lebih = 0%. */
    public static int imageSimilarity(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return -1;
        long diff = 0;
        for (int i = 0; i < a.length; i++) diff += Math.abs((a[i] & 0xFF) - (b[i] & 0xFF));
        double mean = (double) diff / a.length;
        return (int) Math.max(0, Math.round(100.0 - mean * 100.0 / 64.0));
    }

    // ------------------------------------------------------------------ tombol keyboard (Walk / Hold / Tap)
    public static final String WALK_KEYS = "walk_keys", HOLD_KEYS = "hold_keys", TAP_KEYS = "tap_keys";
    public static final int MAX_WALK = 4, MAX_HOLD = 5, MAX_TAP = 5;

    public static int maxKeys(String listKey) {
        return WALK_KEYS.equals(listKey) ? MAX_WALK : (HOLD_KEYS.equals(listKey) ? MAX_HOLD : MAX_TAP);
    }

    public static List<Integer> keys(SharedPreferences sp, String listKey) {
        String def = WALK_KEYS.equals(listKey) ? String.valueOf(KeyEvent.KEYCODE_W) : "";
        String s = sp.getString(listKey, def);
        List<Integer> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        for (String p : s.split(",")) {
            try {
                int k = Integer.parseInt(p.trim());
                if (k > 0 && !out.contains(k)) out.add(k);
            } catch (NumberFormatException ignored) { }
        }
        while (out.size() > maxKeys(listKey)) out.remove(out.size() - 1);
        return out;
    }

    public static void setKeys(SharedPreferences sp, String listKey, List<Integer> keys) {
        StringBuilder sb = new StringBuilder();
        for (int k : keys) {
            if (sb.length() > 0) sb.append(',');
            sb.append(k);
        }
        sp.edit().putString(listKey, sb.toString()).apply();
    }

    /** Auto tap: jarak antar ketukan (ms). */
    public static final String AT_EVERY = "at_every";
    public static final int D_AT_EVERY = 200;
    public static final int[] AT_EVERY_STEPS = { 50, 80, 100, 150, 200, 250, 300, 400, 500, 750, 1000, 1500, 2000 };
    /** Auto tap: lama tiap tekanan (ms). */
    public static final String AT_PRESS = "at_press";
    public static final int D_AT_PRESS = 80;
    public static final int[] AT_PRESS_STEPS = { 20, 30, 50, 80, 100, 120, 150, 200, 300 };
    /** Auto tap: semua tombol bersamaan (true) atau satu per satu bergantian (false). */
    public static final String AT_ALL = "at_all";

    /** Cara kirim tombol: true = langsung ke perangkat keyboard (/dev/input, seperti keyboard sungguhan), false = lewat Android. */
    public static final String KEY_DIRECT = "key_direct";

    /** Walk / Hold tetap ditekan saat di dalam bunker (tombol merah Exit Bunker terlihat). */
    public static final String KEEP_INSIDE = "keep_inside";

    // ------------------------------------------------------------------ panel
    public static final String PANEL_X = "panel_x", PANEL_Y = "panel_y";
    public static final String PANEL_MIN = "panel_min";
    public static final String PANEL_TIMES = "panel_times";

    /** Langkah berikutnya untuk tombol - / + (benar juga kalau nilai di antara dua langkah). */
    public static int step(int[] steps, int cur, int dir) {
        if (dir > 0) {
            for (int s : steps) if (s > cur) return s;
            return cur;
        }
        for (int i = steps.length - 1; i >= 0; i--) if (steps[i] < cur) return steps[i];
        return cur;
    }
}
