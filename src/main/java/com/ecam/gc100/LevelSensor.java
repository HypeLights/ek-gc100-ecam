package com.ecam.gc100;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.view.Surface;

/**
 * Electronic level for the Pro display. Reads the accelerometer only while the
 * level guide is on screen, low-pass filters gravity, and reports the horizon
 * tilt in canvas degrees for the current display rotation.
 */
final class LevelSensor implements SensorEventListener {

    interface Listener { void onLevel(float canvasDeg, boolean valid); }

    private static final float SMOOTH = 0.18f;

    private final SensorManager sm;
    private final Sensor accel;
    private final Listener listener;
    private boolean registered;
    private int rotation = Surface.ROTATION_0;
    private float gx, gy, gz;
    private boolean primed;

    LevelSensor(Context ctx, Listener l) {
        listener = l;
        sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        accel = (sm != null) ? sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
    }

    boolean available() { return accel != null; }

    void start(int displayRotation) {
        rotation = displayRotation;
        if (registered || accel == null) return;
        primed = false;
        try {
            registered = sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI);
        } catch (RuntimeException e) {
            registered = false;
        }
    }

    void stop() {
        if (!registered) return;
        registered = false;
        try { sm.unregisterListener(this); } catch (RuntimeException ignored) {}
        listener.onLevel(0f, false);
    }

    @Override public void onSensorChanged(SensorEvent e) {
        if (!registered || e.values == null || e.values.length < 3) return;
        if (!primed) {
            gx = e.values[0]; gy = e.values[1]; gz = e.values[2];
            primed = true;
        } else {
            gx += SMOOTH * (e.values[0] - gx);
            gy += SMOOTH * (e.values[1] - gy);
            gz += SMOOTH * (e.values[2] - gz);
        }
        float deg = Horizon.canvasDegrees(gx, gy, gz, rotation);
        listener.onLevel(Float.isNaN(deg) ? 0f : deg, !Float.isNaN(deg));
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
