package com.ecam.gc100;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * Viewfinder overlay drawn inside the exact GL viewfinder rect (4:3 or 16:9).
 * - 3 display levels: Standard, Pro (user-chosen guides) and Clean (no HUD)
 * - Pro guides are opt-in: thirds grid, electronic level, histogram, center mark
 * - AF brackets (white focusing, green locked, red failed)
 * - Double-exposure ghost, live slit-scan, self-timer countdown and shutter pulse
 */
public class HudOverlayView extends View {

    public static final int AF_IDLE = 0;
    public static final int AF_FOCUSING = 1;
    public static final int AF_LOCKED = 2;
    public static final int AF_FAILED = 3;

    public static final int INFO_CLEAN = 0; // Clean modern floating exposure dock (no grid/hist)
    public static final int INFO_PRO = 1;   // Canon Full HUD: Grid + Live Histogram + Meter + Status chips
    public static final int INFO_PURE = 2;  // Pure Stealth Viewfinder: Zero HUD clutter!

    // Pro display guides (Fujifilm-style custom display: the user picks what appears)
    public static final int GUIDE_GRID = 1;
    public static final int GUIDE_LEVEL = 2;
    public static final int GUIDE_HIST = 4;
    public static final int GUIDE_EV = 8;
    public static final int GUIDE_CENTER = 16;
    public static final int GUIDES_DEFAULT = GUIDE_GRID | GUIDE_LEVEL | GUIDE_HIST | GUIDE_EV;
    private static final float LEVEL_SNAP_DEG = 0.8f;

    private int guides = GUIDES_DEFAULT;
    private volatile float levelDeg = 0f;
    private volatile boolean levelValid = false;

    private int infoLevel = INFO_CLEAN;
    private final int[] histBins = new int[64];
    private float clipPercent = 0f;

    private int afState = AF_IDLE;
    private float afNormX = 0.5f;
    private float afNormY = 0.5f;
    private long flashUntilMs = 0L;

    // Active viewport rect (matches CameraGlView)
    private int vpX = 0, vpY = 0, vpW = 1280, vpH = 720;

    // Creative overlays
    private Bitmap ghostBitmap = null;
    private int ghostAlpha = 115;
    private Bitmap liveCanvasBitmap = null;
    private float scanProgress = -1f; // [0..1]
    private boolean scanVertical = false;
    private String centerCountdown = null;

    private final Paint matte = new Paint();
    private int guideFrame;
    public void setFrame(int frame) {
        guideFrame=frame;
        invalidate();
    }


    private final Paint gridPaint = new Paint();
    private final Paint frameBorderPaint = new Paint();
    private final Paint histBgPaint = new Paint();
    private final Paint histFillPaint = new Paint();
    private final Paint histStrokePaint = new Paint();
    private final Paint histBorderPaint = new Paint();
    private final Paint textPaint = new Paint();
    private final Paint afPaint = new Paint();
    private final Paint afShadowPaint = new Paint();
    private final Paint flashPaint = new Paint();
    private final Paint ghostPaint = new Paint();
    private final Paint scanlinePaint = new Paint();
    private final Paint countdownPaint = new Paint();
    private final Paint levelPaint = new Paint();
    private final Paint levelShadowPaint = new Paint();
    private final Paint centerPaint = new Paint();
    private final Path histPath = new Path();
    private final Path histCurvePath = new Path();
    private final RectF histRect = new RectF();
    private final Rect dstRect = new Rect();

    public HudOverlayView(Context context) {
        super(context);

        gridPaint.setColor(Color.argb(48, 255, 255, 255));
        gridPaint.setStrokeWidth(1.0f);

        frameBorderPaint.setColor(Color.argb(38, 255, 255, 255));
        frameBorderPaint.setStyle(Paint.Style.STROKE);
        frameBorderPaint.setStrokeWidth(1.0f);

        histBgPaint.setColor(Color.argb(175, 10, 12, 16));
        histBgPaint.setAntiAlias(true);
        histFillPaint.setColor(Color.argb(190, 232, 240, 250));
        histFillPaint.setAntiAlias(true);
        histStrokePaint.setColor(Color.argb(235, 255, 255, 255));
        histStrokePaint.setStyle(Paint.Style.STROKE);
        histStrokePaint.setStrokeWidth(1.6f);
        histStrokePaint.setAntiAlias(true);
        histBorderPaint.setColor(Color.argb(65, 255, 255, 255));
        histBorderPaint.setStyle(Paint.Style.STROKE);
        histBorderPaint.setStrokeWidth(1.0f);
        histBorderPaint.setAntiAlias(true);

        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(13f);
        textPaint.setTypeface(UiType.bold);
        textPaint.setAntiAlias(true);

        afPaint.setStyle(Paint.Style.STROKE);
        afPaint.setStrokeWidth(3.0f);
        afPaint.setStrokeCap(Paint.Cap.ROUND);
        afPaint.setAntiAlias(true);

        afShadowPaint.setStyle(Paint.Style.STROKE);
        afShadowPaint.setStrokeWidth(5.5f);
        afShadowPaint.setStrokeCap(Paint.Cap.ROUND);
        afShadowPaint.setColor(Color.argb(115, 0, 0, 0));
        afShadowPaint.setAntiAlias(true);

        flashPaint.setColor(Color.argb(105, 255, 255, 255));
        ghostPaint.setFilterBitmap(true);

        scanlinePaint.setColor(Color.parseColor("#FF6D00")); // Canon amber scanline
        scanlinePaint.setStrokeWidth(3f);

        countdownPaint.setColor(Color.argb(235, 255, 255, 255));
        countdownPaint.setTextSize(140f);
        countdownPaint.setTypeface(UiType.bold);
        countdownPaint.setTextAlign(Paint.Align.CENTER);
        countdownPaint.setAntiAlias(true);
        countdownPaint.setShadowLayer(12f, 0f, 4f, Color.BLACK);

        levelPaint.setStyle(Paint.Style.STROKE);
        levelPaint.setStrokeWidth(2.2f);
        levelPaint.setStrokeCap(Paint.Cap.ROUND);
        levelPaint.setAntiAlias(true);
        levelShadowPaint.setStyle(Paint.Style.STROKE);
        levelShadowPaint.setStrokeWidth(4.5f);
        levelShadowPaint.setStrokeCap(Paint.Cap.ROUND);
        levelShadowPaint.setColor(Color.argb(90, 0, 0, 0));
        levelShadowPaint.setAntiAlias(true);

        centerPaint.setColor(Color.argb(150, 255, 255, 255));
        centerPaint.setStrokeWidth(1.6f);
        centerPaint.setAntiAlias(true);
    }

    public void setGuides(int mask) {
        this.guides = mask;
        postInvalidate();
    }

    public int getGuides() { return guides; }

    /** True when the Pro screen is up and the given guide is enabled. */
    public boolean showsGuide(int guide) {
        return infoLevel == INFO_PRO && (guides & guide) != 0;
    }

    /** Horizon tilt in canvas degrees (0 = level). Pass valid=false to hide the level. */
    public void setLevel(float deg, boolean valid) {
        boolean changed = valid != levelValid || Math.abs(deg - levelDeg) >= 0.15f;
        levelDeg = deg;
        levelValid = valid;
        if (changed && showsGuide(GUIDE_LEVEL)) postInvalidate();
    }

    public void setViewport(int x, int y, int w, int h) {
        this.vpX = x; this.vpY = y; this.vpW = w; this.vpH = h;
        postInvalidate();
    }

    public void setInfoLevel(int level) {
        this.infoLevel = level % 3;
        postInvalidate();
    }

    public int getInfoLevel() { return infoLevel; }

    public void setGhostOverlay(Bitmap bmp, int alpha) {
        this.ghostBitmap = bmp;
        this.ghostAlpha = alpha;
        postInvalidate();
    }

    public void setLiveSlit(Bitmap bmp, float progress, boolean vertical) {
        this.liveCanvasBitmap = bmp;
        this.scanProgress = progress;
        this.scanVertical = vertical;
        postInvalidate();
    }

    public void setCenterCountdown(String text) {
        this.centerCountdown = text;
        postInvalidate();
    }

    public void setAfState(int state, float normX, float normY) {
        this.afState = state;
        this.afNormX = normX;
        this.afNormY = normY;
        postInvalidate();
    }

    public void setAfState(int state) {
        this.afState = state;
        postInvalidate();
    }

    public void triggerShutterFlash() {
        flashUntilMs = System.currentTimeMillis() + 85L;
        postInvalidate();
        postDelayed(new Runnable() {
            @Override public void run() { invalidate(); }
        }, 100L);
    }

    public void updateFromNv21(byte[] nv21, int width, int height) {
        if (nv21 == null || nv21.length < width * height) return;
        int[] bins = new int[64];
        int step = 10;
        int total = 0, clipped = 0;
        for (int y = 0; y < height; y += step) {
            int row = y * width;
            for (int x = 0; x < width; x += step) {
                int luma = nv21[row + x] & 0xFF;
                bins[luma >> 2]++;
                if (luma >= 248) clipped++;
                total++;
            }
        }
        if (total == 0) return;
        synchronized (histBins) {
            System.arraycopy(bins, 0, histBins, 0, 64);
            clipPercent = (100f * clipped) / total;
        }
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        int rx = vpX, ry = vpY, rw = (vpW > 0 ? vpW : w), rh = (vpH > 0 ? vpH : h);

        // 0a. Live Slit-Scan sweep inside active viewport
        Bitmap live = liveCanvasBitmap;
        if (live != null && !live.isRecycled() && scanProgress >= 0f) {
            if (!scanVertical) {
                int splitX = Math.round(scanProgress * rw);
                int srcSplit = Math.round(scanProgress * live.getWidth());
                if (splitX > 0 && srcSplit > 0) {
                    canvas.drawBitmap(live,
                            new Rect(0, 0, srcSplit, live.getHeight()),
                            new Rect(rx, ry, rx + splitX, ry + rh), null);
                }
                canvas.drawLine(rx + splitX, ry, rx + splitX, ry + rh, scanlinePaint);
            } else {
                int splitY = Math.round(scanProgress * rh);
                int srcSplit = Math.round(scanProgress * live.getHeight());
                if (splitY > 0 && srcSplit > 0) {
                    canvas.drawBitmap(live,
                            new Rect(0, 0, live.getWidth(), srcSplit),
                            new Rect(rx, ry, rx + rw, ry + splitY), null);
                }
                canvas.drawLine(rx, ry + splitY, rx + rw, ry + splitY, scanlinePaint);
            }
        }

        // 0b. Double Exposure Ghost Overlay
        Bitmap ghost = ghostBitmap;
        if (ghost != null && !ghost.isRecycled()) {
            ghostPaint.setAlpha(ghostAlpha);
            dstRect.set(rx, ry, rx + rw, ry + rh);
            canvas.drawBitmap(ghost, null, dstRect, ghostPaint);
        }

        // Subtle frame border when pillarboxed (4:3)
        if (rw < w - 10) {
            canvas.drawRect(rx, ry, rx + rw, ry + rh, frameBorderPaint);
        }

        // Composition only. Keep the full sensor area for focus and capture.
        int dx=0,dy=0;
        if (infoLevel==INFO_PRO && guideFrame!=0) {
            float aspect=guideFrame==1?1f:guideFrame==2?1.5f:2.39f;
            dx=Math.max(0,Math.round((rw-rh*aspect)*.5f));
            dy=Math.max(0,Math.round((rh-rw/aspect)*.5f));
            matte.setColor(0xaa080c0f);
            canvas.drawRect(rx,ry,rx+dx,ry+rh,matte);
            canvas.drawRect(rx+rw-dx,ry,rx+rw,ry+rh,matte);
            canvas.drawRect(rx,ry,rx+rw,ry+dy,matte);
            canvas.drawRect(rx,ry+rh-dy,rx+rw,ry+rh,matte);
            canvas.drawRect(rx+dx,ry+dy,rx+rw-dx,ry+rh-dy,frameBorderPaint);
        }

        // 1. Rule-of-thirds grid (Pro guide)
        if (showsGuide(GUIDE_GRID)) {
            int l=rx+dx,t=ry+dy,r=rx+rw-dx,b=ry+rh-dy;
            float x1=l+(r-l)/3f,x2=r-(r-l)/3f;
            float y1=t+(b-t)/3f,y2=b-(b-t)/3f;
            canvas.drawLine(x1,t,x1,b,gridPaint);
            canvas.drawLine(x2,t,x2,b,gridPaint);
            canvas.drawLine(l,y1,r,y1,gridPaint);
            canvas.drawLine(l,y2,r,y2,gridPaint);
        }

        // 1b. Center mark (Pro guide)
        if (showsGuide(GUIDE_CENTER)) {
            float cx = rx + rw * 0.5f, cy = ry + rh * 0.5f;
            canvas.drawLine(cx - 9f, cy, cx + 9f, cy, centerPaint);
            canvas.drawLine(cx, cy - 9f, cx, cy + 9f, centerPaint);
        }

        // 1c. Electronic level (Pro guide). Split line leaves the AF point clear;
        // fixed side ticks show true level, and the line turns green when it snaps.
        if (showsGuide(GUIDE_LEVEL) && levelValid && Math.abs(levelDeg) < 45f) {
            float cx = rx + rw * 0.5f, cy = ry + rh * 0.5f;
            boolean level = Math.abs(levelDeg) < LEVEL_SNAP_DEG;
            levelPaint.setColor(level ? Color.parseColor("#69F0AE") : Color.argb(200, 255, 255, 255));
            float inner = 64f, outer = Math.min(190f, rw * 0.22f);
            canvas.save();
            canvas.rotate(level ? 0f : levelDeg, cx, cy);
            canvas.drawLine(cx - outer, cy, cx - inner, cy, levelShadowPaint);
            canvas.drawLine(cx + inner, cy, cx + outer, cy, levelShadowPaint);
            canvas.drawLine(cx - outer, cy, cx - inner, cy, levelPaint);
            canvas.drawLine(cx + inner, cy, cx + outer, cy, levelPaint);
            canvas.restore();
            float tick = outer + 12f;
            canvas.drawLine(cx - tick - 14f, cy, cx - tick, cy, levelShadowPaint);
            canvas.drawLine(cx + tick, cy, cx + tick + 14f, cy, levelShadowPaint);
            canvas.drawLine(cx - tick - 14f, cy, cx - tick, cy, levelPaint);
            canvas.drawLine(cx + tick, cy, cx + tick + 14f, cy, levelPaint);
        }

        // 2. Modern Canon EOS R5 Open Corner-Bracket AF Reticle (with drop-shadow for sunlit visibility!)
        if (afState != AF_IDLE) {
            float cx = rx + afNormX * rw;
            float cy = ry + afNormY * rh;
            float halfW = (afState == AF_FOCUSING) ? 46f : 38f;
            float halfH = (afState == AF_FOCUSING) ? 36f : 30f;
            float arm = 14f;
            if (afState == AF_FOCUSING) afPaint.setColor(Color.WHITE);
            else if (afState == AF_LOCKED) afPaint.setColor(Color.parseColor("#00E676"));
            else afPaint.setColor(Color.parseColor("#FF5252"));

            drawAfBrackets(canvas, cx, cy, halfW, halfH, arm, afShadowPaint);
            drawAfBrackets(canvas, cx, cy, halfW, halfH, arm, afPaint);
            // Crisp center crosshair dot
            canvas.drawCircle(cx, cy, 2.5f, afPaint);
        }

        // 3. Luma histogram (Pro guide), tucked top-right inside the frame
        if (showsGuide(GUIDE_HIST)) {
            float hw = 168f, hh = 64f;
            float maxRight = Math.min(rx + rw, w - 134);
            float left = Math.max(rx + 16f, maxRight - hw - 14f);
            float top = Math.max(86f, ry+12f); // below the top status row, never under it
            histRect.set(left, top, left + hw, top + hh);
            canvas.drawRoundRect(histRect, 6f, 6f, histBgPaint);
            canvas.drawRoundRect(histRect, 6f, 6f, histBorderPaint);

            int maxBin = 1;
            int[] local = new int[64];
            float clip;
            synchronized (histBins) {
                System.arraycopy(histBins, 0, local, 0, 64);
                clip = clipPercent;
            }
            for (int v : local) if (v > maxBin) maxBin = v;

            float il = left + 8f, iw = hw - 16f, ib = top + hh - 7f, ih = hh - 14f;
            histFillPaint.setShader(new LinearGradient(0, top + 7f, 0, ib,
                    Color.argb(190, 240, 246, 255), Color.argb(30, 180, 200, 230), Shader.TileMode.CLAMP));

            histPath.reset();
            histCurvePath.reset();
            histPath.moveTo(il, ib);
            for (int i = 0; i < 64; i++) {
                float x = il + (i / 63f) * iw;
                float norm = (float) Math.sqrt((double) local[i] / maxBin);
                float py = ib - norm * ih;
                histPath.lineTo(x, py);
                if (i == 0) histCurvePath.moveTo(x, py);
                else histCurvePath.lineTo(x, py);
            }
            histPath.lineTo(il + iw, ib);
            histPath.close();
            canvas.drawPath(histPath, histFillPaint);
            canvas.drawPath(histCurvePath, histStrokePaint);

            // Highlight clipping: quiet until it matters (Canon-style blink warning, without the blink)
            if (clip > 1.0f) {
                textPaint.setColor(clip > 4.0f ? Color.parseColor("#FF5252") : Color.parseColor("#FFB300"));
                textPaint.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(String.format(java.util.Locale.US, "CLIP %.0f%%", clip), left + hw - 8f, top + hh + 17f, textPaint);
                textPaint.setTextAlign(Paint.Align.LEFT);
                canvas.drawRect(il + iw - 3f, top + 6f, il + iw, ib, textPaint);
            }
        }

        // 4. Self-Timer Countdown
        if (centerCountdown != null) {
            canvas.drawText(centerCountdown, rx + rw * 0.5f, ry + rh * 0.5f + 46f, countdownPaint);
        }

        // 5. Subtle shutter flash pulse inside frame
        if (System.currentTimeMillis() < flashUntilMs) {
            canvas.drawRect(rx, ry, rx + rw, ry + rh, flashPaint);
        }
    }

    private void drawAfBrackets(Canvas c, float cx, float cy, float hw, float hh, float arm, Paint p) {
        float l = cx - hw, r = cx + hw, t = cy - hh, b = cy + hh;
        // Top-left
        c.drawLine(l, t, l + arm, t, p); c.drawLine(l, t, l, t + arm, p);
        // Top-right
        c.drawLine(r - arm, t, r, t, p); c.drawLine(r, t, r, t + arm, p);
        // Bottom-left
        c.drawLine(l, b, l + arm, b, p); c.drawLine(l, b - arm, l, b, p);
        // Bottom-right
        c.drawLine(r - arm, b, r, b, p); c.drawLine(r, b - arm, r, b, p);
    }
}
