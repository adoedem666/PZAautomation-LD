package com.pzaautomation.ld;

import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Program kecil yang dijalankan dengan ROOT (lewat su + app_process), bukan bagian dari aplikasi biasa.
 * Membaca perintah dari stdin, satu per baris:
 *   D <kode>   tombol ditekan (tetap ditekan sampai U)
 *   U <kode>   tombol dilepas
 *   R          lepas semua tombol
 *   P          cek hidup -> menjawab "PONG"
 * Kalau stdin tertutup (aplikasi berhenti), semua tombol dilepas lalu program selesai.
 */
public final class RootHelper {
    private RootHelper() { }

    private static Object im;
    private static Method inject;
    private static int deviceId = KeyCharacterMap.VIRTUAL_KEYBOARD;
    /** Tombol yang sedang ditekan -> waktu mulai ditekan. */
    private static final Map<Integer, Long> held = new HashMap<>();

    public static void main(String[] args) {
        try {
            try { Looper.prepareMainLooper(); } catch (Throwable ignored) { }
            Class<?> imClass = Class.forName("android.hardware.input.InputManager");
            im = imClass.getMethod("getInstance").invoke(null);
            inject = imClass.getMethod("injectInputEvent", InputEvent.class, int.class);
            String devName = pickKeyboard();
            out("READY " + deviceId + " " + devName);
        } catch (Throwable e) {
            out("ERR " + e);
            return;
        }
        try {
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    char c = line.charAt(0);
                    if (c == 'P') {
                        out("PONG");
                    } else if (c == 'R') {
                        releaseAll();
                    } else if (c == 'D' || c == 'U') {
                        int code = Integer.parseInt(line.substring(1).trim());
                        if (c == 'D') down(code); else up(code);
                    }
                } catch (Throwable e) {
                    out("ERR " + e);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            releaseAll();
        }
    }

    private static void out(String s) {
        System.out.println(s);
        System.out.flush();
    }

    /** Pakai keyboard (fisik / bawaan emulator) supaya game menganggapnya keyboard sungguhan. */
    private static String pickKeyboard() {
        String fallback = "virtual";
        int fallbackId = KeyCharacterMap.VIRTUAL_KEYBOARD;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC) continue;
            if (!d.isVirtual()) {
                deviceId = id;
                return d.getName().replace(' ', '_');
            }
            fallbackId = id;
            fallback = d.getName().replace(' ', '_');
        }
        deviceId = fallbackId;
        return fallback;
    }

    private static void send(int action, int code, long downTime) throws Exception {
        long now = SystemClock.uptimeMillis();
        KeyEvent e = new KeyEvent(downTime, now, action, code, 0, 0, deviceId, 0, 0, InputDevice.SOURCE_KEYBOARD);
        inject.invoke(im, e, 0); // 0 = INJECT_INPUT_EVENT_MODE_ASYNC
    }

    private static void down(int code) throws Exception {
        if (held.containsKey(code)) return;
        long t = SystemClock.uptimeMillis();
        send(KeyEvent.ACTION_DOWN, code, t);
        held.put(code, t);
    }

    private static void up(int code) throws Exception {
        Long t = held.remove(code);
        send(KeyEvent.ACTION_UP, code, t != null ? t : SystemClock.uptimeMillis());
    }

    private static void releaseAll() {
        for (int code : new ArrayList<>(held.keySet())) {
            try { up(code); } catch (Throwable ignored) { }
        }
        held.clear();
    }
}
