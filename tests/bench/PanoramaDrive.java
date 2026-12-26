package com.ecam.gc100;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;

/**
 * Takes a real panorama with the camera standing still. Only the guide is turned, so its dots, the
 * automatic shots, their timing and their light are tested. All photos show the same view and cannot
 * be joined, which also tests that the single photos are kept. Deletes what it made.
 * Arguments: photos (2 to 8), turn (1 right, -1 left), drive (0 quick, 1 best; otherwise as it is set).
 */
public final class PanoramaDrive extends Instrumentation {
    private Bundle args;
    @Override public void onCreate(Bundle b) { args=b; start(); }
    private static Field field(String name) throws Exception { Field f=MainActivity.class.getDeclaredField(name); f.setAccessible(true); return f; }

    @Override public void onStart() {
        Bundle results=new Bundle();
        MainActivity a=null;
        HashSet<String> before=new HashSet<String>();
        try {
            int photos=args.containsKey("photos") ? Integer.parseInt(args.getString("photos")) : 3,side=args.containsKey("turn") ? Integer.parseInt(args.getString("turn")) : 1;
            a=(MainActivity)startActivitySync(new Intent(Intent.ACTION_MAIN).setClassName(getTargetContext(),"com.ecam.gc100.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            final MainActivity main=a;
            final File album=(File)field("dcimDir").get(a);
            for (String s:album.list()) before.add(s);
            final Method mode=MainActivity.class.getDeclaredMethod("switchMode",int.class),press=MainActivity.class.getDeclaredMethod("onShutterPressed");
            mode.setAccessible(true); press.setAccessible(true);
            final int was=field("currentMode").getInt(a);
            final Field drive=field("driveMode");
            final int wasDrive=drive.getInt(a);
            if (args.containsKey("drive")) drive.setInt(a,Integer.parseInt(args.getString("drive")));
            SystemClock.sleep(3500);
            Runnable shutter=new Runnable() { public void run() { try { press.invoke(main); } catch (Exception e) { throw new RuntimeException(e); } } };
            runOnMainSync(new Runnable() { public void run() { try { mode.invoke(main,5); } catch (Exception e) { throw new RuntimeException(e); } } });
            SystemClock.sleep(1500);
            runOnMainSync(shutter);
            long start=SystemClock.elapsedRealtime();
            AimGuide g=(AimGuide)field("aim").get(a);
            Field now=AimGuide.class.getDeclaredField("now"); now.setAccessible(true);
            StringBuilder times=new StringBuilder();
            int seen=0;
            long aimed=0;
            while (seen<photos && SystemClock.elapsedRealtime()-start<60000) {
                AimGuide.View v=g.view;
                if (v.count>seen) { seen=v.count; times.append(" photo ").append(seen).append(" at ").append(SystemClock.elapsedRealtime()-start).append(aimed>0 ? " ("+(SystemClock.elapsedRealtime()-aimed)+" after aiming)" : ""); aimed=0; }
                if (v.count<photos && v.dots>0 && v.state==AimGuide.TURN) {
                    float x=v.x[side>0 ? v.dots-1 : 0];
                    if (Math.abs(x)>.004f) synchronized (g) { now.set(g,Stitch.times(Stitch.small(0,Math.max(-.012,Math.min(.012,x*.9)),0),(double[])now.get(g))); }
                } else if (v.state==AimGuide.HOLD && aimed==0) aimed=SystemClock.elapsedRealtime();
                SystemClock.sleep(20);
            }
            results.putString("taken",seen+" photos"+times);
            runOnMainSync(shutter);
            Field joining=field("joining");
            SystemClock.sleep(2500);
            long from=SystemClock.elapsedRealtime();
            while (joining.getBoolean(a) && SystemClock.elapsedRealtime()-from<60000) SystemClock.sleep(200);
            SystemClock.sleep(500);
            int n=0;
            for (String s:new java.util.TreeSet<String>(java.util.Arrays.asList(album.list()))) if (!before.contains(s) && s.endsWith(".jpg")) {
                File f=new File(album,s);
                BitmapFactory.Options o=new BitmapFactory.Options();
                o.inSampleSize=16;
                Bitmap b=BitmapFactory.decodeFile(f.getPath(),o);
                int[] px=new int[b.getWidth()*b.getHeight()];
                b.getPixels(px,0,b.getWidth(),0,0,b.getWidth(),b.getHeight());
                long red=0,green=0,blue=0;
                for (int p:px) { red+=p>>16&255; green+=p>>8&255; blue+=p&255; }
                results.putString("file"+(++n),s+" "+16*b.getWidth()+"x"+16*b.getHeight()+String.format(java.util.Locale.US," mean %.1f %.1f %.1f",red/(double)px.length,green/(double)px.length,blue/(double)px.length)+" "+f.length()/1024+" KB");
                android.media.ExifInterface x=new android.media.ExifInterface(f.getPath());
                results.putString("details"+n,"turned "+x.getAttribute("Orientation")+" time "+x.getAttribute("DateTime")+" exposure "+x.getAttribute("ExposureTime")+" iso "+x.getAttribute("ISOSpeedRatings")+" model "+x.getAttribute("Model"));
            }
            runOnMainSync(new Runnable() { public void run() { try { drive.setInt(main,wasDrive); mode.invoke(main,was); } catch (Exception e) { throw new RuntimeException(e); } } });
        } catch (Throwable e) { results.putString("failure",android.util.Log.getStackTraceString(e)); }
        if (a!=null && !before.isEmpty()) {
            File album=MediaIndex.folder(getTargetContext());
            for (String s:album.list()) if (!before.contains(s) && s.endsWith(".jpg")) {
                File f=new File(album,s);
                ImageProcessor.getThumbCacheFile(f).delete();
                getTargetContext().getContentResolver().delete(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,"_data=?",new String[]{f.getPath()});
                f.delete();
            }
            a.finish();
        }
        finish(results.containsKey("failure") ? 0 : -1,results);
    }
}
