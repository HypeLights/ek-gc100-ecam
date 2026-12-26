package com.ecam.gc100;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Joins overlapping 16 MP photos into one picture at full resolution. Every photo stays in one
 * piece: Stitch finds where it points, and it is cut where it agrees best with its neighbor.
 * No Android calls, so tests/check-stitch.py runs this very code on a PC.
 *
 * Only one unpacked photo and the finished picture are in memory at a time.
 */
final class Panorama {
    static native int measure(byte[] jpeg,int[] rows);
    private static native int tiny(byte[] jpeg,int[] rows,int[] rgb,int from,int to);
    private static native int guide(int[] source,int[] map,int from,int to);
    private static native int unpack(byte[] jpeg,int[] rows,int from,int to,int[] guide,int strength,byte[] full,byte[] half);
    private static native int halve(byte[] from,int w,int h,byte[] to);
    private static native int find(byte[] patch,int n,byte[] window,int m,float[] result);
    private static native int slide(byte[] a,byte[] b,int w,int h,int rx,int ry,int minimum,float[] result);
    private static native int paint(byte[] photo,byte[] canvas,int cw,int ch,int[] mesh,int nx,int firstCell,int from,int to,int[] seam);
    private static native int small(byte[] canvas,int cw,int ch,int step,int[] out);
    private static native int encode(byte[] canvas,int cw,int ch,int from,int to,byte[] template,int[] config,int[] seeds,
            int[] cube,byte[] noise,int[] glow,int gw,int gh,byte[] out,int[] ends);

    /** The film recipe, as ParallelJpeg.develop takes it. Null arrays leave out that part. */
    static final class Film {
        int[] config,seeds,cube,glow;
        byte[] noise;
        int glowW,glowH;
    }
    interface Host {
        /** Called when the picture is joined, before the film is applied. */
        Film film(Panorama p);
        void progress(int percent);
        void log(String line);
    }

    private static final int W=Stitch.W, H=Stitch.H, CELL=32, NODE=9, NOWHERE=-9000, TW=576, TH=432, SAMPLE=8;
    /** Matches per pair before the lens itself is measured again. Only the calibration lowers it. */
    int enough=40;
    /** Memory for the finished picture. 40 MP take 60 MB. */
    static final int MOST_PIXELS=40000000;
    private static final int THREADS=4, BANDS=8;

    private static final class Photo {
        final File file;
        final int iso;
        byte[][] gray=new byte[4][]; // Halves, quarters, eighths, sixteenths.
        final byte[][] color=new byte[3][TW*TH];
        int[] mesh;
        int firstCell,nodes; // Across. All rows of the picture are in the mesh.
        Photo(File file,int iso) { this.file=file; this.iso=iso; }
    }

    /** What two neighbors share. */
    private static final class Pair {
        final List<Stitch.Match> matches=new ArrayList<Stitch.Match>();
        double left,right;      // Canvas u where both photos exist.
        double scale;           // For which left, right and the offsets below hold.
        double[] place,offset;  // u, v, trust and du, dv of the matches that are left over after turning.
        int[] seam;             // Picture x for every picture row.
        int c0,c1;              // Mesh cells of the overlap.
        int found;              // Details seen in both photos.
        float[][] light;        // Y, U and V of the left photo minus the right one, smoothed, at every sample.
    }

    private final List<Photo> photos=new ArrayList<Photo>();
    private final List<Pair> pairs=new ArrayList<Pair>();
    private final ExecutorService pool;
    private final Host host;
    final Stitch stitch;
    int width,height;
    double originU,originV; // Canvas place of the first pixel.
    private byte[] canvas;
    /** Typical and largest remaining miss of the photos, in pixels, and how many places were compared. */
    double miss;
    int compared;
    private long began;

    Panorama(double focal,double bend,ExecutorService pool,Host host) {
        stitch=new Stitch(focal,bend);
        this.pool=pool;
        this.host=host;
    }

    /** In order from left to right. turn is what the sensors measured. */
    void add(File jpeg,double[] turn,int iso) {
        photos.add(new Photo(jpeg,iso));
        stitch.views.add(new Stitch.View(turn));
    }

    private void say(String what) { host.log(what+" ms="+(System.nanoTime()-began)/1000000); }

    /** Joins and writes. The stream gets a complete JPEG. */
    void write(OutputStream out,byte[] template,int mostPixels) throws Exception {
        began=System.nanoTime();
        int n=photos.size(),done=0;
        if (n<2) throw new IllegalArgumentException("One photo");
        // Yaw may have wrapped between two photos.
        for (int i=1;i<n;i++) {
            Stitch.View v=stitch.views.get(i);
            v.yaw=Stitch.near(v.yaw,stitch.views.get(i-1).yaw);
            pairs.add(new Pair());
        }
        for (Photo p:photos) { prepare(p); host.progress(++done*25/n); }
        say("read");
        align();
        for (Photo p:photos) p.gray=null;
        host.progress(35);
        say(String.format(java.util.Locale.US,"aligned miss=%.2f of %d focal=%.1f bend=%.4f",miss,compared,stitch.focal,stitch.bend));
        frame(mostPixels);
        split(n,new Job() { public void run(int from,int to) { for (int i=from;i<to;i++) mesh(i); } });
        cut();
        say("cut "+width+"x"+height);
        host.progress(40);
        canvas=new byte[width*height*3/2];
        java.util.Arrays.fill(canvas,width*height,canvas.length,(byte)128);
        byte[] full=new byte[W*H*3/2];
        done=0;
        for (int i=0;i<n;i++) {
            paint(i,full);
            photos.get(i).mesh=null;
            host.progress(40+ ++done*40/n);
        }
        full=null;
        int holes=0;
        for (int k=0;k<width*height;k+=41) if (canvas[k]==0) holes++;
        say("painted, holes "+holes);
        save(out,template,host.film(this));
        host.progress(100);
        say("written");
    }

    /** The joined picture at a fraction of its size, without the film. */
    int[] small(int step) {
        int[] out=new int[(width/step)*(height/step)];
        if (small(canvas,width,height,step,out)==0) throw new IllegalStateException("Small view");
        return out;
    }

    void close() { canvas=null; photos.clear(); pairs.clear(); }

    // --- Reading ---

    private interface Job { void run(int from,int to) throws Exception; }
    private void split(int count,final Job job) throws Exception {
        List<Future<?>> all=new ArrayList<Future<?>>();
        for (int i=0;i<THREADS;i++) {
            final int from=i*count/THREADS,to=(i+1)*count/THREADS;
            if (from<to) all.add(pool.submit(new Callable<Object>() { public Object call() throws Exception { job.run(from,to); return null; } }));
        }
        Exception failed=null;
        for (Future<?> f:all) try { f.get(); } catch (Exception e) { failed=e; }
        if (failed!=null) throw failed;
    }
    private static void check(int ok,String what) { if (ok==0) throw new IllegalStateException(what); }

    private static byte[] read(File file) throws IOException {
        RandomAccessFile f=new RandomAccessFile(file,"r");
        try {
            byte[] b=new byte[(int)f.length()];
            f.readFully(b);
            return b;
        } finally { f.close(); }
    }

    private void prepare(final Photo p) throws Exception {
        final byte[] jpeg=read(p.file);
        final int[] rows=new int[433],rgb=new int[TW*TH];
        check(measure(jpeg,rows),"Unknown photo layout");
        p.gray[0]=new byte[W*H/4];
        split(216,new Job() { public void run(int a,int b) {
            check(unpack(jpeg,rows,a,b,null,0,null,p.gray[0]),"Photo");
            check(tiny(jpeg,rows,rgb,2*a,2*b),"Photo colors");
        } });
        for (int i=1;i<4;i++) {
            p.gray[i]=new byte[p.gray[i-1].length/4];
            check(halve(p.gray[i-1],W>>i,H>>i,p.gray[i]),"Shrink");
        }
        for (int i=0;i<rgb.length;i++) {
            int r=rgb[i]>>16&255,g=rgb[i]>>8&255,b=rgb[i]&255;
            p.color[0][i]=(byte)Math.max(1,(77*r+150*g+29*b+128)>>8);
            p.color[1][i]=(byte)(128+((127*b-84*g-43*r+128)>>8));
            p.color[2][i]=(byte)(128+((127*r-106*g-21*b+128)>>8));
        }
    }

    // --- Where the photos point ---

    private void overlap(int i) {
        Pair p=pairs.get(i);
        double[] at=new double[2];
        p.scale=stitch.scale;
        // At half height, where a photo reaches furthest.
        stitch.canvas(stitch.views.get(i+1),edgeX(stitch.views.get(i+1),false),edgeY(stitch.views.get(i+1),false),at);
        p.left=at[0];
        stitch.canvas(stitch.views.get(i),edgeX(stitch.views.get(i),true),edgeY(stitch.views.get(i),true),at);
        p.right=at[0];
    }
    // The middle of the photo's side that faces right or left in the world.
    private static double edgeX(Stitch.View v,boolean right) {
        double x=v.turn[0],y=v.turn[1],c=Math.cos(v.yaw),s=-Math.sin(v.yaw);
        double along=x*c+v.turn[6]*s,across=y*c+v.turn[7]*s;
        return Math.abs(along)>=Math.abs(across) ? along>0==right ? W-1 : 0 : (W-1)*.5;
    }
    private static double edgeY(Stitch.View v,boolean right) {
        double x=v.turn[0],y=v.turn[1],c=Math.cos(v.yaw),s=-Math.sin(v.yaw);
        double along=x*c+v.turn[6]*s,across=y*c+v.turn[7]*s;
        return Math.abs(along)>=Math.abs(across) ? (H-1)*.5 : across>0==right ? H-1 : 0;
    }

    /** Part of the canvas as seen by one photo. 0 marks places it does not show. @return whether all are there */
    private boolean render(int photo,double u0,double v0,double step,int w,int h,byte[] src,int shrink,byte[] out) {
        final int grid=8;
        Stitch.View view=stitch.views.get(photo);
        int gw=W/shrink,gh=H/shrink,nx=(w+grid-1)/grid+1;
        double[] at=new double[2];
        double[][] line=new double[2][2*nx];
        boolean[][] good=new boolean[2][nx];
        boolean whole=true;
        for (int y=0;y<h;y+=grid) {
            for (int k=y==0 ? 0 : 1;k<2;k++) for (int i=0;i<nx;i++) {
                good[k][i]=stitch.photo(view,u0+i*grid*step,v0+(y+k*grid)*step,at);
                line[k][2*i]=(at[0]+.5)/shrink-.5;
                line[k][2*i+1]=(at[1]+.5)/shrink-.5;
            }
            for (int i=0;i+1<nx;i++) {
                boolean ok=good[0][i] && good[0][i+1] && good[1][i] && good[1][i+1];
                int right=Math.min(grid,w-i*grid),low=Math.min(grid,h-y);
                for (int b=0;b<low;b++) {
                    double t=b/(double)grid;
                    double x0=line[0][2*i]+t*(line[1][2*i]-line[0][2*i]),x1=line[0][2*i+2]+t*(line[1][2*i+2]-line[0][2*i+2]);
                    double y0=line[0][2*i+1]+t*(line[1][2*i+1]-line[0][2*i+1]),y1=line[0][2*i+3]+t*(line[1][2*i+3]-line[0][2*i+3]);
                    int to=(y+b)*w+i*grid;
                    for (int a=0;a<right;a++,to++) {
                        double x=x0+a*(x1-x0)/grid,z=y0+a*(y1-y0)/grid;
                        if (!ok || x<0 || z<0 || x>=gw-1.01 || z>=gh-1.01) { out[to]=0; whole=false; continue; }
                        out[to]=(byte)Math.max(1,pick(src,gw,(float)x,(float)z)+.5f);
                    }
                }
            }
            double[] d=line[0]; line[0]=line[1]; line[1]=d;
            boolean[] g=good[0]; good[0]=good[1]; good[1]=g;
        }
        return whole;
    }
    private static float pick(byte[] src,int w,float x,float y) {
        int i=(int)x,j=(int)y,k=j*w+i;
        float fx=x-i,fy=y-j;
        float a=(src[k]&255)*(1-fx)+(src[k+1]&255)*fx,b=(src[k+w]&255)*(1-fx)+(src[k+w+1]&255)*fx;
        return a*(1-fy)+b*fy;
    }

    /** Keeps only detail, so that light and dark areas do not decide. */
    private static byte[] detail(byte[] in,int w,int h) {
        final int r=5;
        long[] sum=new long[(w+1)*(h+1)];
        int[] n=new int[(w+1)*(h+1)];
        for (int y=0;y<h;y++) for (int x=0,k=y*w;x<w;x++,k++) {
            int i=(y+1)*(w+1)+x+1,v=in[k]&255;
            sum[i]=sum[i-1]+sum[i-w-1]-sum[i-w-2]+v;
            n[i]=n[i-1]+n[i-w-1]-n[i-w-2]+(v>0 ? 1 : 0);
        }
        byte[] out=new byte[w*h];
        for (int y=0;y<h;y++) for (int x=0,k=y*w;x<w;x++,k++) {
            if (in[k]==0) continue;
            int a=Math.max(0,y-r)*(w+1),b=Math.min(h,y+r+1)*(w+1),c=Math.max(0,x-r),d=Math.min(w,x+r+1);
            long s=sum[b+d]-sum[b+c]-sum[a+d]+sum[a+c];
            int m=n[b+d]-n[b+c]-n[a+d]+n[a+c];
            out[k]=(byte)Math.max(1,Math.min(255,128+3*((in[k]&255)-(int)(s/m))));
        }
        return out;
    }

    private void align() throws Exception {
        final int n=pairs.size();
        // Roughly: slide each photo over its neighbor. The gyroscope can be off by several degrees.
        for (int i=0;i<n;i++) {
            overlap(i);
            Pair p=pairs.get(i);
            double step=16,extra=Math.toRadians(9)*stitch.scale;
            double[] a=stitch.reach(stitch.views.get(i)),b=stitch.reach(stitch.views.get(i+1));
            double u0=p.left-extra,v0=Math.max(a[2],b[2]);
            int w=Math.max(16,(int)((p.right+extra-u0)/step)),h=Math.max(16,(int)((Math.min(a[3],b[3])-v0)/step));
            byte[] left=new byte[w*h],right=new byte[w*h];
            render(i,u0,v0,step,w,h,photos.get(i).gray[3],16,left);
            render(i+1,u0,v0,step,w,h,photos.get(i+1).gray[3],16,right);
            float[] best=new float[3];
            int rx=Math.min(w-1,(int)(extra/step)),ry=Math.min(h-1,(int)(Math.toRadians(6)*stitch.scale/step));
            check(slide(detail(left,w,h),detail(right,w,h),w,h,rx,ry,Math.max(400,w*h/6),best),"Slide");
            host.log(String.format(java.util.Locale.US,"pair %d moved %.0f,%.0f px match=%.2f",i,best[0]*step,best[1]*step,Math.sqrt(Math.max(0,best[2]))));
            if (best[2]<.04f) continue;
            // It must explain more details than the sensors do. A pattern can match in the wrong place.
            compare(i,8,8,false);
            int sensors=p.matches.size();
            List<Stitch.View> before=stitch.copy();
            // Found further right in the second photo, so that one must turn left.
            stitch.shift(i+1,-best[0]*step/stitch.scale,-best[1]*step/stitch.scale);
            compare(i,8,8,false);
            if (p.matches.size()<sensors) { stitch.restore(before); host.log("pair "+i+" stays where the sensors saw it"); }
        }
        final int[][] passes={{8,8},{8,6},{4,7},{2,7},{2,5}}; // Pixels per step, then steps to search each way.
        final double[] widest={60,40,20,10,8};
        for (int pass=0;pass<passes.length;pass++) {
            final int step=passes[pass][0],reach=passes[pass][1];
            split(n,new Job() { public void run(int from,int to) { for (int i=from;i<to;i++) compare(i,step,reach,false); } });
            List<Stitch.Match> all=new ArrayList<Stitch.Match>();
            for (Pair p:pairs) all.addAll(p.matches);
            // The lens is only worth asking when there is enough to see.
            double typical=stitch.solve(all,pass>=2 && all.size()>=enough*n,widest[pass]);
            host.log(String.format(java.util.Locale.US,"pass %d places=%d miss=%.2f",pass,all.size(),typical));
        }
        // A scene that says little can mislead. Then the measured lens is better than a new guess.
        if (Math.abs(stitch.focal/stitch.firstFocal-1)>.05 || Math.abs(stitch.bend-stitch.firstBend)>.05) {
            host.log(String.format(java.util.Locale.US,"unlikely lens %.0f %.3f",stitch.focal,stitch.bend));
            stitch.focal=stitch.firstFocal;
            stitch.bend=stitch.firstBend;
            List<Stitch.Match> all=new ArrayList<Stitch.Match>();
            for (Pair p:pairs) all.addAll(p.matches);
            stitch.solve(all,false,20);
        }
        double[] misses=new double[4096];
        for (Pair p:pairs) for (Stitch.Match m:p.matches) if (compared<misses.length && m.weight>.2) { misses[compared++]=m.miss; p.found++; }
        java.util.Arrays.sort(misses,0,compared);
        miss=compared==0 ? 0 : misses[compared/2];
        // What turning alone cannot explain: close objects, seen from two places.
        split(n,new Job() { public void run(int from,int to) { for (int i=from;i<to;i++) { compare(i,4,12,true); leftovers(i); } } });
    }

    /** Finds the same details in two neighbors. */
    private void compare(int i,int step,int reach,boolean dense) {
        Pair p=pairs.get(i);
        p.matches.clear();
        overlap(i);
        final int n=24,m=n+2*reach,columns=dense ? 9 : 7,rows=dense ? 16 : 14;
        int level=step==2 ? 0 : step==4 ? 1 : 2;
        byte[] a=photos.get(i).gray[level],b=photos.get(i+1).gray[level],rough=photos.get(i).gray[2];
        Stitch.View first=stitch.views.get(i),second=stitch.views.get(i+1);
        double[] boxA=stitch.reach(first),boxB=stitch.reach(second),at=new double[2],to=new double[2];
        double top=Math.max(boxA[2],boxB[2]),bottom=Math.min(boxA[3],boxB[3]);
        double du=(p.right-p.left)/columns,dv=(bottom-top)/rows;
        if (du<=0 || dv<=0) return;
        byte[] patch=new byte[n*n],window=new byte[m*m];
        float[] f=new float[8];
        for (int y=0;y<rows;y++) for (int x=0;x<columns;x++) {
            // The spot with the most detail in this part of the overlap.
            double u=0,v=0,best=6;
            for (int k=0;k<9;k++) {
                double cu=p.left+(x+(k%3+.5)/3)*du,cv=top+(y+(k/3+.5)/3)*dv;
                if (!stitch.photo(second,cu,cv,to) || to[0]<0 || to[1]<0 || to[0]>W-1 || to[1]>H-1) continue;
                if (!stitch.photo(first,cu,cv,at)) continue;
                double s=corner(rough,(int)(at[0]/8),(int)(at[1]/8));
                if (s>best) { best=s; u=cu; v=cv; }
            }
            if (best<=6) continue;
            double half=(n-1)*.5*step,wide=(m-1)*.5*step;
            if (!render(i,u-half,v-half,step,n,n,a,step,patch) || !render(i+1,u-wide,v-wide,step,m,m,b,step,window)) continue;
            if (find(patch,n,window,m,f)==0 || f[2]<(dense ? .45f : .5f) || f[7]>.8f*f[2] || f[3]<0 || f[4]<0 || f[5]<0 || f[6]<0) continue;
            double bu=u+(f[0]-reach+peak(f[3],f[2],f[4]))*step,bv=v+(f[1]-reach+peak(f[5],f[2],f[6]))*step;
            if (!stitch.photo(first,u,v,at) || !stitch.photo(second,bu,bv,to)) continue;
            p.matches.add(new Stitch.Match(i,i+1,at[0],at[1],to[0],to[1],u,v,f[2]));
        }
    }
    private static double peak(double a,double b,double c) {
        double d=a-2*b+c;
        return d>=0 ? 0 : Math.max(-.5,Math.min(.5,.5*(a-c)/d));
    }
    /** Detail in both directions, so an edge alone does not count. */
    private static double corner(byte[] g,int x,int y) {
        final int w=TW,r=3;
        if (x<r+1 || y<r+1 || x>=w-r-1 || y>=TH-r-1) return 0;
        double xx=0,yy=0,xy=0;
        for (int j=-r;j<=r;j++) for (int i=-r;i<=r;i++) {
            int k=(y+j)*w+x+i;
            double dx=(g[k+1]&255)-(g[k-1]&255),dy=(g[k+w]&255)-(g[k-w]&255);
            xx+=dx*dx; yy+=dy*dy; xy+=dx*dy;
        }
        return (xx+yy-Math.sqrt((xx-yy)*(xx-yy)+4*xy*xy))/49;
    }

    /** How far each detail still is from its twin. Both photos later meet halfway, near the seam only. */
    private void leftovers(int i) {
        Pair p=pairs.get(i);
        double[] a=new double[2],b=new double[2];
        int n=p.matches.size();
        p.place=new double[3*n];
        p.offset=new double[2*n];
        for (int k=0;k<n;k++) {
            Stitch.Match m=p.matches.get(k);
            stitch.canvas(stitch.views.get(i),m.ax,m.ay,a);
            stitch.canvas(stitch.views.get(i+1),m.bx,m.by,b);
            p.place[3*k]=a[0]; p.place[3*k+1]=a[1];
            p.place[3*k+2]=m.score;
            p.offset[2*k]=b[0]-a[0]; p.offset[2*k+1]=b[1]-a[1];
        }
        p.matches.clear();
    }

    /** The smoothed offset at a canvas place, in canvas pixels. */
    private void offset(Pair p,double u,double v,double[] out) {
        double k=p.scale/stitch.scale,x=u*k,y=v*k,sum=.6,a=0,b=0;
        final double wide=1/(2*170.0*170.0);
        for (int i=0,n=p.offset.length/2;i<n;i++) {
            double dx=p.place[3*i]-x,dy=p.place[3*i+1]-y,d=(dx*dx+dy*dy)*wide;
            if (d>6) continue;
            double w=p.place[3*i+2]*Math.exp(-d);
            sum+=w; a+=w*p.offset[2*i]; b+=w*p.offset[2*i+1];
        }
        out[0]=a/(sum*k); out[1]=b/(sum*k);
    }
    private static double smooth(double t) { t=Math.max(0,Math.min(1,t)); return t*t*(3-2*t); }

    /** Photo place of a canvas place, with the small shifts toward both neighbors. */
    private boolean place(int i,double u,double v,double[] out,double[] spare) {
        double x=u,y=v;
        for (int side=0;side<2;side++) {
            int k=side==0 ? i-1 : i;
            if (k<0 || k>=pairs.size()) continue;
            Pair p=pairs.get(k);
            double f=stitch.scale/p.scale,t=(u-p.left*f)/((p.right-p.left)*f);
            // The left photo of the pair must be back in its own place where the overlap begins.
            double w=.5*(side==0 ? smooth((1-t)/.3) : -smooth(t/.3));
            if (w==0 || t<-.5 || t>1.5) continue;
            offset(p,u,v,spare);
            x+=w*spare[0]; y+=w*spare[1];
        }
        return stitch.photo(stitch.views.get(i),x,y,out);
    }

    // --- The frame around it ---

    private void frame(int mostPixels) {
        for (int tries=0;tries<3;tries++) {
            double u0=1e9,u1=-1e9,v0=1e9,v1=-1e9;
            for (Stitch.View v:stitch.views) {
                double[] r=stitch.reach(v);
                u0=Math.min(u0,r[0]); u1=Math.max(u1,r[1]); v0=Math.min(v0,r[2]); v1=Math.max(v1,r[3]);
            }
            int w=(int)((u1-u0)/CELL)+1,h=(int)((v1-v0)/CELL)+1;
            boolean[][] node=new boolean[h+1][w+1],full=new boolean[h][w];
            double[] at=new double[2],spare=new double[2];
            for (int i=0;i<photos.size();i++) {
                double[] r=stitch.reach(stitch.views.get(i));
                int from=Math.max(0,(int)((r[0]-u0)/CELL)-1),to=Math.min(w,(int)((r[1]-u0)/CELL)+2);
                for (int y=0;y<=h;y++) for (int x=from;x<=to;x++)
                    if (!node[y][x] && place(i,u0+x*CELL,v0+y*CELL,at,spare) && at[0]>4 && at[1]>4 && at[0]<W-5 && at[1]<H-5) node[y][x]=true;
            }
            for (int y=0;y<h;y++) for (int x=0;x<w;x++) full[y][x]=node[y][x] && node[y][x+1] && node[y+1][x] && node[y+1][x+1];
            int[] box=Stitch.inside(full);
            width=(box[2]-box[0])*CELL&~63;
            height=(box[3]-box[1])*CELL&~15;
            originU=u0+box[0]*CELL;
            originV=v0+box[1]*CELL;
            if (width<64 || height<64) throw new IllegalStateException("The photos do not overlap");
            if ((double)width*height<=mostPixels) return;
            stitch.scale*=Math.sqrt(.985*mostPixels/((double)width*height));
        }
        throw new IllegalStateException("Panorama too large");
    }

    private void mesh(int i) {
        Photo p=photos.get(i);
        double[] r=stitch.reach(stitch.views.get(i)),at=new double[2],spare=new double[2];
        int cells=(width+CELL-1)/CELL,rows=(height+CELL-1)/CELL;
        p.firstCell=Math.max(0,Math.min(cells-1,(int)Math.floor((r[0]-originU)/CELL)));
        int last=Math.max(p.firstCell+1,Math.min(cells,(int)Math.ceil((r[1]-originU)/CELL)));
        p.nodes=last-p.firstCell+1;
        p.mesh=new int[(rows+1)*p.nodes*NODE];
        for (int y=0,k=0;y<=rows;y++) for (int x=0;x<p.nodes;x++,k+=NODE) {
            if (!place(i,originU+(p.firstCell+x)*CELL,originV+y*CELL,at,spare)) { p.mesh[k]=p.mesh[k+1]=NOWHERE; continue; }
            // Places far outside only need to stay outside.
            p.mesh[k]=(int)(65536*Math.max(-7000,Math.min(W+7000,at[0])));
            p.mesh[k+1]=(int)(65536*Math.max(-7000,Math.min(H+7000,at[1])));
            p.mesh[k+2]=4096;
        }
    }

    // --- Where to cut, and evening out the light ---

    /** One photo's small colors over the cells of an overlap. NaN where it shows nothing. */
    private float[][] sample(Photo p,int c0,int c1,double light,double fall,float[] far) {
        final int n=CELL/SAMPLE,rows=(height+CELL-1)/CELL,w=(c1-c0)*n,h=rows*n;
        float[][] out=new float[3][w*h];
        for (int cy=0;cy<rows;cy++) for (int cx=c0;cx<c1;cx++) {
            int a=(cy*p.nodes+cx-p.firstCell)*NODE,b=a+NODE,c=a+p.nodes*NODE,d=c+NODE;
            boolean ok=cx>=p.firstCell && cx-p.firstCell+1<p.nodes && p.mesh[a]!=NOWHERE && p.mesh[b]!=NOWHERE && p.mesh[c]!=NOWHERE && p.mesh[d]!=NOWHERE;
            for (int j=0;j<n;j++) for (int i=0;i<n;i++) {
                int to=(cy*n+j)*w+(cx-c0)*n+i;
                out[0][to]=Float.NaN;
                if (!ok) continue;
                float s=(i+.5f)/n,t=(j+.5f)/n,q=1/65536f;
                float x=q*((p.mesh[a]*(1-s)+p.mesh[b]*s)*(1-t)+(p.mesh[c]*(1-s)+p.mesh[d]*s)*t);
                float y=q*((p.mesh[a+1]*(1-s)+p.mesh[b+1]*s)*(1-t)+(p.mesh[c+1]*(1-s)+p.mesh[d+1]*s)*t);
                if (x<8 || y<8 || x>W-9 || y>H-9) continue;
                float u=(x+.5f)/8-.5f,v=(y+.5f)/8-.5f,dx=(x-W*.5f)/(W*.5f),dy=(y-H*.5f)/(W*.5f),rr=dx*dx+dy*dy;
                float gain=(float)Math.exp(light+fall*rr);
                if (far!=null) far[to]=rr;
                out[0][to]=gain*pick(p.color[0],TW,u,v);
                for (int k=1;k<3;k++) out[k][to]=gain*(pick(p.color[k],TW,u,v)-128);
            }
        }
        return out;
    }

    private void cut() throws Exception {
        int n=photos.size(),rows=(height+CELL-1)/CELL,per=CELL/SAMPLE,h=rows*per;
        for (int i=0;i+1<n;i++) {
            Pair p=pairs.get(i);
            Photo a=photos.get(i),b=photos.get(i+1);
            p.c0=Math.max(a.firstCell,b.firstCell);
            p.c1=Math.min(a.firstCell+a.nodes-1,b.firstCell+b.nodes-1);
            if (p.c1-p.c0<4) throw new IllegalStateException("Photos "+(i+1)+" and "+(i+2)+" hardly overlap");
        }
        final double[] light=light();
        for (int i=0;i<n;i++) {
            int[] m=photos.get(i).mesh;
            for (int k=0;k<m.length;k+=NODE) if (m[k]!=NOWHERE) {
                double dx=(m[k]/65536.0-W*.5)/(W*.5),dy=(m[k+1]/65536.0-H*.5)/(W*.5);
                m[k+2]=(int)(4096*Math.exp(light[i]+light[n]*Math.min(1.7,dx*dx+dy*dy)));
            }
        }
        split(n-1,new Job() { public void run(int from,int to) { for (int i=from;i<to;i++) seam(i,light); } });
        for (int i=1;i<n;i++) mix(i);
    }

    private void seam(int i,double[] light) {
        int n=photos.size(),rows=(height+CELL-1)/CELL,per=CELL/SAMPLE,h=rows*per;
        Pair p=pairs.get(i);
        int w=(p.c1-p.c0)*per;
        float[][] a=sample(photos.get(i),p.c0,p.c1,light[i],light[n],null),b=sample(photos.get(i+1),p.c0,p.c1,light[i+1],light[n],null);
        p.light=new float[3][];
        float[][] cost=new float[h][w];
        for (int k=0;k<3;k++) { // Brightness, then the two colors.
            float[] d=new float[w*h];
            for (int j=0;j<d.length;j++) d[j]=a[0][j]!=a[0][j] || b[0][j]!=b[0][j] ? Float.NaN : a[k][j]-b[k][j];
            p.light[k]=even(d,w,h);
            for (int j=0;j<d.length;j++) cost[j/w][j%w]+=d[j]!=d[j] ? 80 : Math.abs(d[j]-p.light[k][j]);
        }
        double f=stitch.scale/p.scale,left=(p.left*f-originU)/SAMPLE-p.c0*per,right=(p.right*f-originU)/SAMPLE-p.c0*per;
        float[][] wide=new float[h][w];
        for (int y=0;y<h;y++) for (int x=0;x<w;x++) {
            float s=0,m=0;
            for (int q=-1;q<=1;q++) for (int r=-1;r<=1;r++) {
                int yy=Math.max(0,Math.min(h-1,y+q)),xx=Math.max(0,Math.min(w-1,x+r));
                s+=cost[yy][xx]; m=Math.max(m,cost[yy][xx]);
            }
            // The middle is sharpest in both photos, and the outer parts were bent to fit.
            double t=(x+.5-left)/(right-left)*2-1;
            wide[y][x]=s/9+.5f*m+(float)(3*t*t)+(Math.abs(t)>.56 ? 120*(float)(Math.abs(t)-.5) : 0);
        }
        int[] path=Stitch.path(wide);
        float sum0=0,worst=0;
        for (int y=0;y<h;y++) { float c=cost[y][path[y]]; sum0+=c; worst=Math.max(worst,c); }
        host.log(String.format(java.util.Locale.US,"seam %d differs by %.1f, at most %.0f",i,sum0/h,worst));
        // Plain walls have nothing to compare and still fit. These two show different things.
        if (p.found<4 && sum0/h>14) throw new IllegalStateException("Photos "+(i+1)+" and "+(i+2)+" do not fit together");
        p.seam=new int[height];
        for (int y=0;y<height;y++) {
            // Straight between samples, and averaged over a few of them.
            double sum=0;
            for (int q=-2;q<=2;q++) {
                double at=Math.max(0,Math.min(h-1.001,(y+.5)/SAMPLE-.5+q));
                int j=(int)at;
                sum+=path[j]+(at-j)*(path[Math.min(h-1,j+1)]-path[j]);
            }
            p.seam[y]=p.c0*CELL+(int)((sum/5+.5)*SAMPLE);
        }
    }

    /** Brightness of every photo and how much the lens darkens the edges, from what neighbors share. Logarithms. */
    private double[] light() throws Exception {
        final int n=photos.size(),per=CELL/SAMPLE,rows=(height+CELL-1)/CELL;
        final double[][] m=new double[n+1][n+2];
        for (int i=0;i<=n;i++) { m[i][i]+=i<n ? 400 : 100; }
        split(n-1,new Job() { public void run(int first,int last) { for (int i=first;i<last;i++) {
            Pair p=pairs.get(i);
            double[][] own=new double[n+1][n+2];
            float[] ra=new float[(p.c1-p.c0)*per*rows*per],rb=new float[ra.length];
            float[] a=sample(photos.get(i),p.c0,p.c1,0,0,ra)[0],b=sample(photos.get(i+1),p.c0,p.c1,0,0,rb)[0];
            // First the typical ratio, then only places near it. Moving things and clipped skies do not vote.
            double middle=0;
            for (int round=0;round<4;round++) {
                double sum=0,count=1e-6;
                for (int k=0;k<a.length;k+=3) if (a[k]>25 && b[k]>25 && a[k]<235 && b[k]<235) {
                    double d=Math.log(a[k]/b[k]);
                    if (round==0 || Math.abs(d-middle)<.5/(1<<round)) { sum+=d; count++; }
                }
                middle=sum/count;
            }
            for (int k=0;k<a.length;k+=3) if (a[k]>25 && b[k]>25 && a[k]<235 && b[k]<235) {
                double d=Math.log(a[k]/b[k]);
                if (Math.abs(d-middle)>.12) continue;
                int[] at={i,i+1,n};
                double[] c={1,-1,ra[k]-rb[k]};
                for (int x=0;x<3;x++) {
                    for (int y=0;y<3;y++) own[at[x]][at[y]]+=c[x]*c[y];
                    own[at[x]][n+1]-=c[x]*d;
                }
            }
            synchronized (m) { for (int x=0;x<=n;x++) for (int y=0;y<=n+1;y++) m[x][y]+=own[x][y]; }
        } } });
        // Small and well conditioned, so plain elimination is enough.
        double[] x=new double[n+1];
        for (int i=0;i<=n;i++) for (int j=i+1;j<=n;j++) {
            double f=m[j][i]/m[i][i];
            for (int k=i;k<=n+1;k++) m[j][k]-=f*m[i][k];
        }
        for (int i=n;i>=0;i--) {
            double s=m[i][n+1];
            for (int j=i+1;j<=n;j++) s-=m[i][j]*x[j];
            x[i]=s/m[i][i];
        }
        StringBuilder text=new StringBuilder("light");
        for (int i=0;i<n;i++) { x[i]=Math.max(-.7,Math.min(.7,x[i])); text.append(String.format(java.util.Locale.US," %.3f",Math.exp(x[i]))); }
        x[n]=Math.max(-.05,Math.min(.35,x[n]));
        host.log(text+String.format(java.util.Locale.US," edges=%.3f",x[n]));
        return x;
    }

    /** Blurs over about 200 pixels, ignoring missing places and anything that clearly is another object. */
    private static float[] even(float[] d,int w,int h) {
        float[] out=new float[w*h],n=new float[w*h],line=new float[Math.max(w,h)],count=new float[Math.max(w,h)];
        for (int i=0;i<d.length;i++) if (d[i]==d[i]) { float big=Math.abs(d[i]); float t=big>20 ? 20/big : 1; n[i]=t*t+1e-4f; out[i]=d[i]*n[i]; }
        final int r=11;
        for (int pass=0;pass<4;pass++) {
            boolean across=(pass&1)==0;
            int length=across ? w : h,lines=across ? h : w,step=across ? 1 : w,next=across ? w : 1;
            for (int y=0;y<lines;y++) {
                float s=0,c=0;
                int at=y*next;
                for (int x=-r;x<length;x++) {
                    if (x+r<length) { s+=out[at+(x+r)*step]; c+=n[at+(x+r)*step]; }
                    if (x-r-1>=0) { s-=line[x-r-1]; c-=count[x-r-1]; }
                    if (x>=0) { line[x]=out[at+x*step]; count[x]=n[at+x*step]; out[at+x*step]=s; n[at+x*step]=c; }
                    // line and count keep the values that this pass overwrites.
                }
            }
        }
        for (int i=0;i<out.length;i++) out[i]=n[i]>1e-3f ? out[i]/n[i] : 0;
        return out;
    }

    /** Spreads the difference in light over up to 400 pixels on each side of the seam. */
    private void mix(int i) {
        Photo p=photos.get(i);
        Pair q=pairs.get(i-1);
        int rows=(height+CELL-1)/CELL,per=CELL/SAMPLE,w=(q.c1-q.c0)*per,h=rows*per;
        double f=stitch.scale/q.scale;
        for (int y=0;y<=rows;y++) {
            int seam=q.seam[Math.min(height-1,y*CELL)];
            double half=Math.max(40,Math.min(400,Math.min(seam-(q.left*f-originU),q.right*f-originU-seam)-40));
            for (int x=0;x<p.nodes;x++) {
                int k=(y*p.nodes+x)*NODE,at=(p.firstCell+x)*CELL;
                double r=smooth((at-seam)/(2*half)+.5);
                if (p.mesh[k]==NOWHERE || r<=0 || r>=1) continue;
                int sx=Math.max(0,Math.min(w-1,(p.firstCell+x-q.c0)*per)),sy=Math.min(h-1,y*per);
                for (int c=0;c<3;c++) {
                    double d=4096*q.light[c][sy*w+sx];
                    p.mesh[k+3+c]=(int)(-r*d);
                    p.mesh[k+6+c]=(int)((1-r)*d);
                }
            }
        }
    }

    // --- The picture ---

    private void paint(int i,final byte[] full) throws Exception {
        final Photo p=photos.get(i);
        final byte[] jpeg=read(p.file);
        final int[] rows=new int[433];
        check(measure(jpeg,rows),"Unknown photo layout");
        // The same cleaning as a single photo at high ISO.
        final int strength=p.iso>=3200 ? 124 : p.iso>=1600 ? 108 : p.iso>=800 ? 80 : 0;
        final int[] map=strength>0 ? new int[TW*TH] : null;
        if (map!=null) {
            final int[] rgb=new int[TW*TH];
            split(TH,new Job() { public void run(int a,int b) { check(tiny(jpeg,rows,rgb,a,b),"Photo colors"); } });
            check(guide(rgb,null,0,TH),"Guide");
            split(TH,new Job() { public void run(int a,int b) { check(guide(rgb,map,a,b),"Guide"); } });
        }
        split(216,new Job() { public void run(int a,int b) { check(unpack(jpeg,rows,a,b,map,strength,full,null),"Photo"); } });
        final int[] seam;
        if (i>0) seam=pairs.get(i-1).seam;
        else java.util.Arrays.fill(seam=new int[height],-100000);
        split((height+CELL-1)/CELL,new Job() { public void run(int a,int b) {
            check(paint(full,canvas,width,height,p.mesh,p.nodes,p.firstCell,a,b,seam),"Paint");
        } });
    }

    /** The template's header for this size, with a restart marker after every row of blocks. */
    static byte[] header(byte[] template,int w,int h) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(255); out.write(0xd8);
        for (int p=2;p<template.length-4;) {
            int tag=template[p+1]&255,n=2+(template[p+2]&255)*256+(template[p+3]&255);
            if (tag==0xda) for (int v:new int[]{255,0xdd,0,4,w/16>>8,w/16&255}) out.write(v);
            if (tag!=0xdd) out.write(template,p,n);
            if (tag==0xda) break;
            p+=n;
        }
        byte[] b=out.toByteArray();
        for (int p=2;p<b.length-8;p+=2+(b[p+2]&255)*256+(b[p+3]&255)) if ((b[p+1]&255)==0xc0) {
            b[p+5]=(byte)(h>>8); b[p+6]=(byte)h; b[p+7]=(byte)(w>>8); b[p+8]=(byte)w;
            return b;
        }
        throw new IllegalArgumentException("JPEG template");
    }

    private void save(OutputStream out,final byte[] template,final Film film) throws Exception {
        final int bands=height/16,parts=(bands+BANDS-1)/BANDS;
        out.write(header(template,width,height));
        final byte[][] data=new byte[THREADS][width*16*BANDS*2];
        for (int start=0;start<parts;start+=THREADS) {
            List<Future<Integer>> jobs=new ArrayList<Future<Integer>>();
            for (int k=0;k<THREADS && start+k<parts;k++) {
                final int from=(start+k)*BANDS,to=Math.min(bands,from+BANDS),slot=k;
                jobs.add(pool.submit(new Callable<Integer>() { public Integer call() {
                    Film f=film==null ? new Film() : film;
                    return encode(canvas,width,height,from,to,template,f.config,f.seeds,f.cube,f.noise,f.glow,f.glowW,f.glowH,data[slot],new int[BANDS]);
                } }));
            }
            // Wait for all, even after a failure, because they still use the canvas.
            int[] sizes=new int[jobs.size()];
            Exception failed=null;
            for (int k=0;k<sizes.length;k++) try { sizes[k]=jobs.get(k).get(); } catch (Exception e) { failed=e; }
            if (failed!=null) throw failed;
            for (int k=0;k<sizes.length;k++) {
                if (sizes[k]<=0) throw new IOException("JPEG rows "+(start+k)*BANDS);
                out.write(data[k],0,sizes[k]);
            }
            host.progress(80+20*Math.min(parts,start+THREADS)/parts);
        }
    }
}
