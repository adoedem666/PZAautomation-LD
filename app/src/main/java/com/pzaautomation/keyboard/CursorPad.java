package com.pzaautomation.keyboard;

import android.annotation.SuppressLint;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The cursor's touchpad over the game, and a round Click button. Slide on the pad: the cursor moves. Tap it: one click. Hold the
 * Click button: the mouse button stays down. Everything here runs on the main thread.
 *
 * Android ends the touch of a finger when the cursor comes into the window that the finger is on. So while a finger slides, the
 * pad is covered by a second, invisible window (the shield) that catches the cursor. The finger stays with the pad: Android
 * decides that when it goes down.
 */
@SuppressLint("ClickableViewAccessibility")
final class CursorPad {
    /** The first Android on which the cursor can move while a finger is on the screen. */
    static final int MIN_SDK = 34;

    /** Small, medium, large (dp). */
    private static final int[] WIDTH = { 150, 190, 240 }, HEIGHT = { 104, 136, 176 };
    private static final int HEAD = 34, ROUND = 72;

    private static final int PAD_BG = 0x73101010, EDGE = 0x66FFFFFF, FAINT = 0xB3FFFFFF, OPEN_BG = 0xF2161616;
    private static final int CLICK_BG = 0x73101010, CLICK_DOWN = 0xE63D5AFE, CHIP = 0xFF3A3A3A, CHIP_ON = 0xFF3D5AFE;

    /** A finger that moved less than this (dp) and was up again within TAP_MS wanted to click. */
    private static final int STILL_DP = 4, TAP_MS = 220;
    /** A finger that rests this long moves the cursor from the first pixel on, for careful aiming. */
    private static final int CAREFUL_MS = 120;
    /** Android needs a moment until the shield is there. Longer when the cursor is already over the pad. */
    private static final int SHIELD_MS = 48, SHIELD_OVER_MS = 110;
    /** How long a tap presses the mouse button. The game looks about 60 times a second. */
    private static final int CLICK_MS = 60;

    private final MainService s;
    private final WindowManager wm;

    private LinearLayout pad, settings;
    private View shield;
    /** Where you slide. It shows a hint until you have used it. */
    private TextView hint;
    private LinearLayout clickBox;
    private WindowManager.LayoutParams padLp, shieldLp, clickLp;
    private boolean shown = false, open = false;
    /** You have used it, so the hint isn't needed anymore. */
    private boolean known = false;

    CursorPad(MainService s, WindowManager wm) {
        this.s = s;
        this.wm = wm;
    }

    // ------------------------------------------------------------------ showing and hiding

    /** Show it or hide it. (Called all the time.) */
    void show(boolean on) {
        if (on == shown) return;
        shown = on;
        if (on) build();
        else remove();
    }

    private void build() {
        SharedPreferences sp = Prefs.get(s);
        int size = Math.max(0, Math.min(2, sp.getInt(Prefs.PAD_SIZE, Prefs.D_PAD_SIZE)));
        Point real = s.realSize();

        pad = new LinearLayout(s);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setBackground(edged(open ? OPEN_BG : PAD_BG, 14));
        pad.setOnHoverListener((v, e) -> hovers(e));

        LinearLayout head = s.row();
        GlyphView grip = new GlyphView(s, GlyphView.GRIP, FAINT, 0, HEAD);
        grip.setContentDescription("Move the touchpad");
        TextView name = s.text(12, FAINT, false);
        name.setText("Cursor");
        GlyphView tune = new GlyphView(s, GlyphView.TUNE, FAINT, 0, HEAD);
        tune.setContentDescription("Cursor settings");
        tune.setOnClickListener(v -> {
            MainService.haptic(v);
            open = !open;
            rebuild();
        });
        head.addView(grip);
        head.addView(name, s.weight(0));
        head.addView(tune);
        pad.addView(head, s.fill(0));

        settings = null;
        if (open) addSettings(sp, size);

        hint = s.text(12, FAINT, false);
        hint.setGravity(Gravity.CENTER);
        hint.setText(open ? "Slide here to try it" : known ? "" : "Slide = move\nTap = click");
        hint.setOnTouchListener(this::onSlide);
        pad.addView(hint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, s.dp(HEIGHT[size])));

        int w = s.dp(open ? Math.max(WIDTH[size], 200) : WIDTH[size]);
        int h = s.dp(HEAD + HEIGHT[size]);
        // for the right thumb: left of the skill buttons, and above Raid Again
        padLp = window(sp.getInt(Prefs.PAD_X, real.x - w - s.dp(116)), sp.getInt(Prefs.PAD_Y, Math.round(real.y * 0.82f) - h),
                w, ViewGroup.LayoutParams.WRAP_CONTENT);
        s.makeDraggable(grip, pad, padLp, () -> dropped(pad, padLp, Prefs.PAD_X, Prefs.PAD_Y));
        s.addWindow(pad, padLp);
        final View mine = pad;
        mine.post(() -> { if (mine == pad) s.keepOnScreen(mine, padLp); });

        shield = new Shield();
        shieldLp = window(padLp.x, padLp.y, w, h);
        shieldLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        s.addWindow(shield, shieldLp);

        if (sp.getBoolean(Prefs.PAD_CLICK, true)) buildClick(sp, real);
    }

    private void buildClick(SharedPreferences sp, Point real) {
        clickBox = s.row();
        GlyphView grip = new GlyphView(s, GlyphView.GRIP, FAINT, 0, HEAD);
        grip.setContentDescription("Move the Click button");
        TextView b = s.text(14, Color.WHITE, true);
        b.setText("Click");
        b.setGravity(Gravity.CENTER);
        b.setBackground(edged(CLICK_BG, ROUND / 2f));
        b.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                MainService.haptic(v);
                hold(true);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                hold(false);
            } else {
                return true;
            }
            b.setBackground(edged(held ? CLICK_DOWN : CLICK_BG, ROUND / 2f));
            return true;
        });
        clickBox.addView(grip);
        clickBox.addView(b, new LinearLayout.LayoutParams(s.dp(ROUND), s.dp(ROUND)));
        // for the other thumb
        clickLp = window(sp.getInt(Prefs.CLICK_X, s.dp(116)), sp.getInt(Prefs.CLICK_Y, real.y - s.dp(ROUND + 22)),
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        final View mine = clickBox;
        s.makeDraggable(grip, clickBox, clickLp, () -> dropped(mine, clickLp, Prefs.CLICK_X, Prefs.CLICK_Y));
        s.addWindow(clickBox, clickLp);
        mine.post(() -> { if (mine == clickBox) s.keepOnScreen(mine, clickLp); });
    }

    private void remove() {
        letGo();
        s.removeWindow(shield);
        s.removeWindow(pad);
        s.removeWindow(clickBox);
        shield = pad = clickBox = null;
        finger = -1;
        over = false;
    }

    private void rebuild() {
        if (!shown) return;
        remove();
        build();
    }

    /** The open panel, or null. The Click button would lie on its buttons, so it waits until the panel is small or elsewhere. */
    void makeRoom(View panel, WindowManager.LayoutParams lp) {
        if (clickBox == null) return;
        boolean hide = panel != null && clickLp.x < lp.x + panel.getWidth() && lp.x < clickLp.x + clickBox.getWidth()
                && clickLp.y < lp.y + panel.getHeight() && lp.y < clickLp.y + clickBox.getHeight();
        int v = hide ? View.INVISIBLE : View.VISIBLE;
        if (clickBox.getVisibility() == v) return;
        if (hide) hold(false);
        clickBox.setVisibility(v);
    }

    /** The phone was turned. */
    void keepOnScreen() {
        if (pad != null) s.keepOnScreen(pad, padLp);
        if (clickBox != null) s.keepOnScreen(clickBox, clickLp);
    }

    private WindowManager.LayoutParams window(int x, int y, int w, int h) {
        WindowManager.LayoutParams lp = s.overlayParams(x, y, w, h);
        // without this, a second finger on the game would belong to the pad too
        lp.flags |= WindowManager.LayoutParams.FLAG_SPLIT_TOUCH;
        return lp;
    }

    private void dropped(View v, WindowManager.LayoutParams lp, String keyX, String keyY) {
        if (!shown) return;
        s.keepOnScreen(v, lp);
        SharedPreferences sp = Prefs.get(s);
        sp.edit().putInt(keyX, lp.x).putInt(keyY, lp.y).apply();
        for (Prefs.Spot spot : new Prefs.Spot[] { Prefs.E, Prefs.R }) {
            int[] at = spot.at(sp);
            if (at != null && inside(v, lp, at[0], at[1])) {
                s.toast("This covers " + spot.button + " (" + spot.letter + "), so the app can't see that button. Better move it a bit.");
            }
        }
    }

    private static boolean inside(View v, WindowManager.LayoutParams lp, float x, float y) {
        return v != null && x >= lp.x && y >= lp.y && x < lp.x + v.getWidth() && y < lp.y + v.getHeight();
    }

    /** Is this place on the pad or on the Click button? */
    boolean covers(float x, float y) { return inside(pad, padLp, x, y) || inside(clickBox, clickLp, x, y); }

    private GradientDrawable edged(int color, float radiusDp) {
        GradientDrawable d = s.rounded(color, radiusDp);
        d.setStroke(s.dp(1), EDGE);
        return d;
    }

    // ------------------------------------------------------------------ settings

    private void addSettings(SharedPreferences sp, int size) {
        settings = new LinearLayout(s);
        settings.setOrientation(LinearLayout.VERTICAL);
        settings.setPadding(s.dp(8), 0, s.dp(8), s.dp(8));

        LinearLayout speed = line("Speed");
        TextView val = s.text(13, Color.WHITE, true);
        val.setGravity(Gravity.CENTER);
        val.setMinWidth(s.dp(50));
        val.setText(MainService.show(Prefs.num(sp, Prefs.PAD_SPEED, Prefs.D_PAD_SPEED), "%"));
        speed.addView(stepper("\u2212", -1, val), s.wrap(4));
        speed.addView(val, s.wrap(0));
        speed.addView(stepper("+", 1, val), s.wrap(0));

        LinearLayout sizes = line("Size");
        for (int i = 0; i < WIDTH.length; i++) {
            final int k = i;
            sizes.addView(choice(i == 0 ? "S" : i == 1 ? "M" : "L", i == size, () -> sp.edit().putInt(Prefs.PAD_SIZE, k).apply()), s.wrap(4));
        }

        boolean click = sp.getBoolean(Prefs.PAD_CLICK, true);
        LinearLayout button = line("Click button");
        button.addView(choice(click ? "ON" : "OFF", click, () -> sp.edit().putBoolean(Prefs.PAD_CLICK, !click).apply()), s.wrap(4));
        pad.addView(settings, s.fill(0));
    }

    private LinearLayout line(String label) {
        LinearLayout r = s.row();
        TextView l = s.text(12, 0xFFCFCFCF, false);
        l.setText(label);
        r.addView(l, s.weight(0));
        settings.addView(r, s.fill(4));
        return r;
    }

    private TextView stepper(String sign, int dir, TextView val) {
        return s.stepButton(sign, dir, val, "Cursor speed", Prefs.PAD_SPEED, Prefs.D_PAD_SPEED, Prefs.PAD_SPEED_STEPS, "%");
    }

    private TextView choice(String name, boolean on, Runnable choose) {
        TextView b = s.chip(name, 13, on ? CHIP_ON : CHIP, Color.WHITE);
        b.setMinWidth(s.dp(38));
        b.setMinHeight(s.dp(34));
        b.setPadding(s.dp(6), 0, s.dp(6), 0);
        b.setOnClickListener(v -> {
            MainService.haptic(v);
            choose.run();
            rebuild();
        });
        return b;
    }

    // ------------------------------------------------------------------ sliding

    /** The finger that moves the cursor, or -1. */
    private int finger = -1;
    private long downAt;
    private float downX, downY, lastX, lastY, restX, restY;
    /** The finger went so far that it isn't a tap / it moves the cursor now. */
    private boolean far, moving;
    /** The cursor is over the pad. */
    private boolean over = false;
    private long leftAt = 0;
    private float speed;

    private boolean onSlide(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                finger = e.getPointerId(0);
                if (State.now() - leftAt < 100) over = true; // it is still there: Android says "left" when a finger comes
                downAt = e.getEventTime();
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                restX = restY = 0;
                far = moving = false;
                speed = Prefs.num(Prefs.get(s), Prefs.PAD_SPEED, Prefs.D_PAD_SPEED) / 100f;
                setShield(true);
                v.requestUnbufferedDispatch(e); // every move at once, not only once per picture
                return true;
            case MotionEvent.ACTION_MOVE:
                int i = finger < 0 ? -1 : e.findPointerIndex(finger);
                if (i >= 0) moved(e.getX(i), e.getY(i), e.getEventTime() - downAt);
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerId(e.getActionIndex()) == finger) finger = -1; // the other finger doesn't take over: no jump
                return true;
            case MotionEvent.ACTION_UP:
                if (finger >= 0 && !far && e.getEventTime() - downAt <= TAP_MS) {
                    MainService.haptic(v);
                    click();
                } else if (finger >= 0) {
                    moved(e.getX(), e.getY(), Long.MAX_VALUE); // a quick slide: what is still missing
                }
                finger = -1;
                setShield(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                finger = -1;
                setShield(false);
                return true;
            default:
                return true;
        }
    }

    private void moved(float x, float y, long after) {
        if (!far && Math.hypot(x - downX, y - downY) > s.dp(STILL_DP)) {
            far = true;
            known = true;
            if (!open) hint.setText("");
        }
        if (!moving) {
            if (!far && after < CAREFUL_MS) return;
            moving = true;
            lastX = x;
            lastY = y;
            return;
        }
        if (after < (over ? SHIELD_OVER_MS : SHIELD_MS)) return; // it catches up with the next move
        restX += (x - lastX) * speed;
        restY += (y - lastY) * speed;
        lastX = x;
        lastY = y;
        int dx = (int) restX, dy = (int) restY; // the rest counts next time, so slow moves aren't lost
        if (dx == 0 && dy == 0) return;
        restX -= dx;
        restY -= dy;
        Helper.moveMouse(dx, dy);
    }

    /** Lies over the pad while a finger slides, and catches the cursor. */
    private final class Shield extends View {
        private boolean passing = false;

        Shield() { super(s); }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            // the next touch can come before Android has taken the shield away: it is meant for the pad
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) passing = finger < 0;
            if (passing && pad != null) pad.dispatchTouchEvent(e);
            return true;
        }

        @Override
        public boolean onHoverEvent(MotionEvent e) { return hovers(e); }
    }

    private boolean hovers(MotionEvent e) {
        over = e.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT;
        if (!over) leftAt = State.now();
        return true;
    }

    private void setShield(boolean on) {
        if (shield == null || pad == null) return;
        int off = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        shieldLp.flags = on ? shieldLp.flags & ~off : shieldLp.flags | off;
        shieldLp.x = padLp.x;
        shieldLp.y = padLp.y;
        shieldLp.width = pad.getWidth();
        shieldLp.height = pad.getHeight();
        try { wm.updateViewLayout(shield, shieldLp); } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ clicking

    /** The Click button is held / a tap is pressing the mouse button. */
    private boolean held = false, tapping = false;
    private final Runnable tapOver = () -> {
        tapping = false;
        if (!held) Helper.mouseButton(false);
    };

    private void hold(boolean on) {
        if (held == on) return;
        held = on;
        if (on || !tapping) Helper.mouseButton(on);
    }

    private void click() {
        if (held) return; // it is pressed already
        s.main.removeCallbacks(tapOver);
        if (tapping) Helper.mouseButton(false); // two quick taps are two clicks
        tapping = true;
        Helper.mouseButton(true);
        s.main.postDelayed(tapOver, CLICK_MS);
    }

    private void letGo() {
        s.main.removeCallbacks(tapOver);
        if (held || tapping) Helper.mouseButton(false);
        held = tapping = false;
    }
}
