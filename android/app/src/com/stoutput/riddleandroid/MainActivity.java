package com.stoutput.riddleandroid;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

/** A full-page diary. A still press anywhere opens settings. */
public class MainActivity extends Activity {
    private static final int REQUEST_SETTINGS = 1;
    private DiaryView diary;
    private PenLayer penLayer;
    private FrameLayout root;
    private boolean settingsOpen;
    private boolean engineStarted;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Logs.useFileSink(new java.io.File(getFilesDir(), "riddle.log"));
        applyFullscreen();
        Config config = new Config(this);
        String settings;
        try {
            settings = config.engineSettings(this);
        } catch (ApiKey.Invalid invalid) {
            Toast.makeText(this, invalid.getMessage(), Toast.LENGTH_LONG).show();
            settings = config.sharedSettings(this);
        } catch (Exception ex) {
            Toast.makeText(this, "Could not open the saved key. Check the oracle in Settings.", Toast.LENGTH_LONG).show();
            Logs.i("Oracle key read failed: " + ex.getClass().getSimpleName());
            settings = config.sharedSettings(this);
        }
        try {
            if (Config.needsMigration(this)) config.save(this);
            deleteFile("riddle.env");
        } catch (Exception ex) {
            Logs.i("Oracle migration failed: " + ex.getClass().getSimpleName());
        }

        root = new FrameLayout(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                // The selected page fills this container. Record ink before the vendor
                // surface can consume or modify events for its fast preview.
                if (penLayer == null) return super.dispatchTouchEvent(event);
                diary.onTouchEvent(event);
                super.dispatchTouchEvent(event);
                return true;
            }
        };
        root.setBackgroundColor(Color.WHITE);
        diary = new DiaryView(this);
        diary.setOnHoldForSettings(this::openSettings);
        penLayer = PenLayer.create(this);
        View pageView = diary;
        if (penLayer != null) {
            diary.setPenLayer(penLayer);
            pageView = penLayer.view();
        }
        root.addView(pageView, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        if (!DiaryView.nativeReady) {
            showFatal(getString(R.string.native_missing));
            return;
        }
        engineStarted = DiaryView.nativeCreate(settings, diary,
                getFilesDir().getAbsolutePath(), getCacheDir().getAbsolutePath());
        if (engineStarted) DiaryView.nativeStart();
        else showFatal("The diary could not open.");
    }

    private void applyFullscreen() {
        if (Config.fullscreen(this)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(0);
        }
    }

    private void openSettings() {
        if (settingsOpen || isFinishing()) return;
        settingsOpen = true;
        startActivityForResult(new Intent(this, SettingsActivity.class), REQUEST_SETTINGS);
    }

    @Override protected void onResume() {
        super.onResume();
        applyFullscreen();
        if (diary != null) diary.resumeInput();
    }

    @Override protected void onPause() {
        if (diary != null) diary.pauseInput();
        super.onPause();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_SETTINGS) return;
        settingsOpen = false;
        if (resultCode == RESULT_OK) {
            Toast.makeText(this, R.string.settings_applied, Toast.LENGTH_SHORT).show();
            recreate();
        }
    }

    @Override protected void onDestroy() {
        if (diary != null) diary.dispose();
        if (penLayer != null) penLayer.release();
        if (engineStarted) DiaryView.nativeDestroy();
        super.onDestroy();
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private void showFatal(String message) {
        TextView tv = new TextView(this);
        tv.setText(message);
        tv.setTextSize(18f);
        tv.setPadding(dp(32), dp(32), dp(32), dp(32));
        tv.setBackgroundColor(Color.WHITE);
        tv.setTextColor(Color.BLACK);
        tv.setGravity(Gravity.CENTER);
        root.addView(tv, new FrameLayout.LayoutParams(-1, -1));
    }
}
