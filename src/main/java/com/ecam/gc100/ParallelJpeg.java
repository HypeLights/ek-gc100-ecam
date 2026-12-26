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
    /** Occupies the bus between two times in microseconds, without their top bits. Returns how late it ended, or -100000000. */
    static native int ispHoldUntil(int from,int to);
    /** Waits for the kernel to receive the next viewfinder frame. Returns when, in microseconds without the top bits, or -1 if unknown. */
    static native int frameDone(int limitMillis);
    /** Bit 0 while ispHold occupies the bus, bit 1 while ispAsk waits for it. */
    static native int ispState();
    /** Waits for ispHold to begin, then for waitMicros, and requests register 0B:00 without collecting the answer. Returns 1 when sent. */
    static native int ispAsk(int waitMicros);
    /** Bounds of the 24 strips, then of the 432 unit rows. Zero for any other layout. */
    private static native int offsets(byte[] src,int[] ranges);
    /** Decodes, grades and encodes one strip in a single pass. Zero means the older route must do it. */
    private static native int develop(byte[] jpeg,int[] ranges,int strip,int[] config,int[] seeds,int[] cube,byte[] noise,
            byte[] header,byte[] out,int[] meta,int[] small,int[] check,int[] guide,int strength);
    private static native int colorSourcePixels(int[] rgb);
    private static native int colorGuide(int[] source,int[] guide,int start,int end);

    private static native int sampleGuide(byte[] jpeg,int[] ranges,int[] rgb,int start,int end);

    // Separate passes with a barrier. The second pass needs neighboring rows.
    private static boolean guidePass(ExecutorService pool,final Frame frame,final int[] source,final int[] guide) {
        if (frame==null && colorSourcePixels(source)==0) return false;
        Tile[] jobs=new Tile[WORKERS];
        try {
            for (int i=0;i<WORKERS;i++) {
                final int start=i*SMALL_H/WORKERS,end=(i+1)*SMALL_H/WORKERS;
                jobs[i]=new Tile() {
                    @Override public void run() {
                        int ok=frame==null ? colorGuide(source,guide,start,end)
                                : sampleGuide(frame.jpeg,frame.ranges,source,start,end);
                        if (ok==0) throw new IllegalStateException("Guide");
                    }
                };
                jobs[i].submit(pool);
            }
            for (Tile job:jobs) job.await();
            return true;
        } catch (Exception e) {
            Log.w(TAG,"Retrying guide",e);
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            for (Tile job:jobs) if (job!=null) job.close();
        }
        return frame==null && colorGuide(source,guide,0,SMALL_H)!=0;
    }
    private static native int cleanTile(Bitmap tile,int y,int[] guide,int strength);
    private static native int level(byte[] jpeg,int[] ranges);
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

    private static native int packCube(int[] source,int[] packed);
    // FilmCube tables are immutable. Keep just the last expanded table.
    private static int[] lastCube,lastPacked;
    private static synchronized int[] packed(int[] cube) {
        if (cube==null) return null;
        if (cube!=lastCube) {
            int[] table=new int[4096*8*4];
            if (packCube(cube,table)==0) throw new IllegalStateException("Film table");
            lastPacked=table;
            lastCube=cube;
        }
        return lastPacked;
    }

    /** Match the original four bands and 128-row grain resets, even inside a tile. */
    static final class Recipe {
        final int[] config=new int[774], seeds=new int[HEIGHT];
        final int look,grain,tone,keep,bwTint;
        final int[] push, cube, fullCube;
        final byte[] noise;
        volatile Bitmap halationMap;
        int[] guide;
        Guide scratch;
        int strength;
        void prepareGuide(Frame frame,ExecutorService pool,int iso) {
            if (iso<800 || headroom()<48) return;
            try {
                scratch=borrowGuide();
                if (!scratch.read(frame,pool)) return;
                if (!guidePass(pool,null,scratch.rgb,scratch.map)) return;
                strength=iso>=3200 ? 124 : iso>=1600 ? 108 : 80;
                guide=scratch.map;
                if (FilmLooks.hasHalation(look)) halationMap=FilmLooks.buildHalationMap(scratch.small,look);
            } catch (OutOfMemoryError e) {
                Log.w(TAG,"Skipping extra color cleanup under memory pressure");
            }
        }
        Recipe(int look,int grain,int tone,int[] push,int keep) {
            this(look,grain,tone,push,keep,0);
        }
        Recipe(int look,int grain,int tone,int[] push,int keep,int bwTint) {
            this.look=look; this.grain=grain; this.tone=tone; this.push=push; this.keep=keep; this.bwTint=bwTint;
            cube=FilmCube.uses(look)?FilmCube.table(look,tone):null;
            fullCube=packed(cube);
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
        // The one-pass encoder overwrites every pixel after guide use ends.
        Bitmap reusableThumb() { return guide==null ? null : scratch.small; }

        Bitmap corner(Frame frame,ExecutorService pool) {
            if (guide==null) return frame.preview(pool,true);
            // Same 2:1 bilinear reduction as Frame.preview, without a second decode.
            return Bitmap.createScaledBitmap(scratch.small,288,216,true);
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
            if (guide!=null && cleanTile(tile,y,guide,strength)==0)
                throw new IllegalStateException("Cannot clean tile");
            int[] check=null;
            if (y==0) {
                check=new int[WIDTH];
                tile.getPixels(check,0,WIDTH,0,0,WIDTH,1);
                FilmLooks.applyRecipeBand(check,WIDTH,1,0,look,grain,tone,push,keep,bwTint);
            }
            if (grade(tile,config,seeds,y,fullCube,noise)==0) throw new IllegalStateException("Cannot grade tile");
            if (check!=null) {
                int[] actual=new int[WIDTH];
                tile.getPixels(actual,0,WIDTH,0,0,WIDTH,1);
                if (!java.util.Arrays.equals(check,actual)) throw new IllegalStateException("Native recipe mismatch");
            }
            Bitmap hm = halationMap;
            if (hm != null) FilmLooks.applyHalationToBitmap(tile, y, HEIGHT, hm);
        }
        /** Compares the native colors of the first row with the Java recipe. First row before, then after. */
        void verify(int[] rows) {
            int[] want=java.util.Arrays.copyOf(rows,WIDTH);
            FilmLooks.applyRecipeBand(want,WIDTH,1,0,look,grain,tone,push,keep,bwTint);
            for (int i=0;i<WIDTH;i++) if (want[i]!=rows[WIDTH+i]) throw new IllegalStateException("Native recipe mismatch");
        }
        void close() {
            Bitmap hm = halationMap;
            halationMap = null;
            guide=null;
            if (scratch!=null) retainGuide(scratch);
            scratch=null;
            if (hm != null && !hm.isRecycled()) hm.recycle();
        }
    }

    /** A film recipe for a picture of any size. The glow is left to the caller. */
    static Panorama.Film film(int look,int grain,int tone,int tint,float gain,int rows) {
        Recipe r=new Recipe(look,grain,tone,ImageProcessor.pushes(gain) ? ImageProcessor.buildFilmicPushLut(gain) : null,ImageProcessor.chromaKeep(gain),tint);
        Panorama.Film f=new Panorama.Film();
        f.config=r.config;
        f.cube=r.fullCube;
        f.noise=r.noise;
        f.seeds=new int[rows];
        for (int y=0;y<rows;y++) f.seeds[y]=r.seeds[y%HEIGHT];
        return f;
    }

    static final class Frame {
        final byte[] jpeg;
        final int[] ranges=new int[INTERVALS+2+HEIGHT/8+1];
        int maxTile;
        volatile boolean onePass=true;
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
            return preview(pool,graded,null);
        }
        Bitmap preview(ExecutorService pool,boolean graded,final Guide scratch) {
            final int step=INTERVALS/WORKERS;
            final int size=capacity(step);
            if (size>3*1024*1024) return null;
            final Bitmap.Config config=graded || scratch!=null ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
            Tile[] jobs=new Tile[WORKERS];
            Bitmap small=null;
            try {
                for (int i=0;i<WORKERS;i++) {
                    final int index=i*step;
                    final byte[] input=scratch==null ? null : scratch.input(i,size);
                    jobs[i]=new Tile() {
                        @Override public void run() {
                            bitmap=read(input==null ? new byte[size] : input,index,step,8,config,null);
                        }
                    };
                    jobs[i].submit(pool);
                }
                int w=graded?288:576,h=graded?54:108;
                small=scratch==null ? Bitmap.createBitmap(w,h*WORKERS,config) : scratch.small;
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
                if (small!=null && scratch==null) small.recycle();
            }
        }
    }

    /** Width and height of the small copy that a one-pass encode leaves in its sidecar. */
    static final int SMALL_W=WIDTH/8, SMALL_H=HEIGHT/8;

    /** One pass needs the device's own JPEG header, learned in prepare(), and no light spreading between pixels. */
    static boolean onePass(Frame frame,Recipe recipe) {
        return profile!=null && frame.onePass && !FilmLooks.hasHalation(recipe.look);
    }

    /** Mean brightness, 0 to 255, or -1. Takes about 15 ms. */
    static double brightness(byte[] jpeg) {
        Frame frame=open(jpeg);
        int level=frame==null ? -1 : level(jpeg,frame.ranges);
        return level<0 ? -1 : level/16.0;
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
        int[] small;
        byte[] joined;
        boolean direct;
        long decodeMs,gradeMs,compressMs;
        @Override public void run() {
            direct=onePass(frame,recipe) && develop();
            if (!direct) unpack();
        }
        private boolean develop() {
            long t=android.os.SystemClock.elapsedRealtime();
            if (small==null) small=new int[SMALL_W*ROWS/8];
            int[] check=y==0 ? new int[2*WIDTH] : null;
            Profile verified=profile;
            info[1]=verified.heightOffset;
            data.size=ParallelJpeg.develop(frame.jpeg,frame.ranges,y/ROWS,recipe.config,recipe.seeds,recipe.fullCube,recipe.noise,
                    verified.header,data.bytes,info,small,check,recipe.guide,recipe.strength);
            if (data.size<=0) {
                if (frame.onePass) Log.w(TAG,"One pass failed at row "+y);
                frame.onePass=false;
                return false;
            }
            if (check!=null) recipe.verify(check);
            decodeMs=gradeMs=0; compressMs=android.os.SystemClock.elapsedRealtime()-t;
            return true;
        }
        private void unpack() {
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
    // Exclusive until all strips finish. Never keep frame or recipe references.
    private static final class Guide {
        final int[] rgb=new int[SMALL_W*SMALL_H],map=new int[rgb.length];
        final Bitmap small=Bitmap.createBitmap(SMALL_W,SMALL_H,Bitmap.Config.ARGB_8888);
        final byte[][] inputs=new byte[WORKERS][];
        byte[] input(int i,int size) {
            // Don't retain unusually large input tiles across a sequence.
            if (size>1536*1024) return null;
            if (inputs[i]==null || inputs[i].length<size)
                inputs[i]=new byte[(size+262143)&~262143];
            return inputs[i];
        }
        boolean read(Frame frame,ExecutorService pool) {
            if (guidePass(pool,frame,rgb,null)) {
                small.setPixels(rgb,0,SMALL_W,0,0,SMALL_W,SMALL_H);
                return true;
            }
            if (frame.preview(pool,false,this)==null) return false;
            small.getPixels(rgb,0,SMALL_W,0,0,SMALL_W,SMALL_H);
            return true;
        }
    }
    private static Guide guideCache;
    private static Guide borrowGuide() {
        synchronized (ParallelJpeg.class) {
            Guide old=guideCache;
            guideCache=null;
            if (old!=null) return old;
        }
        return new Guide();
    }
    private static synchronized void retainGuide(Guide guide) {
        if (guideCache==null && headroom()>80) {
            guideCache=guide;
            idle.removeCallbacks(trim);
            idle.postDelayed(trim,RETAIN_MS);
        } else guide.small.recycle();
    }
    private static Encoder[] cache;
    // Cover composition and the first press without keeping buffers through idle.
    private static final int RETAIN_MS=60000;
    private static final Runnable trim=new Runnable() {
        public void run() { release(); }
    };
    static synchronized void release() {
        if (guideCache!=null) guideCache.small.recycle();
        guideCache=null;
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
        idle.postDelayed(trim,RETAIN_MS);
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
                if (i==0) e.joined=new byte[2*1024*1024];
                e.small=new int[SMALL_W*ROWS/8];
                if (profile!=null) continue;
                e.input=new byte[512*1024];
                e.bitmap=Bitmap.createBitmap(WIDTH,ROWS,Bitmap.Config.ARGB_8888);
                e.bitmap.setHasAlpha(false);
                if (i==0 && !incompatible && pattern(e.bitmap)!=0) e.compress();
                if (profile!=null) { e.bitmap.recycle(); e.bitmap=null; e.input=null; } // One pass needs neither.
            }
            retain(slots);
            slots=null;
            if (headroom()>112) {
                Guide guide=borrowGuide();
                retainGuide(guide);
            }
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
            if (slots[0]==null) slots[0]=new Encoder();
            if (slots[0].joined==null) slots[0].joined=new byte[2*1024*1024];
            byte[] out=slots[0].joined, header=null;
            int count=HEIGHT/ROWS;
            for (int i=0;i<count+slots.length;i++) {
                int slot=i%slots.length;
                Encoder e=slots[slot];
                if (e==null) slots[slot]=e=new Encoder();
                if (i>=slots.length) {
                    e.await();
                    dec+=e.decodeMs; grade+=e.gradeMs; compress+=e.compressMs;
                    int part=sidecar.getHeight()/count,top=(i-slots.length)*part;
                    if (!e.direct) thumb.drawBitmap(e.bitmap,null,new Rect(0,top,sidecar.getWidth(),top+part),filter);
                    else sidecar.setPixels(e.small,0,SMALL_W,0,top,SMALL_W,part);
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
            Log.i(TAG,"worker sums onePass="+onePass(frame,recipe)+" slots="+slots.length+" native="+(profile!=null)+" decode="+dec+" grade="+grade+" compress="+compress+" serialJoin="+joining);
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
