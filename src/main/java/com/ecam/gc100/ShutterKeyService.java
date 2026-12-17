package com.ecam.gc100;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.InputStream;

/** Listen only to the GC100 gpio-keys shutter detents. Never change input device permissions. */
public class ShutterKeyService extends Service {
    private static final String TAG="ECamLaunch";
    private static final String PATH="/dev/input/event1";
    static final LaunchGate gate=new LaunchGate();
    private volatile boolean running;
    private volatile boolean userLeft;
    private volatile InputStream stream;
    private volatile Process reader;
    private Thread worker;

    @Override public int onStartCommand(Intent intent,int flags,int id) {
        if (!BootAndButtonReceiver.enabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent!=null && intent.getBooleanExtra("userLeft",false)) {
            synchronized (this) { userLeft=true; notifyAll(); }
        }
        if (worker==null || !worker.isAlive()) {
            running=true;
            worker=new Thread(new Runnable() { public void run() { watch(); } },"GC100Shutter");
            worker.setDaemon(true);
            worker.start();
        }
        return START_STICKY;
    }

    private boolean gpioKeys() throws Exception {
        BufferedReader name=new BufferedReader(new FileReader("/sys/class/input/event1/device/name"));
        try { return "gpio-keys".equals(name.readLine()); }
        finally { name.close(); }
    }

    private void watch() {
        while (running) {
            try {
                if (!gpioKeys()) { Log.w(TAG,"Unexpected GPIO device, not opening"); return; }
                if (new File(PATH).canRead()) {
                    stream=new FileInputStream(PATH);
                } else {
                    // Boot, package update and service restarts must never invoke su.
                    // On a fresh boot only a user leaving E-Cam can arm the existing
                    // root-backed fallback. Do not grant other apps read access.
                    synchronized (this) {
                        while (running && !userLeft) wait();
                        if (!running) return;
                        userLeft=false;
                    }
                    if (!BootAndButtonReceiver.property("sys.boot_completed") || !gpioKeys()) continue;
                    reader=Runtime.getRuntime().exec(new String[]{"su","-c","exec /system/bin/cat "+PATH});
                    stream=reader.getInputStream();
                }
                Log.i(TAG,"Shutter armed on gpio-keys");
                byte[] packet=new byte[16];
                while (running) {
                    int offset=0;
                    while (offset<16) {
                        int count=stream.read(packet,offset,16-offset);
                        if (count<=0) throw new java.io.EOFException();
                        offset+=count;
                    }
                    if (!running || packet[8]!=1 || packet[9]!=0) continue;
                    int code=(packet[10]&255)|((packet[11]&255)<<8);
                    int value=(packet[12]&255)|((packet[13]&255)<<8)|((packet[14]&255)<<16)|(packet[15]<<24);
                    if (gate.key(code,value,SystemClock.uptimeMillis(),MainActivity.isForeground)
                            && running && BootAndButtonReceiver.enabled(this)) {
                        BootAndButtonReceiver.open(this,code==LaunchGate.FOCUS?"focus":"shutter");
                    }
                }
            } catch (Exception e) {
                if (running) Log.w(TAG,"Shutter unavailable",e);
            } finally {
                closeReader();
                if (running) gate.clear();
            }
            if (running) SystemClock.sleep(1500);
        }
    }

    private synchronized void closeReader() {
        try { if (stream!=null) stream.close(); } catch (Exception ignored) {}
        if (reader!=null) reader.destroy();
        reader=null;
        stream=null;
    }

    @Override public void onDestroy() {
        synchronized (this) { running=false; notifyAll(); }
        closeReader();
        gate.clear();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
