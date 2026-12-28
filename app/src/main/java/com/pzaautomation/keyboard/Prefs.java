package com.pzaautomation.keyboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** All settings, saved on the device. */
public final class Prefs {
    private Prefs() { }

    private static final String SCHEMA = "schema";
    private static volatile boolean migrated = false;

    public static SharedPreferences get(Context c) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences("pza_keyboard", Context.MODE_PRIVATE);
        if (!migrated) {
            synchronized (Prefs.class) {
                if (!migrated) migrate(sp);
                migrated = true;
            }
        }
        return sp;
    }

    /** Settings from older versions. */
    private static void migrate(SharedPreferences sp) {
        if (sp.getInt(SCHEMA, 0) >= 1) return;
        SharedPreferences.Editor e = sp.edit().putInt(SCHEMA, 1);
        // Since 1.2 Raid has its own keys. It starts with a copy of yours.
        if (sp.contains(HOLD_KEYS)) e.putString(RAID_HOLD, sp.getString(HOLD_KEYS, ""));
        if (sp.contains(TAP_KEYS)) e.putString(RAID_TAP, sp.getString(TAP_KEYS, ""));
        for (int p = 1; p <= PRESETS; p++) {
            if (sp.contains(AT_EVERY)) e.putInt(slot(p, RAID_TAP_EVERY), sp.getInt(AT_EVERY, D_AT_EVERY));
            if (sp.getBoolean(AT_ALL, false)) e.putBoolean(slot(p, RAID_TAP_ALL), true);
        }
        e.apply();
    }

    // ------------------------------------------------------------------ presets
    /** The chosen preset of Normal, and the one of Raid. They have nothing to do with each other. */
    public static final String PRESET = "preset", RAID_PRESET = "raid_preset";
    public static final int PRESETS = 3;

    /** 1, 2 or 3. which: PRESET or RAID_PRESET. */
    public static int preset(SharedPreferences sp, String which) {
        return Math.max(1, Math.min(PRESETS, sp.getInt(which, 1)));
    }

    /**
     * The name under which a setting is saved now. Every preset has its own keys and more. Preset 1 uses the plain names,
     * so the keys from before 1.2 are Preset 1.
     */
    public static String slot(SharedPreferences sp, String key) {
        return slot(preset(sp, OF_RAID.contains(key) ? RAID_PRESET : PRESET), key);
    }

    public static String slot(int p, String key) {
        return p == 1 || !OF_NORMAL.contains(key) && !OF_RAID.contains(key) ? key : key + "@" + p;
    }

    // ------------------------------------------------------------------ cursor
    /** The touchpad: its place, its size (0 to 2), and how far the cursor goes (percent of how far your finger went). */
    public static final String PAD_X = "pad_x", PAD_Y = "pad_y", PAD_SIZE = "pad_size", PAD_SPEED = "pad_speed";
    /** The Click button: whether it is shown, and its place. */
    public static final String PAD_CLICK = "pad_click", CLICK_X = "click_x", CLICK_Y = "click_y";
    public static final int D_PAD_SIZE = 1, D_PAD_SPEED = 150;
    public static final int[] PAD_SPEED_STEPS = { 25, 50, 75, 100, 125, 150, 175, 200, 250, 300, 350, 400, 500, 600 };

    // ------------------------------------------------------------------ spots
    /** A small spot on a button in the game that is watched for a colour. You place it with a marker. */
    public static final class Spot {
        /** The letter on the marker, and the button it belongs on. */
        final String letter, button;
        /** Names of the settings: the middle on the screen, the marker's place, the screen size it was placed on, the colour. */
        final String x, y, mx, my, sw, sh, color;
        final int normalColor;
        /** Where the marker starts, as a part of the screen. */
        final float startX, startY;

        Spot(String letter, String button, String name, int normalColor, float startX, float startY) {
            this.letter = letter;
            this.button = button;
            x = name + "_x";
            y = name + "_y";
            mx = name + "_mx";
            my = name + "_my";
            sw = name + "_sw";
            sh = name + "_sh";
            color = name + "_color";
            this.normalColor = normalColor;
            this.startX = startX;
            this.startY = startY;
        }

        /** Where it is, or null when it hasn't been placed. */
        int[] at(SharedPreferences sp) {
            int px = sp.getInt(x, -1), py = sp.getInt(y, -1);
            return px < 0 || py < 0 ? null : new int[] { px, py };
        }

        /** The colour that means "the button is showing" (0xRRGGBB). It can be picked from the screen. */
        int colorOf(SharedPreferences sp) { return sp.getInt(color, normalColor); }
    }

    /** E: on the Enter Bunker button. */
    public static final Spot E = new Spot("E", "Enter Bunker", "enter", 0x20C638, 0.4f, 0.75f);
    /** R: on the Raid Again button. Raid also clicks there. (After a win the button is a little lower than after a loss.) */
    public static final Spot R = new Spot("R", "Raid Again", "again", 0x21C638, 0.64f, 0.9f);
    /** The same button after you pressed it with friends: "Ready 1/3". */
    public static final int READY_COLOR = 0xF8CA00;

    // ------------------------------------------------------------------ Raid
    /** The panel shows Raid instead of Enter, Walk, Hold and Tap. */
    public static final String RAID_MODE = "raid_mode";
    /** In the middle: the keys that are held, the keys that are tapped, how fast, and whether Enter is used. */
    public static final String RAID_HOLD = "raid_hold", RAID_TAP = "raid_tap", RAID_ENTER = "raid_enter";
    public static final String RAID_TAP_EVERY = "raid_tap_every", RAID_TAP_ALL = "raid_tap_all";
    /** From the button (Raid Again or Ready) disappearing to walking (ms). */
    public static final String RAID_WAIT = "raid_wait";
    public static final int D_RAID_WAIT = 3000;
    public static final int[] RAID_WAIT_STEPS = { 0, 500, 1000, 1500, 2000, 2500, 3000, 3500, 4000, 5000, 6000, 7000, 8000,
            9000, 10_000, 12_000, 15_000, 20_000 };
    /** Walking to the middle: the key and how long it is held (ms). */
    public static final String RAID_WALK_KEY = "raid_walk_key", RAID_WALK = "raid_walk";
    public static final int D_RAID_WALK_KEY = KeyEvent.KEYCODE_D, D_RAID_WALK = 2000;
    public static final int[] RAID_WALK_STEPS = steps(0, 10_000, 100);
    /** Upgrading the weapon: the key, how many times it is pressed in one raid, and the time between two presses (ms). */
    public static final String UP_KEY = "up_key", UP_TIMES = "up_times", UP_EVERY = "up_every";
    public static final int D_UP_KEY = KeyEvent.KEYCODE_V, D_UP_TIMES = 4, D_UP_EVERY = 3000;
    public static final int[] UP_TIMES_STEPS = steps(0, 20, 1);
    public static final int[] UP_EVERY_STEPS = { 500, 1000, 1500, 2000, 2500, 3000, 4000, 5000, 6000, 8000, 10_000, 15_000,
            20_000, 30_000, 45_000, 60_000 };

    private static int[] steps(int from, int to, int by) {
        int[] s = new int[(to - from) / by + 1];
        for (int i = 0; i < s.length; i++) s[i] = from + i * by;
        return s;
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

    /** The captured picture is upside down (rare). */
    public static final String FLIP = "flip";

    // ------------------------------------------------------------------ keys (Walk / Hold / Tap)
    public static final String WALK_KEYS = "walk_keys", HOLD_KEYS = "hold_keys", TAP_KEYS = "tap_keys";
    public static final int MAX_WALK = 4, MAX_HOLD = 5, MAX_TAP = 5;

    /** The settings that every preset of Normal has for itself, and those of every preset of Raid. */
    private static final Set<String> OF_NORMAL = new HashSet<>(Arrays.asList(WALK_KEYS, HOLD_KEYS, TAP_KEYS));
    private static final Set<String> OF_RAID = new HashSet<>(Arrays.asList(RAID_HOLD, RAID_TAP, RAID_ENTER, RAID_TAP_EVERY,
            RAID_TAP_ALL, RAID_WAIT, RAID_WALK_KEY, RAID_WALK, UP_KEY, UP_TIMES, UP_EVERY));

    public static int maxKeys(String listKey) {
        return WALK_KEYS.equals(listKey) ? MAX_WALK : HOLD_KEYS.equals(listKey) || RAID_HOLD.equals(listKey) ? MAX_HOLD : MAX_TAP;
    }

    public static List<Integer> keys(SharedPreferences sp, String listKey) { return parse(listKey, slot(sp, listKey), sp); }

    public static List<Integer> keys(SharedPreferences sp, int preset, String listKey) {
        return parse(listKey, slot(preset, listKey), sp);
    }

    private static List<Integer> parse(String listKey, String name, SharedPreferences sp) {
        // W walks up, Q is the bunker skill
        String def = WALK_KEYS.equals(listKey) ? String.valueOf(KeyEvent.KEYCODE_W)
                : HOLD_KEYS.equals(listKey) || RAID_HOLD.equals(listKey) ? String.valueOf(KeyEvent.KEYCODE_Q) : "";
        String s = sp.getString(name, def);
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
        sp.edit().putString(slot(sp, listKey), sb.toString()).apply();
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

    /** Only press keys while Roblox is in front. */
    public static final String ONLY_GAME = "only_game";

    // ------------------------------------------------------------------ panel
    public static final String PANEL_X = "panel_x", PANEL_Y = "panel_y";
    public static final String PANEL_MIN = "panel_min";
    public static final String PANEL_TIMES = "panel_times";

    /** A setting of the chosen preset (or one that all presets share). */
    public static int num(SharedPreferences sp, String key, int def) { return sp.getInt(slot(sp, key), def); }

    public static boolean flag(SharedPreferences sp, String key, boolean def) { return sp.getBoolean(slot(sp, key), def); }

    /** Seconds for the panel: "3 s", "2.1 s". */
    public static String seconds(int ms) {
        return ms % 1000 == 0 ? ms / 1000 + " s" : ms / 1000 + "." + ms % 1000 / 100 + " s";
    }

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
