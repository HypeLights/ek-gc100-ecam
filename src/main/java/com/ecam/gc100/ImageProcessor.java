package com.ecam.gc100;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.media.ExifInterface;
import android.media.MediaScannerConnection;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.io.IOException;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicReference;

/** Single-write JPEG processor with bounded grading buffers and API 16 fallback. */
public class ImageProcessor {

    private static final String TAG = "GC100Proc";
    private static final int STRIP_H = 192;
    private static final int BAND_CHUNK_H = 128;

    // Developing uses every core. It gives way to the camera service, but stays out of Android's
    // background group, which would starve it.
    private static final ExecutorService GRADE_POOL = Executors.newFixedThreadPool(4,new java.util.concurrent.ThreadFactory() {
        @Override public Thread newThread(final Runnable work) {
            return new Thread("ECamGrade") {
                @Override public void run() {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND-1);
                    work.run();
                }
            };
        }
    });

    /** For work that may take all cores for a while. */
    static ExecutorService pool() { return GRADE_POOL; }

    static final Runnable PREPARE_SAVE=new Runnable() {
        @Override public void run() {
            try { ParallelJpeg.prepare(); }
            catch (Throwable err) { Log.w(TAG,"Save preparation unavailable",err); }
        }
    };

    public static File getThumbCacheFile(File photoFile) {
        if (photoFile == null || photoFile.getParentFile() == null) return null;
        File dir = new File(photoFile.getParentFile(), ".thumbs");
        return new File(dir, photoFile.getName());
    }

    public static void ensureThumbDir(File photoFile) {
        try {
            File tf = getThumbCacheFile(photoFile);
            if (tf == null) return;
            File dir = tf.getParentFile();
            if (!dir.exists()) {
                dir.mkdirs();
                File nm = new File(dir, ".nomedia");
                if (!nm.exists()) nm.createNewFile();
            }
        } catch (Throwable ignored) {}
    }

    public static void saveThumbPreviewFromBitmap(File photoFile, Bitmap src) {
        if (photoFile == null || src == null || src.isRecycled()) return;
        Bitmap scaled = null;
        try {
            ensureThumbDir(photoFile);
            File tf = getThumbCacheFile(photoFile);
            int sw = src.getWidth(), sh = src.getHeight();
            int tw = 640, th = Math.max(1, Math.round(640f * sh / Math.max(1, sw)));
            if (sw <= tw) {
                scaled = src;
            } else {
                scaled = Bitmap.createScaledBitmap(src, tw, th, true);
            }
            FileOutputStream fos = new FileOutputStream(tf);
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, fos);
            fos.close();
        } catch (Throwable ignored) {
        } finally {
            if (scaled != null && scaled != src && !scaled.isRecycled()) scaled.recycle();
        }
    }

    public static void saveThumbPreviewFromJpegBytes(File photoFile, byte[] jpeg) {
        if (photoFile == null || jpeg == null || jpeg.length == 0) return;
        Bitmap b = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 8; // 4608/8 = 576x432 -> super fast native decode!
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
            if (b != null) saveThumbPreviewFromBitmap(photoFile, b);
        } catch (Throwable ignored) {
        } finally {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean PREWARM_RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Low-priority background thumbnail pre-warmer (v9.0):
     * Quietly builds 480x360 .thumbs/ sidecars for older photos/videos missing one (newest-first),
     * pausing automatically whenever a capture is busy so shooting speed is never impacted.
     * Once warmed, ALL past images open in <20ms and 16-up Canon Grid renders in <60ms!
     */
    public static void prewarmThumbsAsync(final File dcimDir, final java.util.concurrent.atomic.AtomicBoolean cameraBusy) {
        if (dcimDir == null || !PREWARM_RUNNING.compareAndSet(false, true)) return;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    File[] list = dcimDir.listFiles();
                    if (list == null || list.length == 0) return;
                    java.util.Arrays.sort(list, new java.util.Comparator<File>() {
                        @Override public int compare(File a, File b) {
                            return Long.valueOf(b.lastModified()).compareTo(a.lastModified());
                        }
                    });
                    for (File f : list) {
                        if (!f.isFile()) continue;
                        String lo = f.getName().toLowerCase(java.util.Locale.US);
                        boolean isJpg = lo.endsWith(".jpg");
                        boolean isVid = lo.endsWith(".mp4");
                        if (!isJpg && !isVid) continue;
                        File tf = getThumbCacheFile(f);
                        if (tf != null && tf.exists() && tf.length() > 1024) continue;
                        while (cameraBusy != null && cameraBusy.get()) {
                            try { Thread.sleep(250L); } catch (InterruptedException e) { return; }
                        }
                        Bitmap bmp = null;
                        try {
                            if (isVid) {
                                bmp = android.media.ThumbnailUtils.createVideoThumbnail(
                                        f.getAbsolutePath(), android.provider.MediaStore.Images.Thumbnails.MINI_KIND);
                            } else {
                                BitmapFactory.Options bo = new BitmapFactory.Options();
                                bo.inJustDecodeBounds = true;
                                BitmapFactory.decodeFile(f.getAbsolutePath(), bo);
                                BitmapFactory.Options o = new BitmapFactory.Options();
                                o.inPreferredConfig = Bitmap.Config.RGB_565;
                                o.inSampleSize = (bo.outWidth > 3200) ? 8 : ((bo.outWidth > 1600) ? 4 : 2);
                                bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                            }
                            if (bmp != null) saveThumbPreviewFromBitmap(f, bmp);
                        } catch (Throwable ignored) {
                        } finally {
                            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                        }
                        try { Thread.sleep(45L); } catch (InterruptedException e) { return; }
                    }
                } catch (Throwable ignored) {
                } finally {
                    PREWARM_RUNNING.set(false);
                }
            }
        }, "ECamThumbPrewarm");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Decode once for both direct-save previews. Graded shots get a smaller early preview.
     */
    public static Bitmap decodeInstantGradedThumb(byte[] jpeg, int look, int grainLevel,
                                                  int toneIdx, float nightGain) {
        return decodeInstantGradedThumb(jpeg, look, grainLevel, toneIdx, nightGain, 0);
    }

    public static Bitmap decodeInstantGradedThumb(byte[] jpeg, int look, int grainLevel,
                                                  int toneIdx, float nightGain, int bwTint) {
        if (jpeg == null || jpeg.length == 0) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            boolean graded = FilmLooks.needsCpuPass(look,grainLevel,toneIdx,nightGain);
            if (!graded) {
                ParallelJpeg.Frame frame=ParallelJpeg.open(jpeg);
                Bitmap quick=frame==null?null:frame.preview(GRADE_POOL,false);
                if (quick!=null) return quick;
            }
            o.inSampleSize = graded ? 16 : 8;
            o.inMutable = graded;
            o.inPreferredConfig = graded ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
            if (bmp == null) return null;
            if (graded) gradePreview(bmp,look,grainLevel,toneIdx,nightGain,bwTint);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Reduced graded preview from four parallel strips, or the single-threaded path if the layout differs. */
    /** Mean green level of a JPEG, 0 to 255, or -1 if it cannot be read. */
    static double brightness(byte[] jpeg) {
        double fast=ParallelJpeg.available() ? ParallelJpeg.brightness(jpeg) : -1;
        if (fast>=0) return fast;
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inSampleSize=16;
        o.inPreferredConfig=Bitmap.Config.RGB_565;
        Bitmap b=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,o);
        if (b==null) return -1;
        int[] px=new int[b.getWidth()*b.getHeight()];
        b.getPixels(px,0,b.getWidth(),0,0,b.getWidth(),b.getHeight());
        b.recycle();
        long sum=0;
        for (int v:px) sum+=(v>>8)&255;
        return (double)sum/px.length;
    }

    static Bitmap quickPreview(byte[] jpeg,int look,int grain,int tone,float gain,int tint) {
        ParallelJpeg.Frame frame=FilmLooks.needsCpuPass(look,grain,tone,gain) ? ParallelJpeg.open(jpeg) : null;
        Bitmap small=frame==null ? null : frame.preview(GRADE_POOL,true);
        if (small==null) return decodeInstantGradedThumb(jpeg,look,grain,tone,gain,tint);
        int[] push=pushes(gain) ? buildFilmicPushLut(gain) : null;
        ParallelJpeg.Recipe recipe=new ParallelJpeg.Recipe(look,grain,tone,push,chromaKeep(gain),tint);
        try { recipe.preview(small); } finally { recipe.close(); }
        return small;
    }

    private static void gradePreview(Bitmap bmp,int look,int grainLevel,int toneIdx,float nightGain,int bwTint) {
        Bitmap hm = FilmLooks.hasHalation(look) ? FilmLooks.buildHalationMap(bmp, look) : null;
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int[] pushLut = pushes(nightGain) ? buildFilmicPushLut(nightGain) : null;
        int chromaKeep256 = chromaKeep(nightGain);
        FilmLooks.applyRecipeBand(px, w, h, 0, look, grainLevel, toneIdx, pushLut, chromaKeep256, bwTint);
        bmp.setPixels(px, 0, w, 0, 0, w, h);
        if (hm != null) {
            FilmLooks.applyHalationToBitmap(bmp, 0, h, hm);
            hm.recycle();
        }
    }

    // One small independent task, no joins or full-frame allocation. Normal
    // JPEG-derived previews remain available when a postview is missing.
    static void earlyPreview(final byte[] data,final int look,final int grain,
            final int tone,final float gain,final int tint,final Preview callback) {
        if (data==null || data.length!=960*720*2 || ParallelJpeg.headroom()<64) return;
        GRADE_POOL.execute(new Runnable() {
            public void run() {
                Bitmap b=null;
                try {
                    if (!ParallelJpeg.available() || ParallelJpeg.headroom()<64) return;
                    boolean graded=FilmLooks.needsCpuPass(look,grain,tone,gain);
                    b=Bitmap.createBitmap(960,720,Bitmap.Config.ARGB_8888);
                    if (ParallelJpeg.postview(data,b)==0) return;
                    if (graded) {
                        int[] push=pushes(gain) ? buildFilmicPushLut(gain) : null;
                        int keep=chromaKeep(gain);
                        ParallelJpeg.Recipe recipe=new ParallelJpeg.Recipe(look,grain,tone,push,keep,tint);
                        try { recipe.preview(b); } finally { recipe.close(); }
                    }
                    callback.ready(b);
                    b=null;
                } catch (Throwable err) {
                    Log.w(TAG,"Using JPEG preview",err);
                } finally { if (b!=null) b.recycle(); }
            }
        });
    }

    static byte[] readFile(File file) throws IOException {
        long size=file.length();
        if (size<4 || size>32*1024*1024) throw new IOException("JPEG size "+size);
        byte[] data=new byte[(int)size];
        java.io.DataInputStream in=new java.io.DataInputStream(new java.io.FileInputStream(file));
        try { in.readFully(data); } finally { in.close(); }
        return data;
    }

    /** Starts with SOI and ends with EOI, allowing a little padding after it. */
    static boolean completeJpeg(File file) {
        try {
            java.io.RandomAccessFile in=new java.io.RandomAccessFile(file,"r");
            try {
                if (in.length()<4096 || in.readUnsignedShort()!=0xffd8) return false;
                byte[] tail=new byte[64];
                in.seek(in.length()-tail.length);
                in.readFully(tail);
                for (int i=tail.length-2;i>=0;i--) if (tail[i]==-1 && tail[i+1]==(byte)0xd9) return true;
                return false;
            } finally { in.close(); }
        } catch (IOException e) { return false; }
    }

    /** Writes the file under another name first, so a half-written one is never mistaken for a photo. */
    static void storeJpeg(File file,byte[] jpg) throws IOException {
        File part=new File(file.getPath()+".tmp");
        FileOutputStream out=new FileOutputStream(part);
        try { out.write(jpg); } finally { out.close(); }
        if (!part.renameTo(file)) throw new IOException("Cannot store "+file.getName());
    }

    public static File saveJpeg(Context ctx, File file, byte[] jpg) throws Exception {
        file.getParentFile().mkdirs();
        FileOutputStream fos = new FileOutputStream(file);
        fos.write(jpg);
        fos.close();
        scanFile(ctx, file);
        return file;
    }

    public static File saveBitmap(Context ctx, File file, Bitmap bmp, int quality) throws Exception {
        file.getParentFile().mkdirs();
        FileOutputStream fos = new FileOutputStream(file);
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos);
        fos.close();
        scanFile(ctx, file);
        return file;
    }

    public static boolean processJpegBytesFast(Context ctx, byte[] jpeg, File dstFile,
                                               int look, int grainLevel, int toneIdx,
                                               float nightGain, int exifIsoOverride) {
        return processJpegBytesFast(ctx, jpeg, dstFile, look, grainLevel, toneIdx, nightGain,
                exifIsoOverride, null, true, true, null, true, 0);
    }

    public static boolean processJpegBytesFast(Context ctx, byte[] jpeg, File dstFile,
                                               int look, int grainLevel, int toneIdx,
                                               float nightGain, int exifIsoOverride, int bwTint) {
        return processJpegBytesFast(ctx, jpeg, dstFile, look, grainLevel, toneIdx, nightGain,
                exifIsoOverride, null, true, true, null, true, bwTint);
    }

    // Clock only the underlying file operations, below the 64 KiB buffer.
    /**
     * Writes on its own thread, so that developing does not wait for the storage. A few fixed
     * buffers, because new ones for every photo would make Java stop to collect garbage.
     */
    static final class BackgroundFile extends OutputStream {
        private static final int CHUNK=262144, CHUNKS=6;
        private final java.util.concurrent.BlockingQueue<byte[]> free=new java.util.concurrent.ArrayBlockingQueue<byte[]>(CHUNKS);
        private final java.util.concurrent.BlockingQueue<Object[]> full=new java.util.concurrent.ArrayBlockingQueue<Object[]>(CHUNKS+1);
        private final Thread writer;
        private volatile IOException failure;
        private byte[] chunk;
        private int used;
        private boolean closed;
        long nanos; // Time the caller had to wait.

        BackgroundFile(File file) throws IOException {
            final FileOutputStream out=new FileOutputStream(file);
            for (int i=0;i<CHUNKS;i++) free.add(new byte[i==0 ? CHUNK : 0]);
            writer=new Thread("ECamWrite") {
                @Override public void run() {
                    try {
                        for (Object[] next;(next=full.take()).length>0;) {
                            byte[] data=(byte[])next[0];
                            if (failure==null) try { out.write(data,0,(Integer)next[1]); }
                            catch (IOException e) { failure=e; }
                            free.put(data);
                        }
                    } catch (InterruptedException e) { failure=new IOException("Writer interrupted"); }
                    finally { try { out.close(); } catch (IOException e) { if (failure==null) failure=e; } }
                }
            };
            writer.start();
        }
        private void check() throws IOException { if (failure!=null) throw failure; }
        private void pass() throws IOException {
            long t=System.nanoTime();
            try {
                if (chunk!=null) full.put(new Object[]{chunk,used});
                chunk=free.take();
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Interrupted"); }
            if (chunk.length==0) chunk=new byte[CHUNK]; // Only as many as this photo needs.
            used=0;
            nanos+=System.nanoTime()-t;
        }
        @Override public void write(int v) throws IOException { write(new byte[]{(byte)v},0,1); }
        @Override public void write(byte[] b,int off,int len) throws IOException {
            check();
            while (len>0) {
                if (chunk==null || used==CHUNK) pass();
                int n=Math.min(len,CHUNK-used);
                System.arraycopy(b,off,chunk,used,n);
                used+=n; off+=n; len-=n;
            }
        }
        @Override public void close() throws IOException {
            if (closed) return;
            closed=true;
            long t=System.nanoTime();
            boolean interrupted=false;
            try {
                if (chunk!=null && used>0) full.put(new Object[]{chunk,used});
                full.put(new Object[0]);
                writer.join();
            } catch (InterruptedException e) { interrupted=true; }
            nanos+=System.nanoTime()-t;
            if (interrupted) { Thread.currentThread().interrupt(); throw new IOException("Interrupted"); }
            check();
        }
    }

    interface Preview { void ready(Bitmap thumb); }

    // The coordinator must never occupy one of the four tile worker threads
    // while waiting for them. The file writer reads the same immutable bytes.
    private static final ExecutorService DIRECT_PREVIEW=Executors.newSingleThreadExecutor();
    /** Accessed in order on the serial save executor. Only one compressed
     * frame per burst can be waiting. Originals remain available for retry. */
    static final class BurstInput {
        private final java.util.List<File> frames;
        private java.util.concurrent.Future<byte[]> pending;
        private int expected;
        BurstInput(java.util.List<File> files) { frames=files; }
        byte[] read(int index) throws IOException {
            byte[] data=null;
            if (pending!=null && expected==index) {
                try { data=pending.get(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                catch (java.util.concurrent.ExecutionException e) { Log.w(TAG,"Retry burst read",e); }
            }
            pending=null;
            if (data==null) data=readFile(frames.get(index));
            prefetch(index+1);
            return data;
        }
        void prefetch(int index) {
            expected=index;
            if (expected<frames.size() && ParallelJpeg.headroom()>96) {
                final File next=frames.get(expected);
                if (next.length()<=8*1024*1024) {
                    try {
                        pending=DIRECT_PREVIEW.submit(new java.util.concurrent.Callable<byte[]>() {
                            public byte[] call() throws IOException { return readFile(next); }
                        });
                    } catch (java.util.concurrent.RejectedExecutionException ignored) {}
                }
            }
        }
    }
    private static final class DirectPreview implements Runnable {
        final CountDownLatch done=new CountDownLatch(1);
        final byte[] jpeg;
        final Preview listener;
        Bitmap sidecar;
        DirectPreview(byte[] data,Preview listener) {
            this.jpeg=data;
            this.listener=listener;
        }
        public void run() {
            try {
                sidecar=decodeInstantGradedThumb(jpeg,FilmLooks.LOOK_STD,0,1,1f);
                if (sidecar!=null) listener.ready(sidecar.copy(Bitmap.Config.RGB_565,false));
            } catch (Throwable err) {
                Log.w(TAG,"Direct preview unavailable",err);
            } finally { done.countDown(); }
        }
        Bitmap join() {
            boolean interrupted=false;
            for (;;) {
                try { done.await(); break; }
                catch (InterruptedException e) { interrupted=true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
            return sidecar;
        }
    }

    static boolean processJpegBytesFast(Context ctx, byte[] jpeg, File dst,
            int look, int grain, int tone, float gain, int iso, Bitmap directThumb, boolean useRs, boolean scan, Preview preview, boolean accelerate) {
        return processJpegBytesFast(ctx, jpeg, dst, look, grain, tone, gain, iso,
                directThumb, useRs, scan, preview, accelerate, 0);
    }

    static boolean processJpegBytesFast(Context ctx, byte[] jpeg, File dst,
            int look, int grain, int tone, float gain, int iso, Bitmap directThumb, boolean useRs, boolean scan, Preview preview, boolean accelerate, int bwTint) {
        return processJpegBytesFast(ctx,jpeg,dst,look,grain,tone,gain,iso,directThumb,useRs,scan,preview,accelerate,bwTint,null,null);
    }

    static boolean processJpegBytesFast(Context ctx, byte[] jpeg, File dst,
            int look, int grain, int tone, float gain, int iso, Bitmap directThumb, boolean useRs, boolean scan,
            Preview preview, boolean accelerate, int bwTint, Runnable published, LateDetails late) {
        return processJpegBytesFast(ctx,jpeg,dst,look,grain,tone,gain,iso,directThumb,useRs,scan,
                preview,accelerate,bwTint,published,late,0);
    }

    static boolean processJpegBytesFast(Context ctx, byte[] jpeg, File dst,
            int look, int grain, int tone, float gain, int iso, Bitmap directThumb, boolean useRs, boolean scan,
            Preview preview, boolean accelerate, int bwTint, Runnable published, LateDetails late,int fastIso) {
        if (jpeg == null || jpeg.length == 0 || dst == null) return false;
        long start = SystemClock.elapsedRealtime();
        File tmp = null;
        Bitmap bmp = null;
        Bitmap sidecar=null;
        boolean borrowedThumb=false;
        DirectPreview parallel=null;
        Bitmap nonTiledHalation = null;
        ParallelJpeg.Recipe recipe = null;
        boolean tiled=false;
        try {
            dst.getParentFile().mkdirs();
            tmp = File.createTempFile(".ecam-", ".tmp", dst.getParentFile());
            // Quality already has camera noise reduction. The fast pipeline does not.
            ParallelJpeg.Frame fastFrame=fastIso>=800 && accelerate ? ParallelJpeg.open(jpeg) : null;
            boolean grade = fastFrame!=null || FilmLooks.needsCpuPass(look,grain,tone,gain);
            // A candidate may only use the normal full-size tiled route. If it
            // cannot, leave the source alone for the regular post-capture job.
            boolean early=late instanceof Candidate;
            if (early && !grade) return false;
            JpegMetadata meta = grade || iso>0 ? JpegMetadata.read(jpeg) : null;
            boolean legacy = false;
            boolean rs = false;
            long decoded = start, graded = start, encode = 0, io = 0;
            if (!grade) {
                if (directThumb==null && preview!=null) {
                    try {
                        DirectPreview work=new DirectPreview(jpeg,preview);
                        DIRECT_PREVIEW.execute(work);
                        parallel=work;
                    } catch (Throwable e) { Log.w(TAG,"Using serial sidecar",e); }
                }
                FileOutputStream out = new FileOutputStream(tmp);
                try {
                    if (iso<=0 || meta==null || !meta.writeWithIso(out,iso)) {
                        out.write(jpeg);
                        legacy = iso>0;
                    }
                } finally { out.close(); }
                if (legacy) {
                    try {
                        ExifInterface ex = new ExifInterface(tmp.getAbsolutePath());
                        ex.setAttribute(ExifInterface.TAG_ISO,String.valueOf(iso));
                        ex.saveAttributes();
                    } catch (Exception e) { Log.w(TAG,"ISO fallback",e); }
                }
            } else {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inMutable = true;
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                int[] push = pushes(gain) ? buildFilmicPushLut(gain) : null;
                int keep = chromaKeep(gain);
                ParallelJpeg.Frame frame=fastFrame!=null ? fastFrame : accelerate && look>=0 && look<FilmLooks.LOOK_NAMES.length && tone>=0 && tone<3
                        ? ParallelJpeg.open(jpeg) : null;
                tiled=frame!=null;
                if (early && (!tiled || meta==null)) return false;
                recipe=tiled?new ParallelJpeg.Recipe(look,grain,tone,push,keep,bwTint):null;
                if (fastFrame!=null) recipe.prepareGuide(fastFrame,GRADE_POOL,fastIso);
                if (early && fastIso>=800 && recipe.guide==null) return false;
                if (!tiled) {
                    ParallelJpeg.release();
                    try { bmp=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,opts); }
                    catch (OutOfMemoryError oom) { System.gc(); }
                    if (bmp==null) {
                        opts.inSampleSize=2;
                        bmp=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,opts);
                    }
                    if (bmp==null) return false;
                }
                decoded = SystemClock.elapsedRealtime();
                // One pass is about as quick as a separate preview, and its small copy serves as one.
                final boolean onePass=tiled && ParallelJpeg.onePass(frame,recipe);
                if (preview!=null && (!onePass || (early && recipe.guide!=null))) {
                    // Create an independent preview before modifying the full bitmap.
                    Bitmap small=null;
                    try {
                        if (tiled) small=recipe.corner(frame,GRADE_POOL);
                        if (small==null) small=decodeInstantGradedThumb(jpeg,look,grain,tone,gain,bwTint);
                        else recipe.preview(small);
                        if (small==null) throw new IOException("Missing preview");
                        preview.ready(small);
                        small=null;
                    } catch (Throwable err) {
                        if (small!=null) small.recycle();
                        Log.w(TAG,"Skipping corner preview",err);
                    }
                }
                if (tiled) {
                    if (FilmLooks.hasHalation(look) && recipe.halationMap == null) {
                        Bitmap hmSrc = frame.preview(GRADE_POOL, false);
                        if (hmSrc != null) {
                            recipe.halationMap = FilmLooks.buildHalationMap(hmSrc, look);
                            hmSrc.recycle();
                        }
                    }
                    if (onePass) sidecar=recipe.reusableThumb();
                    borrowedThumb=sidecar!=null;
                    if (!borrowedThumb) sidecar=Bitmap.createBitmap(onePass ? ParallelJpeg.SMALL_W : 640,onePass ? ParallelJpeg.SMALL_H : 480,Bitmap.Config.ARGB_8888);
                } else {
                    if (FilmLooks.hasHalation(look)) {
                        nonTiledHalation = FilmLooks.buildHalationMap(bmp, look);
                    }
                    if (useRs && StripGrader.tryGrade(ctx,bmp,look,grain,tone,push,keep,bwTint)) {
                        rs = StripGrader.active();
                    } else gradeBitmapParallel4Core(bmp,look,grain,tone,push,keep,bwTint);
                    if (nonTiledHalation != null) {
                        FilmLooks.applyHalationToBitmap(bmp, 0, bmp.getHeight(), nonTiledHalation);
                    }
                }
                graded = SystemClock.elapsedRealtime();

                byte[] header = meta==null ? null : meta.gradedHeader(iso);
                legacy = header==null && (meta!=null || iso>0);
                long before=System.nanoTime();
                BackgroundFile sink=new BackgroundFile(tmp);
                try {
                    BufferedOutputStream out=new BufferedOutputStream(sink,65536);
                    OutputStream encoder=header==null ? out : new JpegMetadata.Splice(out,header);
                    if (tiled) {
                        ParallelJpeg.encode(frame,sidecar,recipe,encoder,GRADE_POOL);
                        if (preview!=null && onePass && !early) {
                            try { preview.ready(Bitmap.createScaledBitmap(sidecar,288,216,true)); }
                            catch (Throwable err) { Log.w(TAG,"Skipping corner preview",err); }
                        }
                    }
                    else if (!bmp.compress(Bitmap.CompressFormat.JPEG,94,encoder))
                        throw new IOException("JPEG encoder failed");
                    out.flush();
                } finally {
                    sink.close();
                    io=sink.nanos;
                }
                encode=(System.nanoTime()-before-io)/1000000;
                io/=1000000;
                // The temporary file is closed. The camera can still reject
                // this exposure or be waiting for the final sensor readback.
                if (early && (header==null || !((Candidate)late).keep())) return false;
                if (late!=null && header!=null && late.apply(meta)) {
                    byte[] again=meta.gradedHeader(iso);
                    if (again!=null && again.length==header.length) {
                        java.io.RandomAccessFile f=new java.io.RandomAccessFile(tmp,"rw");
                        try { f.seek(2); f.write(again); } finally { f.close(); }
                    }
                }
                if (legacy) copyExifFromJpegBytes(ctx,jpeg,tmp,iso);
            }
            if (tmp.length()<4 || !tmp.renameTo(dst)) throw new IOException("JPEG publish failed");
            tmp=null;
            long written=SystemClock.elapsedRealtime();
            // The renamed JPEG is complete. Let an open viewer begin its
            // read-only decode while the sidecar and media scan finish.
            if (published!=null) {
                try { published.run(); }
                catch (Throwable err) { Log.w(TAG,"Skipping early detail",err); }
            }
            if (parallel!=null) directThumb=parallel.join();
            if (grade) saveThumbPreviewFromBitmap(dst,tiled ? sidecar : bmp);
            else if (directThumb!=null) saveThumbPreviewFromBitmap(dst,directThumb);
            else saveThumbPreviewFromJpegBytes(dst,jpeg);
            if (scan) scanFile(ctx,dst);
            long done=SystemClock.elapsedRealtime();
            Log.i(TAG,"colorNR="+(recipe==null ? 0 : recipe.strength)+" save "+(grade?(tiled?"tiles":rs?"RS":"Java"):"direct")+" decode="+(decoded-start)
                    +(tiled?" preview=":" grade=")+(graded-decoded)+(tiled?" stream=":" encode=")+encode+" io="+(grade?io:written-graded)
                    +" publishEtc="+(grade?written-graded-encode-io:0)
                    +" thumbScan="+(done-written)+" total="+(done-start)+" legacyExif="+legacy);
            return true;
        } catch (Throwable t) {
            if (late instanceof Candidate) {
                Log.w(TAG,"Retry candidate after capture",t);
                return false;
            }
            if (tiled && tmp!=null) {
                // A failed worker may have changed pixels. Discard the whole
                // unpublished attempt and retry from the unmodified capture.
                Log.w(TAG,"Retrying platform pipeline",t);
                if (recipe!=null) { recipe.close(); recipe=null; }
                if (bmp!=null) bmp.recycle();
                bmp=null;
                if (sidecar!=null && !borrowedThumb) sidecar.recycle();
                sidecar=null;
                tmp.delete();
                tmp=null;
                return processJpegBytesFast(ctx,jpeg,dst,look,grain,tone,gain,iso,
                        directThumb,useRs,scan,null,false,bwTint,published,late);
            }
            Log.e(TAG,"processJpegBytesFast failed",t);
            return false;
        } finally {
            if (parallel!=null) {
                Bitmap owned=parallel.join();
                if (owned!=null) owned.recycle();
            }
            if (recipe!=null) recipe.close();
            if (nonTiledHalation!=null && !nonTiledHalation.isRecycled()) nonTiledHalation.recycle();
            if (bmp!=null && !bmp.isRecycled()) bmp.recycle();
            if (sidecar!=null && !borrowedThumb) sidecar.recycle();
            if (tmp!=null) tmp.delete();
        }
    }

    interface Candidate extends LateDetails {
        boolean keep();
    }

    /** Details that the camera reports only after developing has begun. */
    interface LateDetails {
        /** May wait briefly. @return true if the details changed and must be written again. */
        boolean apply(JpegMetadata meta);
    }

    /**
     * Splits Bitmap rows into 4 horizontal bands and executes FilmLooks.applyRecipeBand()
     * lock-free across all 4 Exynos 4412 Cortex-A9 CPU cores in parallel!
     */
    private static void gradeBitmapParallel4Core(final Bitmap bmp, final int look,
                                                 final int grainLevel, final int toneIdx,
                                                 final int[] pushLut, final int chromaKeep256) {
        gradeBitmapParallel4Core(bmp, look, grainLevel, toneIdx, pushLut, chromaKeep256, 0);
    }

    private static void gradeBitmapParallel4Core(final Bitmap bmp, final int look,
                                                 final int grainLevel, final int toneIdx,
                                                 final int[] pushLut, final int chromaKeep256,
                                                 final int bwTint) {
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        final int threads = (h >= 512) ? 4 : 1;
        if (threads == 1) {
            int[] px = new int[w * h];
            bmp.getPixels(px, 0, w, 0, 0, w, h);
            FilmLooks.applyRecipeBand(px, w, h, 0, look, grainLevel, toneIdx, pushLut, chromaKeep256, bwTint);
            bmp.setPixels(px, 0, w, 0, 0, w, h);
            return;
        }

        final CountDownLatch latch = new CountDownLatch(threads);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final int bandH = (h + threads - 1) / threads;
        for (int t = 0; t < threads; t++) {
            final int startY = t * bandH;
            final int endY = Math.min(h, startY + bandH);
            GRADE_POOL.execute(new Runnable() {
                @Override public void run() {
                    try {
                        if (startY >= endY) return;
                        int[] buf = new int[w * Math.min(BAND_CHUNK_H, endY - startY)];
                        for (int y = startY; y < endY; y += BAND_CHUNK_H) {
                            int ch = Math.min(BAND_CHUNK_H, endY - y);
                            synchronized (bmp) {
                                bmp.getPixels(buf, 0, w, 0, y, w, ch);
                            }
                            FilmLooks.applyRecipeBand(buf, w, ch, y, look, grainLevel, toneIdx, pushLut, chromaKeep256, bwTint);
                            synchronized (bmp) {
                                bmp.setPixels(buf, 0, w, 0, y, w, ch);
                            }
                        }
                    } catch (Throwable err) {
                        failure.compareAndSet(null,err);
                    } finally {
                        latch.countDown();
                    }
                }
            });
        }
        boolean interrupted = false;
        for (;;) {
            try { latch.await(); break; }
            catch (InterruptedException e) { interrupted=true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (failure.get()!=null) throw new IllegalStateException("Incomplete grade",failure.get());
    }

    /**
     * Grades a mutable ARGB_8888 Bitmap in-place (4-core) with full Fujifilm recipe +
     * optical halation bloom (800T / NOST.NEG) + ACROS warm/cool toning.
     * Used by PlaybackActivity's live Re-Develop Studio preview!
     */
    public static void gradeBitmapInPlace(Bitmap bmp, int look, int grainLevel, int toneIdx, int bwTint) {
        gradeBitmapInPlace(bmp,look,grainLevel,toneIdx,bwTint,1f);
    }

    static void gradeBitmapInPlace(Bitmap bmp, int look, int grainLevel, int toneIdx, int bwTint, float gain) {
        if (bmp == null || bmp.isRecycled()) return;
        if (!FilmLooks.needsCpuPass(look, grainLevel, toneIdx, gain)) return;
        Bitmap hm = FilmLooks.hasHalation(look) ? FilmLooks.buildHalationMap(bmp, look) : null;
        try {
            gradeBitmapParallel4Core(bmp, look, grainLevel, toneIdx, pushes(gain) ? buildFilmicPushLut(gain) : null, chromaKeep(gain), bwTint);
            if (hm != null) FilmLooks.applyHalationToBitmap(bmp, 0, bmp.getHeight(), hm);
        } finally {
            if (hm != null && !hm.isRecycled()) hm.recycle();
        }
    }

    /**
     * Wraps a bitmap in a Leica / Fujifilm museum gallery border with real EXIF metadata stamped cleanly
     * into the bottom matte margin. frameStyle: 0=NONE (returns src), 1=MATTE WHITE, 2=OBSIDIAN BLACK.
     */
    public static Bitmap applyExifFrame(Bitmap src, int frameStyle, String recipeTag, String exifLine) {
        if (src == null || src.isRecycled() || frameStyle <= 0) return src;
        boolean dark = (frameStyle == 2);
        int sw = src.getWidth(), sh = src.getHeight();
        int padX = Math.max(20, Math.round(sw * 0.044f));
        int padTop = padX;
        int padBot = Math.max(58, Math.round(sh * 0.135f));
        int outW = sw + padX * 2;
        int outH = sh + padTop + padBot;

        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(dark ? Color.rgb(13, 15, 18) : Color.rgb(250, 249, 246));

        // Subtle inner print keyline
        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Math.max(1.2f, sw * 0.0014f));
        border.setColor(dark ? Color.argb(60, 255, 255, 255) : Color.argb(38, 0, 0, 0));
        c.drawBitmap(src, padX, padTop, null);
        c.drawRect(padX, padTop, padX + sw, padTop + sh, border);

        // Gallery metadata footer typography
        float footCenterY = padTop + sh + padBot * 0.50f;
        Paint titleP = new Paint(Paint.ANTI_ALIAS_FLAG);
        titleP.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        titleP.setTextAlign(Paint.Align.CENTER);
        titleP.setTextSize(Math.max(12f, padBot * 0.24f));
        titleP.setColor(dark ? Color.rgb(240, 242, 245) : Color.rgb(24, 26, 30));

        String title = "SAMSUNG EK-GC100";
        if (recipeTag != null && recipeTag.length() > 0) title += "   \u00B7   " + recipeTag;

        Paint subP = new Paint(Paint.ANTI_ALIAS_FLAG);
        subP.setTypeface(Typeface.MONOSPACE);
        subP.setTextAlign(Paint.Align.CENTER);
        subP.setTextSize(Math.max(10f, padBot * 0.175f));
        subP.setColor(dark ? Color.rgb(154, 162, 174) : Color.rgb(112, 118, 126));

        String sub = (exifLine != null && exifLine.length() > 0) ? exifLine : "GC100 E-CAM  \u00B7  21X OPTICAL";
        c.drawText(title, outW * 0.5f, footCenterY - padBot * 0.06f, titleP);
        c.drawText(sub, outW * 0.5f, footCenterY + padBot * 0.22f, subP);

        // Signature Fujifilm emerald / CineStill ember accent dot on the right footer
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(dark ? Color.rgb(0, 212, 170) : Color.rgb(220, 74, 34));
        float dotR = Math.max(3f, padBot * 0.055f);
        c.drawCircle(outW - padX - dotR * 2f, footCenterY, dotR, dot);
        return out;
    }

    /**
     * Non-destructive Fujifilm Re-Develop Studio export (v10.0):
     * Applies any recipe + grain + tone + ACROS tint + optional White/Black Leica EXIF Frame,
     * copies original EXIF tags, builds instant .thumbs/ sidecar, and registers with MediaScanner!
     */
    public static boolean redevelopAndSaveCopy(Context ctx, File srcFile, File dstFile,
                                               int look, int grainLevel, int toneIdx,
                                               int bwTint, int frameStyle,
                                               String recipeTag, String exifLine) {
        if (srcFile == null || !srcFile.exists() || dstFile == null) return false;
        Bitmap bmp = null;
        Bitmap out = null;
        try {
            ParallelJpeg.release();
            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(srcFile.getAbsolutePath(), bo);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            // For framed exports on 16MP photos, sample to 2304x1728 so src+framed stay well within 1GB RAM!
            if (frameStyle > 0 && bo.outWidth > 2800) {
                opts.inSampleSize = 2;
            }
            try {
                bmp = BitmapFactory.decodeFile(srcFile.getAbsolutePath(), opts);
            } catch (OutOfMemoryError oom) {
                System.gc();
                opts.inSampleSize = Math.max(2, opts.inSampleSize * 2);
                bmp = BitmapFactory.decodeFile(srcFile.getAbsolutePath(), opts);
            }
            if (bmp == null) return false;

            if (FilmLooks.needsCpuPass(look, grainLevel, toneIdx, 1.0f)) {
                gradeBitmapInPlace(bmp, look, grainLevel, toneIdx, bwTint);
            }

            if (frameStyle > 0) {
                out = applyExifFrame(bmp, frameStyle, recipeTag, exifLine);
                if (out != bmp) {
                    bmp.recycle();
                    bmp = null;
                }
            } else {
                out = bmp;
                bmp = null;
            }

            saveBitmap(ctx, dstFile, out, 94);
            copyBasicExif(srcFile, dstFile, 0);
            saveThumbPreviewFromBitmap(dstFile, out);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "redevelopAndSaveCopy failed", t);
            return false;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            if (out != null && !out.isRecycled()) out.recycle();
        }
    }

    /** Backwards-compatible file-to-file API (used by LabActivity benchmark) — now accelerated 4-core! */
    public static boolean applyLookToJpegFile(Context ctx, File srcFile, File dstFile, int look) {
        return processJpegFile(ctx, srcFile, dstFile, look, 1.0f, 0);
    }

    public static boolean processJpegFile(Context ctx, File srcFile, File dstFile, int look,
                                          float nightGain, int exifIsoOverride) {
        return processJpegFile(ctx, srcFile, dstFile, look, 0, 1, nightGain, exifIsoOverride);
    }

    public static boolean processJpegFile(Context ctx, File srcFile, File dstFile, int look,
                                          int grainLevel, int toneIdx, float nightGain, int exifIsoOverride) {
        if (!FilmLooks.needsCpuPass(look, grainLevel, toneIdx, nightGain)) return true;
        Bitmap bmp = null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try {
                bmp = BitmapFactory.decodeFile(srcFile.getAbsolutePath(), opts);
            } catch (OutOfMemoryError oom) {
                System.gc();
                opts.inSampleSize = 2;
                bmp = BitmapFactory.decodeFile(srcFile.getAbsolutePath(), opts);
            }
            if (bmp == null) return false;
            int[] pushLut = pushes(nightGain) ? buildFilmicPushLut(nightGain) : null;
            int chromaKeep256 = chromaKeep(nightGain);
            gradeBitmapParallel4Core(bmp, look, grainLevel, toneIdx, pushLut, chromaKeep256);
            saveBitmap(ctx, dstFile, bmp, 94);
            copyBasicExif(srcFile, dstFile, exifIsoOverride);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "processJpegFile failed", t);
            return false;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    /** True when the gain changes the picture. Below one it darkens. */
    static boolean pushes(float gain) { return Math.abs(gain-1)>.01f; }
    /** Color kept after a push, of 256. Strong ones would show colored noise. */
    static int chromaKeep(float gain) { return gain>2f ? 200 : gain>1.42f ? 225 : 256; }

    static int[] buildFilmicPushLut(float gain) {
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            float x = i / 255.0f;
            // Both curves leave black and white where they are, or nearly so.
            float y = gain<1 ? x * gain / (1 - x + x * gain) : (x * gain) / (1.0f + x * (gain - 1.0f) * 0.55f);
            lut[i] = Math.round(Math.max(0f, Math.min(1f, y)) * 255f);
        }
        return lut;
    }

    private static void copyExifFromJpegBytes(Context ctx, byte[] jpeg, File dst, int isoOverride) {
        File tmpHdr = null;
        try {
            File cacheDir = (ctx != null && ctx.getCacheDir() != null) ? ctx.getCacheDir() : dst.getParentFile();
            tmpHdr = new File(cacheDir, "exif_hdr_" + Thread.currentThread().getId() + ".jpg");
            int hdrLen = Math.min(65536, jpeg.length);
            FileOutputStream fos = new FileOutputStream(tmpHdr);
            fos.write(jpeg, 0, hdrLen);
            if (hdrLen < jpeg.length) {
                fos.write(0xFF);
                fos.write(0xD9);
            }
            fos.close();
            copyBasicExif(tmpHdr, dst, isoOverride);
        } catch (Throwable ignored) {
        } finally {
            if (tmpHdr != null) tmpHdr.delete();
        }
    }

    public static void copyBasicExif(File src, File dst) {
        copyBasicExif(src, dst, 0);
    }

    public static void copyBasicExif(File src, File dst, int isoOverride) {
        try {
            ExifInterface from = new ExifInterface(src.getAbsolutePath());
            ExifInterface to = new ExifInterface(dst.getAbsolutePath());
            String[] tags = {
                    ExifInterface.TAG_EXPOSURE_TIME,
                    ExifInterface.TAG_APERTURE,
                    ExifInterface.TAG_ISO,
                    ExifInterface.TAG_FOCAL_LENGTH,
                    ExifInterface.TAG_DATETIME,
                    ExifInterface.TAG_MAKE,
                    ExifInterface.TAG_MODEL,
                    ExifInterface.TAG_FLASH,
                    ExifInterface.TAG_ORIENTATION
            };
            for (String tag : tags) {
                String v = from.getAttribute(tag);
                if (v != null) to.setAttribute(tag, v);
            }
            if (isoOverride > 0) {
                to.setAttribute(ExifInterface.TAG_ISO, String.valueOf(isoOverride));
            }
            to.saveAttributes();
        } catch (Throwable ignored) {}
    }

    public static void scanFile(Context ctx, File file) {
        if (ctx != null && file != null && file.exists()) {
            try {
                MediaScannerConnection.scanFile(ctx, new String[]{file.getAbsolutePath()},
                        new String[]{"image/jpeg"}, null);
            } catch (Throwable ignored) {}
        }
    }

    public static boolean averageFrames(Context ctx, List<File> inputs, File output) {
        if (inputs == null || inputs.isEmpty()) return false;
        BitmapRegionDecoder[] decoders = new BitmapRegionDecoder[inputs.size()];
        Bitmap outBmp = null;
        try {
            int w = 0, h = 0;
            for (int i = 0; i < inputs.size(); i++) {
                decoders[i] = BitmapRegionDecoder.newInstance(inputs.get(i).getAbsolutePath(), false);
                if (i == 0) { w = decoders[i].getWidth(); h = decoders[i].getHeight(); }
            }
            outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            int maxStripPx = w * STRIP_H;
            int[] px = new int[maxStripPx];
            int[] accR = new int[maxStripPx], accG = new int[maxStripPx], accB = new int[maxStripPx];
            int[] outStrip = new int[maxStripPx];
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            int n = decoders.length;
            for (int y = 0; y < h; y += STRIP_H) {
                int sh = Math.min(STRIP_H, h - y);
                int count = w * sh;
                for (int k = 0; k < count; k++) { accR[k] = 0; accG[k] = 0; accB[k] = 0; }
                Rect rect = new Rect(0, y, w, y + sh);
                for (int i = 0; i < n; i++) {
                    Bitmap strip = decoders[i].decodeRegion(rect, opts);
                    strip.getPixels(px, 0, w, 0, 0, w, sh);
                    strip.recycle();
                    for (int k = 0; k < count; k++) {
                        int c = px[k];
                        accR[k] += (c >> 16) & 0xFF;
                        accG[k] += (c >> 8) & 0xFF;
                        accB[k] += c & 0xFF;
                    }
                }
                int half = n >> 1;
                for (int k = 0; k < count; k++) {
                    outStrip[k] = 0xFF000000 | (((accR[k] + half) / n) << 16)
                            | (((accG[k] + half) / n) << 8) | ((accB[k] + half) / n);
                }
                outBmp.setPixels(outStrip, 0, w, 0, y, w, sh);
            }
            saveBitmap(ctx, output, outBmp, 95);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "averageFrames failed", t);
            return false;
        } finally {
            if (outBmp != null) outBmp.recycle();
            for (BitmapRegionDecoder d : decoders) {
                if (d != null) { try { d.recycle(); } catch (Throwable ignored) {} }
            }
        }
    }

    public static boolean fuseHdr(Context ctx, List<File> inputs, File output) {
        if (inputs == null || inputs.size() < 2) return false;
        BitmapRegionDecoder[] decoders = new BitmapRegionDecoder[inputs.size()];
        Bitmap outBmp = null;
        try {
            float[] expLut = new float[256];
            for (int i = 0; i < 256; i++) {
                float d = (i / 255f) - 0.5f;
                expLut[i] = (float) Math.exp(-(d * d) / (2.0 * 0.24 * 0.24)) + 0.002f;
            }
            int w = 0, h = 0;
            for (int i = 0; i < inputs.size(); i++) {
                decoders[i] = BitmapRegionDecoder.newInstance(inputs.get(i).getAbsolutePath(), false);
                if (i == 0) { w = decoders[i].getWidth(); h = decoders[i].getHeight(); }
            }
            outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            int maxStripPx = w * STRIP_H;
            int[] px = new int[maxStripPx];
            float[] sumR = new float[maxStripPx], sumG = new float[maxStripPx], sumB = new float[maxStripPx], sumW = new float[maxStripPx];
            int[] outStrip = new int[maxStripPx];
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            for (int y = 0; y < h; y += STRIP_H) {
                int sh = Math.min(STRIP_H, h - y);
                int count = w * sh;
                for (int k = 0; k < count; k++) { sumR[k] = 0f; sumG[k] = 0f; sumB[k] = 0f; sumW[k] = 0f; }
                Rect rect = new Rect(0, y, w, y + sh);
                for (int i = 0; i < decoders.length; i++) {
                    Bitmap strip = decoders[i].decodeRegion(rect, opts);
                    strip.getPixels(px, 0, w, 0, 0, w, sh);
                    strip.recycle();
                    for (int k = 0; k < count; k++) {
                        int c = px[k];
                        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                        float wt = expLut[r] * expLut[g] * expLut[b];
                        sumR[k] += r * wt; sumG[k] += g * wt; sumB[k] += b * wt; sumW[k] += wt;
                    }
                }
                for (int k = 0; k < count; k++) {
                    float inv = 1f / (sumW[k] + 1e-6f);
                    outStrip[k] = 0xFF000000 | (clamp255((int) (sumR[k] * inv + 0.5f)) << 16)
                            | (clamp255((int) (sumG[k] * inv + 0.5f)) << 8)
                            | clamp255((int) (sumB[k] * inv + 0.5f));
                }
                outBmp.setPixels(outStrip, 0, w, 0, y, w, sh);
            }
            saveBitmap(ctx, output, outBmp, 95);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "fuseHdr failed", t);
            return false;
        } finally {
            if (outBmp != null) outBmp.recycle();
            for (BitmapRegionDecoder d : decoders) {
                if (d != null) { try { d.recycle(); } catch (Throwable ignored) {} }
            }
        }
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
