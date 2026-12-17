package com.ecam.gc100;

import android.app.Activity;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

/** Standalone browser for long reviews with the camera released. */
public class PlaybackActivity extends Activity {
    private PlaybackPanel panel;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON |
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LOW_PROFILE);
        panel=new PlaybackPanel(this,new Runnable() {
            public void run() { finish(); }
        },SystemClock.elapsedRealtime());
        setContentView(panel.open(getIntent().getStringExtra("start_path")));
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return (panel!=null && panel.dispatchKeyEvent(event)) || super.dispatchKeyEvent(event);
    }
    @Override protected void onDestroy() {
        if (panel!=null) panel.close();
        super.onDestroy();
    }
}
