package com.ecam.gc100;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Flagship Canon EOS R5 / Fujifilm-Grade Playback & Index Viewer (v9.0):
 *  - Guaranteed #1 latest-photo opening (even mid-save via live MainActivity pendingSave handoff!)
 *  - Silky 2-finger pinch-to-zoom (1x -> 8x) anchored at finger midpoint + Double-tap 3.5x focus check
 *  - 3-tier sharpness engine: 0ms 10-photo LruCache -> 2304x1728 -> BitmapRegionDecoder 1:1 native 16MP crop!
 *  - Canon-style Multi-Photo Index Grid Zoom-Out: 1x Single <-> 2x2 (4-up) <-> 3x3 (9-up) <-> 4x4 (16-up)
 *    with 48-tile .thumbs/ LruCache, OverScroller vertical fling, amber selection ring & instant tap-to-open
 *  - Smooth 60fps physical Zoom Rocker (slow & fast twist) + draggable tactile vertical Zoom Scroller rail
 *  - True 3-stage HUD show/hide (FULL HUD -> CLEAN -> PURE FULLSCREEN hiding ALL bars!)
 *  - Quick bottom Filmstrip Scrubber bar, Star Favorites (★), Highlight Clipping Alert, & Canon Zoom Navigator
 */
final class PlaybackPanel extends android.content.ContextWrapper {
    private final Runnable exit;
    private FrameLayout root;
    private volatile boolean closed;
    private int scanVersion;
    private final long requestedAt;
    private boolean drawn;
    private boolean detailDrawn;
    private int earlyDetailGen=-1;
    private Bitmap loadedDetail;
    private final Runnable saved=new Runnable() {
        public void run() { if (!closed) onPendingSaveCompleted(); }
    };

    PlaybackPanel(Activity owner, Runnable exit, long requestedAt) {
        super(owner);
        this.exit=exit;
        this.requestedAt=requestedAt;
    }

    private void finish() { if (!closed) exit.run(); }


    private static final String FAV_PREFS = "ecam_playback_favs";
    private static final float MAX_ZOOM = 8.0f;

    private static final int HUD_FULL = 0;   // Top bar + Bottom EXIF/Scrubber + Histogram + Zoom Scroller
    private static final int HUD_CLEAN = 1;  // Top bar only (unobstructed lower photo)
    private static final int HUD_HIDDEN = 2; // Pure 100% fullscreen photo (ALL HUD hidden; tap to restore!)

    private static class PhotoEntry {
        final Bitmap bmp;
        final int[] hist;
        final String exifSummary;
        final int origW, origH;
        final Bitmap clipMask; // tiny highlight-clipping overlay when >252

        PhotoEntry(Bitmap bmp, int[] hist, String exifSummary, int origW, int origH, Bitmap clipMask) {
            this.bmp = bmp;
            this.hist = hist;
            this.exifSummary = exifSummary;
            this.origW = origW;
            this.origH = origH;
            this.clipMask = clipMask;
        }
    }

    private final List<File> allPhotos = new ArrayList<File>();
    private final List<File> photos = new ArrayList<File>();
    private final Set<String> favorites = new HashSet<String>();
    private final Set<String> selectedNames = new HashSet<String>();
    private int gridFilter = 0; // 0=ALL, 1=FAVS, 2=VIDS
    private boolean selectMode = false;
    private int index = 0;
    private volatile String savingPendingPath = null;

    // Fujifilm Re-Develop Studio state (v10.0)
    private boolean redevMode = false;
    private boolean redevSaving = false;
    private int redevLook = FilmLooks.LOOK_STD;
    private int redevGrain = 0;
    private int redevTone = 1;
    private int redevBwTint = 0;
    private int redevFrame = 0;
    private Bitmap redevBaseBmp = null;
    private Bitmap redevPreviewBmp = null;
    private String redevExifLine = "";
    private final AtomicInteger redevGen = new AtomicInteger(0);

    // Single-photo render state
    private Bitmap currentBmp = null;
    private Bitmap currentHiResBmp = null;
    private String currentHiResPath = null;
    private Bitmap currentTileBmp = null;
    private Rect currentTileSrcRect = null;
    private Bitmap currentClipMask = null;
    private int currentOrigW = 0, currentOrigH = 0;
    private final int[] photoHist = new int[64];

    // Grid mode state: 1 = Single Photo, 2 = 2x2 (4-up), 3 = 3x3 (9-up), 4 = 4x4 (16-up)
    private int gridCols = 1;
    private float gridScrollY = 0f;
    private OverScroller gridScroller;
    private VelocityTracker gridVel;

    // Smooth zoom & pan state
    private float zoomScale = 1f;
    private float panX = 0f, panY = 0f;
    private ValueAnimator zoomAnim = null;
    private int rockerDir = 0;       // -1 out, 0 idle, +1 in
    private boolean rockerFast = false;
    private long zoomOutDetentUntil = 0L;

    // HUD & viewer feature flags
    private int hudMode = HUD_FULL;
    private boolean showClipAlert = false;
    private boolean confirmDelete = false;

    // Async pipelines & caches
    private final Handler uiHandler = new Handler(Looper.getMainLooper()) {
        @Override public void dispatchMessage(android.os.Message msg) {
            if (!closed) super.dispatchMessage(msg);
        }
    };
    private final ExecutorService decodeExec = Executors.newFixedThreadPool(3);
    private final ExecutorService gridExec = Executors.newFixedThreadPool(2);
    private final AtomicInteger loadGen = new AtomicInteger(0);
    private final AtomicInteger tileGen = new AtomicInteger(0);
    private final LruCache<String, PhotoEntry> photoCache = new LruCache<String, PhotoEntry>(10);
    private final LruCache<String, Bitmap> gridThumbCache = new LruCache<String, Bitmap>(48);
    private final Set<String> gridInFlight = Collections.synchronizedSet(new HashSet<String>());

    // UI widgets
    private PhotoCanvasView photoView;
    private LinearLayout topBar;
    private LinearLayout bottomGroup;
    private FilmstripScrubView scrubView;
    private LinearLayout bottomBar;
    private ZoomScrollerView zoomRail;
    private TextView counterText;
    private TextView exifText;
    private Button editBtn;
    private Button gridBtn;
    private Button filterBtn;
    private Button selectBtn;
    private Button batchStarBtn;
    private Button starBtn;
    private Button clipBtn;
    private Button wifiBtn;
    private Button hudBtn;
    private Button deleteBtn;
    private Button playVideoBtn;
    private LinearLayout wifiQrCard;
    private ImageView wifiQrImg;
    private TextView wifiQrUrlTxt;
    private Bitmap wifiQrBmp;
    private WifiPhotoServer wifiServer;

    // Re-Develop Studio Drawer widgets
    private LinearLayout redevPanel;
    private Button redevGrainBtn, redevToneBtn, redevTintBtn, redevFrameBtn, redevSaveBtn;
    private LinearLayout redevLookRow;
    private final LinearLayout[] redevLookCards = new LinearLayout[FilmLooks.LOOK_NAMES.length];
    private final TextView[] redevLookTexts = new TextView[FilmLooks.LOOK_NAMES.length];

    // Gesture detectors
    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;
    private float lastTouchX, lastTouchY;
    private float downTouchX, downTouchY;
    private boolean isDragging = false;
    private boolean pinchActive = false;
    private boolean pinchGridTriggered = false;
    private long lastPinchEndMs = 0L;

    // 60fps continuous physical zoom rocker loop
    private final Runnable rockerTickTask = new Runnable() {
        @Override public void run() {
            if (rockerDir == 0 || gridCols > 1) return;
            float factor = rockerFast ? 1.085f : 1.042f;
            float next = (rockerDir > 0) ? (zoomScale * factor) : (zoomScale / factor);
            if (rockerDir < 0 && zoomScale > 1.001f && next <= 1.0f) {
                setZoomCentered(1.0f);
                zoomOutDetentUntil = System.currentTimeMillis() + 300L;
                rockerDir = 0;
                return;
            }
            if (rockerDir < 0 && zoomScale <= 1.001f) {
                if (System.currentTimeMillis() >= zoomOutDetentUntil) {
                    stepGridMode(1);
                    rockerDir = 0;
                }
                return;
            }
            setZoomCentered(next);
            if (zoomScale >= MAX_ZOOM - 0.01f && rockerDir > 0) {
                rockerDir = 0;
                return;
            }
            uiHandler.postDelayed(this, 16L);
        }
    };

    // Debounced 1:1 native 16MP crop tile decoder when zoomed > 3.0x
    private final Runnable tileDecodeTask = new Runnable() {
        @Override public void run() {
            if (gridCols == 1 && zoomScale > 3.0f && !photos.isEmpty()) {
                triggerNativeRegionTile(photos.get(index));
            }
        }
    };

    private final Runnable gridFlingTick = new Runnable() {
        @Override public void run() {
            if (gridCols > 1 && gridScroller.computeScrollOffset()) {
                gridScrollY = clampGridScroll(gridScroller.getCurrY());
                photoView.invalidate();
                uiHandler.postDelayed(this, 16L);
            }
        }
    };

    FrameLayout open(String path) {
        gridScroller=new OverScroller(this);
        loadFavorites();
        if (path!=null) {
            File first=new File(path);
            allPhotos.add(first);
            photos.add(first);
            if (path.equals(MainActivity.pendingSavePath)) savingPendingPath=path;
        }
        buildUi();
        setupGestures();
        MainActivity.pendingSaveListener=saved;
        if (!photos.isEmpty()) showPhoto(0);
        refreshList();
        return root;
    }

    // The first image never waits for a directory walk or the thumbnail warmer.
    private void refreshList() {
        final int request=++scanVersion;
        gridExec.execute(new Runnable() {
            public void run() {
                final List<File> files=MediaIndex.scan();
                uiHandler.post(new Runnable() {
                    public void run() {
                        if (request!=scanVersion) return;
                        String selected=photos.isEmpty()?null:photos.get(index).getAbsolutePath();
                        allPhotos.clear();
                        allPhotos.addAll(files);
                        if (savingPendingPath!=null) {
                            File pending=new File(savingPendingPath);
                            allPhotos.remove(pending);
                            allPhotos.add(0,pending);
                        }
                        rebuildFilteredPhotos(selected);
                        if (photos.isEmpty()) {
                            loadGen.incrementAndGet();
                            currentBmp=null;
                            currentHiResBmp=null;
                            clearRegionTile();
                            counterText.setText("No photos");
                            exifText.setText("");
                            playVideoBtn.setVisibility(View.GONE);
                        } else if (gridCols==1) {
                            File cur=photos.get(index);
                            if (!cur.getAbsolutePath().equals(selected)) showPhoto(index);
                            else counterText.setText(String.format(Locale.US,"%d / %d   %s",
                                    index+1,photos.size(),cur.getName()));
                        }
                        updateGridTopBarState();
                        photoView.invalidate();
                        scrubView.invalidate();
                    }
                });
            }
        });
    }

    // Only read the file after the writer atomically publishes it. Keep
    // pending guards on edit/delete until normal save completion.
    void onJpegPublished(final String path) {
        if (closed || !path.equals(savingPendingPath) || gridCols!=1 || photos.isEmpty() ||
                !path.equals(photos.get(index).getAbsolutePath()) || ParallelJpeg.headroom()<64) return;
        final int generation=loadGen.get();
        if (generation==earlyDetailGen) return;
        earlyDetailGen=generation;
        final File file=photos.get(index);
        android.util.Log.i("ECamReview","detailStartMs="+(android.os.SystemClock.elapsedRealtime()-requestedAt));
        decodeExec.execute(new Runnable() {
            public void run() {
                if (closed || generation!=loadGen.get()) return;
                final PhotoEntry entry=decodePhotoEntry(file,false,false);
                uiHandler.post(new Runnable() {
                    public void run() {
                        if (closed || loadGen.get()!=generation || gridCols!=1 || photos.isEmpty()
                                || !photos.get(index).equals(file)) return;
                        if (entry==null || entry.bmp==null) {
                            earlyDetailGen=-1;
                            if (savingPendingPath==null) reloadKeepingZoom();
                            return;
                        }
                        photoCache.put(path,entry);
                        applyEntryToUi(entry);
                        if (zoomScale>1.05f) scheduleHighResChecks();
                        if (savingPendingPath==null) preloadNeighbors(index);
                    }
                });
            }
        });
    }

    private void reloadKeepingZoom() {
        float scale=zoomScale,x=panX,y=panY;
        showPhoto(index);
        zoomScale=scale; panX=x; panY=y;
        if (scale>1.05f) scheduleHighResChecks();
    }

    private void onPendingSaveCompleted() {
        String path=savingPendingPath;
        if (path==null || path.equals(MainActivity.pendingSavePath)) return;
        savingPendingPath=null;
        boolean reading=earlyDetailGen==loadGen.get();
        if (!reading) photoCache.remove(path);
        gridThumbCache.remove(path);
        boolean viewing=!photos.isEmpty() && photos.get(index).getAbsolutePath().equals(path);
        if (viewing && gridCols==1 && new File(path).isFile()) {
            if (!reading) reloadKeepingZoom();
            else if (photoCache.get(path)!=null) preloadNeighbors(index);
        }
        refreshList();
    }

    private void loadFavorites() {
        SharedPreferences sp = getSharedPreferences(FAV_PREFS, MODE_PRIVATE);
        Set<String> s = sp.getStringSet("stars", null);
        if (s != null) favorites.addAll(s);
    }

    private void toggleFavorite() {
        if (photos.isEmpty()) return;
        String name = photos.get(index).getName();
        if (favorites.contains(name)) favorites.remove(name);
        else favorites.add(name);
        getSharedPreferences(FAV_PREFS, MODE_PRIVATE).edit()
                .putStringSet("stars", new HashSet<String>(favorites)).apply();
        updateStarVisual();
        photoView.invalidate();
    }

    private void updateStarVisual() {
        boolean starred = !photos.isEmpty() && favorites.contains(photos.get(index).getName());
        starBtn.setText(starred ? "★" : "☆");
        starBtn.setTextColor(starred ? Color.parseColor("#FFD54F") : Color.WHITE);
    }

    private void loadPhotoList() {
        allPhotos.clear();
        scanVersion++;
        allPhotos.addAll(MediaIndex.scan());
        rebuildFilteredPhotos(null);
    }

    private void rebuildFilteredPhotos(String preservePath) {
        photos.clear();
        for (File f : allPhotos) {
            String name = f.getName();
            boolean isVid = name.toLowerCase(Locale.US).endsWith(".mp4");
            if (gridFilter == 1 && !favorites.contains(name)) continue;
            if (gridFilter == 2 && !isVid) continue;
            photos.add(f);
        }
        if (preservePath != null) {
            int found = -1;
            for (int i = 0; i < photos.size(); i++) {
                if (preservePath.equals(photos.get(i).getAbsolutePath())) { found = i; break; }
            }
            index = (found >= 0) ? found : 0;
        } else if (index >= photos.size()) {
            index = Math.max(0, photos.size() - 1);
        }
    }

    private void cycleGridFilter() {
        String curPath = (!photos.isEmpty() && index >= 0 && index < photos.size())
                ? photos.get(index).getAbsolutePath() : null;
        gridFilter = (gridFilter + 1) % 3;
        selectedNames.clear();
        confirmDelete = false;
        rebuildFilteredPhotos(curPath);
        updateGridTopBarState();
        gridScrollY = 0f;
        if (gridCols > 1) {
            photoView.invalidate();
        } else if (!photos.isEmpty()) {
            showPhoto(index);
        } else {
            currentBmp = null;
            photoView.invalidate();
        }
    }

    private void setSelectMode(boolean on) {
        selectMode = on;
        selectedNames.clear();
        confirmDelete = false;
        updateGridTopBarState();
        photoView.invalidate();
    }

    private void updateGridTopBarState() {
        if (filterBtn == null) return;
        String[] fLbls = { "ALL", "★ FAV", "VID" };
        filterBtn.setText(fLbls[gridFilter]);
        filterBtn.setTextColor(gridFilter == 1 ? Color.parseColor("#FFD54F")
                : (gridFilter == 2 ? Color.parseColor("#4FC3F7") : Color.WHITE));
        boolean inGrid = (gridCols > 1);
        filterBtn.setVisibility(inGrid ? View.VISIBLE : View.GONE);
        selectBtn.setVisibility(inGrid ? View.VISIBLE : View.GONE);
        batchStarBtn.setVisibility((inGrid && selectMode) ? View.VISIBLE : View.GONE);
        starBtn.setVisibility(inGrid ? View.GONE : View.VISIBLE);
        clipBtn.setVisibility(inGrid ? View.GONE : View.VISIBLE);
        boolean curIsJpg = !inGrid && !photos.isEmpty() && index >= 0 && index < photos.size()
                && !photos.get(index).getName().toLowerCase(Locale.US).endsWith(".mp4");
        editBtn.setVisibility(curIsJpg ? View.VISIBLE : View.GONE);

        if (selectMode && inGrid) {
            int n = selectedNames.size();
            selectBtn.setText("DONE");
            selectBtn.setTextColor(Color.parseColor("#69F0AE"));
            batchStarBtn.setText("★ (" + n + ")");
            deleteBtn.setText(confirmDelete ? ("DEL " + n + "?") : ("DEL (" + n + ")"));
            counterText.setText(String.format(Locale.US, "SELECT  %d chosen   (%d shown)", n, photos.size()));
        } else {
            selectBtn.setText("SELECT");
            selectBtn.setTextColor(Color.WHITE);
            deleteBtn.setText(confirmDelete ? "CONFIRM?" : "DEL");
            if (inGrid) {
                String tag = (gridFilter == 1 ? "★ " : (gridFilter == 2 ? "VID " : ""));
                counterText.setText(String.format(Locale.US, "%sINDEX %d×%d   (%d)", tag, gridCols, gridCols, photos.size()));
            }
        }
    }

    private void handleBatchStar() {
        if (selectedNames.isEmpty()) return;
        boolean anyUnstarred = false;
        for (String n : selectedNames) {
            if (!favorites.contains(n)) { anyUnstarred = true; break; }
        }
        if (anyUnstarred) favorites.addAll(selectedNames);
        else favorites.removeAll(selectedNames);
        getSharedPreferences(FAV_PREFS, MODE_PRIVATE).edit()
                .putStringSet("stars", new HashSet<String>(favorites)).apply();
        if (gridFilter == 1) rebuildFilteredPhotos(null);
        updateGridTopBarState();
        photoView.invalidate();
        scrubView.invalidate();
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setClickable(true);
        root.setBackgroundColor(Color.BLACK);

        photoView = new PhotoCanvasView(this);
        root.addView(photoView, new FrameLayout.LayoutParams(-1, -1));

        // Top Floating Obsidian Glass Playback Pill Bar
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(14, 10, 14, 10);
        GradientDrawable topBg = new GradientDrawable();
        topBg.setColor(Color.argb(214, 14, 17, 23));
        topBg.setCornerRadius(28);
        topBg.setStroke(1, Color.argb(55, 255, 255, 255));
        topBar.setBackgroundDrawable(topBg);

        Button backBtn = makeBtn("◀ SHOOT", Color.argb(215, 34, 40, 50));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        topBar.addView(backBtn);

        counterText = new TextView(this);
        counterText.setTextColor(Color.WHITE);
        counterText.setTextSize(14f);
        counterText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        counterText.setSingleLine(true);
        counterText.setPadding(14, 0, 10, 0);
        topBar.addView(counterText, new LinearLayout.LayoutParams(0, -2, 1f));

        editBtn = makeBtn("EDIT", Color.argb(225, 48, 34, 18));
        editBtn.setTextColor(Color.parseColor("#FFD54F"));
        editBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openRedevStudio(); }
        });
        gridBtn = makeBtn("GRID", Color.argb(215, 34, 40, 50));
        gridBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleGridMode(); }
        });
        filterBtn = makeBtn("ALL", Color.argb(215, 34, 40, 50));
        filterBtn.setVisibility(View.GONE);
        filterBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleGridFilter(); }
        });
        selectBtn = makeBtn("SELECT", Color.argb(215, 34, 40, 50));
        selectBtn.setVisibility(View.GONE);
        selectBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setSelectMode(!selectMode); }
        });
        batchStarBtn = makeBtn("★ (0)", Color.argb(220, 62, 50, 18));
        batchStarBtn.setTextColor(Color.parseColor("#FFD54F"));
        batchStarBtn.setVisibility(View.GONE);
        batchStarBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { handleBatchStar(); }
        });
        starBtn = makeBtn("☆", Color.argb(215, 34, 40, 50));
        starBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleFavorite(); }
        });
        clipBtn = makeBtn("CLIP", Color.argb(215, 34, 40, 50));
        clipBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showClipAlert = !showClipAlert;
                clipBtn.setTextColor(showClipAlert ? Color.parseColor("#FF5252") : Color.WHITE);
                photoView.invalidate();
            }
        });
        wifiBtn = makeBtn("WI-FI", Color.argb(220, 0, 137, 123));
        wifiBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleWifiDrop(); }
        });
        hudBtn = makeBtn("HUD", Color.parseColor("#FF6D00"));
        hudBtn.setTextColor(Color.BLACK);
        hudBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleHudMode(); }
        });
        deleteBtn = makeBtn("DEL", Color.argb(215, 165, 34, 34));
        deleteBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { handleDelete(); }
        });

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.setMargins(7, 0, 0, 0);
        topBar.addView(editBtn, gap);
        topBar.addView(gridBtn, gap);
        topBar.addView(filterBtn, gap);
        topBar.addView(selectBtn, gap);
        topBar.addView(batchStarBtn, gap);
        topBar.addView(starBtn, gap);
        topBar.addView(clipBtn, gap);
        topBar.addView(wifiBtn, gap);
        topBar.addView(hudBtn, gap);
        topBar.addView(deleteBtn, gap);

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(-1, -2);
        topLp.gravity = Gravity.TOP;
        topLp.setMargins(18, 12, 18, 0);
        root.addView(topBar, topLp);

        // Smooth Right-Edge Tactile Zoom Scroller Rail (1x -> 8x + Grid Out!)
        zoomRail = new ZoomScrollerView(this);
        FrameLayout.LayoutParams zrLp = new FrameLayout.LayoutParams(62, 300);
        zrLp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        zrLp.rightMargin = 16;
        root.addView(zoomRail, zrLp);

        // Compact Left-Side Floating Wi-Fi Tether QR Card (never blocks photo center or right zoom rail!)
        wifiQrCard = new LinearLayout(this);
        wifiQrCard.setOrientation(LinearLayout.VERTICAL);
        wifiQrCard.setGravity(Gravity.CENTER_HORIZONTAL);
        wifiQrCard.setPadding(12, 10, 12, 10);
        GradientDrawable qrBg = new GradientDrawable();
        qrBg.setColor(Color.argb(236, 12, 16, 22));
        qrBg.setCornerRadius(20);
        qrBg.setStroke(1, Color.argb(135, 105, 240, 174));
        wifiQrCard.setBackgroundDrawable(qrBg);
        wifiQrCard.setVisibility(View.GONE);
        wifiQrCard.setClickable(true);

        LinearLayout qrHdr = new LinearLayout(this);
        qrHdr.setOrientation(LinearLayout.HORIZONTAL);
        qrHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView qrTitle = new TextView(this);
        qrTitle.setText("● LIVE TETHER");
        qrTitle.setTextColor(Color.parseColor("#69F0AE"));
        qrTitle.setTextSize(11f);
        qrTitle.setSingleLine(true);
        qrTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        qrHdr.addView(qrTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView qrHide = new TextView(this);
        qrHide.setText("×");
        qrHide.setTextColor(Color.parseColor("#8C99A8"));
        qrHide.setTextSize(17f);
        qrHide.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        qrHide.setPadding(8, 0, 2, 0);
        qrHide.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { wifiQrCard.setVisibility(View.GONE); }
        });
        qrHdr.addView(qrHide);
        LinearLayout.LayoutParams qhLp = new LinearLayout.LayoutParams(196, -2);
        qhLp.bottomMargin = 8;
        wifiQrCard.addView(qrHdr, qhLp);

        FrameLayout qrFrame = new FrameLayout(this);
        GradientDrawable qrWhite = new GradientDrawable();
        qrWhite.setColor(Color.WHITE);
        qrWhite.setCornerRadius(12);
        qrFrame.setBackgroundDrawable(qrWhite);
        qrFrame.setPadding(6, 6, 6, 6);
        wifiQrImg = new ImageView(this);
        wifiQrImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrFrame.addView(wifiQrImg, new FrameLayout.LayoutParams(184, 184));
        wifiQrCard.addView(qrFrame, new LinearLayout.LayoutParams(196, 196));

        wifiQrUrlTxt = new TextView(this);
        wifiQrUrlTxt.setTextColor(Color.WHITE);
        wifiQrUrlTxt.setTextSize(11f);
        wifiQrUrlTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        wifiQrUrlTxt.setGravity(Gravity.CENTER);
        wifiQrUrlTxt.setSingleLine(true);
        wifiQrUrlTxt.setPadding(0, 8, 0, 2);
        wifiQrCard.addView(wifiQrUrlTxt, new LinearLayout.LayoutParams(196, -2));

        TextView qrSub = new TextView(this);
        qrSub.setText("Scan to open gallery");
        qrSub.setTextColor(Color.parseColor("#8C99A8"));
        qrSub.setTextSize(10.5f);
        qrSub.setSingleLine(true);
        qrSub.setGravity(Gravity.CENTER);
        wifiQrCard.addView(qrSub);

        FrameLayout.LayoutParams qrLp = new FrameLayout.LayoutParams(-2, -2);
        qrLp.gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
        qrLp.leftMargin = 18;
        root.addView(wifiQrCard, qrLp);

        // Big Center PLAY VIDEO pill
        playVideoBtn = makeBtn("▶  PLAY VIDEO", Color.argb(235, 211, 47, 47));
        playVideoBtn.setTextSize(18f);
        playVideoBtn.setPadding(36, 18, 36, 18);
        playVideoBtn.setVisibility(View.GONE);
        playVideoBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (photos.isEmpty()) return;
                File cur = photos.get(index);
                try {
                    Intent vi = new Intent(Intent.ACTION_VIEW);
                    vi.setDataAndType(Uri.fromFile(cur), "video/mp4");
                    startActivity(vi);
                } catch (Throwable ignored) {}
            }
        });
        FrameLayout.LayoutParams pvLp = new FrameLayout.LayoutParams(-2, -2);
        pvLp.gravity = Gravity.CENTER;
        root.addView(playVideoBtn, pvLp);

        // Bottom Group: Quick Filmstrip Scrubber + Floating EXIF Pill
        bottomGroup = new LinearLayout(this);
        bottomGroup.setOrientation(LinearLayout.VERTICAL);

        scrubView = new FilmstripScrubView(this);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(-1, 34);
        scLp.bottomMargin = 8;
        bottomGroup.addView(scrubView, scLp);

        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setPadding(22, 11, 22, 11);
        GradientDrawable botBg = new GradientDrawable();
        botBg.setColor(Color.argb(210, 14, 17, 23));
        botBg.setCornerRadius(24);
        botBg.setStroke(1, Color.argb(55, 255, 255, 255));
        bottomBar.setBackgroundDrawable(botBg);

        exifText = new TextView(this);
        exifText.setTextColor(Color.parseColor("#ECEFF1"));
        exifText.setTextSize(14f);
        exifText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        exifText.setSingleLine(true);
        bottomBar.addView(exifText, new LinearLayout.LayoutParams(-1, -2));
        bottomGroup.addView(bottomBar, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams botLp = new FrameLayout.LayoutParams(-1, -2);
        botLp.gravity = Gravity.BOTTOM;
        botLp.setMargins(18, 0, 18, 12);
        root.addView(bottomGroup, botLp);

        // Fujifilm Re-Develop Studio Drawer (v10.0 — Live Non-Destructive Re-Grade + Leica EXIF Frame!)
        redevPanel = buildRedevStudioPanel();
        FrameLayout.LayoutParams rdLp = new FrameLayout.LayoutParams(-1, -2);
        rdLp.gravity = Gravity.BOTTOM;
        rdLp.setMargins(18, 0, 18, 12);
        root.addView(redevPanel, rdLp);


        applyHudVisibility();
        updateGridTopBarState();
    }

    private LinearLayout buildRedevStudioPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(16, 12, 16, 12);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(236, 13, 16, 22));
        bg.setCornerRadius(24);
        bg.setStroke(1, Color.argb(85, 255, 140, 0));
        panel.setBackgroundDrawable(bg);
        panel.setVisibility(View.GONE);
        panel.setClickable(true);

        // Row 1: Studio header + tactile control pills + CANCEL + SAVE COPY
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("FUJI RE-DEVELOP");
        title.setTextColor(Color.parseColor("#FF6D00"));
        title.setTextSize(13.5f);
        title.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        hdr.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        redevGrainBtn = makeBtn("GRAIN: OFF", Color.parseColor("#232A36"));
        redevGrainBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                redevGrain = (redevGrain + 1) % FilmLooks.GRAIN_LABELS.length;
                refreshRedevControls();
                renderRedevPreviewAsync();
            }
        });
        redevToneBtn = makeBtn("TONE: STD", Color.parseColor("#232A36"));
        redevToneBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                redevTone = (redevTone + 1) % FilmLooks.TONE_LABELS.length;
                refreshRedevControls();
                renderRedevPreviewAsync();
            }
        });
        redevTintBtn = makeBtn("TINT: NEUT", Color.parseColor("#232A36"));
        redevTintBtn.setVisibility(View.GONE);
        redevTintBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                redevBwTint = (redevBwTint + 1) % FilmLooks.BW_TINT_LABELS.length;
                refreshRedevControls();
                renderRedevPreviewAsync();
            }
        });
        redevFrameBtn = makeBtn("FRAME: NONE", Color.parseColor("#232A36"));
        redevFrameBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                redevFrame = (redevFrame + 1) % FilmLooks.FRAME_LABELS.length;
                refreshRedevControls();
                renderRedevPreviewAsync();
            }
        });
        Button cancelBtn = makeBtn("CANCEL", Color.parseColor("#2A313D"));
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeRedevStudio(); }
        });
        redevSaveBtn = makeBtn("SAVE COPY", Color.parseColor("#FF6D00"));
        redevSaveBtn.setTextColor(Color.BLACK);
        redevSaveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveRedevCopyAsync(); }
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = 8;
        hdr.addView(redevGrainBtn, lp);
        hdr.addView(redevToneBtn, lp);
        hdr.addView(redevTintBtn, lp);
        hdr.addView(redevFrameBtn, lp);
        hdr.addView(cancelBtn, lp);
        hdr.addView(redevSaveBtn, lp);
        LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(-1, -2);
        hdrLp.bottomMargin = 10;
        panel.addView(hdr, hdrLp);

        // Row 2: Horizontal 8 Fujifilm film simulation cards
        int[] accents = {
                Color.parseColor("#90A4AE"), Color.parseColor("#00E676"),
                Color.parseColor("#FF7043"), Color.parseColor("#FFB300"),
                Color.parseColor("#FFAB91"), Color.parseColor("#AB47BC"),
                Color.parseColor("#ECEFF1"), Color.parseColor("#26C6DA"),
                Color.parseColor("#97AC84"), Color.parseColor("#E68E64")
        };
        String[] subs = {
                "Original", "Doc Chrome", "Superia", "Amber Bloom",
                "Soft Reala", "Velvia 50", "Acros B&W+", "800T Halo", "Olive & Slate", "Teal & Amber"
        };
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        redevLookRow = new LinearLayout(this);
        redevLookRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < FilmLooks.LOOK_NAMES.length; i++) {
            final int lk = i;
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);

            View bar = new View(this);
            GradientDrawable bd = new GradientDrawable();
            bd.setColor(accents[i]);
            bd.setCornerRadii(new float[]{12, 12, 12, 12, 0, 0, 0, 0});
            bar.setBackgroundDrawable(bd);
            card.addView(bar, new LinearLayout.LayoutParams(-1, 7));

            TextView nm = new TextView(this);
            nm.setText(FilmLooks.LOOK_NAMES[i]);
            nm.setTextColor(Color.WHITE);
            nm.setTextSize(13.5f);
            nm.setIncludeFontPadding(false);
            nm.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            nm.setSingleLine(true);
            nm.setPadding(6, 12, 6, 5);
            card.addView(nm);

            TextView sb = new TextView(this);
            sb.setText(subs[i]);
            sb.setTextColor(Color.parseColor("#8C99A8"));
            sb.setTextSize(11f);
            sb.setIncludeFontPadding(false);
            sb.setSingleLine(true);
            sb.setPadding(6, 0, 6, 10);
            card.addView(sb);

            card.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    redevLook = lk;
                    refreshRedevControls();
                    renderRedevPreviewAsync();
                }
            });
            redevLookCards[i] = card;
            redevLookTexts[i] = nm;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(158, 88);
            clp.rightMargin = 9;
            redevLookRow.addView(card, clp);
        }
        scroll.addView(redevLookRow);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        return panel;
    }

    private void setupGestures() {
        scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScaleBegin(ScaleGestureDetector d) {
                cancelZoomAnim();
                pinchActive = true;
                pinchGridTriggered = false;
                return true;
            }

            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float factor = d.getScaleFactor();
                if (gridCols > 1) {
                    // Pinch OUT (spread fingers) zooms back toward 1x; Pinch IN zooms deeper to 3x3 / 4x4!
                    if (!pinchGridTriggered) {
                        if (factor > 1.18f) {
                            stepGridMode(-1);
                            pinchGridTriggered = true;
                        } else if (factor < 0.84f) {
                            stepGridMode(1);
                            pinchGridTriggered = true;
                        }
                    }
                    return true;
                }
                // Single photo mode: smooth focal-anchored 2-finger pinch 1x -> 8x (or pinch <0.84x -> Canon 2x2 Grid!)
                float target = zoomScale * factor;
                if (zoomScale <= 1.05f && target < 0.84f && !pinchGridTriggered) {
                    pinchGridTriggered = true;
                    enterGridMode(2);
                    return true;
                }
                setZoomAroundPoint(target, d.getFocusX(), d.getFocusY());
                return true;
            }

            @Override
            public void onScaleEnd(ScaleGestureDetector d) {
                pinchActive = false;
                lastPinchEndMs = System.currentTimeMillis();
                if (gridCols == 1 && zoomScale < 1.04f) {
                    animateZoomTo(1.0f, photoView.getWidth() * 0.5f, photoView.getHeight() * 0.5f);
                } else if (gridCols == 1) {
                    scheduleHighResChecks();
                }
            }
        });

        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (gridCols > 1 || photos.isEmpty()) return false;
                if (zoomScale > 1.3f) {
                    animateZoomTo(1.0f, photoView.getWidth() * 0.5f, photoView.getHeight() * 0.5f);
                } else {
                    animateZoomTo(3.5f, e.getX(), e.getY());
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (redevMode || photos.isEmpty()) return;
                if (gridCols > 1) {
                    int hit = hitTestGridTile(e.getX(), e.getY());
                    if (hit >= 0 && hit < photos.size()) {
                        if (!selectMode) {
                            selectMode = true;
                            selectedNames.clear();
                        }
                        String nm = photos.get(hit).getName();
                        if (selectedNames.contains(nm)) selectedNames.remove(nm);
                        else selectedNames.add(nm);
                        confirmDelete = false;
                        updateGridTopBarState();
                        photoView.invalidate();
                    }
                }
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (closed) return false;
                if (redevMode || photos.isEmpty()) return false;
                if (gridCols > 1) {
                    int hit = hitTestGridTile(e.getX(), e.getY());
                    if (hit >= 0 && hit < photos.size()) {
                        if (selectMode) {
                            String nm = photos.get(hit).getName();
                            if (selectedNames.contains(nm)) selectedNames.remove(nm);
                            else selectedNames.add(nm);
                            confirmDelete = false;
                            updateGridTopBarState();
                            photoView.invalidate();
                        } else {
                            index = hit;
                            exitGridModeAndShow(hit);
                        }
                    }
                    return true;
                }
                if (hudMode == HUD_HIDDEN) {
                    // When HUD is hidden, tapping center restores HUD cleanly!
                    hudMode = HUD_FULL;
                    applyHudVisibility();
                    return true;
                }
                float w = photoView.getWidth();
                if (zoomScale <= 1.05f && e.getX() < w * 0.18f) {
                    stepPhoto(-1);
                } else if (zoomScale <= 1.05f && e.getX() > w * 0.82f) {
                    stepPhoto(1);
                } else {
                    cycleHudMode();
                }
                return true;
            }
        });

        photoView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (redevMode) return true;
                scaleDetector.onTouchEvent(e);
                gestureDetector.onTouchEvent(e);

                if (gridCols > 1) {
                    handleGridTouch(e);
                    return true;
                }

                int act = e.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    cancelZoomAnim();
                    downTouchX = lastTouchX = e.getX();
                    downTouchY = lastTouchY = e.getY();
                    isDragging = false;
                } else if (act == MotionEvent.ACTION_MOVE) {
                    if (!pinchActive && e.getPointerCount() == 1
                            && (System.currentTimeMillis() - lastPinchEndMs > 120L)) {
                        float dx = e.getX() - lastTouchX;
                        float dy = e.getY() - lastTouchY;
                        if (Math.hypot(e.getX() - downTouchX, e.getY() - downTouchY) > 16f) isDragging = true;
                        if (zoomScale > 1.03f) {
                            panX += dx;
                            panY += dy;
                            clampPan();
                            photoView.invalidate();
                        }
                    }
                    lastTouchX = e.getX();
                    lastTouchY = e.getY();
                } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    if (!pinchActive && isDragging && (System.currentTimeMillis() - lastPinchEndMs > 160L)) {
                        float totalDx = e.getX() - downTouchX;
                        if (zoomScale <= 1.05f && Math.abs(totalDx) > 85f) {
                            if (totalDx < 0) stepPhoto(1);
                            else stepPhoto(-1);
                        } else if (zoomScale > 3.0f) {
                            scheduleHighResChecks();
                        }
                    }
                    isDragging = false;
                }
                return true;
            }
        });
    }

    private void handleGridTouch(MotionEvent e) {
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            gridScroller.forceFinished(true);
            uiHandler.removeCallbacks(gridFlingTick);
            if (gridVel != null) gridVel.recycle();
            gridVel = VelocityTracker.obtain();
            gridVel.addMovement(e);
            lastTouchY = e.getY();
        } else if (act == MotionEvent.ACTION_MOVE) {
            if (!pinchActive && e.getPointerCount() == 1) {
                if (gridVel != null) gridVel.addMovement(e);
                float dy = e.getY() - lastTouchY;
                gridScrollY = clampGridScroll(gridScrollY - dy);
                photoView.invalidate();
            }
            lastTouchY = e.getY();
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            if (gridVel != null) {
                gridVel.addMovement(e);
                gridVel.computeCurrentVelocity(1000);
                int vy = (int) -gridVel.getYVelocity();
                gridVel.recycle();
                gridVel = null;
                if (Math.abs(vy) > 250) {
                    gridScroller.fling(0, (int) gridScrollY, 0, vy, 0, 0, 0, (int) maxGridScroll());
                    uiHandler.post(gridFlingTick);
                }
            }
        }
    }

    // --- HUD Show / Hide (3-Stage Canon Toggle) ---

    private void cycleHudMode() {
        if (gridCols > 1) {
            hudMode = (hudMode == HUD_HIDDEN) ? HUD_FULL : HUD_HIDDEN;
        } else {
            hudMode = (hudMode + 1) % 3;
        }
        applyHudVisibility();
    }

    private void applyHudVisibility() {
        if (redevMode) {
            topBar.setVisibility(View.GONE);
            bottomGroup.setVisibility(View.GONE);
            zoomRail.setVisibility(View.GONE);
            photoView.invalidate();
            return;
        }
        boolean showTop = (hudMode != HUD_HIDDEN);
        boolean showBot = (hudMode == HUD_FULL) && (gridCols == 1);
        boolean showZoomRail = (gridCols == 1) && (hudMode == HUD_FULL || (hudMode == HUD_CLEAN && zoomScale > 1.05f));

        topBar.setVisibility(showTop ? View.VISIBLE : View.GONE);
        bottomGroup.setVisibility(showBot ? View.VISIBLE : View.GONE);
        zoomRail.setVisibility(showZoomRail ? View.VISIBLE : View.GONE);

        if (hudMode == HUD_FULL) {
            hudBtn.setText("HUD");
            hudBtn.setTextColor(Color.BLACK);
        } else if (hudMode == HUD_CLEAN) {
            hudBtn.setText("CLEAN");
            hudBtn.setTextColor(Color.BLACK);
        } else {
            hudBtn.setText("OFF");
        }
        photoView.invalidate();
    }

    // --- Canon Multi-Photo Index Grid (1x <-> 2x2 <-> 3x3 <-> 4x4) ---

    private void cycleGridMode() {
        if (gridCols == 1) enterGridMode(2);
        else if (gridCols == 2) enterGridMode(3);
        else if (gridCols == 3) enterGridMode(4);
        else exitGridModeAndShow(index);
    }

    private void stepGridMode(int deltaCols) {
        int next = gridCols + deltaCols;
        if (next <= 1) {
            if (gridCols > 1) exitGridModeAndShow(index);
        } else {
            enterGridMode(Math.min(4, next));
        }
    }

    private void enterGridMode(int cols) {
        cancelZoomAnim();
        rockerDir = 0;
        gridCols = Math.max(2, Math.min(4, cols));
        zoomScale = 1f; panX = 0f; panY = 0f;
        playVideoBtn.setVisibility(View.GONE);
        gridBtn.setText(gridCols + "×" + gridCols);
        gridBtn.setTextColor(Color.parseColor("#FF6D00"));
        if (hudMode == HUD_HIDDEN) hudMode = HUD_FULL;
        updateGridTopBarState();
        applyHudVisibility();
        scrollGridToIndex(index);
        photoView.invalidate();
    }

    private void exitGridModeAndShow(int idx) {
        selectMode = false;
        selectedNames.clear();
        confirmDelete = false;
        gridCols = 1;
        gridBtn.setText("GRID");
        gridBtn.setTextColor(Color.WHITE);
        updateGridTopBarState();
        applyHudVisibility();
        if (!photos.isEmpty()) showPhoto(Math.max(0, Math.min(photos.size() - 1, idx)));
        else photoView.invalidate();
    }

    private float getGridTopInset() { return (hudMode == HUD_HIDDEN) ? 14f : 86f; }
    private float getGridCellGap() { return (gridCols == 2) ? 14f : (gridCols == 3 ? 10f : 7f); }

    private float getGridCellW() {
        int vw = Math.max(1, photoView.getWidth());
        float pad = 20f;
        float gap = getGridCellGap();
        return (vw - pad * 2f - gap * (gridCols - 1)) / gridCols;
    }

    private float getGridCellH() {
        if (gridCols >= 4) {
            // Fit all 4 rows (16 photos at once!) cleanly on the 720p landscape screen like Canon EOS
            int vh = Math.max(480, photoView.getHeight());
            float availH = vh - getGridTopInset() - 16f - getGridCellGap() * 3f;
            return Math.min(getGridCellW() * 0.75f, availH / 4f);
        }
        return getGridCellW() * 0.75f; // Native 4:3 photo aspect!
    }

    private float maxGridScroll() {
        int rows = (photos.size() + gridCols - 1) / Math.max(1, gridCols);
        float gap = getGridCellGap();
        float totalH = getGridTopInset() + rows * getGridCellH() + Math.max(0, rows - 1) * gap + 28f;
        return Math.max(0f, totalH - photoView.getHeight());
    }

    private float clampGridScroll(float y) {
        return Math.max(0f, Math.min(maxGridScroll(), y));
    }

    private void scrollGridToIndex(int idx) {
        if (photoView.getWidth() <= 0) return;
        int row = idx / Math.max(1, gridCols);
        float cellH = getGridCellH();
        float gap = getGridCellGap();
        float targetY = row * (cellH + gap) - photoView.getHeight() * 0.25f;
        gridScrollY = clampGridScroll(targetY);
    }

    private int hitTestGridTile(float tx, float ty) {
        float pad = 20f;
        float gap = getGridCellGap();
        float cw = getGridCellW();
        float ch = getGridCellH();
        float y = ty + gridScrollY - getGridTopInset();
        if (y < 0) return -1;
        int col = (int) ((tx - pad) / (cw + gap));
        int row = (int) (y / (ch + gap));
        if (col < 0 || col >= gridCols || row < 0) return -1;
        int idx = row * gridCols + col;
        return (idx >= 0 && idx < photos.size()) ? idx : -1;
    }

    // --- Smooth Zoom Helpers (Focal-Anchored + Animated + Clamp + 3-Tier Sharpness) ---

    private void cancelZoomAnim() {
        if (zoomAnim != null) {
            zoomAnim.cancel();
            zoomAnim = null;
        }
    }

    private void setZoomCentered(float targetScale) {
        setZoomAroundPoint(targetScale, photoView.getWidth() * 0.5f, photoView.getHeight() * 0.5f);
    }

    private void setZoomAroundPoint(float targetScale, float focusX, float focusY) {
        float clamped = Math.max(1f, Math.min(MAX_ZOOM, targetScale));
        if (Math.abs(clamped - zoomScale) < 0.0005f) return;
        float vw = photoView.getWidth(), vh = photoView.getHeight();
        float ratio = clamped / Math.max(0.01f, zoomScale);
        // Keep exact point under user's fingers stationary during pinch/double-tap!
        float relX = focusX - vw * 0.5f;
        float relY = focusY - vh * 0.5f;
        panX = relX - (relX - panX) * ratio;
        panY = relY - (relY - panY) * ratio;
        zoomScale = clamped;
        if (zoomScale <= 1.01f) {
            zoomScale = 1f;
            panX = 0f; panY = 0f;
            clearRegionTile();
        } else {
            clampPan();
            scheduleHighResChecks();
        }
        if (hudMode == HUD_CLEAN) applyHudVisibility();
        zoomRail.invalidate();
        photoView.invalidate();
    }

    private void animateZoomTo(final float targetScale, final float focusX, final float focusY) {
        cancelZoomAnim();
        final float startScale = zoomScale;
        final float clampedTarget = Math.max(1f, Math.min(MAX_ZOOM, targetScale));
        zoomAnim = ValueAnimator.ofFloat(startScale, clampedTarget);
        zoomAnim.setDuration(190L);
        zoomAnim.setInterpolator(new DecelerateInterpolator());
        zoomAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator anim) {
                float v = (Float) anim.getAnimatedValue();
                if (clampedTarget <= 1.01f) {
                    float t = anim.getAnimatedFraction();
                    zoomScale = v;
                    panX *= (1f - t);
                    panY *= (1f - t);
                    if (t >= 0.99f) { zoomScale = 1f; panX = 0f; panY = 0f; clearRegionTile(); }
                    zoomRail.invalidate();
                    photoView.invalidate();
                } else {
                    setZoomAroundPoint(v, focusX, focusY);
                }
            }
        });
        zoomAnim.start();
    }

    private void clampPan() {
        Bitmap drawBmp = getActiveDisplayBitmap();
        if (drawBmp == null || photoView.getWidth() <= 0) return;
        float vw = photoView.getWidth(), vh = photoView.getHeight();
        float baseScale = Math.min(vw / drawBmp.getWidth(), vh / drawBmp.getHeight());
        float scaledW = drawBmp.getWidth() * baseScale * zoomScale;
        float scaledH = drawBmp.getHeight() * baseScale * zoomScale;
        float maxPanX = Math.max(0f, (scaledW - vw) * 0.5f);
        float maxPanY = Math.max(0f, (scaledH - vh) * 0.5f);
        panX = Math.max(-maxPanX, Math.min(maxPanX, panX));
        panY = Math.max(-maxPanY, Math.min(maxPanY, panY));
    }

    private void scheduleHighResChecks() {
        if (photos.isEmpty()) return;
        File f = photos.get(index);
        if (zoomScale >= 1.45f) triggerHiResUpgrade(f);
        uiHandler.removeCallbacks(tileDecodeTask);
        if (zoomScale > 3.0f) {
            uiHandler.postDelayed(tileDecodeTask, 140L);
        } else {
            clearRegionTile();
        }
    }

    private void clearRegionTile() {
        tileGen.incrementAndGet();
        if (currentTileBmp != null && !currentTileBmp.isRecycled()) {
            currentTileBmp.recycle();
        }
        currentTileBmp = null;
        currentTileSrcRect = null;
    }

    private Bitmap getActiveDisplayBitmap() {
        if (redevMode && redevPreviewBmp != null && !redevPreviewBmp.isRecycled()) {
            return redevPreviewBmp;
        }
        if (zoomScale > 1.05f && currentHiResBmp != null && !currentHiResBmp.isRecycled()) {
            return currentHiResBmp;
        }
        return currentBmp;
    }

    // --- Fujifilm Re-Develop Studio & Leica/Fuji EXIF Gallery Frame (v10.0) ---

    private void openRedevStudio() {
        if (closed || photos.isEmpty() || gridCols > 1 || redevMode) return;
        File cur = photos.get(index);
        if (cur.getAbsolutePath().equals(savingPendingPath) || !cur.exists() || cur.getName().toLowerCase(Locale.US).endsWith(".mp4")) return;
        cancelZoomAnim();
        rockerDir = 0;
        zoomScale = 1f; panX = 0f; panY = 0f;
        clearRegionTile();
        wifiQrCard.setVisibility(View.GONE);

        redevMode = true;
        redevSaving = false;
        redevLook = FilmLooks.LOOK_STD;
        redevGrain = 0;
        redevTone = 1;
        redevBwTint = 0;
        redevFrame = 0;
        redevExifLine = buildExifCaptionForFrame(cur);

        if (redevBaseBmp != null && !redevBaseBmp.isRecycled()) redevBaseBmp.recycle();
        redevBaseBmp = null;
        if (redevPreviewBmp != null && !redevPreviewBmp.isRecycled()) redevPreviewBmp.recycle();
        redevPreviewBmp = null;

        if (currentBmp != null && !currentBmp.isRecycled()) {
            try {
                redevBaseBmp = currentBmp.copy(Bitmap.Config.ARGB_8888, true);
            } catch (Throwable ignored) {}
        }
        redevSaveBtn.setEnabled(true);
        redevSaveBtn.setText("SAVE COPY");
        refreshRedevControls();
        applyHudVisibility();
        redevPanel.setVisibility(View.VISIBLE);
        redevPanel.setTranslationY(44f);
        redevPanel.setAlpha(0f);
        redevPanel.animate().translationY(0f).alpha(1f).setDuration(170)
                .setInterpolator(new DecelerateInterpolator()).start();
        renderRedevPreviewAsync();
    }

    private void closeRedevStudio() {
        if (!redevMode) return;
        redevGen.incrementAndGet();
        redevMode = false;
        redevSaving = false;
        redevPanel.setVisibility(View.GONE);
        if (redevPreviewBmp != null && !redevPreviewBmp.isRecycled()) redevPreviewBmp.recycle();
        redevPreviewBmp = null;
        if (redevBaseBmp != null && !redevBaseBmp.isRecycled()) redevBaseBmp.recycle();
        redevBaseBmp = null;
        applyHudVisibility();
        updateGridTopBarState();
        photoView.invalidate();
    }

    private void refreshRedevControls() {
        redevGrainBtn.setText("GRAIN: " + FilmLooks.GRAIN_LABELS[redevGrain]);
        redevGrainBtn.setTextColor(redevGrain > 0 ? Color.parseColor("#FF6D00") : Color.WHITE);
        redevToneBtn.setText("TONE: " + FilmLooks.TONE_LABELS[redevTone]);
        redevToneBtn.setTextColor(redevTone != 1 ? Color.parseColor("#FF6D00") : Color.WHITE);
        redevTintBtn.setVisibility(redevLook == FilmLooks.LOOK_ACROS ? View.VISIBLE : View.GONE);
        redevTintBtn.setText("TINT: " + FilmLooks.BW_TINT_LABELS[redevBwTint]);
        redevTintBtn.setTextColor(redevBwTint == 1 ? Color.parseColor("#FFD54F")
                : (redevBwTint == 2 ? Color.parseColor("#4FC3F7") : Color.WHITE));
        redevFrameBtn.setText("FRAME: " + FilmLooks.FRAME_LABELS[redevFrame]);
        redevFrameBtn.setTextColor(redevFrame > 0 ? Color.parseColor("#69F0AE") : Color.WHITE);

        for (int i = 0; i < redevLookCards.length; i++) {
            boolean sel = (i == redevLook);
            GradientDrawable d = new GradientDrawable();
            d.setColor(sel ? Color.parseColor("#2B1F14") : Color.parseColor("#1D232E"));
            d.setCornerRadius(12);
            d.setStroke(sel ? 2 : 1, sel ? Color.parseColor("#FF6D00") : Color.argb(48, 255, 255, 255));
            redevLookCards[i].setBackgroundDrawable(d);
            redevLookTexts[i].setTextColor(sel ? Color.parseColor("#FF6D00") : Color.WHITE);
        }
    }

    private String currentRedevRecipeTag() {
        String tag = FilmLooks.LOOK_NAMES[redevLook];
        if (redevLook == FilmLooks.LOOK_ACROS && redevBwTint > 0) {
            tag += " " + FilmLooks.BW_TINT_LABELS[redevBwTint];
        } else if (FilmLooks.hasHalation(redevLook)) {
            tag += " HALATION";
        }
        return tag;
    }

    private void renderRedevPreviewAsync() {
        if (!redevMode || redevBaseBmp == null || redevBaseBmp.isRecycled()) return;
        final int gen = redevGen.incrementAndGet();
        final int lk = redevLook, gr = redevGrain, tn = redevTone, bt = redevBwTint, fr = redevFrame;
        final String rTag = currentRedevRecipeTag();
        final String exLine = redevExifLine;
        final Bitmap baseRef = redevBaseBmp;

        decodeExec.execute(new Runnable() {
            @Override public void run() {
                Bitmap work = null;
                Bitmap out = null;
                try {
                    if (baseRef.isRecycled() || redevGen.get() != gen) return;
                    work = baseRef.copy(Bitmap.Config.ARGB_8888, true);
                    if (work == null) return;
                    ImageProcessor.gradeBitmapInPlace(work, lk, gr, tn, bt);
                    if (redevGen.get() != gen) { work.recycle(); return; }
                    if (fr > 0) {
                        out = ImageProcessor.applyExifFrame(work, fr, rTag, exLine);
                        if (out != work) { work.recycle(); work = null; }
                    } else {
                        out = work;
                        work = null;
                    }
                    final Bitmap finalBmp = out;
                    out = null;
                    uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (redevMode && redevGen.get() == gen) {
                                if (redevPreviewBmp != null && !redevPreviewBmp.isRecycled()) {
                                    redevPreviewBmp.recycle();
                                }
                                redevPreviewBmp = finalBmp;
                                photoView.invalidate();
                            } else if (finalBmp != null && !finalBmp.isRecycled()) {
                                finalBmp.recycle();
                            }
                        }
                    });
                } catch (Throwable ignored) {
                } finally {
                    if (work != null && !work.isRecycled()) work.recycle();
                    if (out != null && !out.isRecycled()) out.recycle();
                }
            }
        });
    }

    private void saveRedevCopyAsync() {
        if (!redevMode || redevSaving || photos.isEmpty()) return;
        redevSaving = true;
        redevSaveBtn.setEnabled(false);
        redevSaveBtn.setText("SAVING...");

        final File srcFile = photos.get(index);
        final int lk = redevLook, gr = redevGrain, tn = redevTone, bt = redevBwTint, fr = redevFrame;
        final String rTag = currentRedevRecipeTag();
        final String exLine = redevExifLine;

        decodeExec.execute(new Runnable() {
            @Override public void run() {
                File dir = srcFile.getParentFile();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                String stock = FilmLooks.LOOK_NAMES[lk].replace(".", "");
                String suffix = (fr == 1) ? "_WFRAME" : (fr == 2 ? "_BFRAME" : "");
                final File dst = new File(dir, "IMG_EDIT_" + stock + suffix + "_" + ts + ".jpg");
                final boolean ok = ImageProcessor.redevelopAndSaveCopy(
                        PlaybackPanel.this, srcFile, dst, lk, gr, tn, bt, fr, rTag, exLine);
                if (ok) {
                    try {
                        long maxM = System.currentTimeMillis();
                        for (File f : allPhotos) if (f.lastModified() >= maxM) maxM = f.lastModified() + 1000L;
                        dst.setLastModified(maxM);
                    } catch (Throwable ignored) {}
                }
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        redevSaving = false;
                        if (ok) {
                            closeRedevStudio();
                            gridFilter = 0; // Ensure new copy is visible in ALL
                            loadPhotoList();
                            int newIdx = 0;
                            for (int i = 0; i < photos.size(); i++) {
                                if (dst.getAbsolutePath().equals(photos.get(i).getAbsolutePath())) {
                                    newIdx = i; break;
                                }
                            }
                            index = newIdx;
                            showPhoto(index);
                            exifText.setText("SAVED COPY -> " + dst.getName());
                        } else {
                            redevSaveBtn.setEnabled(true);
                            redevSaveBtn.setText("SAVE COPY");
                        }
                    }
                });
            }
        });
    }

    private String buildExifCaptionForFrame(File f) {
        StringBuilder sb = new StringBuilder();
        try {
            ExifInterface ex = new ExifInterface(f.getAbsolutePath());
            String fl = ex.getAttribute(ExifInterface.TAG_FOCAL_LENGTH);
            if (fl != null && fl.length() > 0) {
                double mm = 0;
                if (fl.contains("/")) {
                    String[] p = fl.split("/");
                    double num = Double.parseDouble(p[0]), den = Double.parseDouble(p[1]);
                    if (den > 0) mm = num / den;
                } else {
                    mm = Double.parseDouble(fl);
                }
                if (mm > 0) {
                    // EK-GC100 1/2.3" sensor crop factor ~5.61x (4.1mm -> 23mm eq)
                    int eq = (mm < 90.0) ? Math.round((float) (mm * 5.61f)) : Math.round((float) mm);
                    sb.append(eq).append("mm");
                }
            }
            String a = ex.getAttribute(ExifInterface.TAG_APERTURE);
            if (a != null && a.length() > 0) {
                if (sb.length() > 0) sb.append("   \u00B7   ");
                sb.append("f/").append(a);
            }
            String e = ex.getAttribute(ExifInterface.TAG_EXPOSURE_TIME);
            if (e != null && e.length() > 0) {
                double d = Double.parseDouble(e);
                String es = (d > 0 && d < 0.5) ? ("1/" + Math.round(1.0 / d) + "s")
                        : String.format(Locale.US, "%.2fs", d);
                if (sb.length() > 0) sb.append("   \u00B7   ");
                sb.append(es);
            }
            String is = ex.getAttribute(ExifInterface.TAG_ISO);
            if (is != null && is.length() > 0) {
                if (sb.length() > 0) sb.append("   \u00B7   ");
                sb.append("ISO ").append(is);
            }
        } catch (Throwable ignored) {}
        return sb.length() > 0 ? sb.toString() : "GC100 E-CAM   \u00B7   21X OPTICAL";
    }

    // --- Navigation, Delete & Fast Async Photo Loading ---

    private void stepPhoto(int delta) {
        if (photos.isEmpty()) return;
        index = (index + delta + photos.size()) % photos.size();
        showPhoto(index);
    }

    private void handleDelete() {
        if (photos.isEmpty()) return;
        if (savingPendingPath!=null && (selectMode ||
                savingPendingPath.equals(photos.get(index).getAbsolutePath()))) {
            exifText.setText("Wait for the photo to finish saving");
            return;
        }
        if (gridCols > 1 && selectMode) {
            if (selectedNames.isEmpty()) return;
            if (!confirmDelete) {
                confirmDelete = true;
                updateGridTopBarState();
                return;
            }
            confirmDelete = false;
            ++scanVersion;
            Set<String> toDel = new HashSet<String>(selectedNames);
            selectedNames.clear();
            for (int i = allPhotos.size() - 1; i >= 0; i--) {
                File f = allPhotos.get(i);
                if (toDel.contains(f.getName())) {
                    allPhotos.remove(i);
                    favorites.remove(f.getName());
                    String p = f.getAbsolutePath();
                    photoCache.remove(p);
                    gridThumbCache.remove(p);
                    File tf = ImageProcessor.getThumbCacheFile(f);
                    if (tf != null && tf.exists()) tf.delete();
                    f.delete();
                }
            }
            getSharedPreferences(FAV_PREFS, MODE_PRIVATE).edit()
                    .putStringSet("stars", new HashSet<String>(favorites)).apply();
            selectMode = false;
            rebuildFilteredPhotos(null);
            refreshList();
            updateGridTopBarState();
            photoView.invalidate();
            scrubView.invalidate();
            return;
        }
        if (!confirmDelete) {
            confirmDelete = true;
            deleteBtn.setText("CONFIRM?");
            return;
        }
        confirmDelete = false;
        deleteBtn.setText("DEL");
        ++scanVersion;
        File f = photos.remove(index);
        allPhotos.remove(f);
        favorites.remove(f.getName());
        String p = f.getAbsolutePath();
        photoCache.remove(p);
        gridThumbCache.remove(p);
        File tf = ImageProcessor.getThumbCacheFile(f);
        if (tf != null && tf.exists()) tf.delete();
        f.delete();
        refreshList();
        if (photos.isEmpty()) {
            currentBmp = null;
            currentHiResBmp = null;
            currentHiResPath = null;
            clearRegionTile();
            counterText.setText("No photos");
            exifText.setText("");
            updateGridTopBarState();
            photoView.invalidate();
        } else {
            if (index >= photos.size()) index = photos.size() - 1;
            if (gridCols > 1) {
                updateGridTopBarState();
                photoView.invalidate();
            } else {
                showPhoto(index);
            }
        }
    }

    private void showPhoto(final int idx) {
        if (closed || idx<0 || idx>=photos.size()) return;
        cancelZoomAnim();
        rockerDir = 0;
        confirmDelete = false;
        deleteBtn.setText("DEL");
        zoomScale = 1f; panX = 0f; panY = 0f;
        currentHiResBmp = null;
        currentHiResPath = null;
        clearRegionTile();
        zoomRail.invalidate();
        scrubView.invalidate();

        final int gen = loadGen.incrementAndGet();
        final File f = photos.get(idx);
        final String path = f.getAbsolutePath();
        final boolean isVid = f.getName().toLowerCase(Locale.US).endsWith(".mp4");
        playVideoBtn.setVisibility(isVid ? View.VISIBLE : View.GONE);
        if (editBtn != null) editBtn.setVisibility((!isVid && gridCols == 1) ? View.VISIBLE : View.GONE);
        counterText.setText(String.format(Locale.US, "%d / %d   %s", idx + 1, photos.size(), f.getName()));
        updateStarVisual();

        currentBmp=MainActivity.reviewBitmap(path);
        currentClipMask=null;
        currentOrigW=currentOrigH=0;
        Arrays.fill(photoHist,0);
        photoView.invalidate();
        // Live in-flight 16MP save placeholder -> shows fresh preview immediately as #1!
        if (path.equals(savingPendingPath)) {
            exifText.setText("Saving photo…");
            return;
        }

        // FAST PATH (0ms INSTANT): Already in 10-photo LruCache!
        PhotoEntry cached = photoCache.get(path);
        if (cached != null && cached.bmp != null && !cached.bmp.isRecycled()) {
            applyEntryToUi(cached);
            preloadNeighbors(idx);
            return;
        }

        Bitmap cachedThumb=gridThumbCache.get(path);
        if (cachedThumb!=null && !cachedThumb.isRecycled() && currentBmp==null) currentBmp=cachedThumb;
        final boolean needsThumb=currentBmp==null || currentBmp.getWidth()<480;
        exifText.setText("Loading photo details…");
        decodeExec.execute(new Runnable() {
            @Override public void run() {
                if (needsThumb && !isVid) {
                    try {
                        File tf=ImageProcessor.getThumbCacheFile(f);
                        if (tf!=null && tf.exists()) {
                            BitmapFactory.Options opts=new BitmapFactory.Options();
                            opts.inPreferredConfig=Bitmap.Config.RGB_565;
                            final Bitmap b=BitmapFactory.decodeFile(tf.getPath(),opts);
                            if (b!=null) uiHandler.post(new Runnable() {
                                public void run() {
                                    if (loadGen.get()!=gen || gridCols>1) return;
                                    currentBmp=b;
                                    photoView.invalidate();
                                }
                            });
                        }
                    } catch (Throwable ignored) {}
                }
                if (closed || loadGen.get()!=gen) return;
                final PhotoEntry entry = decodePhotoEntry(f, isVid);
                if (entry != null) photoCache.put(path, entry);
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (loadGen.get() != gen || gridCols > 1) return;
                        if (entry != null) applyEntryToUi(entry);
                        preloadNeighbors(index);
                    }
                });
            }
        });
    }

    private void applyEntryToUi(PhotoEntry entry) {
        if (!detailDrawn) loadedDetail=entry.bmp;
        currentBmp = entry.bmp;
        currentOrigW = entry.origW;
        currentOrigH = entry.origH;
        currentClipMask = entry.clipMask;
        System.arraycopy(entry.hist, 0, photoHist, 0, 64);
        exifText.setText(entry.exifSummary);
        photoView.invalidate();
    }

    private void preloadNeighbors(int centerIdx) {
        if (photos.size() <= 1 || MainActivity.pendingSavePath!=null) return;
        int[] offsets = { 1, -1, 2, -2 };
        for (int off : offsets) {
            final int ni = (centerIdx + off + photos.size()) % photos.size();
            if (ni == centerIdx) continue;
            final File nf = photos.get(ni);
            if (!nf.exists()) continue;
            final String np = nf.getAbsolutePath();
            if (photoCache.get(np) != null) continue;
            final boolean isVid = nf.getName().toLowerCase(Locale.US).endsWith(".mp4");
            decodeExec.execute(new Runnable() {
                @Override public void run() {
                    if (closed || photoCache.get(np) != null || MainActivity.pendingSavePath!=null) return;
                    PhotoEntry e = decodePhotoEntry(nf, isVid);
                    if (e != null) photoCache.put(np, e);
                }
            });
        }
    }

    private void triggerHiResUpgrade(final File f) {
        if (closed || f == null || !f.exists() || f.getName().toLowerCase(Locale.US).endsWith(".mp4")) return;
        final String path = f.getAbsolutePath();
        if (path.equals(currentHiResPath)) return;
        currentHiResPath = path;
        final int gen = loadGen.get();
        decodeExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    BitmapFactory.Options bo = new BitmapFactory.Options();
                    bo.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(path, bo);
                    if (bo.outWidth <= 1600) return;
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 2; // 2304x1728 crisp intermediate zoom!
                    opts.inPreferredConfig = Bitmap.Config.RGB_565;
                    final Bitmap hi = BitmapFactory.decodeFile(path, opts);
                    if (hi == null) return;
                    uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (loadGen.get() == gen && gridCols == 1 && zoomScale > 1.05f) {
                                currentHiResBmp = hi;
                                photoView.invalidate();
                            } else {
                                hi.recycle();
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }
        });
    }

    /**
     * Decodes true 1:1 native 16MP pixels ONLY for the currently visible viewport region when zoomed > 3.0x!
     * Uses ~3 MB RAM instead of 64 MB so 8x focus checking is razor-sharp with zero OOM risk.
     */
    private void triggerNativeRegionTile(final File f) {
        if (closed || f == null || !f.exists() || f.getName().toLowerCase(Locale.US).endsWith(".mp4")) return;
        if (currentOrigW <= 2400 || currentOrigH <= 1800) return;
        final int vw = photoView.getWidth(), vh = photoView.getHeight();
        if (vw <= 0 || vh <= 0) return;

        float baseScale = Math.min((float) vw / currentOrigW, (float) vh / currentOrigH);
        float s = baseScale * zoomScale;
        float imgLeft = (vw - currentOrigW * s) * 0.5f + panX;
        float imgTop = (vh - currentOrigH * s) * 0.5f + panY;

        int srcL = Math.max(0, (int) Math.floor((0 - imgLeft) / s) - 24);
        int srcT = Math.max(0, (int) Math.floor((0 - imgTop) / s) - 24);
        int srcR = Math.min(currentOrigW, (int) Math.ceil((vw - imgLeft) / s) + 24);
        int srcB = Math.min(currentOrigH, (int) Math.ceil((vh - imgTop) / s) + 24);
        if (srcR - srcL < 32 || srcB - srcT < 32) return;
        final Rect reqRect = new Rect(srcL, srcT, srcR, srcB);
        final int tGen = tileGen.incrementAndGet();
        final int lGen = loadGen.get();
        final String path = f.getAbsolutePath();

        decodeExec.execute(new Runnable() {
            @Override public void run() {
                BitmapRegionDecoder dec = null;
                try {
                    dec = BitmapRegionDecoder.newInstance(path, false);
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 1; // TRUE 1:1 16MP PIXELS!
                    opts.inPreferredConfig = Bitmap.Config.RGB_565;
                    final Bitmap tile = dec.decodeRegion(reqRect, opts);
                    if (tile == null) return;
                    uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (tileGen.get() == tGen && loadGen.get() == lGen && gridCols == 1 && zoomScale > 2.8f) {
                                if (currentTileBmp != null && !currentTileBmp.isRecycled()) currentTileBmp.recycle();
                                currentTileBmp = tile;
                                currentTileSrcRect = reqRect;
                                photoView.invalidate();
                            } else {
                                tile.recycle();
                            }
                        }
                    });
                } catch (Throwable ignored) {
                } finally {
                    if (dec != null) { try { dec.recycle(); } catch (Throwable ignored) {} }
                }
            }
        });
    }

    private void requestGridThumb(final File f) {
        final String path = f.getAbsolutePath();
        if (closed || gridThumbCache.get(path) != null || !gridInFlight.add(path)) return;
        gridExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    Bitmap b = null;
                    boolean isVid = f.getName().toLowerCase(Locale.US).endsWith(".mp4");
                    File tf = ImageProcessor.getThumbCacheFile(f);
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    if (tf != null && tf.exists()) {
                        o.inSampleSize = 2; // 320x240 crisp grid tile -> <3ms!
                        b = BitmapFactory.decodeFile(tf.getAbsolutePath(), o);
                    } else if (isVid && f.exists()) {
                        b = ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND);
                        if (b != null) ImageProcessor.saveThumbPreviewFromBitmap(f, b);
                    } else if (f.exists()) {
                        BitmapFactory.Options bo = new BitmapFactory.Options();
                        bo.inJustDecodeBounds = true;
                        BitmapFactory.decodeFile(path, bo);
                        o.inSampleSize = (bo.outWidth > 3200) ? 16 : ((bo.outWidth > 1600) ? 8 : 4);
                        b = BitmapFactory.decodeFile(path, o);
                        if (b != null) ImageProcessor.saveThumbPreviewFromBitmap(f, b);
                    } else if (path.equals(savingPendingPath) && MainActivity.reviewBitmap(path) != null) {
                        b = MainActivity.reviewBitmap(path);
                    }
                    if (b != null) {
                        gridThumbCache.put(path, b);
                        uiHandler.post(new Runnable() {
                            @Override public void run() { if (gridCols > 1) photoView.invalidate(); }
                        });
                    }
                } catch (Throwable ignored) {
                } finally {
                    gridInFlight.remove(path);
                }
            }
        });
    }

    private PhotoEntry decodePhotoEntry(File f, boolean isVid) {
        return decodePhotoEntry(f,isVid,true);
    }

    private PhotoEntry decodePhotoEntry(File f, boolean isVid, boolean allowSidecar) {
        try {
            int origW = 0, origH = 0;
            Bitmap bmp;
            if (isVid) {
                bmp = ThumbnailUtils.createVideoThumbnail(f.getAbsolutePath(), MediaStore.Images.Thumbnails.MINI_KIND);
                File tf = ImageProcessor.getThumbCacheFile(f);
                if (allowSidecar && bmp != null && tf != null && !tf.exists()) ImageProcessor.saveThumbPreviewFromBitmap(f, bmp);
            } else {
                BitmapFactory.Options bo = new BitmapFactory.Options();
                bo.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), bo);
                origW = bo.outWidth;
                origH = bo.outHeight;

                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = (origW > 3200) ? 4 : ((origW > 1600) ? 2 : 1);
                // Match the ARGB postview and avoid RGB565 banding in dark grades.
                opts.inPreferredConfig = ParallelJpeg.headroom()>64 ?
                        Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
                try { bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), opts); }
                catch (OutOfMemoryError e) {
                    opts.inPreferredConfig=Bitmap.Config.RGB_565;
                    bmp=BitmapFactory.decodeFile(f.getAbsolutePath(),opts);
                }

                File tf = ImageProcessor.getThumbCacheFile(f);
                if (allowSidecar && bmp != null && tf != null && !tf.exists()) {
                    ImageProcessor.saveThumbPreviewFromBitmap(f, bmp);
                }
            }

            // Fast bulk-row histogram + tiny 160x120 Highlight Clipping mask (ARGB_8888 sparse overlay)
            int[] hist = new int[64];
            Bitmap clipMask = null;
            if (bmp != null) {
                int bw = bmp.getWidth(), bh = bmp.getHeight();
                int cw = 160, ch = Math.max(1, Math.round(160f * bh / Math.max(1, bw)));
                int[] maskPx = new int[cw * ch];
                int[] row = new int[bw];
                boolean anyClip = false;
                for (int my = 0; my < ch; my++) {
                    int sy = Math.min(bh - 1, (my * bh) / ch);
                    bmp.getPixels(row, 0, bw, 0, sy, bw, 1);
                    int mRow = my * cw;
                    for (int mx = 0; mx < cw; mx++) {
                        int sx = Math.min(bw - 1, (mx * bw) / cw);
                        int c = row[sx];
                        int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                        int l = (r * 77 + g * 150 + b * 29) >> 8;
                        hist[l >> 2]++;
                        if (r >= 248 && g >= 248 && b >= 248) {
                            maskPx[mRow + mx] = 0x99FF1744; // Translucent crimson blinkie alert!
                            anyClip = true;
                        }
                    }
                }
                if (anyClip) {
                    clipMask = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
                    clipMask.setPixels(maskPx, 0, cw, 0, 0, cw, ch);
                }
            }

            String summary;
            if (isVid) {
                summary = String.format(Locale.US, "VIDEO MP4   |   %.2f MB   (Tap PLAY VIDEO)",
                        f.length() / (1024f * 1024f));
            } else {
                String exp = "--", fnum = "--", iso = "--";
                try {
                    ExifInterface ex = new ExifInterface(f.getAbsolutePath());
                    String e = ex.getAttribute(ExifInterface.TAG_EXPOSURE_TIME);
                    if (e != null) {
                        double d = Double.parseDouble(e);
                        exp = (d > 0 && d < 0.5) ? ("1/" + Math.round(1.0 / d) + "s") : String.format(Locale.US, "%.2fs", d);
                    }
                    String a = ex.getAttribute(ExifInterface.TAG_APERTURE);
                    if (a != null) fnum = "f/" + a;
                    String is = ex.getAttribute(ExifInterface.TAG_ISO);
                    if (is != null) iso = "ISO " + is;
                } catch (Throwable ignored) {}
                summary = String.format(Locale.US, "%s   %s   %s   |   %dx%d  (%d KB)",
                        exp, fnum, iso, origW, origH, f.length() / 1024);
            }
            return new PhotoEntry(bmp, hist, summary, origW, origH, clipMask);
        } catch (Throwable t) {
            return null;
        }
    }

    // --- Wi-Fi Photo Drop ---

    private void toggleWifiDrop() {
        if (wifiServer != null && wifiServer.isRunning()) {
            // If server is running but user minimized the QR card, first tap re-shows QR; second tap stops server!
            if (wifiQrCard.getVisibility() != View.VISIBLE) {
                wifiQrCard.setVisibility(View.VISIBLE);
                return;
            }
            wifiServer.stop();
            wifiServer = null;
            wifiBtn.setText("WI-FI");
            wifiQrCard.setVisibility(View.GONE);
            wifiQrImg.setImageBitmap(null);
            if (wifiQrBmp != null && !wifiQrBmp.isRecycled()) {
                wifiQrBmp.recycle();
                wifiQrBmp = null;
            }
            return;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "ECam");
        wifiServer = new WifiPhotoServer(this, dir, 8080);
        if (wifiServer.start()) {
            String ip = getWifiIp();
            String url = "http://" + ip + ":8080/";
            wifiBtn.setText("WI-FI ON");
            if (wifiQrBmp != null && !wifiQrBmp.isRecycled()) wifiQrBmp.recycle();
            wifiQrBmp = QrCodeGen.renderBitmap(url, 5);
            wifiQrImg.setImageBitmap(wifiQrBmp);
            wifiQrUrlTxt.setText(ip + ":8080");
            wifiQrCard.setVisibility(View.VISIBLE);
            wifiQrCard.setAlpha(0f);
            wifiQrCard.setTranslationX(-28f);
            wifiQrCard.animate().alpha(1f).translationX(0f).setDuration(160)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } else {
            wifiQrUrlTxt.setText("Port 8080 busy");
            wifiQrCard.setVisibility(View.VISIBLE);
        }
    }

    private String getWifiIp() {
        try {
            WifiManager wm = (WifiManager) getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo info = wm.getConnectionInfo();
                if (info != null && info.getIpAddress() != 0) {
                    int ip = info.getIpAddress();
                    return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "."
                            + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
                }
            }
        } catch (Throwable ignored) {}
        return "camera-ip";
    }

    // --- Hardware Controls (Canon-Style Shutter Return & Silky 60fps Zoom Rocker!) ---

    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int scan = event.getScanCode();
        int act = event.getAction();

        if (act == KeyEvent.ACTION_DOWN) {
            if (code == KeyEvent.KEYCODE_FOCUS || code == KeyEvent.KEYCODE_CAMERA) {
                finish();
                return true;
            }
            if (code == KeyEvent.KEYCODE_BACK) {
                if (redevMode) {
                    closeRedevStudio();
                    return true;
                }
                if (gridCols > 1 && selectMode) {
                    setSelectMode(false);
                    return true;
                }
                if (hudMode == HUD_HIDDEN) {
                    hudMode = HUD_FULL;
                    applyHudVisibility();
                    return true;
                }
                if (gridCols > 1) {
                    exitGridModeAndShow(index);
                    return true;
                }
                if (zoomScale > 1.05f) {
                    animateZoomTo(1.0f, photoView.getWidth() * 0.5f, photoView.getHeight() * 0.5f);
                    return true;
                }
                finish();
                return true;
            }
            if (code == KeyEvent.KEYCODE_ZOOM_IN || code == KeyEvent.KEYCODE_VOLUME_UP) {
                if (redevMode) return true;
                if (gridCols > 1) {
                    if (event.getRepeatCount() == 0) stepGridMode(-1);
                    return true;
                }
                boolean fast = (scan == 545);
                if (rockerDir != 1 || rockerFast != fast) {
                    cancelZoomAnim();
                    rockerDir = 1;
                    rockerFast = fast;
                    uiHandler.removeCallbacks(rockerTickTask);
                    uiHandler.post(rockerTickTask);
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_ZOOM_OUT || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (redevMode) return true;
                if (gridCols > 1) {
                    if (event.getRepeatCount() == 0) stepGridMode(1);
                    return true;
                }
                if (zoomScale <= 1.01f) {
                    if (event.getRepeatCount() == 0 && System.currentTimeMillis() >= zoomOutDetentUntil) {
                        enterGridMode(2);
                    }
                    return true;
                }
                boolean fast = (scan == 546);
                if (rockerDir != -1 || rockerFast != fast) {
                    cancelZoomAnim();
                    rockerDir = -1;
                    rockerFast = fast;
                    uiHandler.removeCallbacks(rockerTickTask);
                    uiHandler.post(rockerTickTask);
                }
                return true;
            }
        } else if (act == KeyEvent.ACTION_UP) {
            if (code == KeyEvent.KEYCODE_ZOOM_IN || code == KeyEvent.KEYCODE_ZOOM_OUT
                    || code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                rockerDir = 0;
                uiHandler.removeCallbacks(rockerTickTask);
                if (gridCols == 1 && zoomScale > 1.05f) scheduleHighResChecks();
                return true;
            }
        }
        return false;
    }

    void close() {
        if (closed) return;
        closed=true;
        loadGen.incrementAndGet();
        redevGen.incrementAndGet();
        tileGen.incrementAndGet();
        uiHandler.removeCallbacksAndMessages(null);
        if (MainActivity.pendingSaveListener==saved) MainActivity.pendingSaveListener=null;
        cancelZoomAnim();
        uiHandler.removeCallbacks(rockerTickTask);
        uiHandler.removeCallbacks(tileDecodeTask);
        uiHandler.removeCallbacks(gridFlingTick);
        if (redevSaving) decodeExec.shutdown(); else decodeExec.shutdownNow();
        gridExec.shutdownNow();
        if (wifiServer != null) {
            wifiServer.stop();
            wifiServer = null;
        }
        if (wifiQrBmp != null && !wifiQrBmp.isRecycled()) {
            wifiQrBmp.recycle();
            wifiQrBmp = null;
        }
        clearRegionTile();
        photoCache.evictAll();
        gridThumbCache.evictAll();
        currentBmp = null;
        if (redevPreviewBmp != null && !redevPreviewBmp.isRecycled()) {
            redevPreviewBmp.recycle();
            redevPreviewBmp = null;
        }
        if (redevBaseBmp != null && !redevBaseBmp.isRecycled()) {
            redevBaseBmp.recycle();
            redevBaseBmp = null;
        }
        if (currentHiResBmp != null && !currentHiResBmp.isRecycled()) {
            currentHiResBmp.recycle();
            currentHiResBmp = null;
        }
    }

    private Button makeBtn(String txt, int bg) {
        final Button b = new Button(this);
        b.setText(txt);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13.5f);
        b.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        b.setPadding(16, 9, 16, 9);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setMinWidth(0); b.setMinimumWidth(0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(16);
        d.setStroke(1, Color.argb(65, 255, 255, 255));
        b.setBackgroundDrawable(d);
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(70).start();
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                }
                return false;
            }
        });
        return b;
    }

    // =========================================================================
    // CUSTOM VIEWS: Photo/Grid Canvas, Smooth Vertical Zoom Scroller & Filmstrip Scrubber
    // =========================================================================

    private class PhotoCanvasView extends View {
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint histBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint histFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint histBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint navFrame = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tileBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tileSel = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tileBatchSel = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chkMarkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tileBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path histPath = new Path();
        private final Path chkPath = new Path();
        private final Matrix matrix = new Matrix();
        private final Rect srcR = new Rect();
        private final RectF dstR = new RectF();

        PhotoCanvasView(Context ctx) {
            super(ctx);
            histBg.setColor(Color.argb(175, 10, 12, 16));
            histFill.setColor(Color.argb(220, 235, 240, 250));
            histBorder.setColor(Color.argb(115, 255, 255, 255));
            histBorder.setStyle(Paint.Style.STROKE);
            histBorder.setStrokeWidth(1.5f);

            navFrame.setColor(Color.parseColor("#FF6D00"));
            navFrame.setStyle(Paint.Style.STROKE);
            navFrame.setStrokeWidth(2.5f);

            tileBg.setColor(Color.rgb(20, 24, 32));
            tileSel.setColor(Color.parseColor("#FF6D00"));
            tileSel.setStyle(Paint.Style.STROKE);
            tileSel.setStrokeWidth(4.5f);
            tileBatchSel.setColor(Color.parseColor("#69F0AE"));
            tileBatchSel.setStyle(Paint.Style.STROKE);
            tileBatchSel.setStrokeWidth(4.5f);
            chkMarkPaint.setColor(Color.BLACK);
            chkMarkPaint.setStyle(Paint.Style.STROKE);
            chkMarkPaint.setStrokeWidth(3.2f);
            chkMarkPaint.setStrokeCap(Paint.Cap.ROUND);
            chkMarkPaint.setStrokeJoin(Paint.Join.ROUND);
            tileBorder.setColor(Color.argb(55, 255, 255, 255));
            tileBorder.setStyle(Paint.Style.STROKE);
            tileBorder.setStrokeWidth(1.5f);

            badgeBg.setColor(Color.argb(200, 14, 17, 23));
            badgeTxt.setColor(Color.WHITE);
            badgeTxt.setTextSize(15f);
            badgeTxt.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawColor(Color.BLACK);
            if (gridCols > 1) {
                drawCanonGrid(canvas);
                return;
            }

            Bitmap drawBmp = getActiveDisplayBitmap();
            if (drawBmp == null || drawBmp.isRecycled()) return;
            int vw = getWidth(), vh = getHeight();
            int bw = drawBmp.getWidth(), bh = drawBmp.getHeight();
            float availTop = redevMode ? 10f : 0f;
            float availH = redevMode ? Math.max(120f, vh - 198f) : vh;
            float baseScale = Math.min((float) vw / bw, availH / bh);
            float s = baseScale * zoomScale;
            float dx = (vw - bw * s) * 0.5f + panX;
            float dy = availTop + (availH - bh * s) * 0.5f + panY;

            matrix.reset();
            matrix.postScale(s, s);
            matrix.postTranslate(dx, dy);
            canvas.drawBitmap(drawBmp, matrix, bmpPaint);
            if (!drawn) {
                drawn=true;
                android.util.Log.i("ECamReview","viewerDrawMs="+(android.os.SystemClock.elapsedRealtime()-requestedAt)
                        +" width="+bw+" pending="+(savingPendingPath!=null));
            }

            if (!detailDrawn && drawBmp==loadedDetail) {
                detailDrawn=true;
                loadedDetail=null;
                android.util.Log.i("ECamReview","jpegDetailDrawMs="+(android.os.SystemClock.elapsedRealtime()-requestedAt)
                        +" width="+bw+" original="+currentOrigW+"x"+currentOrigH);
            }
            // Overlay true 1:1 native 16MP crop tile when zoomed > 3.0x!
            if (zoomScale > 2.8f && currentTileBmp != null && !currentTileBmp.isRecycled()
                    && currentTileSrcRect != null && currentOrigW > 0) {
                float origBase = Math.min((float) vw / currentOrigW, (float) vh / currentOrigH);
                float os = origBase * zoomScale;
                float ox = (vw - currentOrigW * os) * 0.5f + panX;
                float oy = (vh - currentOrigH * os) * 0.5f + panY;
                dstR.set(ox + currentTileSrcRect.left * os, oy + currentTileSrcRect.top * os,
                        ox + currentTileSrcRect.right * os, oy + currentTileSrcRect.bottom * os);
                canvas.drawBitmap(currentTileBmp, null, dstR, bmpPaint);
            }

            // Optional Canon Highlight Clipping Alert overlay
            if (!redevMode && showClipAlert && currentClipMask != null && !currentClipMask.isRecycled()) {
                dstR.set(dx, dy, dx + bw * s, dy + bh * s);
                canvas.drawBitmap(currentClipMask, null, dstR, bmpPaint);
            }

            // Canon Mini Zoom Navigator (bottom-left when zoomed > 1.3x)
            if (!redevMode && hudMode != HUD_HIDDEN && zoomScale > 1.3f && currentBmp != null && !currentBmp.isRecycled()) {
                float nw = 156f, nh = 156f * ((float) bh / Math.max(1, bw));
                float nLeft = 22f;
                float nBot = (hudMode == HUD_FULL) ? (vh - 122f) : (vh - 24f);
                float nTop = nBot - nh;
                dstR.set(nLeft, nTop, nLeft + nw, nBot);
                canvas.drawRoundRect(dstR, 8f, 8f, histBg);
                canvas.drawBitmap(currentBmp, null, dstR, bmpPaint);
                canvas.drawRoundRect(dstR, 8f, 8f, histBorder);

                float visL = Math.max(0f, (0 - dx) / (bw * s));
                float visT = Math.max(0f, (0 - dy) / (bh * s));
                float visR = Math.min(1f, (vw - dx) / (bw * s));
                float visB = Math.min(1f, (vh - dy) / (bh * s));
                canvas.drawRect(nLeft + visL * nw, nTop + visT * nh,
                        nLeft + visR * nw, nTop + visB * nh, navFrame);
            }

            // Canon Luma Histogram (bottom-right above scrubber/EXIF bar in FULL HUD)
            if (!redevMode && hudMode == HUD_FULL) {
                float hw = 200f, hh = 74f;
                float right = vw - 90f, bottom = vh - 122f;
                float left = right - hw, top = bottom - hh;
                dstR.set(left, top, right, bottom);
                canvas.drawRoundRect(dstR, 8f, 8f, histBg);
                canvas.drawRoundRect(dstR, 8f, 8f, histBorder);
                int maxB = 1;
                for (int v : photoHist) if (v > maxB) maxB = v;
                histPath.reset();
                histPath.moveTo(left + 6, bottom - 6);
                for (int i = 0; i < 64; i++) {
                    float x = (left + 6) + (i / 63f) * (hw - 12);
                    float y = (bottom - 6) - (float) Math.sqrt((double) photoHist[i] / maxB) * (hh - 14);
                    histPath.lineTo(x, y);
                }
                histPath.lineTo(right - 6, bottom - 6);
                histPath.close();
                canvas.drawPath(histPath, histFill);
            }
        }

        private void drawCanonGrid(Canvas canvas) {
            int vw = getWidth(), vh = getHeight();
            float pad = 20f;
            float topOff = getGridTopInset();
            float gap = getGridCellGap();
            float cw = getGridCellW();
            float ch = getGridCellH();
            int firstRow = Math.max(0, (int) ((gridScrollY - topOff) / (ch + gap)) - 1);
            int lastRow = (int) ((gridScrollY + vh - topOff) / (ch + gap)) + 1;
            int startIdx = firstRow * gridCols;
            int endIdx = Math.min(photos.size() - 1, (lastRow + 1) * gridCols - 1);

            for (int i = startIdx; i <= endIdx; i++) {
                if (i < 0 || i >= photos.size()) continue;
                int row = i / gridCols;
                int col = i % gridCols;
                float left = pad + col * (cw + gap);
                float top = topOff + row * (ch + gap) - gridScrollY;
                if (top + ch < 0 || top > vh) continue;

                dstR.set(left, top, left + cw, top + ch);
                canvas.drawRoundRect(dstR, 10f, 10f, tileBg);

                File f = photos.get(i);
                Bitmap tb = gridThumbCache.get(f.getAbsolutePath());
                if (tb != null && !tb.isRecycled()) {
                    // Center-crop fill cleanly into 4:3 card
                    int tw = tb.getWidth(), th = tb.getHeight();
                    float srcAsp = (float) tw / Math.max(1, th);
                    float dstAsp = cw / Math.max(1f, ch);
                    if (srcAsp > dstAsp) {
                        int cropW = Math.round(th * dstAsp);
                        int sx = (tw - cropW) / 2;
                        srcR.set(sx, 0, sx + cropW, th);
                    } else {
                        int cropH = Math.round(tw / dstAsp);
                        int sy = (th - cropH) / 2;
                        srcR.set(0, sy, tw, sy + cropH);
                    }
                    canvas.drawBitmap(tb, srcR, dstR, bmpPaint);
                } else {
                    requestGridThumb(f);
                }

                // Badges: Index number, VID tag, ★ Favorite star
                boolean isVid = f.getName().toLowerCase(Locale.US).endsWith(".mp4");
                boolean isStar = favorites.contains(f.getName());
                if (isVid) {
                    badgeBg.setColor(Color.argb(220, 211, 47, 47));
                    canvas.drawRoundRect(new RectF(left + 8, top + 8, left + 56, top + 30), 6f, 6f, badgeBg);
                    badgeTxt.setColor(Color.WHITE);
                    badgeTxt.setTextSize(13f);
                    canvas.drawText("VID", left + 16, top + 24, badgeTxt);
                }
                if (isStar) {
                    badgeTxt.setColor(Color.parseColor("#FFD54F"));
                    badgeTxt.setTextSize(gridCols <= 3 ? 22f : 18f);
                    canvas.drawText("★", left + cw - 28, top + 26, badgeTxt);
                }
                if (gridCols <= 3) {
                    badgeBg.setColor(Color.argb(175, 10, 12, 16));
                    String num = "#" + (i + 1);
                    canvas.drawRoundRect(new RectF(left + 6, top + ch - 26, left + 52, top + ch - 6), 6f, 6f, badgeBg);
                    badgeTxt.setColor(Color.WHITE);
                    badgeTxt.setTextSize(12.5f);
                    canvas.drawText(num, left + 12, top + ch - 11, badgeTxt);
                }

                boolean isSelItem = selectMode && selectedNames.contains(f.getName());
                if (isSelItem) {
                    badgeBg.setColor(Color.parseColor("#69F0AE"));
                    float cx = left + 22f, cy = top + 22f;
                    canvas.drawCircle(cx, cy, 13f, badgeBg);
                    chkPath.reset();
                    chkPath.moveTo(cx - 5.5f, cy + 0.5f);
                    chkPath.lineTo(cx - 1.5f, cy + 4.8f);
                    chkPath.lineTo(cx + 6.0f, cy - 4.2f);
                    canvas.drawPath(chkPath, chkMarkPaint);
                    canvas.drawRoundRect(dstR, 10f, 10f, tileBatchSel);
                } else {
                    canvas.drawRoundRect(dstR, 10f, 10f, (i == index) ? tileSel : tileBorder);
                }
            }
        }
    }

    /** Tactile Right-Edge Smooth Vertical Zoom Scroller (1.0x -> 8.0x + Grid Out!) */
    private class ZoomScrollerView extends View {
        private final Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pillStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        ZoomScrollerView(Context ctx) {
            super(ctx);
            pillBg.setColor(Color.argb(195, 14, 17, 23));
            pillStroke.setColor(Color.argb(65, 255, 255, 255));
            pillStroke.setStyle(Paint.Style.STROKE);
            pillStroke.setStrokeWidth(1.5f);
            trackBg.setColor(Color.argb(75, 255, 255, 255));
            trackFill.setColor(Color.parseColor("#FF6D00"));
            knobPaint.setColor(Color.WHITE);
            txtPaint.setColor(Color.WHITE);
            txtPaint.setTextSize(14f);
            txtPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            txtPaint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            r.set(1, 1, w - 1, h - 1);
            c.drawRoundRect(r, 24f, 24f, pillBg);
            c.drawRoundRect(r, 24f, 24f, pillStroke);

            float topY = 44f, botY = h - 42f;
            float cx = w * 0.5f;
            // Log-scale slider so 1x..2x feels just as fine-grained as 4x..8x!
            float frac = (float) (Math.log(Math.max(1f, zoomScale)) / Math.log(MAX_ZOOM));
            float ky = botY - frac * (botY - topY);

            r.set(cx - 3f, topY, cx + 3f, botY);
            c.drawRoundRect(r, 3f, 3f, trackBg);
            r.set(cx - 3f, ky, cx + 3f, botY);
            c.drawRoundRect(r, 3f, 3f, trackFill);
            c.drawCircle(cx, ky, 11f, trackFill);
            c.drawCircle(cx, ky, 5f, knobPaint);

            txtPaint.setColor(zoomScale > 1.05f ? Color.parseColor("#FF6D00") : Color.WHITE);
            c.drawText(String.format(Locale.US, "%.1f×", zoomScale), cx, 26f, txtPaint);

            // Crisp 2x2 vector grid icon at bottom (zero Unicode tofu on Android 4.1.2!)
            float gs = 7f, gg = 3f;
            float gx = cx - gs - gg * 0.5f;
            float gy = h - 30f;
            Paint gp = trackBg;
            gp.setColor(Color.parseColor("#B0BEC5"));
            c.drawRoundRect(new RectF(gx, gy, gx + gs, gy + gs), 1.5f, 1.5f, gp);
            c.drawRoundRect(new RectF(gx + gs + gg, gy, gx + 2 * gs + gg, gy + gs), 1.5f, 1.5f, gp);
            c.drawRoundRect(new RectF(gx, gy + gs + gg, gx + gs, gy + 2 * gs + gg), 1.5f, 1.5f, gp);
            c.drawRoundRect(new RectF(gx + gs + gg, gy + gs + gg, gx + 2 * gs + gg, gy + 2 * gs + gg), 1.5f, 1.5f, gp);
            gp.setColor(Color.argb(75, 255, 255, 255));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int h = getHeight();
            float y = e.getY();
            if (e.getAction() == MotionEvent.ACTION_UP && y > h - 38f) {
                enterGridMode(2);
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_UP && y < 34f && zoomScale > 1.05f) {
                animateZoomTo(1.0f, photoView.getWidth() * 0.5f, photoView.getHeight() * 0.5f);
                return true;
            }
            float topY = 44f, botY = h - 42f;
            float frac = Math.max(0f, Math.min(1f, (botY - y) / Math.max(1f, botY - topY)));
            float target = (float) Math.pow(MAX_ZOOM, frac);
            cancelZoomAnim();
            setZoomCentered(target);
            if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                scheduleHighResChecks();
            }
            return true;
        }
    }

    /** Canon-Style Bottom Quick Filmstrip Scrubber Track (zip across 100 photos in 0.5s!) */
    private class FilmstripScrubView extends View {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint starDot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        FilmstripScrubView(Context ctx) {
            super(ctx);
            bg.setColor(Color.argb(185, 14, 17, 23));
            track.setColor(Color.argb(65, 255, 255, 255));
            fill.setColor(Color.parseColor("#FF6D00"));
            starDot.setColor(Color.parseColor("#FFD54F"));
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (photos.size() <= 1 || MainActivity.pendingSavePath!=null) return;
            r.set(0, 0, w, h);
            c.drawRoundRect(r, 17f, 17f, bg);
            float pad = 22f;
            float cy = h * 0.5f;
            float tw = w - pad * 2f;
            r.set(pad, cy - 3f, w - pad, cy + 3f);
            c.drawRoundRect(r, 3f, 3f, track);

            // Show gold dots along track for starred ★ favorites!
            int maxIdx = Math.max(1, photos.size() - 1);
            for (int i = 0; i < photos.size(); i++) {
                if (favorites.contains(photos.get(i).getName())) {
                    float sx = pad + (i / (float) maxIdx) * tw;
                    c.drawCircle(sx, cy, 4f, starDot);
                }
            }
            float kx = pad + (index / (float) maxIdx) * tw;
            r.set(pad, cy - 3f, kx, cy + 3f);
            c.drawRoundRect(r, 3f, 3f, fill);
            c.drawCircle(kx, cy, 10f, fill);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (photos.size() <= 1) return false;
            float pad = 22f;
            float tw = Math.max(1f, getWidth() - pad * 2f);
            float frac = Math.max(0f, Math.min(1f, (e.getX() - pad) / tw));
            int targetIdx = Math.round(frac * (photos.size() - 1));
            if (targetIdx != index) {
                index = targetIdx;
                showPhoto(index);
            }
            return true;
        }
    }
}
