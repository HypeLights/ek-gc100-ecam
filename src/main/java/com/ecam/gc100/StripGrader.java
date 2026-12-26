package com.ecam.gc100;

import android.content.Context;
import android.graphics.Bitmap;
import android.renderscript.Allocation;
import android.renderscript.Element;
import android.renderscript.RenderScript;
import android.util.Log;

/** API 16 CPU RenderScript. Retain one small strip, never a second full-size image. */
final class StripGrader {
    private static final int ROWS = 128;
    private static StripGrader cached;
    private static boolean disabled;

    private final RenderScript rs;
    private final ScriptC_grade script;
    private final Allocation pixels, params, seeds;
    private final int width;
    private final int[] buf, config = new int[518+256], states = new int[ROWS];

    private StripGrader(Context ctx, int w) {
        width = w;
        buf = new int[w*ROWS];
        rs = RenderScript.create(ctx.getApplicationContext());
        try {
            int id = ctx.getResources().getIdentifier("grade", "raw", ctx.getPackageName());
            script = new ScriptC_grade(rs, ctx.getResources(), id);
            Element i = Element.I32(rs);
            pixels = Allocation.createSized(rs, i, buf.length);
            params = Allocation.createSized(rs, i, config.length);
            seeds = Allocation.createSized(rs, i, ROWS);
            script.bind_pixels(pixels);
            script.bind_params(params);
        } catch (RuntimeException e) { rs.destroy(); throw e; }
          catch (Error e) { rs.destroy(); throw e; }
    }

    private static void release() {
        StripGrader old = cached;
        cached = null;
        if (old != null) {
            try { old.rs.destroy(); } catch (Throwable ignored) {}
        }
    }

    static void configure(int[] c,int w,int look,int grain,int tone,int[] push,int keep) {
        configure(c,w,look,grain,tone,push,keep,0);
    }

    static void configure(int[] c,int w,int look,int grain,int tone,int[] push,int keep,int bwTint) {
        c[0]=w; c[2]=(look & 0xFF) | ((bwTint & 0xFF) << 8); c[3]=FilmLooks.grainAmplitude(look,grain);
        c[4]=keep; c[5]=push==null ? 0 : 1;
        System.arraycopy(FilmLooks.TONE_LUTS[FilmCube.uses(look)?0:look][tone],0,c,6,256);
        System.arraycopy(FilmLooks.GRAIN_WEIGHT,0,c,262,256);
        if (push!=null) System.arraycopy(push,0,c,518,256);
    }

    // Only decline before touching the bitmap. If a dispatch fails halfway through,
    // re-read the uncommitted strip and finish the remainder in Java exactly once.
    static synchronized boolean tryGrade(Context ctx, Bitmap bitmap, int look, int grain,
                                         int tone, int[] push, int keep) {
        return tryGrade(ctx, bitmap, look, grain, tone, push, keep, 0);
    }

    static synchronized boolean tryGrade(Context ctx, Bitmap bitmap, int look, int grain,
                                         int tone, int[] push, int keep, int bwTint) {
        if (disabled || ctx == null || bitmap.getHeight()<512 || FilmCube.uses(look) || look<0 || look>=8
                || tone<0 || tone>=3) return false;
        int w = bitmap.getWidth();
        try {
            if (cached == null || cached.width != w) {
                release();
                cached = new StripGrader(ctx,w);
            }
        } catch (Throwable e) {
            disabled = true;
            Log.w("GC100Proc","RenderScript unavailable, using Java",e);
            return false;
        }
        StripGrader g = cached;
        int[] c = g.config;
        configure(c,w,look,grain,tone,push,keep,bwTint);

        // Advance the original 32-bit LCG one whole row via a single affine step.
        int mul=1, add=0;
        for (int i=0;i<w;i++) { mul*=1664525; add=add*1664525+1013904223; }
        int h=bitmap.getHeight(), band=(h+3)/4;
        int[] check = new int[w];
        for (int start=0; start<h; start+=band) {
            int end=Math.min(h,start+band);
            for (int y=start; y<end; y+=ROWS) {
                int n=Math.min(ROWS,end-y);
                bitmap.getPixels(g.buf,0,w,0,y,w,n);
                if (!disabled) {
                    try {
                        int seed=FilmLooks.grainSeed(look,y);
                        for (int i=0;i<n;i++) { g.states[i]=seed; seed=seed*mul+add; }
                        // Check a complete row on the first strip of every photo.
                        if (y==0) {
                            System.arraycopy(g.buf,0,check,0,w);
                            FilmLooks.applyRecipeBand(check,w,1,y,look,grain,tone,push,keep,bwTint);
                        }
                        c[1]=n;
                        g.params.copyFrom(c);
                        g.seeds.copyFrom(g.states);
                        g.pixels.copyFrom(g.buf);
                        g.script.forEach_root(g.seeds);
                        g.pixels.copyTo(g.buf);
                        if (y==0) {
                            for (int i=0;i<w;i++) if (g.buf[i]!=check[i])
                                throw new IllegalStateException("Recipe parity failed at "+i);
                        }
                    } catch (Throwable e) {
                        disabled=true;
                        release();
                        Log.w("GC100Proc","Switching to Java at row "+y,e);
                        if (y==0) return false;
                        bitmap.getPixels(g.buf,0,w,0,y,w,n);
                    }
                }
                if (disabled) FilmLooks.applyRecipeBand(g.buf,w,n,y,look,grain,tone,push,keep,bwTint);
                bitmap.setPixels(g.buf,0,w,0,y,w,n);
            }
        }
        return true;
    }

    static synchronized boolean active() { return cached!=null && !disabled; }
}
