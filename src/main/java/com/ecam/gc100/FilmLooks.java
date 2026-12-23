package com.ecam.gc100;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;

/**
 * E-Cam film recipes, including Fuji-inspired JPEG interpretations.
 *  - Programs native 12-bit M-9MO ISP registers (GBAM 2D WB Shift, Hardware Tone 0x02:0x25, Chroma 0x02:0x0F)
 *  - Finishes with zero-float, zero-division 256-entry LUT + fixed-point Color Chrome Effect,
 *    Filmic Highlight Roll-Off, Split-Toning, Tone Bias (SOFT/STD/PUNCH), and
 *    Luminance-Weighted Organic Silver-Halide Film Grain (OFF/WEAK/STRONG).
 *  - Thread-safe band API (`applyRecipeBand`) for 4-core parallel Exynos 4412 16MP processing!
 */
public class FilmLooks {

    public static final int LOOK_STD = 0;      // PROVIA (Standard Neutral)
    public static final int LOOK_CHROME = 1;   // CL.CHROME (Fuji Classic Chrome)
    public static final int LOOK_CLNEG = 2;    // CL.NEG (Fuji Classic Negative / Superia)
    public static final int LOOK_NOSTNEG = 3;  // NOST.NEG (Fuji Nostalgic Negative / Amber Gold)
    public static final int LOOK_REALA = 4;    // REALA (Fuji Reala Ace / Soft Portra)
    public static final int LOOK_VELVIA = 5;   // VELVIA (Fuji Velvia 50 Slide)
    public static final int LOOK_ACROS = 6;    // ACROS (Fuji Acros+R Monochrome)
    public static final int LOOK_800T = 7;     // 800T (CineStill 800T Tungsten)

    public static final String[] LOOK_NAMES = {
            "PROVIA", "CL.CHROME", "CL.NEG", "NOST.NEG", "REALA", "VELVIA", "ACROS", "800T", "CHROME S", "NEG 400",
            "PETAL 100", "DUSK 250", "SILVER 500"
    };

    // UI names can evolve without changing stored IDs or filenames.
    static final String[] DISPLAY_NAMES = {
            "Provia", "Classic Chrome", "Classic Neg", "Nostalgic Neg", "Reala", "Velvia",
            "Acros", "800T", "Chrome S", "Neg 400", "Petal 100", "Dusk 250", "Silver 500"
    };
    static final int[] FILM_ACCENTS = {
            0xff90A4AE, // PROVIA
            0xff00E676, // CL.CHROME
            0xffFF7043, // CL.NEG
            0xffFFB300, // NOST.NEG
            0xffFFAB91, // REALA
            0xffAB47BC, // VELVIA
            0xffECEFF1, // ACROS
            0xff26C6DA, // 800T
            0xff97AC84, 0xffE68E64,
            0xfff1a9ad, 0xff77d5bc, 0xffb2c7de
    };

    public static final String[] GRAIN_LABELS = { "OFF", "WEAK", "STRONG" };
    public static final String[] TONE_LABELS = { "SOFT", "STD", "PUNCH" };
    public static final String[] BW_TINT_LABELS = { "NEUT", "WARM", "COOL" };
    public static final String[] FRAME_LABELS = { "NONE", "WHITE", "BLACK" };

    // 12-bit M-9MO Hardware Recipe Bases (stacked cleanly with user's custom 2D WB Shift!)
    // Indexed by persistent look ID. Cube-based films use neutral ISP bases.
    public static final int[] ISP_BASE_AB     = { 0, -2,  2,  3,  2,  1,  0, -3, 0, 0, 0, 0, 0 };
    public static final int[] ISP_BASE_GM     = { 0,  1,  3,  1, -2, -1,  0,  2, 0, 0, 0, 0, 0 };
    public static final int[] ISP_BASE_TONE   = { 3,  4,  4,  3,  2,  4,  5,  4, 3, 3, 3, 3, 3 };
    public static final int[] ISP_BASE_CHROMA = { 3,  2,  3,  4,  3,  5,  3,  3, 3, 3, 3, 3, 3 };

    // Precomputed 256-entry filmic tone curves (keyed by [look][toneIdx 0..2]) — zero runtime float math!
    static final int[][][] TONE_LUTS = new int[8][3][256];
    // Luminance-weighted organic grain envelope: peaks cleanly in midtones (0..256)
    static final int[] GRAIN_WEIGHT = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            float x = i / 255f;
            float w = 4f * x * (1f - x); // 0 in pure black/white, 1.0 in midtones
            GRAIN_WEIGHT[i] = Math.round(w * 256f);
        }
        // Per-look base curve params: { sContrast, shadowLift, hiRolloff }
        float[][] curveParams = {
                { 0.14f, 0.000f, 0.14f }, // 0 PROVIA: clean subtle highlight roll-off
                { 0.56f, 0.008f, 0.24f }, // 1 CL.CHROME: crisp documentary contrast + creamy highlights
                { 0.66f, 0.022f, 0.22f }, // 2 CL.NEG: punchy nostalgic S-curve + lifted matte toe
                { 0.36f, 0.018f, 0.28f }, // 3 NOST.NEG: dreamy amber roll-off + open warm shadows
                { 0.22f, 0.012f, 0.26f }, // 4 REALA: soft airy portrait highlights
                { 0.62f, 0.000f, 0.16f }, // 5 VELVIA: deep slide blacks + punchy midtones
                { 0.78f, 0.006f, 0.22f }, // 6 ACROS: dramatic rich micro-contrast + smooth highlights
                { 0.46f, 0.014f, 0.20f }  // 7 800T: cinematic contrast + soft toe
        };
        float[] toneDelta = { -0.22f, 0.0f, 0.24f }; // SOFT / STD / PUNCH
        for (int look = 0; look < 8; look++) {
            for (int t = 0; t < 3; t++) {
                float sc = Math.max(0.0f, curveParams[look][0] + toneDelta[t]);
                float lift = curveParams[look][1] + (t == 0 ? 0.014f : (t == 2 ? -0.006f : 0f));
                float roll = curveParams[look][2] + (t == 0 ? 0.08f : 0f);
                for (int i = 0; i < 256; i++) {
                    float x = i / 255f;
                    // Smooth S-curve around midtone
                    float y;
                    if (x < 0.5f) y = x - (0.5f - x) * x * sc;
                    else y = x + (x - 0.5f) * (1f - x) * sc;
                    // Authentic Fujifilm Highlight Roll-Off shoulder above 0.72
                    if (y > 0.72f && roll > 0f) {
                        float ex = (y - 0.72f) / 0.28f;
                        y = 0.72f + 0.28f * (ex / (1f + ex * roll * 1.4f)) * (1f + roll * 0.55f);
                    }
                    // Subtle matte shadow toe lift
                    if (lift > 0f) {
                        y = lift + y * (1f - lift * 0.85f);
                    }
                    TONE_LUTS[look][t][i] = clamp(Math.round(y * 255f));
                }
            }
        }
    }

    static int grainAmplitude(int look, int grain) {
        return grain == 1 ? 14 : grain == 2 ? 28 : look == LOOK_ACROS ? 8 : 0;
    }

    static int grainSeed(int look, int y) {
        return 0x517CC1B7 ^ (y * 7919) ^ (look * 104729);
    }

    public static boolean needsCpuPass(int look, int grainLevel, int toneIdx, float nightGain) {
        return look != LOOK_STD || grainLevel > 0 || toneIdx != 1 || nightGain > 1.01f;
    }

    public static int[] nv21ToArgb(byte[] nv21, int width, int height) {
        int frameSize = width * height;
        int[] out = new int[frameSize];
        for (int j = 0, yp = 0; j < height; j++) {
            int uvp = frameSize + (j >> 1) * width;
            int u = 0, v = 0;
            for (int i = 0; i < width; i++, yp++) {
                int y = (0xff & nv21[yp]) - 16;
                if (y < 0) y = 0;
                if ((i & 1) == 0) {
                    v = (0xff & nv21[uvp++]) - 128;
                    u = (0xff & nv21[uvp++]) - 128;
                }
                int y1192 = 1192 * y;
                int r = (y1192 + 1634 * v);
                int g = (y1192 - 833 * v - 400 * u);
                int b = (y1192 + 2066 * u);
                if (r < 0) r = 0; else if (r > 262143) r = 262143;
                if (g < 0) g = 0; else if (g > 262143) g = 262143;
                if (b < 0) b = 0; else if (b > 262143) b = 262143;
                out[yp] = 0xff000000 | ((r << 6) & 0xff0000) | ((g >> 2) & 0xff00) | ((b >> 10) & 0xff);
            }
        }
        return out;
    }

    public static Bitmap nv21ToBitmap(byte[] nv21, int width, int height, int look) {
        return nv21ToBitmap(nv21, width, height, look, 0, 1);
    }

    public static boolean hasHalation(int look) {
        return look == LOOK_800T || look == LOOK_NOSTNEG;
    }

    /**
     * Builds a tiny 144x108 (~62KB) soft optical highlight-halation bloom map in ~4ms!
     *  - LOOK_800T: fiery CineStill crimson-orange anti-halation glow around bright lamps/neons
     *  - LOOK_NOSTNEG: dreamy golden-amber optical bloom on sunlit highlights
     */
    public static Bitmap buildHalationMap(Bitmap src, int look) {
        if (src == null || src.isRecycled() || !hasHalation(look)) return null;
        final int mw = 160, mh = 120;
        Bitmap tiny = Bitmap.createScaledBitmap(src, mw, mh, true);
        int[] px = new int[mw * mh];
        tiny.getPixels(px, 0, mw, 0, 0, mw, mh);
        if (tiny != src) tiny.recycle();

        // Extract highlight energy above threshold (luma > 192, quadratic soft knee)
        int[] e1 = new int[mw * mh];
        int[] e2 = new int[mw * mh];
        final int thresh = (look == LOOK_800T) ? 190 : 202;
        final int span = 255 - thresh;
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
            int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
            int l = (77 * r + 150 * g + 29 * b) >> 8;
            int hi = (mx + l) >> 1;
            if (hi > thresh) {
                int ex = ((hi - thresh) * 255) / span;
                e1[i] = (ex * ex) >> 8; // 0..255 smooth quadratic highlight ramp
            }
        }
        // Two separable box-blur passes (radius 5 -> ~160px dreamy Gaussian glow on 16MP!)
        boxBlurH(e1, e2, mw, mh, 5);
        boxBlurV(e2, e1, mw, mh, 5);
        boxBlurH(e1, e2, mw, mh, 4);
        boxBlurV(e2, e1, mw, mh, 4);

        final int tr, tg, tb, boost;
        if (look == LOOK_800T) {
            // Iconic CineStill 800T red-orange halation bounce from film base
            tr = 255; tg = 64; tb = 16; boost = 310;
        } else {
            // Fujifilm Nostalgic Negative golden-amber highlight bloom
            tr = 255; tg = 168; tb = 42; boost = 215;
        }
        for (int i = 0; i < px.length; i++) {
            int v = (e1[i] * boost) >> 8;
            if (v > 255) v = 255;
            int r = (v * tr) >> 8;
            int g = (v * tg) >> 8;
            int b = (v * tb) >> 8;
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        Bitmap bloom = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888);
        bloom.setPixels(px, 0, mw, 0, 0, mw, mh);
        return bloom;
    }

    private static void boxBlurH(int[] src, int[] dst, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sum = src[row] * (r + 1);
            for (int k = 1; k <= r; k++) sum += src[row + Math.min(w - 1, k)];
            for (int x = 0; x < w; x++) {
                dst[row + x] = sum / div;
                int addX = Math.min(w - 1, x + r + 1);
                int subX = Math.max(0, x - r);
                sum += src[row + addX] - src[row + subX];
            }
        }
    }

    private static void boxBlurV(int[] src, int[] dst, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int x = 0; x < w; x++) {
            int sum = src[x] * (r + 1);
            for (int k = 1; k <= r; k++) sum += src[Math.min(h - 1, k) * w + x];
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = sum / div;
                int addY = Math.min(h - 1, y + r + 1);
                int subY = Math.max(0, y - r);
                sum += src[addY * w + x] - src[subY * w + x];
            }
        }
    }

    /**
     * Composites the soft bilinear-interpolated optical halation bloom onto a strip or full bitmap
     * using native Skia PorterDuff.Mode.SCREEN (rolls off smoothly, never harsh-clips!).
     */
    public static void applyHalationToBitmap(Bitmap target, int bandY, int totalH, Bitmap halationMap) {
        if (target == null || target.isRecycled() || halationMap == null || halationMap.isRecycled()) return;
        Canvas c = new Canvas(target);
        c.save();
        c.translate(0, -bandY);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SCREEN));
        synchronized (halationMap) {
            c.drawBitmap(halationMap, null, new Rect(0, 0, target.getWidth(), Math.max(1, totalH)), p);
        }
        c.restore();
    }

    public static Bitmap nv21ToBitmap(byte[] nv21, int width, int height, int look, int grainLevel, int toneIdx) {
        return nv21ToBitmap(nv21, width, height, look, grainLevel, toneIdx, 0);
    }

    public static Bitmap nv21ToBitmap(byte[] nv21, int width, int height, int look, int grainLevel, int toneIdx, int bwTint) {
        int[] px = nv21ToArgb(nv21, width, height);
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Bitmap hm = null;
        if (hasHalation(look)) {
            bmp.setPixels(px, 0, width, 0, 0, width, height);
            hm = buildHalationMap(bmp, look);
        }
        if (needsCpuPass(look, grainLevel, toneIdx, 1.0f)) {
            applyRecipeBand(px, width, height, 0, look, grainLevel, toneIdx, null, 256, bwTint);
        }
        bmp.setPixels(px, 0, width, 0, 0, width, height);
        if (hm != null) {
            applyHalationToBitmap(bmp, 0, height, hm);
            hm.recycle();
        }
        return bmp;
    }

    public static void applyLookInPlace(int[] px, int w, int h, int look) {
        applyRecipeBand(px, w, h, 0, look, 0, 1, null, 256);
    }

    public static void applyRecipeBand(int[] px, int w, int h, int globalStartY,
                                       int look, int grainLevel, int toneIdx,
                                       int[] nightPushLut, int nightChromaKeep256) {
        applyRecipeBand(px, w, h, globalStartY, look, grainLevel, toneIdx, nightPushLut, nightChromaKeep256, 0);
    }

    /**
     * Ultra-fast, zero-float, zero-division fixed-point Fujifilm recipe kernel.
     * Supports ACROS Warm/Cool B&W Toning (bwTint: 0=NEUT, 1=WARM Sepia-Silver, 2=COOL Selenium).
     * Safe to invoke concurrently across 4 Exynos 4412 CPU cores on disjoint row bands!
     */
    public static void applyRecipeBand(int[] px, int w, int h, int globalStartY,
                                       int look, int grainLevel, int toneIdx,
                                       int[] nightPushLut, int nightChromaKeep256, int bwTint) {
        grade(px,w,h,globalStartY,look,grainLevel,toneIdx,nightPushLut,nightChromaKeep256,bwTint,true);
    }

    // Generate the preview from the save kernel. Grain and spatial bloom are
    // applied after interpolation, never baked into individual lattice points.
    static int[] previewTable(int look,int tone,int tint,boolean grainEnabled,float gain) {
        if (FilmCube.uses(look) && gain<=1.01f) return FilmCube.table(look,tone);
        int[] colors=new int[FilmCube.SIZE];
        int n=0;
        for (int b=0;b<17;b++) for (int g=0;g<17;g++) for (int r=0;r<17;r++)
            colors[n++]=0xff000000|(Math.min(255,r*16)<<16)|(Math.min(255,g*16)<<8)|Math.min(255,b*16);
        if (needsCpuPass(look,grainEnabled?1:0,tone,gain)) {
            int[] push=gain>1.01f ? ImageProcessor.buildFilmicPushLut(gain) : null;
            grade(colors,289,17,0,look,0,tone,push,gain>2f?200:push==null?256:225,tint,false);
        }
        return colors;
    }

    private static void grade(int[] px,int w,int h,int globalStartY,int look,int grainLevel,
                              int toneIdx,int[] nightPushLut,int nightChromaKeep256,int bwTint,boolean addGrain) {
        if (px == null) return;
        if (FilmCube.uses(look)) {
            FilmCube.apply(px,w,h,globalStartY,look,grainLevel,toneIdx,nightPushLut,nightChromaKeep256);
            return;
        }
        int lk = (look >= 0 && look < 8) ? look : 0;
        int ti = (toneIdx >= 0 && toneIdx < 3) ? toneIdx : 1;
        int bt = (bwTint >= 0 && bwTint < 3) ? bwTint : 0;
        final int[] lut = TONE_LUTS[lk][ti];
        final int[] gw = GRAIN_WEIGHT;
        final boolean doPush = (nightPushLut != null);
        final int nightInv256 = 256 - nightChromaKeep256;

        int grainAmp = addGrain ? grainAmplitude(lk, grainLevel) : 0;
        int seed = grainSeed(lk, globalStartY);
        final int total = w * h;

        for (int i = 0; i < total; i++) {
            int c = px[i];
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;

            // Optional H10K / H20K filmic-shoulder night push (done in same single memory pass!)
            if (doPush) {
                r = nightPushLut[r];
                g = nightPushLut[g];
                b = nightPushLut[b];
                if (nightInv256 > 0) {
                    int nl = (77 * r + 150 * g + 29 * b) >> 8;
                    r = (r * nightChromaKeep256 + nl * nightInv256) >> 8;
                    g = (g * nightChromaKeep256 + nl * nightInv256) >> 8;
                    b = (b * nightChromaKeep256 + nl * nightInv256) >> 8;
                }
            }

            if (lk == LOOK_STD) {
                // PROVIA: pure clean tone curve + subtle highlight roll-off
                r = lut[r];
                g = lut[g];
                b = lut[b];
            } else if (lk == LOOK_CHROME) {
                // Fuji Classic Chrome: muted greens/cyans, Color Chrome depth, cool slate shadows, warm cream highlights
                int l = (77 * r + 150 * g + 29 * b) >> 8;
                int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
                int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
                int chroma = mx - mn;
                // Color Chrome Effect: deepen luminance slightly on dense saturated colors
                int cce = (chroma * 28) >> 8;
                // Cross-channel green restraint (Fuji Chrome shifts bright greens gently toward olive/slate)
                int nr = l + (((r - l) * 212) >> 8) - cce;
                int ng = l + (((g - l) * 184) >> 8) - cce;
                int nb = l + (((b - l) * 218) >> 8) - (cce >> 1);
                // Split tone: cool slate-blue shadows, warm neutral-cream highlights
                if (l < 112) {
                    int t = 112 - l;
                    nr -= (t * 14) >> 8;
                    nb += (t * 24) >> 8;
                } else if (l > 144) {
                    int t = l - 144;
                    nr += (t * 16) >> 8;
                    ng += (t * 8) >> 8;
                    nb -= (t * 14) >> 8;
                }
                r = lut[clamp(nr)];
                g = lut[clamp(ng)];
                b = lut[clamp(nb)];
            } else if (lk == LOOK_CLNEG) {
                // Fuji Classic Negative (Superia 400): iconic cyan-green shadows, warm copper-red midtones/highs, CCE
                int l = (77 * r + 150 * g + 29 * b) >> 8;
                int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
                int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
                int cce = ((mx - mn) * 24) >> 8;
                // Cross-channel Superia matrix: subtle warmth into reds, cool teal pull in greens/blues
                int nr = ((r * 272 + g * 8 - b * 12) >> 8) - (cce >> 1);
                int ng = ((r * 4 + g * 246 + b * 6) >> 8) - cce;
                int nb = ((b * 234 + g * 12) >> 8) - cce;
                if (l < 120) {
                    int t = 120 - l;
                    nr -= (t * 22) >> 8;
                    ng += (t * 28) >> 8;
                    nb += (t * 34) >> 8;
                } else {
                    int t = l - 120;
                    nr += (t * 26) >> 8;
                    ng += (t * 4) >> 8;
                    nb -= (t * 26) >> 8;
                }
                r = lut[clamp(nr)];
                g = lut[clamp(ng)];
                b = lut[clamp(nb)];
            } else if (lk == LOOK_NOSTNEG) {
                // Fuji Nostalgic Negative / Kodachrome Amber: glowing golden highlights, warm terracotta reds, soft teal sky
                int l = (77 * r + 150 * g + 29 * b) >> 8;
                int nr = (r * 274 + g * 10 - b * 8) >> 8;
                int ng = (r * 10 + g * 252 - b * 4) >> 8;
                int nb = (b * 226 + g * 10 + 14) >> 8;
                if (l > 118) {
                    int t = l - 118;
                    nr += (t * 28) >> 8;
                    ng += (t * 14) >> 8;
                    nb -= (t * 22) >> 8;
                } else {
                    int t = 118 - l;
                    nr += (t * 8) >> 8;
                    nb += (t * 12) >> 8;
                }
                r = lut[clamp(nr)];
                g = lut[clamp(ng)];
                b = lut[clamp(nb)];
            } else if (lk == LOOK_REALA) {
                // Fuji Reala Ace / Portra 400: airy natural skin tones, delicate pastel contrast
                int l = (77 * r + 150 * g + 29 * b) >> 8;
                int nr = l + (((r - l) * 236) >> 8);
                int ng = l + (((g - l) * 230) >> 8);
                int nb = l + (((b - l) * 228) >> 8);
                nr = ((nr * 264) >> 8) + 5;
                ng = ((ng * 258) >> 8) + 4;
                nb = ((nb * 250) >> 8) + 4;
                r = lut[clamp(nr)];
                g = lut[clamp(ng)];
                b = lut[clamp(nb)];
            } else if (lk == LOOK_VELVIA) {
                // Fuji Velvia 50 Slide: lush emerald greens, deep cobalt skies + Color Chrome depth protection
                int l = (77 * r + 150 * g + 29 * b) >> 8;
                int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
                int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
                int cce = ((mx - mn) * 34) >> 8;
                int nr = l + (((r - l) * 316) >> 8) - cce;
                int ng = l + (((g - l) * 310) >> 8) - (cce >> 1);
                int nb = l + (((b - l) * 324) >> 8) - cce;
                r = lut[clamp(nr)];
                g = lut[clamp(ng)];
                b = lut[clamp(nb)];
            } else if (lk == LOOK_ACROS) {
                // Fuji Acros+R B&W: dramatic Red-filter luminance + optional Fujifilm Warm Sepia / Cool Selenium toning!
                int l = (128 * r + 102 * g + 26 * b) >> 8;
                int v = lut[clamp(l)];
                if (bt == 1) {
                    int tw = gw[v]; // peaks in midtones, pure black & white stay crisp!
                    r = clamp(v + ((tw * 22) >> 8));
                    g = clamp(v + ((tw * 7) >> 8));
                    b = clamp(v - ((tw * 20) >> 8));
                } else if (bt == 2) {
                    int tw = gw[v];
                    r = clamp(v - ((tw * 16) >> 8));
                    g = clamp(v - ((tw * 3) >> 8));
                    b = clamp(v + ((tw * 24) >> 8));
                } else {
                    r = v; g = v; b = v;
                }
            } else if (lk == LOOK_800T) {
                // CineStill 800T Tungsten: cool cyan-teal shadows, warm sodium-amber highlights
                int l = (77 * r + 150 * g + 29 * b) >> 8;
                int nr = r, ng = g, nb = b;
                if (l < 128) {
                    int t = 128 - l;
                    nr -= (t * 32) >> 8;
                    ng += (t * 14) >> 8;
                    nb += (t * 48) >> 8;
                } else {
                    int t = l - 128;
                    nr += (t * 48) >> 8;
                    ng += (t * 16) >> 8;
                    nb -= (t * 32) >> 8;
                }
                r = lut[clamp(nr)];
                g = lut[clamp(ng)];
                b = lut[clamp(nb)];
            }

            // Organic Luminance-Weighted Monochrome Silver-Halide Film Grain
            if (grainAmp > 0) {
                seed = seed * 1664525 + 1013904223;
                int luma = (77 * r + 150 * g + 29 * b) >> 8;
                int noise = (((seed >> 16) & 0xFF) - 128); // -128..+127
                int delta = (noise * grainAmp * gw[luma]) >> 15;
                if (delta != 0) {
                    r = clamp(r + delta);
                    g = clamp(g + delta);
                    b = clamp(b + delta);
                }
            }

            px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
    }

    public static Bitmap blendDoubleExposure(Bitmap a, Bitmap b, int look) {
        return blendDoubleExposure(a, b, look, 0, 1);
    }

    public static Bitmap blendDoubleExposure(Bitmap a, Bitmap b, int look, int grainLevel, int toneIdx) {
        int w = Math.min(a.getWidth(), b.getWidth());
        int h = Math.min(a.getHeight(), b.getHeight());
        int[] pa = new int[w * h];
        int[] pb = new int[w * h];
        a.getPixels(pa, 0, w, 0, 0, w, h);
        b.getPixels(pb, 0, w, 0, 0, w, h);
        for (int i = 0; i < pa.length; i++) {
            int ca = pa[i], cb = pb[i];
            int ra = (ca >> 16) & 0xFF, ga = (ca >> 8) & 0xFF, ba = ca & 0xFF;
            int rb = (cb >> 16) & 0xFF, gb = (cb >> 8) & 0xFF, bb = cb & 0xFF;
            int sr = 255 - (((255 - ra) * (255 - rb)) >> 8);
            int sg = 255 - (((255 - ga) * (255 - gb)) >> 8);
            int sb = 255 - (((255 - ba) * (255 - bb)) >> 8);
            int r = (sr * 166 + ((ra + rb) >> 1) * 90) >> 8;
            int g = (sg * 166 + ((ga + gb) >> 1) * 90) >> 8;
            int bl = (sb * 166 + ((ba + bb) >> 1) * 90) >> 8;
            pa[i] = 0xFF000000 | (clamp(r) << 16) | (clamp(g) << 8) | clamp(bl);
        }
        if (needsCpuPass(look, grainLevel, toneIdx, 1.0f)) {
            applyRecipeBand(pa, w, h, 0, look, grainLevel, toneIdx, null, 256);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(pa, 0, w, 0, 0, w, h);
        return out;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
