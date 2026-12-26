package com.ecam.gc100;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The photos of one panorama, in a hidden folder until they are joined. The folder also holds what
 * the joining needs, so it can be repeated after a crash or an empty battery. The single photos are
 * deleted only when the panorama is safely stored, and become normal photos if it cannot be made.
 */
final class PanoramaJob {
    private static final String TAG="ECamPano", FOLDER=".pano", INFO="info.txt", TRIED="tried";
    interface Progress { void at(int percent); }
    /** Folders this process is working on. A restarted screen leaves them alone. */
    private static final java.util.Set<String> ACTIVE=java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    final File dir,out;
    final int look,grain,tone,tint,iso;
    final float gain;
    final double focal,bend,seconds; // The lens, and the exposure time.
    private final List<double[]> turns=new ArrayList<double[]>();
    int width,height; // Of the joined picture.

    PanoramaJob(File album,String stamp,int look,int grain,int tone,int tint,int iso,float gain,double focal,double bend,double seconds) throws IOException {
        this(new File(new File(album,FOLDER),stamp),look,grain,tone,tint,iso,gain,focal,bend,seconds);
        ACTIVE.add(dir.getPath());
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Panorama folder");
        new File(dir.getParentFile(),".nomedia").createNewFile();
    }
    private PanoramaJob(File dir,int look,int grain,int tone,int tint,int iso,float gain,double focal,double bend,double seconds) {
        this.dir=dir;
        out=new File(dir.getParentFile().getParentFile(),"PANO_"+dir.getName()+".jpg");
        this.look=look; this.grain=grain; this.tone=tone; this.tint=tint; this.iso=iso; this.gain=gain; this.focal=focal; this.bend=bend; this.seconds=seconds;
    }

    /** Reserves the next photo. Its file may arrive a little later. */
    synchronized File next(double[] turn) {
        turns.add(turn);
        return new File(dir,turns.size()+".jpg");
    }
    synchronized int count() {
        int n=0;
        for (int i=1;i<=turns.size();i++) if (new File(dir,i+".jpg").length()>0) n++;
        return n;
    }
    synchronized File only() {
        for (int i=1;i<=turns.size();i++) if (new File(dir,i+".jpg").length()>0) return new File(dir,i+".jpg");
        return null;
    }

    /** From here on the panorama survives a restart. */
    synchronized void seal() throws IOException {
        OutputStreamWriter w=new OutputStreamWriter(new FileOutputStream(new File(dir,INFO)),"US-ASCII");
        try {
            w.write(look+" "+grain+" "+tone+" "+tint+" "+iso+" "+gain+" "+focal+" "+bend+" "+seconds+"\n");
            for (double[] t:turns) {
                for (double v:t) w.write(v+" ");
                w.write("\n");
            }
        } finally { w.close(); }
    }

    /** What an earlier run of the app left behind. Photos without a sealed panorama go into the album. */
    static List<PanoramaJob> unfinished(Context context,File album) {
        List<PanoramaJob> jobs=new ArrayList<PanoramaJob>();
        File[] left=new File(album,FOLDER).listFiles();
        if (left!=null) for (File dir:left) {
            if (!dir.isDirectory() || ACTIVE.contains(dir.getPath())) continue;
            PanoramaJob job=null;
            try {
                BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(new File(dir,INFO)),"US-ASCII"));
                try {
                    String[] a=r.readLine().split(" ");
                    job=new PanoramaJob(dir,Integer.parseInt(a[0]),Integer.parseInt(a[1]),Integer.parseInt(a[2]),Integer.parseInt(a[3]),
                            Integer.parseInt(a[4]),Float.parseFloat(a[5]),Double.parseDouble(a[6]),Double.parseDouble(a[7]),Double.parseDouble(a[8]));
                    for (String line;(line=r.readLine())!=null;) {
                        String[] v=line.trim().split(" ");
                        double[] t=new double[9];
                        for (int i=0;i<9;i++) t[i]=Double.parseDouble(v[i]);
                        job.turns.add(t);
                    }
                } finally { r.close(); }
            } catch (Exception e) { Log.w(TAG,"No complete panorama in "+dir.getName()); }
            // One new attempt. If joining itself ended the app, do not repeat that forever.
            if (job!=null && job.count()>1 && !new File(dir,TRIED).exists()) { ACTIVE.add(dir.getPath()); jobs.add(job); }
            else keepSingles(context,dir);
        }
        return jobs;
    }

    void discard() { delete(dir); }
    private static void delete(File dir) {
        File[] all=dir.listFiles();
        if (all!=null) for (File f:all) f.delete();
        dir.delete();
        ACTIVE.remove(dir.getPath());
    }

    /** Moves the photos into the album as they are. @return how many */
    static int keepSingles(Context context,File dir) {
        int kept=0;
        File album=dir.getParentFile().getParentFile();
        for (int i=1;i<=AimGuide.MOST;i++) {
            File f=new File(dir,i+".jpg"),to=new File(album,"IMG_"+dir.getName()+"_"+i+".jpg");
            if (!f.exists() || to.exists() || !ImageProcessor.completeJpeg(f) || !f.renameTo(to)) continue;
            ImageProcessor.scanFile(context,to);
            kept++;
        }
        delete(dir);
        return kept;
    }

    /** Joins, applies the film and stores the picture. Takes many seconds. Not for the main thread. */
    void join(final Context context,final Progress progress) throws Exception {
        final long from=android.os.SystemClock.elapsedRealtime();
        File part=new File(dir,"joined.tmp");
        final Bitmap[] thumb=new Bitmap[1];
        final Panorama p=new Panorama(focal,bend,ImageProcessor.pool(),new Panorama.Host() {
            @Override public Panorama.Film film(Panorama p) {
                // The small copy for the album, then the glow of films that have one.
                int step=p.width>6000 || p.height>6000 ? 16 : 8,w=p.width/step,h=p.height/step;
                Bitmap small=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                small.setPixels(p.small(step),0,w,0,0,w,h);
                Panorama.Film film=!FilmLooks.needsCpuPass(look,grain,tone,gain) ? null : ParallelJpeg.film(look,grain,tone,tint,gain,p.height);
                if (film!=null && FilmLooks.hasHalation(look)) {
                    Bitmap glow=FilmLooks.buildHalationMap(small,look);
                    film.glowW=glow.getWidth();
                    film.glowH=glow.getHeight();
                    film.glow=new int[film.glowW*film.glowH];
                    glow.getPixels(film.glow,0,film.glowW,0,0,film.glowW,film.glowH);
                    glow.recycle();
                }
                ImageProcessor.gradeBitmapInPlace(small,look,0,tone,tint,gain);
                thumb[0]=small;
                return film;
            }
            @Override public void progress(int percent) { if (progress!=null) progress.at(percent); }
            @Override public void log(String line) { Log.i(TAG,line+" heap="+ParallelJpeg.headroom()); }
        });
        try {
            new File(dir,TRIED).createNewFile();
            int first=0;
            synchronized (this) {
                // From left to right, whichever way the camera was turned.
                int n=turns.size();
                boolean back=n>1 && Stitch.near(Stitch.yawOf(turns.get(1)),Stitch.yawOf(turns.get(0)))<Stitch.yawOf(turns.get(0));
                for (int k=0;k<n;k++) {
                    int i=back ? n-1-k : k;
                    File f=new File(dir,(i+1)+".jpg");
                    if (f.length()==0) continue;
                    if (first==0) first=i+1;
                    p.add(f,turns.get(i),iso);
                }
            }
            byte[] head=new byte[65536];
            FileInputStream in=new FileInputStream(new File(dir,first+".jpg"));
            try { for (int n=0,k;n<head.length && (k=in.read(head,n,head.length-n))>0;n+=k) { } } finally { in.close(); }
            JpegMetadata meta=JpegMetadata.read(head);
            // The camera leaves its metering time here, even after a lock.
            if (meta!=null) meta.useSensorTime((int)Math.round(seconds*20000),20000,seconds);
            byte[] exif=meta==null ? null : meta.gradedHeader(iso>3200 ? iso : 0);
            OutputStream file=new ImageProcessor.BackgroundFile(part);
            try { p.write(exif==null ? file : new JpegMetadata.Splice(file,JpegMetadata.upright(exif)),template(),room()); }
            finally { file.close(); }
            width=p.width;
            height=p.height;
        } finally { p.close(); }
        if (!ImageProcessor.completeJpeg(part) || !part.renameTo(out)) throw new IOException("Cannot store the panorama");
        if (thumb[0]!=null) { ImageProcessor.saveThumbPreviewFromBitmap(out,thumb[0]); thumb[0].recycle(); }
        ImageProcessor.scanFile(context,out);
        discard();
        Log.i(TAG,"joined "+width+"x"+height+" ms="+(android.os.SystemClock.elapsedRealtime()-from)+" bytes="+out.length());
    }

    /** Pixels that fit in memory next to one unpacked photo. */
    private static int room() {
        ParallelJpeg.release();
        System.gc();
        long mb=ParallelJpeg.headroom();
        int pixels=(int)Math.min(Panorama.MOST_PIXELS,(mb-24-9-14)*1048576L*2/3);
        Log.i(TAG,String.format(Locale.US,"memory %d MB for %.1f MP",mb,pixels/1e6));
        if (pixels<6000000) throw new IllegalStateException("Not enough memory");
        return pixels;
    }

    // The tables of the phone's own encoder at the usual quality.
    private static byte[] template() {
        Bitmap b=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);
        b.eraseColor(0xff808080);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG,94,out);
        b.recycle();
        byte[] j=out.toByteArray();
        for (int p=2;p<j.length-4;) {
            int n=2+(j[p+2]&255)*256+(j[p+3]&255);
            if ((j[p+1]&255)==0xda) return java.util.Arrays.copyOf(j,p+n);
            p+=n;
        }
        throw new IllegalStateException("JPEG template");
    }
}
