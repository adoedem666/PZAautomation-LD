package com.pzaautomation.ld;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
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

/** The app screen: setup, start and stop, settings, what E sees, log. */
public class MainActivity extends Activity {

    private static final int BG = 0xFF121212, CARD = 0xFF1E1E1E, STROKE = 0xFF2E2E2E, BTN = 0xFF2C2C2C;
    private static final int TXT = 0xFFFFFFFF, SEC = 0xFFB3B3B3, MUTED = 0xFF8A8A8A;
    private static final int GREEN = 0xFF2E7D32, GREEN_T = 0xFF81C784, RED_T = 0xFFEF9A9A, ORANGE_T = 0xFFFFB74D;

    private SharedPreferences sp;
    private final Handler h = new Handler(Looper.getMainLooper());

    private TextView crashWarn, stRoot, stOverlay, stSpot, stAgain, statusText, keysText, spotInfo, logText, errText;
    private TextView btnRoot, btnOverlay, hotkeyText, btnHotkey, rootHint, setupState;
    private LinearLayout setupMore;
    private GlyphView setupArrow;
    /** You opened or closed the setup yourself. Otherwise it is only open while something is missing. */
    private Boolean setupOpen = null;
    /** Waiting for the key that becomes the hotkey, until this time. 0 = not waiting. */
    private long learnUntil = 0;
    private ImageView spotImage;
    private Bitmap shownBitmap;
    private int shownLogVersion = -1;
    private volatile boolean rootBusy = false;
    private boolean previewOpen = false;
    /** The values and switches on this screen. Updated in refresh(), because the panel can change them too. */
    private final List<Object[]> steppers = new ArrayList<>(), toggles = new ArrayList<>();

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
        text(root, "For LDPlayer 9 with root. It presses keyboard keys inside LDPlayer, so your PC keyboard and mouse stay "
                + "free.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);

        crashWarn = text(root, "", 13, RED_T, true);
        crashWarn.setPadding(0, dp(8), 0, 0);
        crashWarn.setVisibility(View.GONE);

        // ---------------------------------------------------------- setup
        LinearLayout setup = card(root, 12);
        LinearLayout sh = row(setup);
        TextView st0 = text(sh, "Setup", 16, TXT, true);
        st0.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        setupState = text(sh, "", 13, SEC, false);
        setupArrow = arrow(sh);
        sh.setOnClickListener(v -> {
            setupOpen = setupMore.getVisibility() != View.VISIBLE;
            refresh();
        });
        setupMore = new LinearLayout(this);
        setupMore.setOrientation(LinearLayout.VERTICAL);
        setup.addView(setupMore, fillLp(0));
        setup = setupMore;
        stRoot = text(setup, "", 13, SEC, false);
        stRoot.setPadding(0, dp(8), 0, 0);
        btnRoot = chip("Turn on root", BTN, v -> startRoot());
        setup.addView(btnRoot, fillLp(6));
        rootHint = text(setup, "No root yet? LDPlayer: Settings > Other settings > Root permission: On, then restart LDPlayer.",
                11, MUTED, false);
        rootHint.setPadding(0, dp(4), 0, 0);
        stOverlay = text(setup, "", 13, SEC, false);
        stOverlay.setPadding(0, dp(10), 0, 0);
        btnOverlay = chip("Allow display over other apps", BTN, v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                toast("Open Settings > Apps > PZAautomation LD > Display over other apps.");
            }
        });
        setup.addView(btnOverlay, fillLp(6));
        stSpot = text(setup, "", 13, SEC, false);
        stSpot.setPadding(0, dp(10), 0, 0);
        stAgain = text(setup, "", 13, SEC, false);
        stAgain.setPadding(0, dp(10), 0, 0);

        // ---------------------------------------------------------- start and stop
        TextView start = chip("Start (show the panel over the game)", GREEN, v -> {
            startActivity(new Intent(this, LaunchActivity.class));
            moveTaskToBack(true);
        });
        start.setTextSize(16);
        start.setPadding(dp(12), dp(14), dp(12), dp(14));
        root.addView(start, fillLp(12));
        root.addView(chip("Stop everything", BTN, v -> {
            MainService s = MainService.instance;
            if (s != null) s.stopEverything();
            else stopService(new Intent(this, MainService.class));
            toast("Everything is stopped.");
        }), fillLp(8));

        LinearLayout st = card(root, 12);
        text(st, "Status", 12, MUTED, false);
        statusText = text(st, "", 13, TXT, false);
        statusText.setPadding(0, dp(6), 0, 0);
        keysText = text(st, "", 12, SEC, false);
        keysText.setPadding(0, dp(8), 0, 0);
        text(st, "Change them on the panel over the game: tap a key to change or remove it, [+] to add one.",
                11, MUTED, false).setPadding(0, dp(4), 0, 0);

        // ---------------------------------------------------------- hotkey
        LinearLayout hk = card(root, 14);
        LinearLayout hh = row(hk);
        hotkeyText = text(hh, "", 16, TXT, true);
        hotkeyText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnHotkey = chip("Change", BTN, v -> learnHotkey());
        hh.addView(btnHotkey, wrapLp(0));
        text(hk, "Press it on your PC keyboard while LDPlayer is the active window. In Normal it turns the cards with the blue key "
                + "on, or off when one of them is on. In Raid it turns Raid on and off. The game gets the key too, and it also "
                + "works while you type in the chat, so choose a key you don't need.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);
        toggle(hk, "Use the hotkey", "Off = the key does nothing in this app.", Prefs.HOTKEY_ON, true);

        // ---------------------------------------------------------- Enter
        LinearLayout ent = foldCard(root, "Enter", null);
        text(ent, "Watches one small spot on the Enter Bunker button (E). When it shows your color, it waits a moment and presses "
                + "the key once. When the color is gone and comes back, it is a new bunker.", 12, MUTED, false)
                .setPadding(0, dp(4), 0, 0);
        stepper(ent, "Wait before key", "The game ignores a key that comes right when the button shows up. If the log says F 2x, "
                + "go higher. If it always says 1x, try lower: that gets you in sooner.",
                Prefs.ENTER_WAIT, Prefs.D_ENTER_WAIT, Prefs.ENTER_WAIT_STEPS, " ms");
        stepper(ent, "Press length", "How long the key is pressed.", Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS, Prefs.ENTER_PRESS_STEPS, " ms");
        stepper(ent, "Press again after", "Only when the button is still there after the key, so it probably didn't work. A new "
                + "bunker never waits for this. Too short can take you out again.",
                Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY, Prefs.ENTER_RETRY_STEPS, " ms");
        stepper(ent, "Look at the spot every", "0 = every new picture from the screen (fastest, still light). Go higher only if "
                + "LDPlayer gets slow.", Prefs.CHECK_MS, Prefs.D_CHECK_MS, Prefs.CHECK_STEPS, " ms");
        ent.addView(chip("Test the Enter key (press it once)", BTN, v -> {
            MainService s = MainService.instance;
            int code = sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY);
            if (s == null) toast("Tap Start first.");
            else {
                s.testKey(code);
                toast("Pressed " + Keys.name(code) + ".");
            }
        }), fillLp(12));

        // ---------------------------------------------------------- what E sees
        LinearLayout chk = foldCard(root, "What E sees", open -> {
            previewOpen = open;
            State.previewWanted = open; // making the picture costs a little
        });
        text(chk, "Use this to check that E is in the right place. The white square is the spot that is watched. The picture "
                + "updates every second while Enter is on.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);
        spotImage = new ImageView(this);
        spotImage.setAdjustViewBounds(true);
        spotImage.setMaxHeight(dp(140));
        spotImage.setScaleType(ImageView.ScaleType.FIT_START);
        chk.addView(spotImage, fillLp(8));
        spotInfo = text(chk, "", 13, SEC, false);
        spotInfo.setPadding(0, dp(6), 0, 0);
        toggle(chk, "Picture is upside down", "Turn on only if the picture above is upside down.", Prefs.FLIP, false);

        // ---------------------------------------------------------- Revive
        LinearLayout rev = foldCard(root, "Revive", null);
        text(rev, "Clicks Revive once when LAST STAND shows. Every click costs tickets, and the app can't read how many, so it stops after "
                + "the number you choose. Turn it off and on again to start counting from 0.\n"
                + "It only clicks when it sees the green Revive button (C) and the grey Give up button (G) at the same time. Set both on the "
                + "panel: the arrow on the Revive card, then Set.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);

        // ---------------------------------------------------------- Walk / Hold / Tap
        LinearLayout kc = foldCard(root, "Walk, Hold, Tap", null);
        text(kc, "Walk and Hold keep their keys down, also when you press and release one of them or Alt yourself. Tap presses its keys "
                + "again and again. A key that is held isn't tapped.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);
        stepper(kc, "Tap: every", "Time from one tap to the next. Raid has its own on the panel (step 3).", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS, " ms");
        stepper(kc, "Tap: press length", "How long each tap presses.", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS, " ms");
        toggle(kc, "Tap: all keys together", "Off = one after another. Raid has its own.", Prefs.AT_ALL, false);

        toggle(kc, "Press keys like a real keyboard", "Leave this on. Turn it off only if the game doesn't react to the keys "
                + "at all: then they are sent through Android instead.", Prefs.KEY_DIRECT, true);

        // ---------------------------------------------------------- log
        LinearLayout lg = card(root, 14);
        LinearLayout lh = row(lg);
        TextView lt = text(lh, "Log", 16, TXT, true);
        lt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lh.addView(chip("Copy", BTN, v -> copy("PZAautomation LD log", "PZAautomation LD " + versionName() + "\n"
                + State.logTail(State.LOG_LINES))), wrapLp(0));
        lh.addView(chip("Clear", BTN, v -> { State.clearLog(); shownLogVersion = -1; }), wrapLp(6));
        logText = text(lg, "", 12, SEC, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setPadding(0, dp(8), 0, 0);

        errText = text(root, "", 12, MUTED, false);
        errText.setPadding(dp(2), dp(12), dp(2), 0);
        errText.setOnClickListener(v -> {
            String all = sp.getString(CrashLog.LAST_CRASH, "") + "\n" + sp.getString(CrashLog.LAST_ERROR, "");
            copy("PZAautomation LD error", "PZAautomation LD " + versionName() + "\n" + all.trim());
            CrashLog.clear(this);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        State.previewWanted = previewOpen;
        h.post(refresher);
    }

    @Override
    protected void onPause() {
        State.previewWanted = false;
        h.removeCallbacks(refresher);
        stopLearning();
        super.onPause();
    }

    // ------------------------------------------------------------------ hotkey

    /** The next key you press becomes the hotkey. The root helper reads it, so a key that is found also works in the game. */
    private void learnHotkey() {
        if (learnUntil > 0) {
            stopLearning();
            refresh();
            return;
        }
        learnUntil = State.now() + 10_000;
        State.learnedKey = 0;
        refresh();
        new Thread(() -> {
            if (!Root.ok()) Root.start(this);
            if (Root.learn(true)) return;
            runOnUiThread(() -> {
                stopLearning();
                refresh();
                toast("Turn on root first.");
            });
        }).start();
    }

    private void stopLearning() {
        if (learnUntil == 0) return;
        learnUntil = 0;
        new Thread(() -> Root.learn(false)).start();
    }

    private void checkLearned() {
        if (learnUntil == 0) return;
        int k = State.learnedKey;
        if (k == 0) {
            if (State.now() > learnUntil) {
                stopLearning();
                toast("No key was seen. Click into LDPlayer, tap Change and press a letter, number or F key.");
            }
            return;
        }
        stopLearning();
        String used = usedBy(k);
        if (used != null) {
            toast(Keys.name(k) + " is already used by " + used + ". Choose another key.");
            return;
        }
        sp.edit().putInt(Prefs.HOTKEY, k).apply();
        State.log("Hotkey: " + Keys.name(k));
        new Thread(() -> Root.setHotkey(sp)).start();
        toast("Your hotkey is " + Keys.name(k) + " now.");
    }

    /** What the app presses this key for, or null. */
    private String usedBy(int k) {
        if (k == sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY)) return "Enter";
        for (int p = 1; p <= Prefs.PRESETS; p++) {
            String in = " (preset " + p + ")", raid = " in Raid" + in;
            if (Prefs.keys(sp, p, Prefs.WALK_KEYS).contains(k)) return "Walk" + in;
            if (Prefs.keys(sp, p, Prefs.HOLD_KEYS).contains(k)) return "Hold" + in;
            if (Prefs.keys(sp, p, Prefs.TAP_KEYS).contains(k)) return "Tap" + in;
            if (Prefs.keys(sp, p, Prefs.RAID_HOLD).contains(k)) return "Hold" + raid;
            if (Prefs.keys(sp, p, Prefs.RAID_TAP).contains(k)) return "Tap" + raid;
            if (k == sp.getInt(Prefs.slot(p, Prefs.RAID_WALK_KEY), Prefs.D_RAID_WALK_KEY)) return "Walk to the middle" + raid;
            if (k == sp.getInt(Prefs.slot(p, Prefs.UP_KEY), Prefs.D_UP_KEY)) return "Upgrade weapon" + raid;
        }
        return null;
    }

    /** While waiting for the hotkey, the key shouldn't also press a button here. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return learnUntil > 0 && e.getKeyCode() != KeyEvent.KEYCODE_BACK || super.dispatchKeyEvent(e);
    }

    private void startRoot() {
        if (rootBusy) return;
        rootBusy = true;
        toast("Asking for root. Allow it if LDPlayer asks.");
        new Thread(() -> {
            boolean ok = Root.start(this);
            rootBusy = false;
            runOnUiThread(() -> toast(ok ? "Root is on." : "Root isn't available. Turn it on in LDPlayer's settings, then try again."));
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
        if (crashAt > 0) crashWarn.setText("The app crashed before. Tap the error text at the bottom to copy it.");

        step(stRoot, State.helperOk, "Root is on: " + State.helperInfo,
                "Root: " + (State.helperInfo.isEmpty() ? "not started" : State.helperInfo));
        btnRoot.setVisibility(State.helperOk ? View.GONE : View.VISIBLE);
        boolean overlay = Settings.canDrawOverlays(this);
        step(stOverlay, overlay, "Can be shown over the game", "Not allowed to show over the game yet (root usually allows it by itself)");
        btnOverlay.setVisibility(overlay ? View.GONE : View.VISIBLE);
        rootHint.setVisibility(State.helperOk ? View.GONE : View.VISIBLE);
        int left = (State.helperOk ? 0 : 1) + (overlay ? 0 : 1);
        if (!spotStep(stSpot, Prefs.E, "Enter Bunker spot")) left++;
        boolean raidMode = sp.getBoolean(Prefs.RAID_MODE, false);
        stAgain.setVisibility(raidMode ? View.VISIBLE : View.GONE);
        if (raidMode && !spotStep(stAgain, Prefs.R, "Raid, step 1, Change")) left++;
        setupState.setText(left == 0 ? "\u2713 All done" : left + " left");
        setupState.setTextColor(left == 0 ? GREEN_T : ORANGE_T);
        boolean openSetup = setupOpen != null ? setupOpen : left > 0;
        setupMore.setVisibility(openSetup ? View.VISIBLE : View.GONE);
        setupArrow.setTicked(openSetup);
        checkLearned();
        boolean hotkeyOn = sp.getBoolean(Prefs.HOTKEY_ON, true);
        hotkeyText.setText(learnUntil > 0 ? "Press a key now..."
                : "Hotkey:  " + (hotkeyOn ? Keys.name(sp.getInt(Prefs.HOTKEY, Prefs.D_HOTKEY)) : "off"));
        btnHotkey.setText(learnUntil > 0 ? "Cancel" : "Change");
        syncControls();

        String[] names = MainService.NAMES;
        boolean[] on = { State.enterOn, State.walkOn, State.holdOn, State.tapOn };
        String[] st = { State.enterStatus, State.walkStatus, State.holdStatus, State.tapStatus };
        StringBuilder sb = new StringBuilder();
        sb.append(MainService.instance != null ? "Running" : "Not started")
                .append("  \u00B7  screen capture ").append(State.capturing ? "on" : "off");
        if (raidMode) {
            sb.append("\n\u25CF Raid: ").append(State.raidOn ? "on" : "off");
            if (State.raidOn && !State.raidStatus.isEmpty()) sb.append(" \u00B7 ").append(State.raidStatus);
        }
        for (int i = 0; i < 4; i++) {
            if (raidMode && !on[i]) continue; // Raid turns them on when it needs them
            sb.append("\n\u25CF ").append(names[i]).append(": ").append(on[i] ? "on" : "off");
            if (on[i] && !st[i].isEmpty()) sb.append(" \u00B7 ").append(st[i]);
        }
        if (!raidMode) {
            sb.append("\n\u25CF Revive: ").append(State.reviveOn ? "on" : "off");
            if (State.reviveOn) {
                sb.append(" \u00B7 ").append(State.reviveStatus).append(" \u00B7 ").append(State.reviveUsed).append(" of ")
                        .append(sp.getInt(Prefs.REVIVE_MAX, Prefs.D_REVIVE_MAX)).append(" used");
            }
        }
        statusText.setText(sb.toString());
        String plan = RaidEngine.plan(sp);
        keysText.setText("Normal, preset " + Prefs.preset(sp, Prefs.PRESET) + ":  Enter "
                + Keys.name(sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY))
                + "  \u00B7  Walk " + keyNames(Prefs.keys(sp, Prefs.WALK_KEYS))
                + "  \u00B7  Hold " + keyNames(Prefs.keys(sp, Prefs.HOLD_KEYS))
                + "  \u00B7  Tap " + keyNames(Prefs.keys(sp, Prefs.TAP_KEYS))
                + "\nRaid, preset " + Prefs.preset(sp, Prefs.RAID_PRESET) + ":  " + (plan.isEmpty() ? "-" : plan));

        Bitmap bm = State.spotPreview;
        if (bm != null && bm != shownBitmap) {
            shownBitmap = bm;
            spotImage.setImageBitmap(bm);
        }
        spotInfo.setText(!State.capturing || !State.enterOn ? "Turn on Enter to see what is under E."
                : State.spotPct + "% of the spot has your color (needs " + MainService.NEED_PCT + "%)\n\u2192 "
                + (State.spotPct >= MainService.NEED_PCT ? "Your color is there" : "Your color isn't there"));

        if (State.logVersion != shownLogVersion) {
            shownLogVersion = State.logVersion;
            String t = State.logTail(25);
            logText.setText(t.isEmpty() ? "-" : t);
        }
        String err = sp.getString(CrashLog.LAST_ERROR, "");
        if (crashAt > 0 || !err.isEmpty()) {
            String first = crashAt > 0 ? sp.getString(CrashLog.LAST_CRASH, "") : err;
            int nl = first.indexOf('\n', first.indexOf('\n') + 1);
            errText.setText("Last error (tap to copy and clear):\n" + (nl > 0 ? first.substring(0, nl) : first));
            errText.setVisibility(View.VISIBLE);
        } else {
            errText.setVisibility(View.GONE);
        }
    }

    /** Is this spot placed for the screen size of now? */
    private boolean spotStep(TextView t, Prefs.Spot s, String button) {
        int[] at = s.at(sp);
        Point real = new Point();
        getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(real);
        int sw = sp.getInt(s.sw, -1), sh = sp.getInt(s.sh, -1);
        // the game may turn the screen, so here only the size counts
        boolean fits = at != null && Math.max(sw, sh) == Math.max(real.x, real.y) && Math.min(sw, sh) == Math.min(real.x, real.y);
        step(t, fits, s.letter + " is placed. It looks for " + MainService.hex(s.colorOf(sp)),
                at == null ? s.letter + " isn't placed yet. On the panel: " + button + ", then drag " + s.letter + " onto " + s.button
                        : "Place " + s.letter + " again (on the panel): LDPlayer's resolution has changed");
        return fits;
    }

    // ------------------------------------------------------------------ small helpers for the screen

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
        toast("Copied");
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

    private GlyphView arrow(ViewGroup parent) {
        GlyphView a = new GlyphView(this, GlyphView.OPEN, SEC, 0x00000000, 30);
        a.setClickable(false); // the whole line is the button
        parent.addView(a, wrapLp(6));
        return a;
    }

    private interface Opened { void now(boolean open); }

    /** A card that only shows its name until you tap it: for settings you rarely need. Returns the part that opens. */
    private LinearLayout foldCard(ViewGroup parent, String name, Opened l) {
        LinearLayout c = card(parent, 10);
        c.setPadding(dp(14), dp(8), dp(10), dp(8));
        LinearLayout head = row(c);
        TextView t = text(head, name, 16, TXT, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        GlyphView a = arrow(head);
        LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.VERTICAL);
        more.setPadding(0, 0, dp(4), dp(6));
        more.setVisibility(View.GONE);
        c.addView(more, fillLp(0));
        head.setOnClickListener(v -> {
            boolean open = more.getVisibility() != View.VISIBLE;
            more.setVisibility(open ? View.VISIBLE : View.GONE);
            a.setTicked(open);
            if (l != null) l.now(open);
        });
        return more;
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

    /** Show the current values (the panel over the game may have changed them). */
    private void syncControls() {
        for (Object[] s : steppers) {
            TextView val = (TextView) s[0];
            String want = sp.getInt((String) s[1], (Integer) s[2]) + (String) s[3];
            if (!want.contentEquals(val.getText())) val.setText(want);
        }
        for (Object[] t : toggles) {
            Switch sw = (Switch) t[0];
            boolean want = sp.getBoolean((String) t[1], (Boolean) t[2]);
            if (sw.isChecked() != want) sw.setChecked(want); // the listener sees the same value, so it logs nothing
        }
    }

    private void stepper(ViewGroup parent, String name, String hint, String key, int def, int[] steps, String unit) {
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
            if (sp.getBoolean(key, def) == on) return; // only updated, not flipped by you
            sp.edit().putBoolean(key, on).apply();
            State.log(name + ": " + (on ? "on" : "off"));
            if (Prefs.KEY_DIRECT.equals(key)) new Thread(() -> Root.setMode(on)).start();
            if (Prefs.HOTKEY_ON.equals(key)) new Thread(() -> Root.setHotkey(sp)).start();
        });
        r.addView(sw, wrapLp(8));
        toggles.add(new Object[] { sw, key, def });
    }
}
