package com.pzaautomation.keyboard;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

/**
 * An invisible screen on top of the game (from the panel, the quick settings tile or the notification).
 * - Normally: only starts the service, which shows the panel.
 * - EXTRA_START_ENTER / EXTRA_START_RAID / EXTRA_CAPTURE: shows Android's question about screen capture. You can choose "A single app" and Roblox.
 */
public class LaunchActivity extends Activity {

    /** Turn Enter (or Raid) on when screen capture was allowed. */
    public static final String EXTRA_START_ENTER = "start_enter", EXTRA_START_RAID = "start_raid";
    /** Only screen capture (to pick the color), without turning anything on. */
    public static final String EXTRA_CAPTURE = "capture";
    private static final int REQ = 3001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Do the setup first.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        MainService s = MainService.instance;
        boolean ask = getIntent().getBooleanExtra(EXTRA_START_ENTER, false)
                || getIntent().getBooleanExtra(EXTRA_START_RAID, false) || getIntent().getBooleanExtra(EXTRA_CAPTURE, false);
        if (s == null || !ask || State.capturing) {
            startForegroundService(base());
            finish();
            return;
        }
        if (savedInstanceState != null) return; // the question is still open (the phone was turned)
        try {
            s.setAsking(true);
            startActivityForResult(getSystemService(MediaProjectionManager.class).createScreenCaptureIntent(), REQ);
        } catch (Exception e) {
            s.setAsking(false);
            MainService.pickReq = false;
            Toast.makeText(this, "Android's question about screen capture can't be shown: " + e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private Intent base() {
        return new Intent(this, MainService.class)
                .putExtra(MainService.EXTRA_START_ENTER, getIntent().getBooleanExtra(EXTRA_START_ENTER, false))
                .putExtra(MainService.EXTRA_START_RAID, getIntent().getBooleanExtra(EXTRA_START_RAID, false));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ) {
            MainService s = MainService.instance;
            if (s != null) s.setAsking(false);
            if (resultCode == RESULT_OK && data != null) {
                startForegroundService(base().putExtra(MainService.EXTRA_CODE, resultCode).putExtra(MainService.EXTRA_DATA, data));
            } else {
                MainService.pickReq = false;
                Toast.makeText(this, "Screen capture was not allowed. Enter and Raid need it to see the buttons. Walk, Hold and Tap "
                        + "work without it.", Toast.LENGTH_LONG).show();
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
