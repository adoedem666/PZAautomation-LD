package com.pzaautomation.ld;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Layar transparan: menyalakan root (sekali), meminta rekam layar (dengan root tidak ada dialog),
 * lalu memulai layanan dan panel. EXTRA_START_ENTER = langsung nyalakan Auto Enter Bunker.
 */
public class LaunchActivity extends Activity {

    public static final String EXTRA_START_ENTER = "start_enter";
    private static final int REQ = 3001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        if (State.capturing && MainService.instance != null) {
            startService(base());
            finish();
            return;
        }
        if (!Root.ok()) Toast.makeText(this, "Menyiapkan root...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            Root.start(this); // memberi izin rekam layar lewat appops supaya tidak ada dialog
            runOnUiThread(this::requestCapture);
        }).start();
    }

    private Intent base() {
        return new Intent(this, MainService.class)
                .putExtra(MainService.EXTRA_START_ENTER, getIntent().getBooleanExtra(EXTRA_START_ENTER, false));
    }

    private void requestCapture() {
        if (isFinishing()) return;
        try {
            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ);
        } catch (Exception e) {
            Toast.makeText(this, "Tidak bisa meminta rekam layar: " + e.getMessage(), Toast.LENGTH_LONG).show();
            startForegroundService(base());
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ) {
            Intent i = base();
            if (resultCode == RESULT_OK && data != null) {
                i.putExtra(MainService.EXTRA_CODE, resultCode);
                i.putExtra(MainService.EXTRA_DATA, data);
            } else {
                Toast.makeText(this, "Rekam layar ditolak: Walk / Hold / Tap tetap bisa, Auto Enter Bunker tidak.",
                        Toast.LENGTH_LONG).show();
            }
            startForegroundService(i);
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
