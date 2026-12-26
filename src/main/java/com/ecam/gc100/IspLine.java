package com.ecam.gc100;

import android.util.Log;

import java.io.File;

/**
 * Direct line to the image processor for the few messages QuickBurst needs. Samsung's
 * driver holds its command lock while it waits, so nothing sent through the camera library
 * can reach the processor at that moment. Needs root once per boot to hand the I2C device
 * to this app alone. The native side can send nothing except fixed messages.
 */
final class IspLine {
    private static final String DEVICE="/dev/i2c-0";
    private static final int STABILIZER_INTERRUPT=1, REPEAT_TRANSFER=2,
            MASK_MODE_INTERRUPT=3, UNMASK_MODE_INTERRUPT=4, SETUP_MODE=5, VIEWFINDER_MODE=6;

    static boolean open() { return new File(DEVICE).canWrite() && ParallelJpeg.available(); }

    /** Asks for root if needed. Call off the UI thread. */
    static boolean request() {
        if (open()) return true;
        try {
            java.lang.Process su=Runtime.getRuntime().exec(new String[]{"su","-c",
                    "chown "+android.os.Process.myUid()+" "+DEVICE+" && chmod 600 "+DEVICE});
            su.getOutputStream().close();
            su.waitFor();
        } catch (Exception e) { Log.w("ECamQuick","No root for the ISP line",e); }
        return open();
    }

    /** Interrupts the driver has taken from the ISP since the camera opened, or -1 if unreadable. */
    static int interrupts() {
        try {
            java.io.FileInputStream f=new java.io.FileInputStream("/proc/interrupts");
            try {
                byte[] b=new byte[16384];
                int n=0,k;
                while (n<b.length && (k=f.read(b,n,b.length-n))>0) n+=k;
                return count(new String(b,0,n,"US-ASCII"));
            } finally { f.close(); }
        } catch (Exception e) { return -1; }
    }

    /** The first column is CPU 0, which takes this interrupt. The others come and go with their CPUs. */
    static int count(String table) {
        for (String line:table.split("\n")) if (line.endsWith("m9mo isp")) {
            String[] part=line.trim().split("\\s+");
            try { return Integer.parseInt(part[1]); } catch (RuntimeException e) { return -1; }
        }
        return -1;
    }

    /** The ISP answers with its stabilizer-ready interrupt within about 7 ms. */
    static void raiseInterrupt() { send(STABILIZER_INTERRUPT); }

    /** Repeats a preview request that the ISP dropped because no frame was ready. */
    static void repeatTransfer() { send(REPEAT_TRANSFER); }

    /** Blocks the bus. Commands from the camera driver wait until this returns. */
    static void hold(int bytes) {
        int done=ParallelJpeg.ispHold(bytes);
        if (done!=2) throw new IllegalStateException("ISP hold "+done);
    }

    private static final int LOW=0x7fffffff;

    /** Occupies the bus from one System.nanoTime() to another, both within half a second. @return microseconds late. */
    static int holdUntil(long from,long to) {
        int late=ParallelJpeg.ispHoldUntil((int)(from/1000)&LOW,(int)(to/1000)&LOW);
        if (late==-100000000) throw new IllegalStateException("ISP hold");
        return late;
    }

    /** Waits for the next viewfinder frame to arrive from the ISP. @return its System.nanoTime(), or 0. */
    static long frame(int limitMs) {
        int at=ParallelJpeg.frameDone(limitMs);
        if (at<0) return 0;
        long now=System.nanoTime()/1000;
        return (now-(((int)now&LOW)-at&LOW))*1000;
    }

    static boolean holding() { return (ParallelJpeg.ispState()&1)!=0; }
    static boolean askWaiting() { return (ParallelJpeg.ispState()&2)!=0; }

    /** Waits for a hold to begin and then a little longer. Requests a register that is 1 after a burst start. Whoever reads next gets that answer. */
    static void ask(int waitMicros) {
        int sent=ParallelJpeg.ispAsk(waitMicros);
        if (sent!=1) throw new IllegalStateException("ISP ask "+sent);
    }

    /**
     * Steps of a viewfinder restart behind the driver's back. It collects one mode interrupt per
     * switch it makes itself, so these must stay masked or the next photo hangs.
     */
    static void maskMode(boolean masked) { send(masked ? MASK_MODE_INTERRUPT : UNMASK_MODE_INTERRUPT); }
    static void viewfinder(boolean on) { send(on ? VIEWFINDER_MODE : SETUP_MODE); }

    private static void send(int which) {
        int sent=ParallelJpeg.isp(which);
        if (sent!=1) throw new IllegalStateException("ISP line "+sent);
    }
}
