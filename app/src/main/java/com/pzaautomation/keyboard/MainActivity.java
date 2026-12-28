package com.pzaautomation.keyboard;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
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

    private TextView crashWarn, stShizuku, shizukuHint, stTest, stOverlay, overlayHint, stNotif, stSpot, statusText, keysText,
            spotInfo, logText, errText;
    private TextView btnShizuku, btnTest, btnOverlay, btnAppInfo, btnNotif, setupState, stAgain;
    private LinearLayout setupMore;
    private GlyphView setupArrow;
    /** You opened or closed the setup yourself. Otherwise it is only open while something is missing. */
    private Boolean setupOpen = null;
    private boolean previewOpen = false;
    private ImageView spotImage;
    private Bitmap shownBitmap;
    private int shownLogVersion = -1;
    /** The key test: the key that should arrive here, 0 = no test is running. */
    private volatile int testing = 0;
    private String testResult = "";
    private boolean testOk = false;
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
        TextView title = text(top, "PZAautomationKeyboard", 22, TXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        text(top, "v" + versionName(), 12, MUTED, false);
        text(root, "Presses keyboard keys in Roblox on your phone, without touching the screen. No root needed.", 12, MUTED,
                false).setPadding(0, dp(4), 0, 0);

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
        stShizuku = text(setup, "", 13, SEC, false);
        stShizuku.setPadding(0, dp(8), 0, 0);
        shizukuHint = text(setup, "", 12, MUTED, false);
        shizukuHint.setPadding(0, dp(4), 0, 0);
        btnShizuku = chip("", BTN, v -> shizukuStep());
        setup.addView(btnShizuku, fillLp(6));
        stTest = text(setup, "", 13, SEC, false);
        stTest.setPadding(0, dp(12), 0, 0);
        btnTest = chip("Test the keyboard", BTN, v -> testKeyboard());
        setup.addView(btnTest, fillLp(6));

        stOverlay = text(setup, "", 13, SEC, false);
        stOverlay.setPadding(0, dp(12), 0, 0);
        btnOverlay = chip("Allow display over other apps", BTN, v -> open(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                "Open Settings > Apps > PZAautomationKeyboard > Display over other apps."));
        setup.addView(btnOverlay, fillLp(6));
        overlayHint = text(setup, "Is the switch grey? Android blocks it for apps installed from an APK. Open App info, tap the "
                + "\u22EE menu (top right), choose \"Allow restricted settings\", then try again.", 12, MUTED, false);
        overlayHint.setPadding(0, dp(8), 0, 0);
        btnAppInfo = chip("Open App info", BTN, v -> open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "Open Settings > Apps > PZAautomationKeyboard."));
        setup.addView(btnAppInfo, fillLp(6));

        stNotif = text(setup, "", 13, SEC, false);
        stNotif.setPadding(0, dp(12), 0, 0);
        btnNotif = chip("Allow notifications", BTN, v -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, 1);
        });
        setup.addView(btnNotif, fillLp(6));
        stSpot = text(setup, "", 13, SEC, false);
        stSpot.setPadding(0, dp(12), 0, 0);
        stAgain = text(setup, "", 13, SEC, false);
        stAgain.setPadding(0, dp(12), 0, 0);

        // ---------------------------------------------------------- start and stop
        TextView start = chip("Show the panel over the game", GREEN, v -> {
            if (!Settings.canDrawOverlays(this)) {
                toast("First allow \"Display over other apps\" (Setup).");
                return;
            }
            startForegroundService(new Intent(this, MainService.class));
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
        // ---------------------------------------------------------- Enter
        LinearLayout ent = foldCard(root, "Enter", null);
        text(ent, "Watches one small spot on the Enter Bunker button (E). When it shows your color, it waits a moment and presses "
                + "the key once. When the color is gone and comes back, it is a new bunker.", 12, MUTED, false)
                .setPadding(0, dp(4), 0, 0);
        text(ent, "When you turn Enter or Raid on, Android asks what to record. Choose \"A single app\", then Roblox.", 12, MUTED, false)
                .setPadding(0, dp(6), 0, 0);
        stepper(ent, "Wait before key", "The game ignores a key that comes right when the button shows up. If the log says F 2x, "
                + "go higher. If it always says 1x, try lower: that gets you in sooner.",
                Prefs.ENTER_WAIT, Prefs.D_ENTER_WAIT, Prefs.ENTER_WAIT_STEPS, " ms");
        stepper(ent, "Press length", "How long the key is pressed.", Prefs.ENTER_PRESS, Prefs.D_ENTER_PRESS, Prefs.ENTER_PRESS_STEPS, " ms");
        stepper(ent, "Press again after", "Only when the button is still there after the key, so it probably didn't work. A new "
                + "bunker never waits for this. Too short can take you out again.",
                Prefs.ENTER_RETRY, Prefs.D_ENTER_RETRY, Prefs.ENTER_RETRY_STEPS, " ms");
        stepper(ent, "Look at the spot every", "0 = every new picture from the screen (fastest, still light). Go higher only if "
                + "the game gets slow.", Prefs.CHECK_MS, Prefs.D_CHECK_MS, Prefs.CHECK_STEPS, " ms");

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

        // ---------------------------------------------------------- Walk / Hold / Tap
        LinearLayout kc = foldCard(root, "Walk, Hold, Tap", null);
        text(kc, "Walk and Hold keep their keys down. Tap presses its keys again and again. A key that is held isn't tapped.\n"
                + "You can touch the game while they are on. Press \u2715 on the panel before you type in the chat, or the letters end up "
                + "there.", 12, MUTED, false).setPadding(0, dp(4), 0, 0);
        stepper(kc, "Tap: every", "Time from one tap to the next. Raid has its own on the panel (step 3).", Prefs.AT_EVERY, Prefs.D_AT_EVERY, Prefs.AT_EVERY_STEPS, " ms");
        stepper(kc, "Tap: press length", "How long each tap presses.", Prefs.AT_PRESS, Prefs.D_AT_PRESS, Prefs.AT_PRESS_STEPS, " ms");
        toggle(kc, "Tap: all keys together", "Off = one after another. Raid has its own.", Prefs.AT_ALL, false);

        // ---------------------------------------------------------- cursor
        LinearLayout cur = foldCard(root, "Cursor", null);
        text(cur, "A mouse cursor for aiming. Turn it on with the arrow on the panel or on the small bar. A touchpad comes up over the "
                + "game: slide = move the cursor, tap = click. Hold the round Click button to keep the mouse button down.\n"
                + "Drag both by their dots. The sliders on the touchpad change its speed and size."
                + (Build.VERSION.SDK_INT < CursorPad.MIN_SDK ? "\nIt needs Android 14 or newer. This phone has Android " + Build.VERSION.RELEASE + "." : ""),
                12, MUTED, false).setPadding(0, dp(4), 0, 0);

        // ---------------------------------------------------------- advanced
        LinearLayout adv = foldCard(root, "Advanced", null);
        toggle(adv, "Only press keys in Roblox", "Leave this on. Otherwise the keys also go to other apps, and type letters there.",
                Prefs.ONLY_GAME, true);

        // ---------------------------------------------------------- log
        LinearLayout lg = card(root, 14);
        LinearLayout lh = row(lg);
        TextView lt = text(lh, "Log", 16, TXT, true);
        lt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lh.addView(chip("Copy", BTN, v -> copy("PZAautomationKeyboard log", "PZAautomationKeyboard " + versionName() + "\n"
                + State.logTail(State.LOG_LINES))), wrapLp(0));
        lh.addView(chip("Clear", BTN, v -> { State.clearLog(); shownLogVersion = -1; }), wrapLp(6));
        logText = text(lg, "", 12, SEC, false);
        logText.setTypeface(Typeface.MONOSPACE);
        logText.setPadding(0, dp(8), 0, 0);

        errText = text(root, "", 12, MUTED, false);
        errText.setPadding(dp(2), dp(12), dp(2), 0);
        errText.setOnClickListener(v -> {
            String all = sp.getString(CrashLog.LAST_CRASH, "") + "\n" + sp.getString(CrashLog.LAST_ERROR, "");
            copy("PZAautomationKeyboard error", "PZAautomationKeyboard " + versionName() + "\n" + all.trim());
            CrashLog.clear(this);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        State.previewWanted = previewOpen;
        Helper.connect(this);
        h.post(refresher);
    }

    @Override
    protected void onPause() {
        State.previewWanted = false;
        h.removeCallbacks(refresher);
        super.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (MainService.instance == null) Helper.disconnect(); // nothing is left running when you only looked at this screen
    }

    private void open(String action, String otherwise) {
        try {
            startActivity(new Intent(action, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            toast(otherwise);
        }
    }

    // ------------------------------------------------------------------ setup

    /** The button under the first step: whatever Shizuku still needs. */
    private void shizukuStep() {
        int step = Helper.step(this);
        try {
            if (step == Helper.NOT_INSTALLED) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + Helper.SHIZUKU)));
            } else if (step == Helper.NOT_ALLOWED && Helper.askAllowed()) {
                return;
            } else {
                Intent i = getPackageManager().getLaunchIntentForPackage(Helper.SHIZUKU);
                if (i == null) toast("Open the Shizuku app.");
                else startActivity(i);
            }
        } catch (Exception e) {
            toast(step == Helper.NOT_INSTALLED ? "Install \"Shizuku\" from the Play Store." : "Open the Shizuku app.");
        }
    }

    private void showShizuku() {
        int step = Helper.step(this);
        String hint = "", btn = "";
        switch (step) {
            case Helper.NOT_INSTALLED:
                step(stShizuku, false, "", "Install Shizuku (free). It lets this app plug in a virtual keyboard");
                btn = "Get Shizuku";
                break;
            case Helper.NOT_RUNNING:
                step(stShizuku, false, "", "Shizuku isn't started");
                hint = "In Shizuku: \"Start via Wireless debugging\" > Pairing (only the first time), then Start. You have to start it "
                        + "again each time the phone was restarted.";
                btn = "Open Shizuku";
                break;
            case Helper.NOT_ALLOWED:
                step(stShizuku, false, "", "Shizuku is running, but this app isn't allowed yet");
                btn = "Allow in Shizuku";
                break;
            case Helper.STARTING:
                step(stShizuku, false, "", "Starting the helper...");
                break;
            default:
                step(stShizuku, true, "Shizuku is ready", "");
                break;
        }
        shizukuHint.setText(hint);
        shizukuHint.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
        btnShizuku.setText(btn);
        btnShizuku.setVisibility(btn.isEmpty() ? View.GONE : View.VISIBLE);
        boolean ready = step == Helper.READY;
        btnTest.setVisibility(ready ? View.VISIBLE : View.GONE);
        stTest.setVisibility(ready ? View.VISIBLE : View.GONE);
        if (ready) {
            step(stTest, testOk, testResult, testResult.isEmpty() ? "Test if your phone accepts the virtual keyboard" : testResult);
        }
    }

    /** Plug the keyboard in and press the Enter key once. This screen gets it, like the game would. */
    private void testKeyboard() {
        if (testing != 0) return;
        final int code = sp.getInt(Prefs.ENTER_KEY, Prefs.D_ENTER_KEY);
        testing = code;
        testOk = false;
        testResult = "Testing...";
        refresh();
        new Thread(() -> {
            boolean sent = false;
            try {
                sent = Helper.plug();
                Thread.sleep(500); // this screen may be drawn again for the new keyboard
                sent = sent && Helper.down(code);
                Thread.sleep(100);
                Helper.up(code);
                Thread.sleep(700);
            } catch (InterruptedException ignored) { }
            final boolean ok = sent;
            runOnUiThread(() -> {
                if (testing != 0) { // it didn't arrive
                    testing = 0;
                    testResult = ok ? "The test key was pressed, but it didn't arrive. Try again" : "The keyboard can't be used. The log "
                            + "says why";
                    State.log("Test: " + testResult);
                }
                refresh();
            });
            if (MainService.instance == null) Helper.unplug(); // the panel isn't open, so nobody needs it
        }, "key-test").start();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int t = testing;
        if (t == 0 || e.getKeyCode() != t) return super.dispatchKeyEvent(e);
        testing = 0;
        testOk = true;
        testResult = "The keyboard works: " + Keys.name(t) + " arrived";
        State.log("Test: " + Keys.name(t) + " arrived from \"" + (e.getDevice() == null ? "?" : e.getDevice().getName()) + "\"");
        refresh();
        return true;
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

        showShizuku();
        boolean overlay = Settings.canDrawOverlays(this);
        step(stOverlay, overlay, "The panel can be shown over the game", "Allow this app to show its panel over the game");
        btnOverlay.setVisibility(overlay ? View.GONE : View.VISIBLE);
        int restricted = !overlay && Build.VERSION.SDK_INT >= 33 ? View.VISIBLE : View.GONE;
        overlayHint.setVisibility(restricted);
        btnAppInfo.setVisibility(restricted);
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        step(stNotif, notif, "Notifications are allowed", "Notifications (optional): shows a button that stops everything");
        btnNotif.setVisibility(notif ? View.GONE : View.VISIBLE);
        int left = (Helper.step(this) == Helper.READY ? 0 : 1) + (overlay ? 0 : 1);
        if (!spotStep(stSpot, Prefs.E, "Enter Bunker spot")) left++;
        boolean raidMode = sp.getBoolean(Prefs.RAID_MODE, false);
        stAgain.setVisibility(raidMode ? View.VISIBLE : View.GONE);
        if (raidMode && !spotStep(stAgain, Prefs.R, "Raid, step 1, Change")) left++;
        setupState.setText(left == 0 ? "\u2713 All done" : left + " left");
        setupState.setTextColor(left == 0 ? GREEN_T : ORANGE_T);
        boolean openSetup = setupOpen != null ? setupOpen : left > 0;
        setupMore.setVisibility(openSetup ? View.VISIBLE : View.GONE);
        setupArrow.setTicked(openSetup);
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
                        : "Place " + s.letter + " again (on the panel): the screen size has changed");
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
            State.wake();
        });
        r.addView(sw, wrapLp(8));
        toggles.add(new Object[] { sw, key, def });
    }
}
