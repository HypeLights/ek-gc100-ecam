#ifndef ECAM_NATIVE
#pragma version(1)
#pragma rs java_package_name(com.ecam.gc100)

// API 16 RenderScript. Each invocation owns one scanline. Rows start at
// the exact LCG state used by FilmLooks.applyRecipeBand in the Java path.
int *pixels;
int *params;
static int clip8(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }
void root(const int *rowSeed, uint32_t x) {
#else
// AndroidBitmap RGBA_8888 stores red in the low byte on ARM.
static int clip8(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }
static void gradeRow(int *pixels, int *params, const int *rowSeed, uint32_t x) {
#endif
    int w = params[0];
    if (x >= (uint32_t)params[1]) return;
    int lk = params[2] & 0xFF, bwTint = (params[2] >> 8) & 0xFF;
    int grainAmp = params[3], nightChromaKeep256 = params[4];
    int doPush = params[5], nightInv256 = 256 - nightChromaKeep256;
    int *lut = params + 6, *gw = params + 262, *nightPushLut = params + 518;
    uint32_t seed = (uint32_t)*rowSeed;
    int *px = pixels + x*w;
    for (int i=0; i<w; ++i) {
        int c = px[i];
#ifdef ECAM_NATIVE
        c = (c & 0xff00) | ((c & 255) << 16) | ((c >> 16) & 255);
#endif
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

        if (lk == 0) {
            // PROVIA: pure clean tone curve + subtle highlight roll-off
            r = lut[r];
            g = lut[g];
            b = lut[b];
        } else if (lk == 1) {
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
            r = lut[clip8(nr)];
            g = lut[clip8(ng)];
            b = lut[clip8(nb)];
        } else if (lk == 2) {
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
            r = lut[clip8(nr)];
            g = lut[clip8(ng)];
            b = lut[clip8(nb)];
        } else if (lk == 3) {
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
            r = lut[clip8(nr)];
            g = lut[clip8(ng)];
            b = lut[clip8(nb)];
        } else if (lk == 4) {
            // Fuji Reala Ace / Portra 400: airy natural skin tones, delicate pastel contrast
            int l = (77 * r + 150 * g + 29 * b) >> 8;
            int nr = l + (((r - l) * 236) >> 8);
            int ng = l + (((g - l) * 230) >> 8);
            int nb = l + (((b - l) * 228) >> 8);
            nr = ((nr * 264) >> 8) + 5;
            ng = ((ng * 258) >> 8) + 4;
            nb = ((nb * 250) >> 8) + 4;
            r = lut[clip8(nr)];
            g = lut[clip8(ng)];
            b = lut[clip8(nb)];
        } else if (lk == 5) {
            // Fuji Velvia 50 Slide: lush emerald greens, deep cobalt skies + Color Chrome depth protection
            int l = (77 * r + 150 * g + 29 * b) >> 8;
            int mx = r > g ? (r > b ? r : b) : (g > b ? g : b);
            int mn = r < g ? (r < b ? r : b) : (g < b ? g : b);
            int cce = ((mx - mn) * 34) >> 8;
            int nr = l + (((r - l) * 316) >> 8) - cce;
            int ng = l + (((g - l) * 310) >> 8) - (cce >> 1);
            int nb = l + (((b - l) * 324) >> 8) - cce;
            r = lut[clip8(nr)];
            g = lut[clip8(ng)];
            b = lut[clip8(nb)];
        } else if (lk == 6) {
            // Fuji Acros+R B&W: dramatic Red-filter luminance + optional Warm Sepia / Cool Selenium toning
            int l = (128 * r + 102 * g + 26 * b) >> 8;
            int v = lut[clip8(l)];
            if (bwTint == 1) {
                int tw = gw[v];
                r = clip8(v + ((tw * 22) >> 8));
                g = clip8(v + ((tw * 7) >> 8));
                b = clip8(v - ((tw * 20) >> 8));
            } else if (bwTint == 2) {
                int tw = gw[v];
                r = clip8(v - ((tw * 16) >> 8));
                g = clip8(v - ((tw * 3) >> 8));
                b = clip8(v + ((tw * 24) >> 8));
            } else {
                r = v; g = v; b = v;
            }
        } else if (lk == 7) {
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
            r = lut[clip8(nr)];
            g = lut[clip8(ng)];
            b = lut[clip8(nb)];
        }

        // Organic Luminance-Weighted Monochrome Silver-Halide Film Grain
        if (grainAmp > 0) {
            seed = seed * 1664525u + 1013904223u;
            int luma = (77 * r + 150 * g + 29 * b) >> 8;
            int noise = ((int)((seed >> 16) & 0xFF) - 128); // -128..+127
            int delta = (noise * grainAmp * gw[luma]) >> 15;
            if (delta != 0) {
                r = clip8(r + delta);
                g = clip8(g + delta);
                b = clip8(b + delta);
            }
        }

#ifdef ECAM_NATIVE
        px[i] = 0xFF000000 | (b << 16) | (g << 8) | r;
#else
        px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
#endif
    }
}
