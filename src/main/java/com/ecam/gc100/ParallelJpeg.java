package com.ecam.gc100;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.Log;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;

/** GC100 16MP only. Bound working memory independently of the final JPEG size. */
final class ParallelJpeg {
    private static final String TAG="GC100Proc";
    private static final int WIDTH=4608, HEIGHT=3456, ROWS=144, INTERVALS=HEIGHT/ROWS;
    private static final int WORKERS=4;
    static native int postview(byte[] data,Bitmap dest);
    /** Fixed ISP message: 1 raises the stabilizer interrupt, 2 repeats a preview transfer request, 3 to 6 restart the viewfinder. Returns 1 when sent. */
    static native int isp(int which);
    /** Occupies the ISP bus with one harmless read of this many bytes. Returns 2 when done. */
    static native int ispHold(int bytes);
    /** Bit 0 while ispHold occupies the bus, bit 1 while ispAsk waits for it. */
    static native int ispState();
    /** Waits for ispHold to begin, then for waitMicros, and requests register 0B:00 without collecting the answer. Returns 1 when sent. */
    static native int ispAsk(int waitMicros);
    private static native int offsets(byte[] src,int[] ranges);
    private static native int analyze(byte[] jpeg,int length,int[] info);
    private static native int join(byte[] jpeg,int length,int[] info,int[] carry,byte[] out,boolean last);
    private static boolean loaded, disabled;

    static synchronized boolean available() {
        if (disabled) return false;
        if (!loaded) {
            try { System.loadLibrary("ecam"); loaded=true; }
            catch (LinkageError err) {
                disabled=true;
                Log.w(TAG,"Optional JPEG library unavailable",err);
                return false;
            }
        }
        return headroom()>28;
    }

    static long headroom() {
        Runtime r=Runtime.getRuntime();
        return (r.maxMemory()-r.totalMemory()+r.freeMemory())>>20;
    }

    // Workers own one private strip
    // each. Drain all submitted tasks before a retry, even after interruption.
    private abstract static class Tile implements Runnable {
        Bitmap bitmap;
        FutureTask<Void> task;
        void submit(ExecutorService pool) {
            FutureTask<Void> next=new FutureTask<Void>(this,null);
            pool.execute(next);
            task=next;
        }
        void await() throws Exception {
            task.get();
            task=null;
        }
        void close() {
            boolean interrupted=false;
            while (task!=null) {
                try { await(); }
                catch (InterruptedException ex) { interrupted=true; }
                catch (Exception ex) { break; }
            }

            if (bitmap!=null) bitmap.recycle();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static native int grade(Bitmap tile,int[] config,int[] seeds,int startY,int[] cube,byte[] noise);

    /** Match the original four bands and 128-row grain resets, even inside a tile. */
    static final class Recipe {
        final int[] config=new int[774], seeds=new int[HEIGHT];
        final int look,grain,tone,keep,bwTint;
        final int[] push, cube;
        final byte[] noise;
        volatile Bitmap halationMap;
        Recipe(int look,int grain,int tone,int[] push,int keep) {
            this(look,grain,tone,push,keep,0);
        }
        Recipe(int look,int grain,int tone,int[] push,int keep,int bwTint) {
            this.look=look; this.grain=grain; this.tone=tone; this.push=push; this.keep=keep; this.bwTint=bwTint;
            cube=FilmCube.uses(look)?FilmCube.table(look,tone):null;
            noise=cube!=null?FilmCube.noise:null;
            StripGrader.configure(config,WIDTH,look,grain,tone,push,keep,bwTint);
            int mul=1, add=0;
            for (int i=0;i<WIDTH;i++) { mul*=1664525; add=add*1664525+1013904223; }
            for (int start=0;start<HEIGHT;start+=864) {
                int seed=0;
                for (int y=start;y<start+864;y++) {
                    if ((y-start)%128==0) seed=FilmLooks.grainSeed(look,y);
                    seeds[y]=seed;
                    seed=seed*mul+add;
                }
            }
        }
        void preview(Bitmap small) {
            if (FilmLooks.hasHalation(look) && halationMap == null) {
                halationMap = FilmLooks.buildHalationMap(small, look);
            }
            // Match reduced-size JPEG grain at review scale. Keep the worker
            // parameters immutable for the full-resolution encoder.
            int[] display=config;
            if (config[3]>0) {
                display=config.clone();
                display[3]=Math.max(1,Math.round(config[3]*(FilmCube.uses(look)?0.52f:0.36f)));
            }
            if (grade(small,display,seeds,0,cube,noise)==0) throw new IllegalStateException("Preview grade");
            if (halationMap != null) FilmLooks.applyHalationToBitmap(small, 0, small.getHeight(), halationMap);
        }
        void apply(Bitmap tile,int y) {
            int[] check=null;
            if (y==0) {
                check=new int[WIDTH];
                tile.getPixels(check,0,WIDTH,0,0,WIDTH,1);
                FilmLooks.applyRecipeBand(check,WIDTH,1,0,look,grain,tone,push,keep,bwTint);
            }
            if (grade(tile,config,seeds,y,cube,noise)==0) throw new IllegalStateException("Cannot grade tile");
            if (check!=null) {
                int[] actual=new int[WIDTH];
                tile.getPixels(actual,0,WIDTH,0,0,WIDTH,1);
                if (!java.util.Arrays.equals(check,actual)) throw new IllegalStateException("Native recipe mismatch");
            }
            Bitmap hm = halationMap;
            if (hm != null) FilmLooks.applyHalationToBitmap(tile, y, HEIGHT, hm);
        }
        void close() {
            Bitmap hm = halationMap;
            halationMap = null;
            if (hm != null && !hm.isRecycled()) hm.recycle();
        }
    }

    static final class Frame {
        final byte[] jpeg;
        final int[] ranges=new int[INTERVALS+2];
        int maxTile;
        Frame(byte[] jpeg) { this.jpeg=jpeg; }
        int capacity(int step) {
            int size=0;
            for (int i=1;i<=INTERVALS;i+=step)
                size=Math.max(size,ranges[i+step]-ranges[i]+ranges[1]+2);
            return size;
        }
        Bitmap read(byte[] data,int index,int step,int sample,Bitmap.Config config,Bitmap reuse) {
            int from=ranges[index+1], to=ranges[index+step+1];
            if (index+step<INTERVALS) to-=2;
            int end=ranges[1]+to-from;
            System.arraycopy(jpeg,0,data,0,ranges[1]);
            int lines=ROWS*step;
            data[ranges[0]]=(byte)(lines>>>8);
            data[ranges[0]+1]=(byte)lines;
            System.arraycopy(jpeg,from,data,ranges[1],to-from);
            data[end]=-1; data[end+1]=(byte)217;
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inMutable=true;
            opts.inSampleSize=sample;
            opts.inBitmap=reuse;
            opts.inPreferredConfig=config;
            Bitmap b=BitmapFactory.decodeByteArray(data,0,end+2,opts);
            if (b==null || b.getWidth()!=WIDTH/sample || b.getHeight()!=lines/sample ||
                    b.getConfig()!=config) throw new IllegalStateException("Decode tile");
            return b;
        }
        Bitmap preview(ExecutorService pool,boolean graded) {
            final int step=INTERVALS/WORKERS;
            final int size=capacity(step);
            if (size>3*1024*1024) return null;
            final Bitmap.Config config=graded?Bitmap.Config.ARGB_8888:Bitmap.Config.RGB_565;
            Tile[] jobs=new Tile[WORKERS];
            Bitmap small=null;
            try {
                for (int i=0;i<WORKERS;i++) {
                    final int index=i*step;
                    jobs[i]=new Tile() {
                        @Override public void run() {
                            bitmap=read(new byte[size],index,step,8,config,null);
                        }
                    };
                    jobs[i].submit(pool);
                }
                int w=graded?288:576,h=graded?54:108;
                small=Bitmap.createBitmap(w,h*WORKERS,config);
                Canvas c=new Canvas(small);
                android.graphics.Paint filter=new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
                for (int i=0;i<WORKERS;i++) {
                    jobs[i].await();
                    c.drawBitmap(jobs[i].bitmap,null,new Rect(0,i*h,w,(i+1)*h),graded?filter:null);
                }
                Bitmap result=small;
                small=null;
                return result;
            } catch (Throwable err) {
                Log.w(TAG,"Preview fallback",err);
                return null;
            } finally {
                for (Tile t:jobs) if (t!=null) t.close();
                if (small!=null) small.recycle();
            }
        }
    }

    static Frame open(byte[] jpeg) {
        if (headroom()<48) release();
        if (!available()) return null;
        try {
            Frame frame=new Frame(jpeg);
            if (offsets(jpeg,frame.ranges)==0) return null;
            frame.maxTile=frame.capacity(1);
            return frame.maxTile<=1048576 ? frame : null;
        } catch (Throwable err) {
            Log.w(TAG,"Platform decode",err);
            return null;
        }
    }

    private static final class Buffer extends OutputStream {
        final byte[] bytes=new byte[1536*1024];
        int size;
        @Override public void write(int v) throws IOException {
            if (size==bytes.length) throw new IOException("Tile overflow");
            bytes[size++]=(byte)v;
        }
        @Override public void write(byte[] b,int off,int n) throws IOException {
            if (n>bytes.length-size) throw new IOException("Tile overflow");
            System.arraycopy(b,off,bytes,size,n);
            size+=n;
        }
    }
    private static native int pattern(Bitmap bitmap);
    private static native int fast(Bitmap bitmap,byte[] header,byte[] output,int[] meta);
    private static final class Profile {
        final byte[] header;
        final int heightOffset;
        Profile(Buffer data,int[] info) {
            header=new byte[info[0]];
            System.arraycopy(data.bytes,0,header,0,header.length);
            heightOffset=info[1];
        }
    }
    private static volatile Profile profile;
    private static volatile boolean incompatible;

    private static final class Encoder extends Tile {
        final Buffer data=new Buffer();
        final int[] info=new int[15];
        Recipe recipe;
        Frame frame;
        byte[] input;
        int y;
        long decodeMs,gradeMs,compressMs;
        @Override public void run() {
            if (input==null || input.length<frame.maxTile) input=new byte[Math.max(512*1024,frame.maxTile)];
            long t=android.os.SystemClock.elapsedRealtime();
            bitmap=frame.read(input,y/ROWS,1,1,Bitmap.Config.ARGB_8888,bitmap);
            long d=android.os.SystemClock.elapsedRealtime();
            recipe.apply(bitmap,y);
            long g=android.os.SystemClock.elapsedRealtime();
            compress();
            decodeMs=d-t; gradeMs=g-d; compressMs=android.os.SystemClock.elapsedRealtime()-g;
        }
        void compress() {
            Profile verified=profile;
            if (verified!=null) {
                info[1]=verified.heightOffset;
                data.size=fast(bitmap,verified.header,data.bytes,info);
                if (data.size<=0) throw new IllegalStateException("Accelerated JPEG failed");
            } else {
                data.size=0;
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG,94,data)) throw new IllegalStateException("Compress");
                if (analyze(data.bytes,data.size,info)==0)
                    throw new IllegalStateException("Unexpected JPEG layout, size "+data.size);
                if (y==0 && !incompatible) {
                    Profile test=new Profile(data,info);
                    byte[] candidate=new byte[data.size+64];
                    int[] details=info.clone();
                    int n=fast(bitmap,test.header,candidate,details);
                    int i=0;
                    while (i<n && i<data.size && data.bytes[i]==candidate[i]) i++;
                    if (i==data.size && n==i && java.util.Arrays.equals(details,info)) {
                        profile=test;
                        Log.i(TAG,"Encoder verified bytes="+n);
                    } else {
                        incompatible=true;
                        Log.w(TAG,"Encoder mismatch at "+i+" native="+n+" platform="+data.size+
                                " nativeDC="+java.util.Arrays.toString(details)+" platformDC="+java.util.Arrays.toString(info));
                    }
                }
            }
        }
    }

    // No JPEG, activity or recipe references survive the call. Reuse buffers
    // only during a shooting sequence, releasing them on idle or memory pressure.
    private static final android.os.Handler idle=new android.os.Handler(android.os.Looper.getMainLooper());
    private static Encoder[] cache;
    private static final Runnable trim=new Runnable() {
        public void run() { release(); }
    };
    static synchronized void release() {
        if (cache!=null) for (Encoder e:cache) if (e!=null) e.close();
        cache=null;
    }
    private static synchronized Encoder[] borrow() {
        idle.removeCallbacks(trim);
        long mb=headroom();
        if (mb<48) { release(); return new Encoder[2]; }
        if (mb<96 && cache==null) return new Encoder[5];
        Encoder[] result=cache;
        cache=null;
        if (result!=null && result.length<WORKERS+2 && mb>=96)
            return java.util.Arrays.copyOf(result,WORKERS+2);
        return result==null ? new Encoder[WORKERS+2] : result;
    }
    private static synchronized void retain(Encoder[] slots) {
        release();
        cache=slots;
        idle.postDelayed(trim,15000);
    }

    // Called on the serial save executor during 16MP readout. Never block
    // the camera thread, and never depend on preparation to take a photo.
    static void prepare() {
        if (!available() || headroom()<112) return;
        synchronized (ParallelJpeg.class) { if (cache!=null) return; }
        long start=android.os.SystemClock.elapsedRealtime();
        Encoder[] slots=borrow();
        try {
            for (int i=0;i<slots.length;i++) {
                Encoder e=slots[i]=new Encoder();
                e.input=new byte[512*1024];
                e.bitmap=Bitmap.createBitmap(WIDTH,ROWS,Bitmap.Config.ARGB_8888);
                e.bitmap.setHasAlpha(false);
                if (i==0 && profile==null && !incompatible && pattern(e.bitmap)!=0) e.compress();
            }
            retain(slots);
            slots=null;
            Log.i(TAG,"Prepared save buffers in "+(android.os.SystemClock.elapsedRealtime()-start)+"ms");
        } catch (Throwable err) {
            Log.w(TAG,"Skipping codec preparation",err);
        } finally {
            if (slots!=null) for (Encoder e:slots) if (e!=null) e.close();
        }
    }

    static void encode(Frame frame,Bitmap sidecar,Recipe recipe,OutputStream dest,ExecutorService pool) throws Exception {
        Canvas thumb=new Canvas(sidecar);
        android.graphics.Paint filter=new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        Encoder[] slots=borrow();
        boolean ok=false;
        long dec=0,grade=0,compress=0,joining=0;
        try {
            int[] carry=new int[5];
            byte[] out=new byte[2*1024*1024], header=null;
            int count=HEIGHT/ROWS;
            for (int i=0;i<count+slots.length;i++) {
                int slot=i%slots.length;
                Encoder e=slots[slot];
                if (e==null) slots[slot]=e=new Encoder();
                if (i>=slots.length) {
                    e.await();
                    dec+=e.decodeMs; grade+=e.gradeMs; compress+=e.compressMs;
                    int top=(i-slots.length)*20;
                    thumb.drawBitmap(e.bitmap,null,new Rect(0,top,640,top+20),filter);
                    byte[] b=e.data.bytes;
                    if (header==null) {
                        header=new byte[e.info[0]];
                        System.arraycopy(b,0,header,0,header.length);
                        int h=e.info[1];
                        dest.write(header,0,h);
                        dest.write(HEIGHT>>>8);
                        dest.write(HEIGHT&255);
                        dest.write(header,h+2,header.length-h-2);
                    } else {
                        if (header.length!=e.info[0]) throw new IOException("Header length");
                        for (int j=0;j<header.length;j++)
                            if (header[j]!=b[j]) throw new IOException("Inconsistent JPEG tables");
                    }
                    long start=android.os.SystemClock.elapsedRealtime();
                    int n=join(b,e.data.size,e.info,carry,out,i==count+slots.length-1);
                    joining+=android.os.SystemClock.elapsedRealtime()-start;
                    if (n<=0) throw new IOException("JPEG join failed");
                    dest.write(out,0,n);
                }
                if (i<count) {
                    e.y=i*ROWS;
                    e.frame=frame;
                    e.recipe=recipe;
                    e.submit(pool);
                }
            }
            dest.write(255);
            dest.write(217);
            Log.i(TAG,"worker sums slots="+slots.length+" native="+(profile!=null)+" decode="+dec+" grade="+grade+" compress="+compress+" serialJoin="+joining);
            ok=true;
        } finally {
            for (Encoder e:slots) if (e!=null) {
                if (!ok) e.close();
                e.frame=null;
                e.recipe=null;
            }
            if (ok && slots.length>2) retain(slots);
            else if (ok) for (Encoder e:slots) e.close();
        }
    }
}
