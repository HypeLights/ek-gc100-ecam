package com.ecam.gc100;

import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Full 16 MP frames through the ISP's burst pipeline (capture mode 0x0D) with the
 * electronic shutter. Call from the camera worker only.
 *
 * Samsung's HAL waits twice for a "shutter sound" interrupt that the electronic shutter
 * never raises, five seconds each time. It does not check which interrupt ends the wait,
 * so a stabilizer-ready interrupt sent over IspLine ends both:
 *
 *   1. After the start. The HAL requests the first preview 4 ms after this wait ends, and
 *      the ISP drops requests made before a frame is ready, so wait RELEASE_MS first.
 *   2. After that preview arrives. Sent during the transfer it would abort the burst.
 *
 * If something else ended the first wait early, the dropped request is repeated.
 * disarm() leaves no interrupt behind, so the next burst or normal photo waits correctly.
 */
final class QuickBurst {
    interface Listener {
        /** A complete JPEG written by the HAL. Runs on the main thread. */
        void onFrame(File file,int index);
    }
    interface Viewfinder {
        /** Frames delivered to the preview surface so far. */
        int frames();
        FrameClock clock();
    }

    private static final String TAG="ECamQuick";
    private static final int RELEASE_MS=75;       // 20 ms was too early for the first request, 60 ms worked.
    private static final int AGAIN_MS=60;          // At 1/500 s the first request is nearly always dropped.
    private static final int BLIND_AGAIN_MS=350;   // Without the interrupt counter, repeat only when a frame is overdue.
    private static final int PREVIEW_LIMIT_MS=900, STALL_MS=4000;
    // Longer exposures slow the viewfinder below 30 fps, and the timing no longer fits. At 1/1000 s and
    // faster, a timed start stalled 6 of about 110 bursts. Untimed ones did not.
    private static final int SLOWEST_TIMED=30, FASTEST_TIMED=500;
    private static final long BYTE_NS=31600;       // One byte on the bus.
    private static final long START_LEAD_NS=5600000; // The driver's writes before the start, and the timestamps' delay.
    private static final long DRIVER_WRITES_NS=2300000;
    private static final long EDGE_MARGIN_NS=6000000;
    private static final long LOCK_NS=50000000;    // A new exposure can change the frame cycle until it applies.
    private static final int ENOUGH_FRAMES=3, FRAMES_LIMIT_MS=200;
    private static final int START_PERCENT=20;     // In the app 10 to 20 works best. Its timestamps run about 3 ms late.
    private static final int AWAKE_THREADS=2;
    private static final long AWAKE_LIMIT_NS=1000000000L;
    private static final int LAST_BEFORE_STOP=2;   // The third frame is already exposed when the second is written.
    private static final int INT_LOW=0x48, INT_LOW_OIS=0x58; // Driver default, plus stabilizer-ready.
    private static final int INT_HIGH=0xD9, INT_HIGH_NO_MODE=0xD8;
    private static final int SETUP_MODE=1;
    private static final int MODE_CHANGE_MS=100; // The masked interrupt came 26 to 62 ms after the switch, at any speed.

    private final SecCameraBridge cam;
    private final File folder;
    private final Viewfinder finder;
    private boolean armed, fired;
    private final AtomicInteger written=new AtomicInteger();
    private int denom;
    private long clockFrom;
    int startPercent=START_PERCENT;
    int releaseMs=RELEASE_MS, againMs=AGAIN_MS; // Only the lab changes these.
    private volatile boolean running, stopRequested;
    private boolean stalled;

    QuickBurst(SecCameraBridge cam,File folder,Viewfinder finder) { this.cam=cam; this.folder=folder; this.finder=finder; }

    /** Selects the pipeline and locks exposure. Wait DrivePolicy.SETTLE_FRAMES before shooting. */
    void arm(int hal,int denom,String halIso,int isoOverride) throws Exception {
        // The planner gives a denominator only when it overrides the shutter table.
        this.denom=denom>0 ? denom : DrivePolicy.denominator(SecCameraBridge.SHUTTER_TABLE[hal]);
        if (!IspLine.open()) throw new IllegalStateException("ISP line closed");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IllegalStateException("Burst folder");
        armed=true;
        cam.setShootingMode(SecCameraBridge.SHOOTING_BURST);
        Object p=cam.getParameters();
        cam.setParam(p,"burst-mode","on");
        cam.setParam(p,"burst-shot-save-folder",folder.getPath());
        cam.setParameters(p);
        cam.lockExactManualExposure(hal,denom,halIso,isoOverride);
        clockFrom=System.nanoTime()+LOCK_NS;
    }

    /** @return frames announced by the HAL, including the repeat, or 0 if the burst stalled. */
    int shoot(final int count,final Listener listener) throws Exception {
        final CountDownLatch stopped=new CountDownLatch(1);
        final int[] taken=new int[1];
        written.set(0);
        final AtomicLong started=new AtomicLong();
        final long fire=SystemClock.elapsedRealtime();
        cam.setBurstListener(new SecCameraBridge.BurstListener() {
            public void onBurst(String event,Object[] args) {
                if (event.endsWith("CapturingProgressed")) {
                    started.compareAndSet(0,SystemClock.elapsedRealtime());
                } else if (event.endsWith("StringProgressed")) {
                    File f=file((byte[])args[0]);
                    int index=f==null ? 0 : DrivePolicy.frameIndex(f.getName());
                    if (index>0) listener.onFrame(f,index);
                    if (written.incrementAndGet()==LAST_BEFORE_STOP && stopRequested) sendStop();
                } else if (event.endsWith("CapturingStopped")) {
                    taken[0]=(Integer)args[0];
                    stopped.countDown();
                }
            }
        });
        KeepAwake awake=new KeepAwake();
        awake.start();
        cam.writeIspReg(0x00,0x11,INT_LOW_OIS);
        // Required before every 16 MP capture. Without it the ISP uses the broken leaf shutter.
        if (!cam.enableRollingShutterForNextShot()) throw new IllegalStateException("Rolling shutter unavailable");
        running=true;
        fired=true;
        cam.startBurst(count);
        long startsAt=0;
        if (startPercent>=0 && denom>=SLOWEST_TIMED && denom<=FASTEST_TIMED) {
            FrameClock clock=finder.clock();
            long limit=SystemClock.elapsedRealtime()+FRAMES_LIMIT_MS;
            while (clock.since(clockFrom)<ENOUGH_FRAMES && SystemClock.elapsedRealtime()<limit) SystemClock.sleep(2);
            awaitFrame();
            // Called this early in a frame, the library stops the viewfinder at the next edge.
            long stop=clock.next(System.nanoTime()+EDGE_MARGIN_NS,clockFrom);
            if (stop!=0) {
                long end=stop+FrameClock.FRAME_NS*(100+startPercent)/100-START_LEAD_NS;
                new Gate(stop,end).start();
                startsAt=end+DRIVER_WRITES_NS;
                Log.i(TAG,"clock gaps="+clock.gaps(clockFrom)+" edge="+clock.edge(clockFrom)/10000);
            }
        }
        try { cam.captureBurst(); }
        finally { awake.until(Math.max(startsAt,System.nanoTime())); }
        long begun=SystemClock.elapsedRealtime();
        SystemClock.sleep(releaseMs+Math.max(0,(startsAt-System.nanoTime())/1000000));
        int before=finder.frames(); // Preview has stopped. The next frame is the burst's own.
        boolean early=started.get()>0;
        int taken0=IspLine.interrupts();
        if (early) IspLine.repeatTransfer(); else IspLine.raiseInterrupt();
        int delivered=taken0+(early ? 1 : 2); // The one just raised, then the frame.
        long limit=SystemClock.elapsedRealtime()+PREVIEW_LIMIT_MS;
        long pause=taken0<0 ? BLIND_AGAIN_MS : againMs;
        long again=SystemClock.elapsedRealtime()+pause;
        int repeats=0;
        while (finder.frames()==before && SystemClock.elapsedRealtime()<limit) {
            SystemClock.sleep(3);
            if (SystemClock.elapsedRealtime()<again || finder.frames()!=before) continue;
            // The viewfinder shows a frame about 20 ms after the ISP delivers it. A request sent in
            // that gap is a surplus one, and the photo transfer after it can stall for five seconds.
            if (taken0>=0 && IspLine.interrupts()>=delivered) { again=Long.MAX_VALUE; continue; }
            IspLine.repeatTransfer();
            repeats++;
            again=SystemClock.elapsedRealtime()+pause;
        }
        long previewed=SystemClock.elapsedRealtime();
        IspLine.raiseInterrupt();
        long releasedAt=SystemClock.elapsedRealtime();
        boolean ok=stopped.await(3000+count*400L,TimeUnit.MILLISECONDS);
        running=false;
        // The writer normally finishes first. Give slow storage time to catch up.
        long late=SystemClock.elapsedRealtime()+2500;
        while (ok && written.get()<taken[0] && SystemClock.elapsedRealtime()<late) Thread.sleep(5);
        // A stall ends with one announced frame and no files.
        if (ok && taken[0]<2) ok=false;
        // Frames can still arrive after a five-second driver timeout, but preview will not restart.
        stalled=!ok || releasedAt-fire>STALL_MS;
        Log.i(TAG,"burst ok="+ok+" frames="+taken[0]+"/"+count+" startMs="+(begun-fire)+" early="+early+" repeats="+repeats
                +" previewMs="+(previewed-fire)+" totalMs="+(SystemClock.elapsedRealtime()-fire));
        return ok ? taken[0] : 0;
    }

    private void awaitFrame() {
        int seen=finder.frames();
        long limit=SystemClock.elapsedRealtime()+150;
        while (finder.frames()==seen && SystemClock.elapsedRealtime()<limit) SystemClock.sleep(1);
    }

    /**
     * Decides when the start reaches the ISP. The library stops the viewfinder one frame after a
     * call made right after a frame, then the kernel polls for that frame's end for 6 to 16 ms. A
     * start that misses the exposure update gives the first picture three times too much light. The
     * safe part of the frame moves with shutter speed and ISO, and START_PERCENT is in most of them.
     * Occupying the bus makes the start wait, so it goes out as this ends. DrivePolicy.firstFrameGood
     * checks the result.
     */
    private static final class Gate extends Thread {
        private final long at,end;
        Gate(long at,long end) { super("ECamGate"); this.at=at; this.end=end; }
        @Override public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            long wait;
            while ((wait=at-System.nanoTime())>0) if (wait>3000000) SystemClock.sleep(1);
            long from=System.nanoTime();
            try { IspLine.hold((int)Math.min(4000,Math.max(2,(end-from)/BYTE_NS))); } catch (Throwable e) { Log.w(TAG,"hold",e); }
            Log.i(TAG,"hold late="+(from-at)/10000+" over="+(System.nanoTime()-end)/10000+" end="+end/100000);
        }
    }

    /**
     * Holding a half-press lets the CPU drop to 200 MHz. The bus and the library's start then run
     * several milliseconds late. Two lowest-priority threads keep the clock up until the start.
     */
    private static final class KeepAwake {
        private volatile long end=System.nanoTime()+AWAKE_LIMIT_NS;

        void until(long time) { end=time; }

        void start() {
            for (int i=0;i<AWAKE_THREADS;i++) new Thread("ECamAwake") {
                @Override public void run() {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST);
                    while (System.nanoTime()<end) {}
                }
            }.start();
        }
    }

    /** True when the camera must be reopened, even if shoot() returned frames. */
    boolean stalled() { return stalled; }

    /** Safe from any thread. Ends a running burst, but not before the third frame, which judges the first. */
    void requestStop() {
        stopRequested=true;
        if (running && written.get()>=LAST_BEFORE_STOP) sendStop();
    }

    private void sendStop() {
        try { cam.stopBurst(); } catch (Throwable t) { Log.w(TAG,"stop",t); }
    }

    /** Restores the still pipeline. The caller resets exposure parameters and restarts preview. */
    void disarm() {
        if (!armed) return;
        armed=false;
        cam.writeIspReg(0x00,0x11,INT_LOW);
        cam.writeIspReg(0x04,0x18,0x02);
        try { cam.endBurst(); } catch (Throwable t) { Log.w(TAG,"end",t); }
        try { cam.setBurstListener(null); } catch (Throwable ignored) {}
        try {
            Object p=cam.getParameters();
            cam.setParam(p,"burst-mode","off");
            cam.setParameters(p);
            cam.setShootingMode(0);
        } catch (Throwable t) { Log.w(TAG,"restore",t); }
        // Released without shooting: preview is still running and must not change mode.
        if (fired && !stalled) enterSetupMode();
    }

    /**
     * Preview starts from setup mode. If the ISP is still in viewfinder mode, the driver switches
     * it there and back, which raises two mode interrupts, and collects only one. The other
     * ends the next capture's wait before its picture exists, and that photo never arrives.
     * Switching first, with that interrupt masked, leaves the driver one to raise and collect.
     */
    private void enterSetupMode() {
        cam.writeIspReg(0x00,0x10,INT_HIGH_NO_MODE);
        try {
            cam.writeIspReg(0x00,0x0B,SETUP_MODE);
            SystemClock.sleep(MODE_CHANGE_MS); // A masked interrupt cannot be polled.
        } finally { cam.writeIspReg(0x00,0x10,INT_HIGH); }
    }

    private static File file(byte[] text) {
        if (text==null) return null;
        int n=0;
        while (n<text.length && text[n]!=0) n++;
        return n==0 ? null : new File(new String(text,0,n));
    }
}
