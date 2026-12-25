package com.pzaautomation.ld;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Layar aplikasi: persiapan (checklist), mulai / stop, pengaturan, cek kotak, catatan. */
public class MainActivity extends Activity {

    private static final int BG = 0xFF121212, CARD = 0xFF1E1E1E, STROKE = 0xFF2E2E2E, BTN = 0xFF2C2C2C;
    private static final int TXT = 0xFFFFFFFF, SEC = 0xFFB3B3B3, MUTED = 0xFF8A8A8A;
    private static final int GREEN = 0xFF2E7D32, GREEN_T = 0xFF81C784, RED_T = 0xFFEF9A9A, ORANGE_T = 0xFFFFB74D;

    private SharedPreferences sp;
    private final Handler h = new Handler(Looper.getMainLooper());

    private TextView crashWarn, stRoot, stOverlay, stBox, stSample, statusText, keysText, boxInfo, logText, errText;
    private TextView btnRoot, btnOverlay;
    private ImageView boxImage;
    private Bitmap shownBitmap;
    private int shownLogVersion = -1;
    private volatile boolean rootBusy = false;
    /** Nilai − / + dan sakelar di layar ini; diselaraskan lagi di refresh() karena panel bisa mengubahnya juga. */
    private final List<Object[]> steppers = new ArrayList<>(), toggles = new ArrayList<>();
    /** Hanya berguna kalau "Cocokkan dengan contoh" menyala: disembunyikan kalau mati. */
    private View minMatchRow, refBtnsRow;

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refresh();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        sp = Prefs.get(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(18), dp(16), dp(40));
        scroll.addView(root);
        setContentView(scroll);

        LinearLayout top = row(root);
        TextView title = text(top, "PZAautomation LD", 22, TXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(top, "v" + versionName(), 12, MUTED, false);
        text(root, "Untuk LDPlayer 9 dengan root. Semua lewat tombol keyboard yang dikirim langsung ke Android: "
                + "keyboard dan mouse PC Anda tidak dipakai.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);

        crashWarn = text(root, "", 13, RED_T, true);
        crashWarn.setPadding(0, dp(8), 0, 0);
        crashWarn.setVisibility(View.GONE);

        // ---------------------------------------------------------- persiapan
        LinearLayout setup = card(root, 12);
        text(setup, "Persiapan", 16, TXT, true);
        stRoot = text(setup, "", 13, SEC, false);
        stRoot.setPadding(0, dp(8), 0, 0);
        btnRoot = chip("Aktifkan root", BTN, v -> startRoot());
        setup.addView(btnRoot, fillLp(6));
        text(setup, "Belum ada root? LDPlayer: Pengaturan > Lainnya > Izin root: Nyala, lalu mulai ulang LDPlayer.",
                11, MUTED, false).setPadding(0, dp(4), 0, 0);
        stOverlay = text(setup, "", 13, SEC, false);
        stOverlay.setPadding(0, dp(10), 0, 0);
        btnOverlay = chip("Izinkan tampil di atas aplikasi lain", BTN, v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                toast("Buka Pengaturan > Aplikasi > PZAautomation LD > Tampil di atas aplikasi lain.");
            }
        });
        setup.addView(btnOverlay, fillLp(6));
        stBox = text(setup, "", 13, SEC, false);
        stBox.setPadding(0, dp(10), 0, 0);
        stSample = text(setup, "", 13, SEC, false);
        stSample.setPadding(0, dp(6), 0, 0);

        // ---------------------------------------------------------- mulai / stop
        TextView start = chip("Mulai (tampilkan panel di atas game)", GREEN, v -> {
            startActivity(new Intent(this, LaunchActivity.class));
            moveTaskToBack(true);
        });
        start.setTextSize(16);
        start.setPadding(dp(12), dp(14), dp(12), dp(14));
        root.addView(start, fillLp(12));
        root.addView(chip("Stop semua", BTN, v -> {
            MainService s = MainService.instance;
            if (s != null) s.stopEverything();
            else stopService(new Intent(this, MainService.class));
            toast("Semua dihentikan.");
        }), fillLp(8));

        LinearLayout st = card(root, 12);
        text(st, "Status", 12, MUTED, false);
        statusText = text(st, "", 13, TXT, false);
        statusText.setPadding(0, dp(6), 0, 0);
        keysText = text(st, "", 12, SEC, false);
        keysText.setPadding(0, dp(8), 0, 0);
        text(st, "Tombol diatur di panel: ketuk tombol di kartu untuk ganti / hapus, [+] untuk menambah.",
                11, MUTED, false).setPadding(0, dp(4), 0, 0);
        toggle(st, "Kirim tombol langsung ke keyboard (disarankan)", "Seperti menekan keyboard sungguhan. Matikan hanya "
                + "kalau game tetap tidak bereaksi, untuk mencoba cara lewat Android.", Prefs.KEY_DIRECT, true);
        root.addView(chip("Tes tombol Enter Bunker (tekan sekali)", BTN, v -> {
            MainService s = MainService.instance;
            int code = sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY);
            if (s == null) toast("Tekan Mulai dulu.");
            else {
                s.testKey(code);
                toast("Menekan " + Keys.name(code) + ". Buka game untuk melihat hasilnya.");
            }
        }), fillLp(8));

        // ---------------------------------------------------------- Auto Enter Bunker
        LinearLayout ent = card(root, 14);
        text(ent, "Auto Enter Bunker", 16, TXT, true);
        text(ent, "Melihat kotak kuning. Begitu kotak cukup hijau terang (tombol Enter Bunker muncul), tombol Enter "
                + "Bunker (bawaan F) langsung ditekan di gambar pertama. Zombie hijau kusam tidak terhitung.", 12, MUTED, false)
                .setPadding(0, dp(4), 0, 0);
        toggle(ent, "Cocokkan dengan contoh (lebih lambat)", "Hanya perlu kalau ada tampilan hijau lain di kotak. Pakai "
                + "Simpan Enter / Simpan Revive di panel; menunggu sampai cukup mirip sebelum menekan.", Prefs.USE_SAMPLES, false);
        stepper(ent, "Lama tekan", "Berapa lama tombol ditekan.", Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS, Prefs.ENTER_PRESS_STEPS, " ms");
        stepper(ent, "Tekan lagi setelah", "Hanya kalau tombolnya masih hijau setelah ditekan. Bunker baru selalu langsung ditekan.",
                Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY, Prefs.ENTER_RETRY_STEPS, " ms");
        stepper(ent, "Jarak periksa kotak", "0 = setiap gambar baru dari layar (tercepat, tetap ringan). Naikkan hanya kalau LDPlayer terasa berat.", Prefs.CHECK_MS, Prefs.D_CHECK_MS, Prefs.CHECK_STEPS, " ms");
        minMatchRow = stepper(ent, "Kemiripan minimal", "Kalau mencocokkan contoh: seberapa mirip supaya ditekan.", Prefs.MIN_MATCH, Prefs.D_MIN_MATCH, Prefs.MATCH_STEPS, " %");
        stepper(ent, "Batas hijau", "Bagian kotak yang harus hijau terang supaya dianggap Enter Bunker.", Prefs.GREEN_PCT, Prefs.D_GREEN_PCT, Prefs.GREEN_STEPS, " %");
        toggle(ent, "Gambar terbalik", "Nyalakan hanya kalau pratinjau di bawah tampak terbalik.", Prefs.FLIP, false);
        LinearLayout refBtns = row(ent);
        refBtns.setPadding(0, dp(10), 0, 0);
        refBtnsRow = refBtns;
        refBtns.addView(chip("Hapus contoh Enter", BTN, v -> {
            sp.edit().remove(Prefs.REF_ENTER).apply();
            State.setEnter(false);
            State.log("Contoh Enter dihapus");
        }), wrapLp(0));
        refBtns.addView(chip("Hapus contoh Revive", BTN, v -> {
            sp.edit().remove(Prefs.REF_REVIVE).apply();
            State.log("Contoh Revive dihapus");
        }), wrapLp(6));

        // ---------------------------------------------------------- Walk / Hold / Tap
        LinearLayout kc = card(root, 14);
        text(kc, "Walk, Auto hold, Auto tap", 16, TXT, true);
        text(kc, "Walk dan Auto hold menahan tombolnya terus (Walk bawaan W; W + D = serong). Auto tap mengetuk "
                + "tombolnya terus. Tombol yang sedang ditahan tidak ikut diketuk.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);
        toggle(kc, "Tetap ditahan di dalam bunker", "Mati = Walk / Hold dilepas saat tombol merah Exit Bunker terlihat "
                + "(butuh rekam layar).", Prefs.KEEP_INSIDE, true);
        stepper(kc, "Tap: ketuk tiap", "Jarak antar ketukan.", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS, " ms");
        stepper(kc, "Tap: lama tekan", "Berapa lama tiap tombol ditekan.", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS, " ms");
        toggle(kc, "Tap: semua tombol bersamaan", "Mati = satu per satu bergantian.", Prefs.AT_ALL, false);

        // ---------------------------------------------------------- cek kotak
        LinearLayout chk = card(root, 14);
        text(chk, "Cek kotak", 16, TXT, true);
        text(chk, "Apa yang terlihat di kotak kuning (diperbarui tiap detik saat Auto Enter Bunker menyala).", 12, MUTED, false)
                .setPadding(0, dp(4), 0, 0);
        boxImage = new ImageView(this);
        boxImage.setAdjustViewBounds(true);
        boxImage.setMaxHeight(dp(140));
        boxImage.setScaleType(ImageView.ScaleType.FIT_START);
        chk.addView(boxImage, fillLp(8));
        boxInfo = text(chk, "", 13, SEC, false);
        boxInfo.setPadding(0, dp(6), 0, 0);

        // ---------------------------------------------------------- catatan
        LinearLayout lg = card(root, 14);
        LinearLayout lh = row(lg);
        TextView lt = text(lh, "Catatan", 16, TXT, true);
        lt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lh.addView(chip("Salin", BTN, v -> copy("Catatan PZAautomation LD", State.logTail(200))), wrapLp(0));
        lh.addView(chip("Hapus", BTN, v -> { State.clearLog(); shownLogVersion = -1; }), wrapLp(6));
        logText = text(lg, "", 12, SEC, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setPadding(0, dp(8), 0, 0);

        errText = text(root, "", 12, MUTED, false);
        errText.setPadding(dp(2), dp(12), dp(2), 0);
        errText.setOnClickListener(v -> {
            String all = sp.getString(CrashLog.LAST_CRASH, "") + "\n" + sp.getString(CrashLog.LAST_ERROR, "");
            copy("Error PZAautomation LD", all.trim());
            CrashLog.clear(this);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        State.previewWanted = true;
        h.post(refresher);
    }

    @Override
    protected void onPause() {
        State.previewWanted = false;
        h.removeCallbacks(refresher);
        super.onPause();
    }

    private void startRoot() {
        if (rootBusy) return;
        rootBusy = true;
        toast("Meminta root... izinkan kalau muncul pertanyaan.");
        new Thread(() -> {
            boolean ok = Root.start(this);
            rootBusy = false;
            runOnUiThread(() -> toast(ok ? "Root aktif." : "Root tidak tersedia. Nyalakan root di pengaturan LDPlayer, lalu coba lagi."));
        }).start();
    }

    private static String keyNames(List<Integer> keys) {
        if (keys.isEmpty()) return "-";
        StringBuilder sb = new StringBuilder();
        for (int k : keys) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Keys.name(k));
        }
        return sb.toString();
    }

    private void step(TextView t, boolean done, String doneText, String todoText) {
        t.setText((done ? "\u2713 " : "\u2022 ") + (done ? doneText : todoText));
        t.setTextColor(done ? GREEN_T : ORANGE_T);
    }

    private void refresh() {
        long crashAt = sp.getLong(CrashLog.LAST_CRASH_AT, 0);
        crashWarn.setVisibility(crashAt > 0 ? View.VISIBLE : View.GONE);
        if (crashAt > 0) crashWarn.setText("Aplikasi sempat berhenti mendadak. Ketuk tulisan error di paling bawah untuk menyalin.");

        step(stRoot, State.helperOk, "Root aktif: " + State.helperInfo,
                "Root: " + (State.helperInfo.isEmpty() ? "belum aktif" : State.helperInfo));
        btnRoot.setVisibility(State.helperOk ? View.GONE : View.VISIBLE);
        boolean overlay = Settings.canDrawOverlays(this);
        step(stOverlay, overlay, "Boleh tampil di atas game", "Tampil di atas aplikasi lain: belum diizinkan (root biasanya mengizinkan otomatis)");
        btnOverlay.setVisibility(overlay ? View.GONE : View.VISIBLE);
        boolean boxSet = sp.getInt(Prefs.BOX_W, 0) >= 10;
        step(stBox, boxSet, "Kotak Enter Bunker sudah diatur", "Kotak Enter Bunker: atur di panel (Atur kotak)");
        Object[] rE = Prefs.ref(sp, Prefs.REF_ENTER), rR = Prefs.ref(sp, Prefs.REF_REVIVE);
        boolean useSamples = sp.getBoolean(Prefs.USE_SAMPLES, false);
        stSample.setVisibility(useSamples ? View.VISIBLE : View.GONE);
        minMatchRow.setVisibility(useSamples ? View.VISIBLE : View.GONE);
        refBtnsRow.setVisibility(useSamples ? View.VISIBLE : View.GONE);
        syncControls();
        step(stSample, rE != null, "Contoh Enter tersimpan (" + ((char) (rE != null ? rE[0] : 'g') == 'g' ? "mode hijau" : "mode gambar") + ")"
                        + (rR != null ? ", contoh Revive juga" : ", contoh Revive belum (disarankan)"),
                "Contoh Enter: belum (panel > Simpan Enter saat Enter Bunker terlihat)");

        String[] names = { "Auto Enter Bunker", "Walk", "Auto hold", "Auto tap" };
        boolean[] on = { State.enterOn, State.walkOn, State.holdOn, State.tapOn };
        String[] st = { State.enterStatus, State.walkStatus, State.holdStatus, State.tapStatus };
        StringBuilder sb = new StringBuilder();
        sb.append(MainService.instance != null ? "Berjalan" : "Belum dimulai")
                .append("  \u00B7  rekam layar ").append(State.capturing ? "aktif" : "mati");
        for (int i = 0; i < 4; i++) {
            sb.append("\n\u25CF ").append(names[i]).append(": ").append(on[i] ? "ON" : "OFF");
            if (on[i] && !st[i].isEmpty()) sb.append(" \u2014 ").append(st[i]);
        }
        statusText.setText(sb.toString());
        keysText.setText("Tombol:  Enter " + Keys.name(sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY))
                + "  \u00B7  Walk " + keyNames(Prefs.keys(sp, Prefs.WALK_KEYS))
                + "  \u00B7  Hold " + keyNames(Prefs.keys(sp, Prefs.HOLD_KEYS))
                + "  \u00B7  Tap " + keyNames(Prefs.keys(sp, Prefs.TAP_KEYS)));

        Bitmap bm = State.boxPreview;
        if (bm != null && bm != shownBitmap) {
            shownBitmap = bm;
            boxImage.setImageBitmap(bm);
        }
        if (!State.capturing || !State.enterOn) {
            boxInfo.setText("Nyalakan Auto Enter Bunker untuk melihat isi kotak.");
        } else {
            String verdict;
            if (State.isEnter) verdict = "Enter Bunker TERLIHAT (ditekan)";
            else if (!useSamples) verdict = "belum cukup hijau (batas " + sp.getInt(Prefs.GREEN_PCT, Prefs.D_GREEN_PCT) + "%)";
            else if (State.matchEnter >= 0) verdict = "bukan Enter Bunker / kurang mirip";
            else if (State.inside) verdict = "di dalam bunker (merah)";
            else verdict = "tidak ada";
            String match = State.matchEnter < 0 ? "" : "\nMirip Enter " + State.matchEnter + "% (minimal "
                    + sp.getInt(Prefs.MIN_MATCH, Prefs.D_MIN_MATCH) + "%)"
                    + (State.matchRevive >= 0 ? "  \u00B7  mirip Revive " + State.matchRevive + "%" : "");
            boxInfo.setText("Hijau " + State.greenPct + "%  \u00B7  Merah " + State.redPct + "%" + match + "\n\u2192 " + verdict);
        }

        if (State.logVersion != shownLogVersion) {
            shownLogVersion = State.logVersion;
            String t = State.logTail(25);
            logText.setText(t.isEmpty() ? "-" : t);
        }
        String err = sp.getString(CrashLog.LAST_ERROR, "");
        if (crashAt > 0 || !err.isEmpty()) {
            String first = crashAt > 0 ? sp.getString(CrashLog.LAST_CRASH, "") : err;
            int nl = first.indexOf('\n', first.indexOf('\n') + 1);
            errText.setText("Error terakhir (ketuk untuk salin & hapus):\n" + (nl > 0 ? first.substring(0, nl) : first));
            errText.setVisibility(View.VISIBLE);
        } else {
            errText.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------ pembantu tampilan

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void copy(String label, String s) {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        cm.setPrimaryClip(ClipData.newPlainText(label, s.isEmpty() ? "-" : s));
        toast("Disalin");
    }

    private GradientDrawable rounded(int color, float r, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(r));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private TextView text(ViewGroup parent, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        parent.addView(t);
        return t;
    }

    private LinearLayout row(ViewGroup parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r);
        return r;
    }

    private LinearLayout card(ViewGroup parent, int topDp) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        c.setBackground(rounded(CARD, 14, STROKE));
        parent.addView(c, fillLp(topDp));
        return c;
    }

    private TextView chip(String s, int bg, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(s);
        b.setTextSize(14);
        b.setTextColor(TXT);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), dp(9), dp(12), dp(9));
        b.setBackground(rounded(bg, 10, 0));
        b.setOnClickListener(v -> {
            try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) { }
            l.onClick(v);
        });
        return b;
    }

    private LinearLayout.LayoutParams fillLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrapLp(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    /** Samakan angka dan sakelar dengan pengaturan sekarang (bisa sudah diubah dari panel di atas game). */
    private void syncControls() {
        for (Object[] s : steppers) {
            TextView val = (TextView) s[0];
            String want = sp.getInt((String) s[1], (Integer) s[2]) + (String) s[3];
            if (!want.contentEquals(val.getText())) val.setText(want);
        }
        for (Object[] t : toggles) {
            Switch sw = (Switch) t[0];
            boolean want = sp.getBoolean((String) t[1], (Boolean) t[2]);
            if (sw.isChecked() != want) sw.setChecked(want); // listener melihat nilainya sama, jadi tidak mencatat apa-apa
        }
    }

    private View stepper(ViewGroup parent, String name, String hint, String key, int def, int[] steps, String unit) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(12), 0, 0);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, name, 14, TXT, false);
        text(col, hint, 11, MUTED, false);
        TextView val = new TextView(this);
        val.setTextSize(15);
        val.setTextColor(TXT);
        val.setTypeface(Typeface.DEFAULT_BOLD);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(dp(74));
        val.setText(sp.getInt(key, def) + unit);
        TextView minus = chip("\u2212", BTN, v -> {
            int next = Prefs.step(steps, sp.getInt(key, def), -1);
            sp.edit().putInt(key, next).apply();
            val.setText(next + unit);
        });
        TextView plus = chip("+", BTN, v -> {
            int next = Prefs.step(steps, sp.getInt(key, def), 1);
            sp.edit().putInt(key, next).apply();
            val.setText(next + unit);
        });
        minus.setMinWidth(dp(44));
        plus.setMinWidth(dp(44));
        r.addView(minus, wrapLp(6));
        r.addView(val, wrapLp(0));
        r.addView(plus, wrapLp(0));
        steppers.add(new Object[] { val, key, def, unit });
        return r;
    }

    private void toggle(ViewGroup parent, String name, String hint, String key, boolean def) {
        LinearLayout r = row(parent);
        r.setPadding(0, dp(12), 0, 0);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(col, name, 14, TXT, false);
        text(col, hint, 11, MUTED, false);
        Switch sw = new Switch(this);
        sw.setChecked(sp.getBoolean(key, def));
        sw.setOnCheckedChangeListener((b, on) -> {
            if (sp.getBoolean(key, def) == on) return; // hanya diselaraskan dengan pengaturan, bukan diubah pengguna
            sp.edit().putBoolean(key, on).apply();
            State.log(name + ": " + (on ? "ya" : "tidak"));
            if (Prefs.KEY_DIRECT.equals(key)) new Thread(() -> Root.setMode(on)).start();
        });
        r.addView(sw, wrapLp(8));
        toggles.add(new Object[] { sw, key, def });
    }
}
