package com.pzaautomation.keyboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/** All settings, saved on the device. */
public final class Prefs {
    private Prefs() { }

    public static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences("pza_keyboard", Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ Enter
    /** The key that gets you into the bunker. */
    public static final String ENTER_KEY = "enter_key";
    public static final int D_ENTER_KEY = KeyEvent.KEYCODE_F;

    /**
     * Time from the button showing up to pressing the key (ms). The game ignores a key that comes right when the button
     * appears, and then only the second press works.
     */
    public static final String ENTER_WAIT = "enter_wait";
    public static final int D_ENTER_WAIT = 150;
    public static final int[] ENTER_WAIT_STEPS = { 0, 50, 75, 100, 125, 150, 175, 200, 250, 300, 400, 500, 600 };

    /** How long the key is pressed (ms). */
    public static final String ENTER_PRESS = "enter_press";
    public static final int D_ENTER_PRESS = 100;
    public static final int[] ENTER_PRESS_STEPS = { 30, 50, 80, 100, 120, 150, 200, 250, 300, 400, 500 };

    /**
     * The button is still there after the press, so the press probably didn't work: press again after this (ms). A new
     * bunker doesn't wait for this. Not shorter than 400: after a good press the button stays green for a moment too.
     */
    public static final String ENTER_RETRY = "enter_retry";
    public static final int D_ENTER_RETRY = 600;
    public static final int[] ENTER_RETRY_STEPS = { 400, 500, 600, 750, 1000, 1500, 2000 };

    /** Shortest time between two looks at the spot (ms). 0 = every new picture from the screen (fastest). */
    public static final String CHECK_MS = "check_ms";
    public static final int D_CHECK_MS = 0;
    public static final int[] CHECK_STEPS = { 0, 16, 30, 50, 80, 100, 150, 200, 300 };

    /** E: the spot on the Enter Bunker button that is watched (screen coordinates of its middle, and of its marker). */
    public static final String ENTER_X = "enter_x", ENTER_Y = "enter_y", ENTER_MX = "enter_mx", ENTER_MY = "enter_my";
    /** The screen size E was placed on: it only counts for that size. */
    public static final String ENTER_SW = "enter_sw", ENTER_SH = "enter_sh";
    /** The colour that means "Enter Bunker is showing" (0xRRGGBB). It can be picked from the screen. */
    public static final String ENTER_COLOR = "enter_color";
    public static final int D_ENTER_COLOR = 0x20C638;

    /** Where E is, or null when it hasn't been placed. */
    public static int[] enterSpot(SharedPreferences sp) {
        int x = sp.getInt(ENTER_X, -1), y = sp.getInt(ENTER_Y, -1);
        return x < 0 || y < 0 ? null : new int[] { x, y };
    }

    public static int enterColor(SharedPreferences sp) { return sp.getInt(ENTER_COLOR, D_ENTER_COLOR); }

    /** The captured picture is upside down (rare). */
    public static final String FLIP = "flip";

    // ------------------------------------------------------------------ keys (Walk / Hold / Tap)
    public static final String WALK_KEYS = "walk_keys", HOLD_KEYS = "hold_keys", TAP_KEYS = "tap_keys";
    public static final int MAX_WALK = 4, MAX_HOLD = 5, MAX_TAP = 5;

    public static int maxKeys(String listKey) {
        return WALK_KEYS.equals(listKey) ? MAX_WALK : (HOLD_KEYS.equals(listKey) ? MAX_HOLD : MAX_TAP);
    }

    public static List<Integer> keys(SharedPreferences sp, String listKey) {
        // W walks up, Q is the bunker skill
        String def = WALK_KEYS.equals(listKey) ? String.valueOf(KeyEvent.KEYCODE_W)
                : HOLD_KEYS.equals(listKey) ? String.valueOf(KeyEvent.KEYCODE_Q) : "";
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

    /** Tap: time from one tap to the next (ms). */
    public static final String AT_EVERY = "at_every";
    public static final int D_AT_EVERY = 200;
    public static final int[] AT_EVERY_STEPS = { 50, 80, 100, 150, 200, 250, 300, 400, 500, 750, 1000, 1500, 2000 };
    /** Tap: how long each tap presses (ms). */
    public static final String AT_PRESS = "at_press";
    public static final int D_AT_PRESS = 80;
    public static final int[] AT_PRESS_STEPS = { 20, 30, 50, 80, 100, 120, 150, 200, 300 };
    /** Tap: all keys at the same time (true) or one after another (false). */
    public static final String AT_ALL = "at_all";

    /** How keys are sent: true = with a virtual keyboard (like a real one), false = through Android. */
    public static final String KEY_DIRECT = "key_direct";
    /** Only press keys while Roblox is in front. */
    public static final String ONLY_GAME = "only_game";

    // ------------------------------------------------------------------ panel
    public static final String PANEL_X = "panel_x", PANEL_Y = "panel_y";
    public static final String PANEL_MIN = "panel_min";
    public static final String PANEL_TIMES = "panel_times";

    /** The next value for a - / + button (also right when the current value lies between two steps). */
    public static int step(int[] steps, int cur, int dir) {
        if (dir > 0) {
            for (int s : steps) if (s > cur) return s;
            return cur;
        }
        for (int i = steps.length - 1; i >= 0; i--) if (steps[i] < cur) return steps[i];
        return cur;
    }
}
