package com.pzaautomation.ld;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Invisible screen: starts root (once), asks for screen capture (with root there is no question), then starts the service and
 * the panel. EXTRA_START_ENTER = turn Enter on right away (also for Raid and Revive).
 */
public class LaunchActivity extends Activity {

    public static final String EXTRA_START_ENTER = "start_enter", EXTRA_START_RAID = "start_raid",
            EXTRA_START_REVIVE = "start_revive";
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
        if (!Root.ok()) Toast.makeText(this, "Starting root...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            Root.start(this); // also allows screen capture, so Android doesn't ask
            runOnUiThread(this::requestCapture);
        }).start();
    }

    private Intent base() {
        return new Intent(this, MainService.class)
                .putExtra(MainService.EXTRA_START_ENTER, getIntent().getBooleanExtra(EXTRA_START_ENTER, false))
                .putExtra(MainService.EXTRA_START_RAID, getIntent().getBooleanExtra(EXTRA_START_RAID, false))
                .putExtra(MainService.EXTRA_START_REVIVE, getIntent().getBooleanExtra(EXTRA_START_REVIVE, false));
    }

    private void requestCapture() {
        if (isFinishing()) return;
        try {
            MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ);
        } catch (Exception e) {
            Toast.makeText(this, "Screen capture can't be started: " + e.getMessage(), Toast.LENGTH_LONG).show();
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
                Toast.makeText(this, "Screen capture was not allowed. Walk, Hold and Tap work, Enter, Revive and Raid don't.",
                        Toast.LENGTH_LONG).show();
            }
            startForegroundService(i);
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
