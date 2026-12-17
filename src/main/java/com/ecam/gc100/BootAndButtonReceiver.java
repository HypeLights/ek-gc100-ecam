package com.ecam.gc100;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;

/** Observe Samsung camera startup without disabling its boot activity or competing for the sensor. */
public class BootAndButtonReceiver extends BroadcastReceiver {
    static final String TAG="ECamLaunch";
    static final String OPEN="com.ecam.gc100.OPEN_SHOOT";
    static final String SAMSUNG="com.sec.android.app.camera.ACTION_START_BACK_CAMERA";
    private static final String RETRY="com.sec.camera.action.RETRY_LAUNCH_CAMERA";
    private static final LaunchGate requests=new LaunchGate();
    private static android.widget.Toast notice;
    static void arrived() {
        requests.complete();
        if (notice!=null) { notice.cancel(); notice=null; }
    }
    private static final String PACKAGE="com.sec.android.app.camera";

    static boolean enabled(Context context) {
        try {
            int state=context.getPackageManager().getComponentEnabledSetting(
                new ComponentName(PACKAGE,PACKAGE+".CameraButtonIntentReceiver"));
            return state==PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                state==PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
        } catch (RuntimeException e) { return false; }
    }

    static boolean property(String key) {
        try {
            return "1".equals(Class.forName("android.os.SystemProperties")
                    .getMethod("get",String.class).invoke(null,key));
        } catch (Exception ignored) { return false; }
    }

    static boolean stockResumed(Context context) {
        return Settings.System.getInt(context.getContentResolver(),"camera_ready",0)==1;
    }

    static void arm(Context context) {
        if (!enabled(context)) return;
        try { context.startService(new Intent(context,ShutterKeyService.class)); }
        catch (RuntimeException e) { Log.w(TAG,"Cannot arm shutter",e); }
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (intent==null) return;
        final String action=intent.getAction();
        final Context app=context.getApplicationContext();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            arm(app);
            if (app.getSharedPreferences("ecam_v6_prefs",0).getBoolean("boot_launch",true))
                open(app,"boot");
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            arm(app);
        } else if (SAMSUNG.equals(action)) {
            // Sent after stock opens its rear camera. Before boot completes Samsung owns startup.
            if (!property("sys.boot_completed") || !enabled(app) || MainActivity.isForeground) return;
            final PendingResult result=goAsync();
            final Handler handler=new Handler(Looper.getMainLooper());
            handler.postDelayed(new Runnable() {
                int checks;
                @Override public void run() {
                    if (MainActivity.isForeground) { result.finish(); return; }
                    if (!stockResumed(app) && ++checks<6) { handler.postDelayed(this,80); return; }
                    try {
                        if (LaunchGate.stockAllowed(enabled(app),property("sys.boot_completed"),
                                stockResumed(app),MainActivity.isForeground)) open(app,"stock");
                    } finally { result.finish(); }
                }
            },100);
        } else if (Intent.ACTION_CAMERA_BUTTON.equals(action) || RETRY.equals(action)) {
            if (!enabled(app) || !property("sys.boot_completed")) return;
            if (Intent.ACTION_CAMERA_BUTTON.equals(action)) {
                Object key=intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (key instanceof KeyEvent && (((KeyEvent)key).getAction()!=KeyEvent.ACTION_DOWN
                        || ((KeyEvent)key).getRepeatCount()!=0)) return;
                if (isOrderedBroadcast()) abortBroadcast();
            }
            open(app,"button");
        }
    }

    static synchronized void open(Context context,String source) {
        final long now=SystemClock.uptimeMillis();
        if (MainActivity.isForeground) return;
        if (!requests.begin(now)) {
            Log.i(TAG,"Already opening, merged "+source);
            return;
        }
        if (!"boot".equals(source) && !"stock".equals(source)) {
            final Context app=context.getApplicationContext();
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                public void run() {
                    if (!requests.waiting(now) || MainActivity.isForeground) return;
                    notice=android.widget.Toast.makeText(app,"Opening E-Cam…",android.widget.Toast.LENGTH_LONG);
                    notice.show();
                    Log.i(TAG,"Waiting for Android, feedbackMs="+(SystemClock.uptimeMillis()-now));
                }
            },120);
        }
        try {
            Intent intent=new Intent(context,MainActivity.class).setAction(OPEN)
                    .putExtra("source",source).putExtra("requested",now)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP|
                            Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_NO_ANIMATION);
            Log.i(TAG,"request="+source);
            context.startActivity(intent);
        } catch (RuntimeException e) {
            requests.complete();
            Log.e(TAG,"Launch failed",e);
        }
    }
}
