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
 * startPreview() leaves no interrupt behind, so the next burst or normal photo waits correctly.
 */
final class QuickBurst {
    interface Listener {
        /** A complete JPEG written by the HAL. Runs on the main thread. */
        void onFrame(File file,int index);
    }
    interface Viewfinder {
        /** Frames delivered to the preview surface so far. */
        int frames();
        /** Called when the next frame will be the burst's own picture. */
        void expectPhoto();
    }

    private static final String TAG="ECamQuick";
    private static final int RELEASE_MS=75;       // 20 ms was too early for the first request, 60 ms worked.
    private static final int AGAIN_MS=60;          // At 1/500 s the first request is nearly always dropped.
    private static final int BLIND_AGAIN_MS=350;   // Without the interrupt counter, repeat only when a frame is overdue.
    private static final int PREVIEW_LIMIT_MS=900, STALL_MS=4000;
    // At 1/1000 s and faster, a timed start stalled 6 of about 110 bursts. Untimed ones did not.
    private static final int FASTEST_TIMED=500;
    private static final long START_LEAD_NS=2500000; // The driver's writes between the end of the hold and the start.
    private static final long CALL_AFTER_NS=5000000, CALL_BEFORE_NS=7000000;
    // The library first claims the camera, which must not find the bus busy. Now and then it stops its
    // stream at once and has the start ready 8 ms after the call.
    private static final long HOLD_AFTER_NS=4000000, READY_NS=21000000;
    private static final long LOCK_NS=50000000;    // A new exposure can change the frame cycle until it applies.
    private static final int FRAMES_LIMIT_MS=350;
    // Best moment for the start, in percent of a 30 fps frame after the kernel received one. Measured
    // from 1/60 to 1/500 s: 8 to 42 up to 52 mm, 40 to 60 from 64 mm, at any speed. Anywhere else
    // the first picture gets 2.2 times too much light.
    private static final int START_WIDE=24, START_TELE=49;
    private static final int JPEG_LIMIT_10_MB=0x00A00000; // 0B:0F to 12 when the camera opens.
    private static final int FRAME_OVERDUE_MS=170, KICK_MS=70, KICK_LIMIT_MS=900, KICK_SETTLE_MS=40;
    private static final int FIRST_SILENT_ZOOM=5;
    private static final int AWAKE_THREADS=2;
    private static final long AWAKE_LIMIT_NS=1000000000L, WATCH_NS=3000000000L, RATHER_NS=700000000L;
    private static final int LAST_BEFORE_STOP=2;   // The third frame is already exposed when the second is written.
    static final int RATE_30=0x19, RATE_NORMAL=0x02; // Viewfinder exposure program. The normal one drops to 11 fps in dim light.
    private static final int INT_LOW=0x48, INT_LOW_OIS=0x58; // Driver default, plus stabilizer-ready.
    // 1350 bytes hold the bus for 42 ms. The driver's request arrives after 11 ms, or up to 25 ms
    // later if Java collects garbage just then.
    private static final int RESUME_HOLD_BYTES=1350, RESUME_ASK_US=34000, RESUME_LIMIT_MS=130;

    private final SecCameraBridge cam;
    private final File folder;
    private final Viewfinder finder;
    private boolean armed, fired;
    private final AtomicInteger written=new AtomicInteger();
    private boolean timed;
    private final FrameClock clock=new FrameClock();
    private int zoomStep;
    private long offAt; // When the viewfinder was switched off, or 0.
    private long clockFrom;
    boolean steadyRate=true;
    int startPercent=-1, kickMs=KICK_MS; // -1 selects by zoom.
    int releaseMs=RELEASE_MS, againMs=AGAIN_MS; // Only the lab changes these.
    private volatile boolean running, stopRequested;
    private boolean stalled;

    QuickBurst(SecCameraBridge cam,File folder,Viewfinder finder) { this.cam=cam; this.folder=folder; this.finder=finder; }

    /** Selects the pipeline and locks exposure. Wait for DrivePolicy.settled if the exposure must be exact. */
    void arm(int hal,int denom,String halIso,int isoOverride,boolean timed,int zoomStep) throws Exception {
        if (!IspLine.open()) throw new IllegalStateException("ISP line closed");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IllegalStateException("Burst folder");
        // The planner gives a denominator only when it overrides the shutter table.
        int speed=denom>0 ? denom : DrivePolicy.denominator(SecCameraBridge.SHUTTER_TABLE[hal]);
        this.zoomStep=zoomStep;
        if (startPercent<0) startPercent=zoomStep>=FIRST_SILENT_ZOOM ? START_TELE : START_WIDE;
        this.timed=timed;
        armed=true;
        cam.setShootingMode(SecCameraBridge.SHOOTING_BURST);
        Object p=cam.getParameters();
        cam.setParam(p,"burst-mode","on");
        cam.setParam(p,"burst-shot-save-folder",folder.getPath());
        cam.setParameters(p);
        cam.lockExactManualExposure(hal,denom,halIso,isoOverride);
        if (steadyRate) cam.writeIspReg(0x03,0x0A,RATE_30);
        watch();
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
        watch(); // After a long half-press.
        cam.writeIspReg(0x00,0x11,INT_LOW_OIS);
        // Required before every 16 MP capture. Without it the ISP uses the broken leaf shutter.
        if (!cam.enableRollingShutterForNextShot()) throw new IllegalStateException("Rolling shutter unavailable");
        running=true;
        fired=true;
        cam.startBurst(count);
        long startsAt=0;
        long[] timing=null;
        if (timed) {
            long limit=SystemClock.elapsedRealtime()+FRAMES_LIMIT_MS;
            // A call close to a frame may or may not catch the library's viewfinder thread at work. In
            // between, it always waits for the next frame, stops, and has the start ready 12 to 17 ms later.
            // That thread is done with a frame once the picture has been delivered. Everything is checked
            // again until the moment of the call, because Java can pause this thread at any point.
            long now;
            while (!(clock.steady(clockFrom) && finder.frames()!=watch.shown
                    && clock.untilBetween(now=System.nanoTime(),clockFrom,CALL_AFTER_NS,CALL_BEFORE_NS)==0)
                    && SystemClock.elapsedRealtime()<limit) SystemClock.sleep(1);
            now=System.nanoTime();
            long offset=FrameClock.FRAME_NS*startPercent/100,stop=clock.next(now,clockFrom);
            if (stop!=0) {
                startsAt=clock.next(stop+READY_NS-offset,clockFrom)+offset;
                new Gate(now+HOLD_AFTER_NS,startsAt-START_LEAD_NS).start();
                timing=new long[]{stop,startsAt,now};
            }
            watch.end();
        }
        try { cam.captureBurst(); }
        finally { awake.until(Math.max(startsAt,System.nanoTime())); }
        if (timing!=null) Log.i(TAG,"clock gaps="+clock.gaps(clockFrom)+" aim="+startPercent
                +" edge="+timing[0]/10000+" start="+timing[1]/10000+" call="+timing[2]/10000);
        long begun=SystemClock.elapsedRealtime();
        SystemClock.sleep(releaseMs+Math.max(0,(startsAt-System.nanoTime())/1000000));
        int before=finder.frames(); // Preview has stopped. The next frame is the burst's own.
        finder.expectPhoto();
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
        long stoppedAt=SystemClock.elapsedRealtime();
        long late=stoppedAt+2500;
        while (ok && written.get()<Math.min(count,taken[0]) && SystemClock.elapsedRealtime()<late) Thread.sleep(5);
        // A stall ends with one announced frame and no files.
        if (ok && taken[0]<Math.min(2,count)) ok=false;
        // Frames can still arrive after a five-second driver timeout, but preview will not restart.
        stalled=!ok || releasedAt-fire>STALL_MS;
        Log.i(TAG,"burst ok="+ok+" frames="+taken[0]+"/"+count+" startMs="+(begun-fire)+" early="+early+" repeats="+repeats
                +" previewMs="+(previewed-fire)+" stoppedMs="+(stoppedAt-fire)+" totalMs="+(SystemClock.elapsedRealtime()-fire));
        return ok ? taken[0] : 0;
    }

    private volatile FrameWatch watch;
    private void watch() {
        if (!timed || watch!=null && watch.isAlive() && System.nanoTime()<watch.limit-RATHER_NS) return;
        if (watch!=null) watch.end();
        watch=new FrameWatch();
        watch.start();
    }

    /** Notes when each viewfinder frame arrives, until the start. Looks 500 times a second, so not for longer than needed. */
    private final class FrameWatch extends Thread {
        private volatile boolean over;
        final long limit=System.nanoTime()+WATCH_NS;
        volatile int shown=-1; // Pictures delivered when the newest frame came in.
        FrameWatch() { super("ECamFrames"); }
        void end() { over=true; }
        @Override public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            while (!over && System.nanoTime()<limit) {
                long at=IspLine.frame(200);
                shown=finder.frames();
                clock.add(at);
            }
        }
    }

    /**
     * Decides when the start reaches the ISP. Left alone, it arrives anywhere in the
     * sensor's frame. A start that misses the exposure update gives the first picture 2.2 times too much light. The
     * safe part of the frame depends on the zoom. See START_WIDE and START_TELE.
     * Occupying the bus makes the start wait, so it goes out as this ends, within half a millisecond. DrivePolicy.firstFrameGood
     * checks the result.
     */
    private static final class Gate extends Thread {
        private final long at,end;
        Gate(long at,long end) { super("ECamGate"); this.at=at; this.end=end; }
        @Override public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            try { Log.i(TAG,"hold late us="+IspLine.holdUntil(at,end)); }
            catch (Throwable e) { Log.w(TAG,"hold",e); }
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

    private boolean awaitFrame(int seen,int ms) {
        long limit=SystemClock.elapsedRealtime()+ms;
        while (finder.frames()==seen) {
            if (SystemClock.elapsedRealtime()>=limit) return false;
            SystemClock.sleep(2);
        }
        return true;
    }

    /**
     * From zoom step 5 (64 mm) the ISP reports viewfinder mode after a burst but sends no frames.
     * After three seconds Samsung's library takes that for an electrical fault and resets the
     * camera, which retracts the lens. Switching the mode off and on starts the frames, 0.35 s
     * later. This is the first half. It runs while the library finishes the photo.
     */
    private void viewOff() {
        IspLine.maskMode(true);
        IspLine.viewfinder(false);
        offAt=SystemClock.elapsedRealtime();
    }

    private void viewOn() {
        SystemClock.sleep(Math.max(0,offAt+kickMs-SystemClock.elapsedRealtime()));
        IspLine.viewfinder(true);
    }

    /** Ends the switch. The masked interrupt comes just before the first frame. */
    private void viewSettled(int seen) {
        boolean back=awaitFrame(seen,KICK_LIMIT_MS);
        SystemClock.sleep(KICK_SETTLE_MS);
        IspLine.maskMode(false);
        Log.i(TAG,"view switched ms="+(SystemClock.elapsedRealtime()-offAt)+" back="+back);
    }

    /**
     * These go through files that Samsung's library reads. Right after a photo they can wait a
     * second for the storage, so the live view comes first.
     */
    private void restoreRegisters() {
        cam.writeIspReg(0x00,0x11,INT_LOW);
        cam.writeIspReg(0x04,0x18,0x02);
        if (steadyRate) cam.writeIspReg(0x03,0x0A,RATE_NORMAL);
    }

    /**
     * Brings the live view back after disarm(). The ISP already streams viewfinder frames when a
     * burst ends, but the driver switches it to setup mode and back first, which takes 0.45 s and
     * leaves a stray interrupt that hangs the next normal photo. It skips both if the mode it
     * reads is already setup. So: hold the bus, let the driver's mode request queue behind it, and
     * queue a request for a register that is 1, the setup mode's number, behind that. The driver
     * collects that answer. Equal thread priorities keep the queue in order.
     *
     * @return false if the driver made the switch after all. The camera must then be reopened.
     */
    boolean startPreview() throws Exception {
        if (!fired) { cam.startPreview(); return true; }
        if (offAt!=0) viewOn();
        int irqs=IspLine.interrupts(),seen=finder.frames();
        final int nice=android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY;
        int before=android.os.Process.getThreadPriority(android.os.Process.myTid());
        android.os.Process.setThreadPriority(nice); // The camera service inherits it for this call.
        // Both threads do their timing in native code. Only the call below depends on Java.
        new Thread("ECamAsk") { @Override public void run() {
            android.os.Process.setThreadPriority(nice);
            try { IspLine.ask(RESUME_ASK_US); } catch (Throwable t) { Log.w(TAG,"ask",t); }
        } }.start();
        long limit=SystemClock.elapsedRealtime()+300;
        while (!IspLine.askWaiting() && SystemClock.elapsedRealtime()<limit) SystemClock.sleep(1);
        new Thread("ECamHold") { @Override public void run() {
            android.os.Process.setThreadPriority(nice);
            try { IspLine.hold(RESUME_HOLD_BYTES); } catch (Throwable t) { Log.w(TAG,"hold",t); }
        } }.start();
        while (!IspLine.holding() && SystemClock.elapsedRealtime()<limit) SystemClock.sleep(1);
        final long from=System.nanoTime();
        try { cam.startPreview(); }
        finally { android.os.Process.setThreadPriority(before); }
        long ms=(System.nanoTime()-from)/1000000;
        // Each mode switch raises an interrupt. Going straight back raises none.
        boolean direct=irqs<0 ? ms<RESUME_LIMIT_MS : IspLine.interrupts()==irqs;
        if (offAt!=0) viewSettled(seen);
        else if (direct && !awaitFrame(seen,FRAME_OVERDUE_MS)) {
            Log.w(TAG,"No frames after the restart");
            viewOff();
            viewOn();
            viewSettled(seen);
        }
        restoreRegisters();
        // The driver leaves the JPEG size limit at 3 MB. Normal photos would lose a quarter of their data.
        // It is one 32-bit value and changes only when all four bytes are written.
        for (int i=0;i<4;i++) cam.writeIspReg(0x0B,0x0F+i,JPEG_LIMIT_10_MB>>(24-8*i)&0xFF);
        Log.i(TAG,"view restart ms="+ms+" direct="+direct);
        return direct;
    }

    /** Restores the still pipeline. The caller resets exposure parameters and restarts preview. */
    void disarm() {
        if (!armed) return;
        armed=false;
        if (watch!=null) watch.end();
        if (!fired) restoreRegisters();
        else if (zoomStep>=FIRST_SILENT_ZOOM && !stalled) viewOff();
        try { cam.endBurst(); } catch (Throwable t) { Log.w(TAG,"end",t); }
        try { cam.setBurstListener(null); } catch (Throwable ignored) {}
        try {
            Object p=cam.getParameters();
            cam.setParam(p,"burst-mode","off");
            cam.setParameters(p);
            cam.setShootingMode(0);
        } catch (Throwable t) { Log.w(TAG,"restore",t); }
    }

    private static File file(byte[] text) {
        if (text==null) return null;
        int n=0;
        while (n<text.length && text[n]!=0) n++;
        return n==0 ? null : new File(new String(text,0,n));
    }
}
