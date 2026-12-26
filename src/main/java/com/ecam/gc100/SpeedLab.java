package com.ecam.gc100;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Hardware timing checks, started only from LabActivity. Takes real photos into /sdcard/ECamLab.
 *   stages  one still at several settings, showing where the time goes
 *   single  repeated stills at one exposure (denom, iso, keep)
 *   mixed   stills before and after bursts in one camera session
 *   burst   QuickBurst rounds, using the direct ISP line (count, rounds, settle, stop), then a contact sheet per round
 */
final class SpeedLab {
    private static final String TAG="ECamSpeed";
    private static final File DIR=new File("/sdcard/ECamLab");
    private final SecCameraBridge cam;
    private final SurfaceTexture surface;
    private boolean keep;
    private int zoomTo, mains;
    private volatile int frames;
    private final QuickBurst.Viewfinder finder=new QuickBurst.Viewfinder() {
        public void expectPhoto() {}
        public int frames() { return frames; }
    };

    private SpeedLab(SecCameraBridge cam,SurfaceTexture surface) { this.cam=cam; this.surface=surface; }

    static void run(String test,SurfaceTexture surface,Bundle args) {
        SecCameraBridge cam=null;
        try {
            DIR.mkdirs();
            cam=new SecCameraBridge();
            cam.open(0);
            SpeedLab lab=new SpeedLab(cam,surface);
            lab.zoomTo=args.getInt("zoom",0);
            lab.mains=args.getInt("mains",0);
            lab.preview();
            lab.keep=args.getBoolean("keep",false);
            int denom=args.getInt("denom",60),iso=args.getInt("iso",800);
            if ("burst".equals(test)) lab.bursts(args,denom,iso);
            else if ("single".equals(test)) for (int i=0;i<4;i++) lab.shot("settle"+i%2*75,denom,iso,i%2*75);
            else if ("ladder".equals(test)) {
                // Normal photos at known exposures, then bursts, to read a burst frame's real exposure.
                for (int d:new int[]{200,100,50,25}) lab.shot("still 1/"+d+" iso 800",d,800,0);
                for (int i:new int[]{200,800,3200}) { Log.i(TAG,"burst iso "+i); lab.bursts(args,100,i); }
            }
            else if ("list".equals(test)) {
                // One session, many settings: "denom/iso/start, ..." with a burst of three for each.
                for (String item:args.getString("list").split(",")) {
                    String[] v=item.split("/");
                    args.putInt("start",Integer.parseInt(v[2]));
                    lab.bursts(args,Integer.parseInt(v[0]),Integer.parseInt(v[1]));
                }
                Log.i(TAG,"flicker register at the end "+cam.readIspReg(0x03,0x06));
            }
            else if ("mixed".equals(test)) {
                // A still before any burst, then stills that each follow one.
                lab.limit("fresh");
                lab.shot("before burst",denom,iso,0);
                lab.limit("after still");
                for (int i=0;i<4;i++) { lab.bursts(args,denom,iso); lab.limit("after burst"); lab.shot("after burst",denom,iso,0); lab.shot("second still",denom,iso,0); }
            }
            else lab.stages();
        } catch (Throwable t) { Log.e(TAG,"FAILED",t); }
        finally {
            if (cam!=null) {
                try { cam.stopPreview(); } catch (Throwable ignored) {}
                cam.release();
            }
            Log.i(TAG,"DONE");
        }
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    private void preview() throws Exception {
        Object p=cam.getParameters();
        cam.setParam(p,"cam_mode",0);
        cam.setPreviewSize(p,960,720);
        cam.setParam(p,"preview-frame-rate",30);
        cam.setPictureSize(p,4608,3456);
        cam.setParam(p,"jpeg-thumbnail-width",0);
        cam.setParam(p,"jpeg-thumbnail-height",0);
        cam.setJpegQuality(p,94);
        cam.setParam(p,"ois","still");
        cam.setParam(p,"recording-hint","false");
        cam.setParam(p,"flash-mode","off");
        cam.setParam(p,"focus-mode","auto");
        cam.setParam(p,"mode","a");
        cam.setParam(p,"aperture","f2.8");
        cam.setParameters(p);
        surface.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            public void onFrameAvailable(SurfaceTexture s) { frames++; }
        });
        cam.setPreviewTexture(surface);
        cam.startPreview();
        Thread.sleep(1500);
        superfine(true);
        int flicker=cam.readIspReg(0x03,0x06);
        if (mains>0) cam.writeIspReg(0x03,0x06,mains==60 ? 2 : 1);
        Log.i(TAG,"rate register "+cam.readIspReg(0x03,0x0A)+" capture "+cam.readIspReg(0x03,0x0B));
        Log.i(TAG,"flicker register "+flicker+" to "+cam.readIspReg(0x03,0x06));
        if (zoomTo>0) {
            long limit=now()+6000;
            cam.setZoomAction("optical-tele-start");
            while (cam.getCurrentZoomLevel()<zoomTo && now()<limit) SystemClock.sleep(15);
            cam.setZoomAction("zoom-stop");
            Thread.sleep(1200);
            Log.i(TAG,"zoom "+cam.getCurrentZoomLevel()+" mm "+cam.equivalentMm());
        }
    }

    private static int hal(int denom) {
        for (int i=1;i<SecCameraBridge.SHUTTER_TABLE.length;i++)
            if (SecCameraBridge.SHUTTER_TABLE[i].equals("1/"+denom)) return i;
        return SecCameraBridge.SHUTTER_TABLE.length-1;
    }

    private static String mean(Bitmap b) {
        if (b==null) return "unreadable";
        int[] px=new int[b.getWidth()*b.getHeight()];
        b.getPixels(px,0,b.getWidth(),0,0,b.getWidth(),b.getHeight());
        b.recycle();
        long r=0,g=0,bl=0;
        for (int v:px) { r+=(v>>16)&255; g+=(v>>8)&255; bl+=v&255; }
        float n=px.length;
        return String.format(Locale.US,"%.1f,%.1f,%.1f",r/n,g/n,bl/n);
    }

    private void superfine(boolean on) {
        cam.writeIspReg(0x0B,0x17,on?0x64:0x62);
        cam.writeIspReg(0x0B,0x1B,on?0x00:0x02);
    }

    private void shot(String label,int denom,int iso,int settle) throws Exception {
        long begin=now();
        cam.lockExactManualExposure(hal(denom),denom,String.valueOf(Math.min(3200,iso)),iso>3200?6400:0);
        if (settle>0) Thread.sleep(settle);
        if (!cam.enableRollingShutterForNextShot()) throw new IllegalStateException("Rolling shutter unavailable");
        final long fire=now();
        final long[] at=new long[2];
        final byte[][] data=new byte[1][];
        final CountDownLatch done=new CountDownLatch(1);
        cam.takePicture(new SecCameraBridge.JpegListener() {
            public void onJpeg(byte[] d) { at[0]=now(); }
        },new SecCameraBridge.JpegListener() {
            public void onJpeg(byte[] d) { at[1]=now(); data[0]=d; done.countDown(); }
        });
        long returned=now();
        done.await(15,TimeUnit.SECONDS);
        int n=cam.imageTimeNum(),d=cam.imageTimeDen();
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inSampleSize=16;
        String level=data[0]==null ? "none" : mean(BitmapFactory.decodeByteArray(data[0],0,data[0].length,o));
        if (keep && data[0]!=null) {
            FileOutputStream f=new FileOutputStream(new File(DIR,"still.jpg"));
            f.write(data[0]);
            f.close();
        }
        long restart=now();
        cam.startPreview();
        long shown=now();
        int seen=frames;
        while (frames==seen && now()-shown<1500) SystemClock.sleep(2);
        Log.i(TAG,String.format(Locale.US,"shot %-20s setup=%d call=%d postview=%d jpeg=%d kb=%d sensor=%d/%d preview=%d first=%d level=%s",
                label,fire-begin,returned-fire,at[0]-fire,at[1]-fire,data[0]==null?0:data[0].length/1024,n,d,shown-restart,now()-shown,level));
        Thread.sleep(250);
    }

    private void stages() throws Exception {
        cam.writeIspReg(0x0B,0x2C,0);
        shot("warmup",125,800,0);
        shot("1/125 800",125,800,0);
        shot("1/1000 800",1000,800,0);
        shot("1/15 800",15,800,0);
        shot("1/125 100",125,100,0);
        shot("1/125 5000",125,5000,0);
        superfine(false);
        shot("stock JPEG 1/125 800",125,800,0);
        superfine(true);
    }

    private void limit(String when) {
        int[] v=new int[4];
        for (int k=0;k<4;k++) v[k]=cam.readIspReg(0x0B,0x0F+k);
        Log.i(TAG,String.format(Locale.US,"JPEG limit %s %02x%02x%02x%02x",when,v[0],v[1],v[2],v[3]));
    }

    private static void clean(File dir) {
        File[] old=dir.listFiles();
        if (old!=null) for (File f:old) if (DrivePolicy.frameIndex(f.getName())>0) f.delete();
        dir.delete();
    }

    private void bursts(Bundle args,int denom,int iso) throws Exception {
        int count=args.getInt("count",2),rounds=args.getInt("rounds",1),failed=0;
        final long stopAt=args.getInt("stop",0);
        final boolean sheets=args.getBoolean("sheets",rounds<=8);
        final boolean[] stress={args.getBoolean("stress",false)};
        // Imitates developing photos while shooting: steady 64 KB writes, new files and garbage.
        if (stress[0]) new Thread("ECamStress") {
            public void run() {
                byte[] chunk=new byte[65536];
                for (int n=0;stress[0];n++) try {
                    File f=new File(DIR,"stress"+n%4);
                    FileOutputStream o=new FileOutputStream(f);
                    for (int i=0;i<48;i++) { o.write(chunk); if (i%8==0) chunk=new byte[65536]; }
                    o.close();
                } catch (java.io.IOException e) { Log.w(TAG,"stress",e); }
                for (int n=0;n<4;n++) new File(DIR,"stress"+n).delete();
            }
        }.start();
        for (int r=0;r<rounds && failed==0;r++) {
            File dir=new File(DIR,"burst/r"+r);
            clean(dir);
            final QuickBurst quick=new QuickBurst(cam,dir,finder);
            quick.startPercent=args.getInt("start",quick.startPercent)+r*args.getInt("step",0);
            quick.kickMs=args.getInt("kick",quick.kickMs);
            quick.steadyRate=args.getBoolean("rate",true);
            quick.releaseMs=args.getInt("release",quick.releaseMs);
            quick.againMs=args.getInt("again",quick.againMs);
            quick.arm(hal(denom),denom,String.valueOf(Math.min(3200,iso)),iso>3200?6400:0,args.getBoolean("timed",true),args.getBoolean("early",true) ? zoomTo : 0);
            // The odd step lands each start at a different point of the sensor's frame.
            Thread.sleep(args.getInt("settle",500)+r*7%34);
            final long t=now();
            final StringBuilder saved=new StringBuilder();
            if (stopAt>0) new Thread() {
                public void run() { SystemClock.sleep(stopAt); quick.requestStop(); }
            }.start();
            int frames=quick.shoot(count,new QuickBurst.Listener() {
                public void onFrame(File f,int index) { saved.append(' ').append(index).append('@').append(now()-t); }
            });
            String sensor=cam.imageTimeNum()+"/"+cam.imageTimeDen();
            long back=now();
            quick.disarm();
            long disarmed=now();
            boolean back2live=true;
            if (quick.stalled()) failed++;
            else if (!(back2live=quick.startPreview())) failed++;
            long shown=now();
            int seen=this.frames;
            while (this.frames==seen && now()-shown<1000) SystemClock.sleep(2);
            Log.i(TAG,"round "+r+" frames="+frames+" saved"+saved+" sensor="+sensor+" burstMs="+(back-t)+" disarm="+(disarmed-back)+" preview="+(shown-disarmed)+" first="+(now()-shown)+" liveMs="+(now()-t)+" zoom="+cam.getCurrentZoomLevel()+(back2live ? "" : " SLOW RESTART"));
            String later=cam.imageTimeNum()+"/"+cam.imageTimeDen();
            if (!later.equals(sensor)) Log.i(TAG,"sensor time changed after restart "+sensor+" to "+later);
            if (count>=3) judge(r,dir,quick.startPercent,denom,iso);
            if (!sheets) clean(dir); // Long runs would fill the camera at 6 MB a round.
            Thread.sleep(args.getInt("gap",300));
        }
        stress[0]=false;
        Log.i(TAG,"failed="+failed);
        if (sheets) for (int r=0;r<rounds;r++) sheet(new File(DIR,"burst/r"+r));
    }

    /** What the app would decide about this burst. */
    private static void judge(int round,File dir,int start,int denom,int iso) throws Exception {
        double[] level={-1,-1,-1};
        long t=now();
        File[] files=dir.listFiles();
        if (files!=null) for (File f:files) {
            int i=DrivePolicy.frameIndex(f.getName());
            if (i==1 || i==3) level[i-1]=ImageProcessor.brightness(ImageProcessor.readFile(f));
        }
        Log.i(TAG,String.format(Locale.US,"level %d 1/%d iso %d start=%d first=%.1f settled=%.1f keep=%d ms=%d",round,denom,iso,start,level[0],level[2],
                DrivePolicy.firstFrameGood(level[0],level[2]) ? 1 : 3,now()-t));
    }

    /** Small proof of every frame and its mean level, so checks need no full-size copies. */
    private static void sheet(File dir) throws Exception {
        File[] files=dir.listFiles();
        if (files==null || files.length==0) return;
        Arrays.sort(files);
        int cols=Math.min(4,files.length),rows=(files.length+cols-1)/cols,n=0;
        Bitmap out=Bitmap.createBitmap(cols*288,rows*216,Bitmap.Config.RGB_565);
        android.graphics.Canvas c=new android.graphics.Canvas(out);
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inSampleSize=16;
        StringBuilder levels=new StringBuilder();
        for (File f:files) {
            if (DrivePolicy.frameIndex(f.getName())==0) continue;
            Bitmap b=BitmapFactory.decodeFile(f.getPath(),o);
            if (b!=null) c.drawBitmap(b,n%cols*288,n/cols*216,null);
            levels.append(' ').append(mean(b)).append('/').append(f.length()/1024).append('k');
            n++;
        }
        FileOutputStream s=new FileOutputStream(dir.getPath()+".jpg");
        out.compress(Bitmap.CompressFormat.JPEG,85,s);
        s.close();
        out.recycle();
        Log.i(TAG,"sheet "+dir.getName()+levels);
    }
}
