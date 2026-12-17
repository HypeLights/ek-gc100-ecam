package com.ecam.gc100;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Lab-only. No sensor commands here. All output is temporary, never scanned. */
final class SaveTrials {
    private final LabActivity lab;
    private final File dir;
    private final ExecutorService queue=Executors.newSingleThreadExecutor();
    private final ArrayList<Shot> shots=new ArrayList<Shot>();
    private final ArrayList<Future<Void>> jobs=new ArrayList<Future<Void>>();
    private final long start=SystemClock.elapsedRealtime();
    private static long now() { return SystemClock.elapsedRealtime(); }

    SaveTrials(LabActivity activity,File folder) throws IOException {
        lab=activity;
        dir=folder;
        if (dir.getUsableSpace()<192L*1024*1024) throw new IOException("Insufficient test space");
    }

    private static void remove(File f) {
        if (f!=null) {
            ImageProcessor.getThumbCacheFile(f).delete();
            f.delete();
        }
    }

    private static byte[] hash(File f) throws Exception {
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        FileInputStream stream=new FileInputStream(f);
        try {
            byte[] buf=new byte[65536];
            int n;
            while ((n=stream.read(buf))!=-1) sha.update(buf,0,n);
        } finally { stream.close(); }
        return sha.digest();
    }
    private static void dimensions(File f,int w,int h) throws IOException {
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(f.getPath(),opts);
        if (opts.outWidth!=w || opts.outHeight!=h) throw new IOException("Dimensions "+opts.outWidth+"x"+opts.outHeight);
    }

    private final class Shot implements Callable<Void>, ImageProcessor.Preview {
        final byte[] input;
        final File file;
        final long submitted;
        long began,corner,done,free;
        final long lead;
        Shot(byte[] jpeg,long leadMs) throws IOException {
            lead=leadMs;
            input=jpeg;
            file=File.createTempFile("v86_trial_",".jpg",dir);
            submitted=now();
        }
        public void ready(Bitmap thumb) {
            corner=now();
            thumb.recycle();
        }
        public Void call() throws Exception {
            began=now();
            boolean ok=ImageProcessor.processJpegBytesFast(lab,input,file,FilmLooks.LOOK_CLNEG,
                    1,1,1f,0,null,true,false,lead>0 ? null : this,true);
            done=now();
            free=ParallelJpeg.headroom();
            if (!ok || (lead==0 && corner==0)) throw new IOException("Save or preview missing");
            dimensions(file,4608,3456);
            dimensions(ImageProcessor.getThumbCacheFile(file),640,480);
            return null;
        }
        void verify(int i) throws Exception {
            File ref=File.createTempFile("v86_ref_",".jpg",dir);
            try {
                if (!ImageProcessor.processJpegBytesFast(lab,input,ref,FilmLooks.LOOK_CLNEG,
                        1,1,1f,0,null,false,false,null,false))
                    throw new IOException("Reference failed");
                byte[] digest=hash(file);
                if (!Arrays.equals(digest,hash(ref))) throw new IOException("JPEG mismatch "+i);
                lab.log("Match "+i+" SHA-256 "+String.format(Locale.US,"%064x",new java.math.BigInteger(1,digest)));
            } finally { remove(ref); }
        }
        String report(int i) {
            return "Shot "+i+" bytes="+input.length+" queued="+(began-submitted)+
                "ms "+(lead>0 ? "previewBeforeJpeg="+lead : "corner="+(corner-began))+"ms process="+(done-began)+"ms latency="+(done-submitted)+
                "ms headroom="+free+"MiB";
        }
    }

    // Bound the capture backlog and retain only six compressed inputs so
    // reference hashes can be calculated after the entire timed sequence.
    void beforeCapture() throws Exception {
        int n=jobs.size();
        if (n>=2) jobs.get(n-2).get();
        if (ParallelJpeg.headroom()<80 || n>=6) throw new IOException("Stopping at safe queue limit");
    }
    void submit(byte[] jpg) throws IOException { submit(jpg,0); }
    void submit(byte[] jpg,long lead) throws IOException {
        if (jpg==null || jpg.length>16000000) throw new IOException("Bad capture");
        Shot shot=new Shot(jpg,lead);
        shots.add(shot);
        jobs.add(queue.submit(shot));
    }
    void drain() throws Exception {
        for (Future<Void> f:jobs) f.get();
        long elapsed=now()-start;
        for (int i=0;i<shots.size();i++) lab.log(shots.get(i).report(i+1));
        lab.log("Drain "+shots.size()+" frames in "+elapsed+"ms including captures");
    }
    void verify() throws Exception {
        ParallelJpeg.release();
        for (int i=0;i<shots.size();i++) shots.get(i).verify(i+1);
    }
    void close() {
        queue.shutdown();
        try {
            if (queue.awaitTermination(60,TimeUnit.SECONDS))
                for (Shot shot:shots) remove(shot.file);
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    // Allocate only within this Dalvik process. Stop early rather than
    // attempting to trigger a system LMK, and release before verification.
    void pressure(byte[] jpeg) throws Exception {
        ParallelJpeg.release();
        System.gc();
        ActivityManager am=(ActivityManager)lab.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo stats=new ActivityManager.MemoryInfo();
        ArrayList<byte[]> held=new ArrayList<byte[]>();
        long before=ParallelJpeg.headroom();
        try {
            while (ParallelJpeg.headroom()>84 && held.size()<168) {
                if (held.size()%4==0) {
                    am.getMemoryInfo(stats);
                    if (stats.lowMemory || stats.availMem<stats.threshold+96L*1024*1024) break;
                }
                held.add(new byte[1024*1024]);
            }
            lab.log("App pressure held="+held.size()+"MiB before="+before+"MiB remaining="+
                    ParallelJpeg.headroom()+"MiB systemFree="+(stats.availMem>>20)+"MiB");
            if (ParallelJpeg.headroom()>=96) throw new IOException("Pressure test skipped at memory guard");
            for (int i=0;i<2;i++) {
                submit(jpeg);
                jobs.get(i).get();
            }
            lab.log("Pressure completed with "+held.size()+"MiB held");
        } finally {
            held.clear();
            System.gc();
        }
        submit(jpeg);
        drain();
        byte[] expected=hash(shots.get(0).file);
        for (Shot s:shots) if (!Arrays.equals(expected,hash(s.file))) throw new IOException("Recovery mismatch");
        shots.get(0).verify(1);
        lab.log("Pressure and recovery matched Java");
    }
}
