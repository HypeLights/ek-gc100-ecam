package com.ecam.gc100;

import android.app.Instrumentation;
import android.os.Bundle;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;

/**
 * Joins photos from a folder inside Studio, with the lens closed and the app's own code. The folder has
 * 1.jpg, 2.jpg and so on in the camera's layout, and turns.txt with "yaw pitch roll" for each, in degrees.
 * Arguments: source, look (a film number) and out. See check-stitch.py for making such photos.
 */
public final class PanoramaBench extends Instrumentation {
    private Bundle args;
    @Override public void onCreate(Bundle b) { args=b; start(); }

    private static void copy(File from,File to) throws Exception {
        FileInputStream in=new FileInputStream(from);
        FileOutputStream out=new FileOutputStream(to);
        byte[] b=new byte[65536];
        for (int n;(n=in.read(b))>0;) out.write(b,0,n);
        in.close(); out.close();
    }

    @Override public void onStart() {
        Bundle results=new Bundle();
        PanoramaJob job=null;
        try {
            if (!ParallelJpeg.available()) throw new Exception("No native library");
            File source=new File(args.getString("source"));
            int look=args.containsKey("look") ? Integer.parseInt(args.getString("look")) : FilmLooks.LOOK_800T;
            int iso=args.containsKey("iso") ? Integer.parseInt(args.getString("iso")) : 100;
            // Beside the album, so nothing of the user's is touched.
            job=new PanoramaJob(new File(source,"album"),"bench",look,1,1,0,iso,1f,Stitch.FOCAL,Stitch.BEND,1/60.0);
            BufferedReader r=new BufferedReader(new FileReader(new File(source,"turns.txt")));
            int n=0;
            for (String line;(line=r.readLine())!=null && line.trim().length()>0;) {
                String[] v=line.trim().split(" ");
                copy(new File(source,++n+".jpg"),job.next(Stitch.turn(Double.parseDouble(v[0]),Double.parseDouble(v[1]),Double.parseDouble(v[2]))));
            }
            r.close();
            job.seal();
            long before=ParallelJpeg.headroom(),from=android.os.SystemClock.elapsedRealtime();
            final long[] low={before};
            job.join(getTargetContext(),new PanoramaJob.Progress() {
                public void at(int percent) { low[0]=Math.min(low[0],ParallelJpeg.headroom()); }
            });
            results.putString("joined",n+" photos "+job.width+"x"+job.height+" in "+(android.os.SystemClock.elapsedRealtime()-from)+" ms, "
                    +job.out.length()/1024+" KB, heap "+before+" then "+low[0]+" MB free");
            if (args.containsKey("out")) copy(job.out,new File(args.getString("out")));
        } catch (Throwable e) { results.putString("failure",android.util.Log.getStackTraceString(e)); }
        if (job!=null) { job.discard(); job.out.delete(); ImageProcessor.getThumbCacheFile(job.out).delete(); }
        finish(results.containsKey("failure") ? 0 : -1,results);
    }
}
