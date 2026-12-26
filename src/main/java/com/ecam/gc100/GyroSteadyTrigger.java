package com.ecam.gc100;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/** Sample motion on the sensor thread. The capture worker can wait for
 * a quiet interval without delaying the UI or polling stale samples. */
public class GyroSteadyTrigger implements SensorEventListener {

    public static class Result {
        public final float startDegPerSec;
        public final float fireDegPerSec;
        public final long waitMs;
        public final String sensorKind;

        public Result(float start, float fire, long waitMs, String kind) {
            this.startDegPerSec = start;
            this.fireDegPerSec = fire;
            this.waitMs = waitMs;
            this.sensorKind = kind;
        }
    }

    private final SensorManager sm;
    private final Sensor gyro;
    private final Sensor accel;
    private volatile boolean registered = false;
    private final Object sampleLock = new Object();
    private long sampleNumber;
    private volatile long lastReadingMs;
    private volatile long lastMotionMs;
    private int motionSamples;
    boolean stillForPreview(long now) {
        return registered && now-lastReadingMs<250 && now-lastMotionMs>500 && currentDegPerSec<5f;
    }
    long lastMotion() { return lastMotionMs; }
    private static final long STILL_CHECK_MS=150;
    private volatile Runnable still;
    private long nextStillCheck;
    /** Runs on the main thread a few times a second while the camera is not being moved. */
    void whenStill(Runnable task) { still=task; }
    boolean sensing(long now) { return registered && lastReadingMs>0 && now-lastReadingMs<250; }
    static long budgetMs(int zoomStep) { return zoomStep>=7 ? 400L : 80L; }

    private volatile float currentDegPerSec = 0f;
    private float prevAx, prevAy, prevAz;
    private boolean hasPrevAcc = false;
    private final RestBias rest=new RestBias();
    private String kind = "NONE";

    public GyroSteadyTrigger(Context ctx) {
        sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
        gyro = (sm != null) ? sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) : null;
        accel = (sm != null) ? sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
        if (gyro != null) kind = "GYRO";
        else if (accel != null) kind = "ACCEL";
    }

    public void start() {
        if (registered || sm == null) return;
        Sensor s = (gyro != null) ? gyro : accel;
        if (s != null) {
            synchronized (sampleLock) {
                lastReadingMs=0;
                currentDegPerSec=0f;
                hasPrevAcc=false;
                registered=sm.registerListener(this, s, 10000);
            }
        }
    }

    public void stop() {
        if (registered && sm != null) {
            sm.unregisterListener(this);
            synchronized (sampleLock) { registered=false; sampleLock.notifyAll(); }
        }
    }

    public boolean isAvailable() {
        return gyro != null || accel != null;
    }

    public float getCurrentDegPerSec() {
        return currentDegPerSec;
    }

    /**
     * Blocks on a worker thread for at most maxWaitMs waiting for hand wobble to cross a quiet valley.
     * Fires immediately if already dead-still (< targetDegPerSec).
     */
    public Result waitForSteadyValley(float targetDegPerSec, long maxWaitMs) {
        synchronized (sampleLock) {
            long t0=android.os.SystemClock.elapsedRealtime();
            float startW=currentDegPerSec;
            float minSeen=startW;
            int risingTicks=0;
            long seen=sampleNumber;
            // Keep the existing movement threshold and reversal test. Stop
            // promptly if no fresh sensor readings are available.
            while (registered && lastReadingMs!=0L && currentDegPerSec>targetDegPerSec) {
                long now=android.os.SystemClock.elapsedRealtime();
                long elapsed=now-t0;
                long left=Math.min(maxWaitMs-elapsed,100L-(now-lastReadingMs));
                if (left<=0L) break;
                if (sampleNumber!=seen) {
                    seen=sampleNumber;
                    float w=currentDegPerSec;
                    if (w<minSeen) { minSeen=w; risingTicks=0; }
                    else if (elapsed>=55 && w>minSeen*1.18f && minSeen<startW*0.65f) {
                        if (++risingTicks>=2) break;
                    }
                }
                try { sampleLock.wait(left); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            return new Result(startW,currentDegPerSec,android.os.SystemClock.elapsedRealtime()-t0,kind);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        synchronized (sampleLock) {
            if (!registered) return;
            updateMotion(event);
            lastReadingMs=android.os.SystemClock.elapsedRealtime();
            // Reject isolated spikes without changing the independent shutter criteria.
            motionSamples=currentDegPerSec>=3.5f ? Math.min(3,motionSamples+1) : 0;
            if (currentDegPerSec>=6f || motionSamples>=3) lastMotionMs=lastReadingMs;
            sampleNumber++;
            sampleLock.notifyAll();
        }
        Runnable task=still;
        if (task==null || lastReadingMs<nextStillCheck || lastReadingMs-lastMotionMs<DrivePolicy.FOCUS_STILL_MS) return;
        nextStillCheck=lastReadingMs+STILL_CHECK_MS;
        task.run();
    }

    private void updateMotion(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            float gx = event.values[0], gy = event.values[1], gz = event.values[2];
            // rad/s -> deg/s
            float mag = rest.rate(gx*57.29578f,gy*57.29578f,gz*57.29578f);
            currentDegPerSec = currentDegPerSec * 0.35f + mag * 0.65f;
        } else if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            float ax = event.values[0], ay = event.values[1], az = event.values[2];
            if (hasPrevAcc) {
                float d = (float) Math.sqrt((ax - prevAx) * (ax - prevAx)
                        + (ay - prevAy) * (ay - prevAy)
                        + (az - prevAz) * (az - prevAz));
                // Scale jerk proxy to comparable deg/s units
                currentDegPerSec = currentDegPerSec * 0.4f + (d * 18f) * 0.6f;
            }
            prevAx = ax; prevAy = ay; prevAz = az;
            hasPrevAcc = true;
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
