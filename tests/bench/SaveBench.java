package com.ecam.gc100;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.File;
import java.security.MessageDigest;

/** Run inside Studio with the lens closed. Only the cache copy is replaced. */
public final class SaveBench extends Instrumentation {
    private String source;
    @Override public void onCreate(Bundle args) {
        source=args.getString("source");
        start();
    }
    private static String digest(File file) throws Exception {
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(ImageProcessor.readFile(file));
        StringBuilder out=new StringBuilder();
        for(byte b:hash) out.append(String.format("%02x",b&255));
        return out.toString();
    }
    @Override public void onStart() {
        Bundle results=new Bundle();
        File temp=null;
        try {
            Context ctx=getTargetContext();
            byte[] jpeg=ImageProcessor.readFile(new File(source));
            if (ParallelJpeg.open(jpeg)==null) throw new IllegalArgumentException("Use a GC100 Quick JPEG");
            temp=File.createTempFile("bench-", ".jpg",ctx.getCacheDir());
            ImageProcessor.PREPARE_SAVE.run();
            for(int i=0;i<7;i++) {
                int look=(i%2==0)?FilmLooks.LOOK_VELVIA:FilmLooks.LOOK_800T;
                long start=SystemClock.elapsedRealtime();
                if(!ImageProcessor.processJpegBytesFast(ctx,jpeg,temp,look,2,1,1f,0,null,true,false,
                        null,true,0,null,null,3200)) throw new Exception("Save failed");
                long elapsed=SystemClock.elapsedRealtime()-start;
                String key="run"+i;
                results.putString(key,look+" "+elapsed+" "+temp.length()+" "+digest(temp)+" "+digest(ImageProcessor.getThumbCacheFile(temp)));
            }
        } catch(Throwable e) {
            results.putString("failure",android.util.Log.getStackTraceString(e));
        } finally {
            if(temp!=null) {
                ImageProcessor.getThumbCacheFile(temp).delete();
                temp.delete();
            }
        }
        finish(results.containsKey("failure") ? 0 : -1,results);
    }
}
