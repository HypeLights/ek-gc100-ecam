package com.ecam.gc100;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;

/** Feeds the gyroscope and gravity to the panorama guide, on a thread that the screen cannot hold up. */
final class TurnSensor implements SensorEventListener {
    interface Listener {
        /** The camera is on the dot and still. Runs on the sensor thread, possibly several times. */
        void onReady();
        void onMoved();
    }
    private final SensorManager manager;
    private final Sensor gyro,accel;
    private final Listener listener;
    private HandlerThread thread;
    private int rotation;
    private volatile AimGuide guide;
    private int skipped;

    TurnSensor(Context context,Listener listener) {
        manager=(SensorManager)context.getSystemService(Context.SENSOR_SERVICE);
        gyro=manager==null ? null : manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        accel=manager==null ? null : manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        this.listener=listener;
    }
    boolean available() { return gyro!=null && accel!=null; }

    void start(AimGuide guide,int rotation) {
        this.guide=guide;
        this.rotation=rotation;
        if (thread!=null || !available()) return;
        thread=new HandlerThread("ECamTurn",android.os.Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        Handler handler=new Handler(thread.getLooper());
        manager.registerListener(this,gyro,10000,handler);
        manager.registerListener(this,accel,20000,handler);
    }
    void stop() {
        if (thread==null) return;
        manager.unregisterListener(this);
        thread.quit();
        thread=null;
    }

    @Override public void onSensorChanged(SensorEvent e) {
        AimGuide g=guide;
        if (g==null || e.values==null || e.values.length<3) return;
        float a=e.values[0],b=e.values[1],x,y;
        switch (rotation&3) { // From the device to the screen: x right, y up.
            case 1:  x=-b; y=a;  break;
            case 2:  x=-a; y=-b; break;
            case 3:  x=b;  y=-a; break;
            default: x=a;  y=b;  break;
        }
        // The lens looks away from the screen: y down, z forward.
        if (e.sensor.getType()==Sensor.TYPE_ACCELEROMETER) { g.gravity(x,-y,-e.values[2]); return; }
        if (g.rate(x,-y,-e.values[2],e.timestamp)) listener.onReady();
        if (++skipped>=3) { skipped=0; listener.onMoved(); }
    }
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy) {}
}
