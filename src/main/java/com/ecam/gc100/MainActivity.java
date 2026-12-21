package com.ecam.gc100;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.ThumbnailUtils;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.DataOutputStream;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * GC100 E-Cam viewfinder: 16 MP electronic rolling shutter, film recipes and 1080p video.
 *
 * UI principles (Fujifilm and Canon inspired):
 *  - Quiet by default: values show in white; anything you have overridden turns amber.
 *  - One touch to change, one hold to reset: dock segments, Q tiles and Pro chips.
 *  - Only the EV readout scrubs exposure; other readouts are tap-only.
 *  - INFO cycles Standard, Pro (your chosen guides: grid, level, histogram, EV scale,
 *    center mark) and Clean. Status that needs attention (timer, low battery) appears
 *    only when it applies.
 *  - A tap that closes a panel never also focuses.
 */
public class MainActivity extends Activity {

    private static final String TAG = "GC100V7";
    private static final String PREFS = "ecam_v6_prefs";
    public static volatile boolean isForeground = false;
    private volatile long launchAt;
    private boolean fromStock, receivedWindowFocus;

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        BootAndButtonReceiver.arrived();
        if (stockCamDisabled && receivedWindowFocus && !new File("/dev/input/event1").canRead()) {
            try { startService(new Intent(this,ShutterKeyService.class).putExtra("userLeft",true)); }
            catch (RuntimeException e) { Log.w("ECamLaunch","Cannot rearm shutter",e); }
        }
    }

    @Override public void onBackPressed() {
        if (!fromStock) { super.onBackPressed(); return; }
        // Back to Samsung would trigger another rear-camera broadcast and loop.
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    private static final int MODE_PHOTO = 0;  // 16MP Rolling Shutter (or 4MP DualCap)
    private static final int MODE_VIDEO = 1;  // 1080p H.264 + AAC Video
    private static final int MODE_RAPID = 2;  // <40ms Instant 60fps Snapshot
    private static final int MODE_DOUBLE = 3; // Handheld 2X Ghost Double Exposure
    private static final int MODE_SLIT = 4;   // Ultra-fine 60fps Slit-Scan

    private static final String[] MODE_SHORT = {"16MP", "VIDEO", "RAPID", "2X", "SLIT"};

    private static final int[] ZOOM_RATIOS = {
            100, 120, 150, 180, 220, 280, 340, 400,
            500, 610, 750, 940, 1140, 1390, 1790, 2100
    };
    private static final int[] PRIME_STEPS = {0, 2, 4, 6, 10, 15}; // 23, 35, 50, 78, 173, 483mm
    /** Real physical wide-open aperture across the 16 EK-GC100 optical zoom steps (f/2.8 -> f/5.9) */
    private static final float[] WIDE_OPEN_F = {
            2.8f, 3.0f, 3.2f, 3.4f, 3.6f, 3.7f, 3.8f, 3.9f,
            4.0f, 4.3f, 4.6f, 4.9f, 5.2f, 5.5f, 5.7f, 5.9f
    };

    private static final String[] ISO_VALS = {
            "auto", "50", "100", "200", "400", "800", "1600", "3200", "5000", "H10K", "H20K"
    };
    private static final String[] ISO_HAL_VALS = {
            "auto", "50", "100", "200", "400", "800", "1600", "3200", "3200", "3200", "3200"
    };
    private static final int[] ISO_ISPD_BOOST = {
            0, 0, 0, 0, 0, 0, 0, 0, 6400, 6400, 6400
    };
    private static final float[] ISO_NIGHT_GAIN = {
            1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.65f, 2.50f
    };
    private static final int[] ISO_EXIF_OVERRIDE = {
            0, 0, 0, 0, 0, 0, 0, 0, 0, 10000, 20000
    };
    private static final String[] WB_LABELS = {"AWB", "DAY", "CLD", "3200K", "4500K", "5500K", "7000K"};
    private static final String[] WB_MODES = {"auto", "daylight", "cloudy-daylight", "temperature", "temperature", "temperature", "temperature"};
    private static final int[] WB_KELVINS = {-1, -1, -1, 3200, 4500, 5500, 7000};
    private static final String[] AF_LABELS = {"CAF", "AF-S", "MACRO", "INF"};
    private static final int[] TIMER_SECS = {0, 2, 5};
    private static final String[] STEADY_LABELS = {"AUTO", "ON", "OFF"};
    private static final String[] XENON_LABELS = {"OFF", "NIGHT", "E-SYNC"};
    private static final String[] XENON_SUBS = {"Rolling Shutter", "Native TTL Flash", "Rolling Strobe"};
    private static final String[] FLASH_PWR_LABELS = {"1/4", "1/2", "3/4", "FULL"};

    private static final String[] TV_LABELS = {
            "AUTO", "1/8000", "1/4000", "1/2000", "1/1000", "1/500", "1/250", "1/125",
            "1/60", "1/30", "1/15", "1/4", "1\"", "4\"", "8\"", "16\""
    };
    private static final int[] TV_INDICES = {
            0, 46, 46, 46, 43, 40, 37, 34,
            31, 28, 25, 19, 13, 7, 4, 1
    };
    private static final int[] TV_ISPD_DENOM = {
            0, 8000, 4000, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0
    };

    private static final String[] FILM_SUBTITLES = {
            "Clean Std", "Doc Chrome", "Superia Neg", "Amber Bloom", "Soft Reala", "Vivid Slide", "Acros B&W+", "Halation 800T", "Olive & Slate", "Teal & Amber"
    };
    private static final int[] FILM_ACCENTS = {
            Color.parseColor("#90A4AE"), // PROVIA
            Color.parseColor("#00E676"), // CL.CHROME
            Color.parseColor("#FF7043"), // CL.NEG
            Color.parseColor("#FFB300"), // NOST.NEG
            Color.parseColor("#FFAB91"), // REALA
            Color.parseColor("#AB47BC"), // VELVIA
            Color.parseColor("#ECEFF1"), // ACROS
            Color.parseColor("#26C6DA"), // 800T
            Color.parseColor("#97AC84"), Color.parseColor("#E68E64")
    };
    private static final String[] SHARP_LABELS = {"ORGANIC", "STD", "CRISP"};
    private static final int[] SHARP_REGS = {1, 3, 5};
    private static final String[] MIN_TV_LABELS = {"OFF", "1/f AUTO", "1/60", "1/125", "1/250", "1/500"};
    private static final String[] MIN_TV_SHORT = {"OFF", "1/f", "1/60", "1/125", "1/250", "1/500"};
    private static final int[] MIN_TV_DENOMS = {0, -1, 60, 125, 250, 500};
    private static final String[] MAX_ISO_LABELS = {"3200", "5000", "H10K"};
    private static final int[] MAX_ISO_VALS = {3200, 5000, 10000};

    private static final int TRAY_NONE = 0;
    private static final int TRAY_FILM = 1;
    private static final int TRAY_TV = 2;
    private static final int TRAY_ISO = 3;
    private static final int TRAY_EV = 4;
    private static final int TRAY_WB = 5;
    private static final int TRAY_FLASH = 6;

    private static final int PIC16_W = 4608, PIC16_H = 3456;
    private static final int PIC4_W = 2304, PIC4_H = 1728;
    private static final int RIGHT_RAIL_W = 122;

    // Flagship Obsidian & Amber Palette
    private static final int AMBER = Color.parseColor("#FF6D00");
    private static final int GOLD = Color.parseColor("#FFD54F");
    private static final int CYAN = Color.parseColor("#4FC3F7");
    private static final int MINT = Color.parseColor("#69F0AE");
    private static final int CRIMSON = Color.parseColor("#E53935");
    private static final int SLATE_TXT = Color.parseColor("#8C99A8");

    private CameraGlView glView;
    private HudOverlayView hudView;
    private GyroSteadyTrigger gyroTrigger;
    private final SecVideoRecorder videoRecorder = new SecVideoRecorder();

    // Floating modern top bar (Mode/Film pill + Always-On Flash Pill + optional PRO status chips)
    private LinearLayout topBarRow;
    private LinearLayout topModePill;
    private View topModeDot;
    private TextView topModeTxt, topLookTxt;
    private LinearLayout topFlashPill;
    private FlashBoltView topFlashIcon;
    private TextView topFlashTxt;
    private TextView topTimerPill;
    private LinearLayout proStatusPill;
    private TextView proChipAf, proChipWb;

    // Battery lives on the shutter rail, out of the frame
    private LinearLayout railBattRow;
    private BatteryIconView railBattIcon;
    private TextView railBattTxt;

    // Pro display guides (user picks what the Pro screen shows)
    private static final int[] GUIDE_BITS = {
            HudOverlayView.GUIDE_GRID, HudOverlayView.GUIDE_LEVEL, HudOverlayView.GUIDE_HIST,
            HudOverlayView.GUIDE_EV, HudOverlayView.GUIDE_CENTER
    };
    private static final String[] GUIDE_NAMES = {"GRID", "LEVEL", "HISTOGRAM", "EV SCALE", "CENTER"};
    private final Button[] guideBtns = new Button[GUIDE_BITS.length];
    private int proGuides = HudOverlayView.GUIDES_DEFAULT;
    private LevelSensor levelSensor;
    private TextView recBanner;
    private TextView toastText;

    // Auto Eco-Idle Power Saver (v10.0)
    private FrameLayout ecoSleepOverlay;
    private TextView ecoSleepPctTxt;
    private Button sysEcoBtn;
    private int battPct = 100;
    private boolean battCharging = false;
    private boolean ecoIdleEnabled = true;
    private volatile boolean ecoDimmed = false;
    private volatile boolean ecoSleeping = false;
    private long lastInteractionMs = 0L;
    private static final long ECO_DIM_MS = 25000L;
    private static final long ECO_SLEEP_MS = 90000L;
    private final BroadcastReceiver battReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null) return;
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            if (level >= 0 && scale > 0) {
                battPct = Math.max(0, Math.min(100, (level * 100) / scale));
            }
            battCharging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL);
            updateBatteryUi();
        }
    };
    private final Runnable ecoCheckTask = new Runnable() {
        @Override public void run() {
            if (!isForeground) return;
            checkEcoIdleState();
            uiHandler.postDelayed(this, 4000L);
        }
    };

    // Clean standalone Canon EV Meter (INFO_PRO only)
    private FrameLayout proEvMeterWrap;
    private CanonEvScaleView evScaleView;

    // Floating Bottom 2-Line Tactile Exposure Dock
    private LinearLayout bottomDock;
    private TextView dockLblTv, dockValTv;
    private TextView dockLblFnum, dockValFnum;
    private TextView dockValIso, dockValEv, dockValFocal;
    private float dockSwipeDownX = 0f, dockSwipeDownY = 0f;
    private int dockSwipeStartEv = 0;
    private boolean dockSwiped = false;
    private boolean dockHeld = false;

    // Slide-Up Tactile Tray (Filmstrip / Shutter / ISO / EV / WB + Fujifilm 2D WB Shift)
    private LinearLayout bottomTray;
    private TextView trayTitle;
    private Button trayBtn1, trayBtn2, trayActionBtn;
    private LinearLayout wbShiftPanel;
    private WbShiftGridView wbShiftGrid;
    private TextView wbShiftReadout;
    private HorizontalScrollView trayScroll;
    private LinearLayout trayItems;
    private int activeTray = TRAY_NONE;

    // Right Gradient Tactile Rail
    private LinearLayout rightRail;
    private RoundedThumbView thumbView;
    private FrameLayout shutterBtn;
    private View shutterCore;
    private Button qBtn;
    private Button infoBtn;

    // Simplified Modern 2-Page Q Dashboard (with active amber tile glow!)
    private FrameLayout qOverlay;
    private FrameLayout qCardWrap;
    private LinearLayout qMainPage, qSysPage;
    private Button[] qModeBtns = new Button[5];
    private LinearLayout tileLook, tileTv, tileIso, tileWb, tileAf, tileXenon, tileSteady;
    private LinearLayout tileRes, tileDr, tileSharp, tileTimer, tileSlit, tileSound, tileDefCam, tileBoot;
    private TextView qValLook, qValTv, qValIso, qValWb, qValAf, qValXenon, qValSteady;
    private TextView qValRes, qValDr, qValSharp, qValTimer, qValSlit, qValSound, qValDefCam, qValBoot;

    // Viewfinder gesture tracking (Swipe-Up for Filmstrip, Double-Tap for Center CAF)
    private float vfDownX = 0f, vfDownY = 0f;
    private long lastVfTapMs = 0L;
    // A tap that only dismisses a panel must not also focus or open the filmstrip.
    private boolean vfDismissGesture = false;

    // Camera engine state
    private SecCameraBridge cam;
    private volatile SurfaceTexture boundSurfaceTexture;
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicBoolean focusBusy = new AtomicBoolean(false);
    private volatile boolean focusLockedRecently = false;
    private volatile long focusLockUntilMs = 0L;

    private int curPrevW = 960, curPrevH = 720, curPrevFps = 30;
    private int currentZoomLevel = 0;

    // Live M-9MO telemetry
    private volatile String liveShutter = "--";
    private volatile float liveFNum = 2.8f;
    private volatile int liveAutoIso = 100;

    // Persisted preferences
    private int currentMode = MODE_PHOTO;
    private int currentLook = FilmLooks.LOOK_STD;
    private int currentEv = 0;
    private int isoIdx = 0;
    private int wbIdx = 0;
    private int afModeIdx = 0;
    private int timerIdx = 0;
    private int steadyMode = 0;
    private boolean hiRes16Mp = true;
    private int tvIdx = 0;
    private int xenonMode = 0;
    private int flashPowerIdx = 3;       // 0=1/4 .. 3=FULL (M-9MO flash-step 1..4 & 0x0B:0x28)
    private boolean slitVertical = false;
    private boolean shutterSound = false;
    private boolean bootLaunch = true;
    private boolean stockCamDisabled = false;
    private boolean dr400 = true;        // Hardware M-9MO WDR (0x0B:0x2C)
    private int sharpMode = 0;           // 0=ORGANIC (0x01), 1=STD (0x03), 2=CRISP (0x05)
    private int wbShiftAB = 0;           // -6..+6 Amber(+)/Blue(-) 12-bit GBAM
    private int wbShiftGM = 0;           // -6..+6 Green(+)/Magenta(-) 12-bit GBAM
    private int grainLevel = 0;          // 0=OFF, 1=WEAK, 2=STRONG (Fuji Silver-Halide Grain)
    private int toneIdx = 1;             // 0=SOFT, 1=STD, 2=PUNCH (Fuji H/S Tone + 0x02:0x25 bias)
    private int bwTint = 0;              // 0=NEUT, 1=WARM Sepia-Silver, 2=COOL Selenium (ACROS B&W)
    private int minTvIdx = 1;            // 0=OFF, 1=1/f AUTO, 2=1/60, 3=1/125, 4=1/250, 5=1/500
    private int maxAutoIsoIdx = 1;       // 0=3200, 1=5000 (HW unlock), 2=H10K
    private int savedInfoLevel = HudOverlayView.INFO_CLEAN;

    // Recording timer
    private long recStartMs = 0L;
    private final Runnable recTimerTask = new Runnable() {
        @Override public void run() {
            if (videoRecorder.isRecording()) {
                long sec = Math.max(0L, (System.currentTimeMillis() - recStartMs) / 1000L);
                recBanner.setText(String.format(Locale.US, "● REC  %02d:%02d", sec / 60, sec % 60));
                uiHandler.postDelayed(this, 500L);
            }
        }
    };

    // Continuous two-speed optical zoom
    private boolean teleSlowHeld = false, teleFastHeld = false;
    private boolean wideSlowHeld = false, wideFastHeld = false;
    private String activeZoomAction = "zoom-stop";

    // Preview NV21 buffers
    private byte[] prevBuf1, prevBuf2;
    private final Object frameLock = new Object();
    private byte[] latestNv21 = null;
    private int prevFrameCounter = 0;

    // Creative states
    private Bitmap doubleExpFirst = null;
    private volatile boolean slitActive = false;
    private Bitmap slitBitmap = null;
    private int[] slitPixels = null;
    private int slitPos = 0;

    private File dcimDir;
    private volatile String lastSavedPath = null;

    // Live handoff state so tapping Playback immediately after a shot ALWAYS opens #1 (never #2!)
    public static volatile String pendingSavePath = null;
    // Publish path + bitmap together. The corner view owns and recycles its
    // own bitmap, so this independent copy can safely outlive the corner.
    private static final class ReviewImage {
        final String path;
        final Bitmap bitmap;
        ReviewImage(String p,Bitmap b) { path=p; bitmap=b; }
    }
    private static volatile ReviewImage recent;
    static Bitmap reviewBitmap(String path) {
        ReviewImage image=recent;
        return image!=null && image.path.equals(path) ? image.bitmap : null;
    }
    private FrameLayout cameraRoot;
    private FrameLayout shootingControls;
    private FrameLayout captureView;
    private volatile FrameLayout reviewLayer;
    private volatile boolean resumed;
    private volatile ReturnToShoot reopening;
    private PlaybackPanel review;
    private int shotId;
    private volatile int earlyShot=-1;
    private boolean awaitingPreview, reviewRequested;
    private long reviewTap;

    public static volatile Runnable pendingSaveListener = null;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService camExec = Executors.newSingleThreadExecutor();
    private final ExecutorService procExec = Executors.newSingleThreadExecutor();

    private final Runnable zoomPollTask = new Runnable() {
        @Override public void run() {
            if (!"zoom-stop".equals(activeZoomAction) && cam != null) {
                camExec.execute(new Runnable() {
                    @Override public void run() {
                        if (cam != null) updateZoomDisplay(cam.getCurrentZoomLevel());
                    }
                });
                uiHandler.postDelayed(this, 115L);
            }
        }
    };

    private final Runnable hideToastTask = new Runnable() {
        @Override public void run() {
            toastText.animate().alpha(0f).setDuration(180).withEndAction(new Runnable() {
                @Override public void run() { toastText.setVisibility(View.GONE); }
            }).start();
        }
    };

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        ParallelJpeg.release();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        dimSystemNavBar();

        dcimDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "ECam");
        dcimDir.mkdirs();

        loadPrefs();
        handleLaunchIntent(getIntent());
        gyroTrigger = new GyroSteadyTrigger(this);
        buildUi();
        glView.setFilmLook(currentLook);
        glView.setGrainLevel(grainLevel);
        glView.setToneIndex(toneIdx);
        glView.setBwTint(bwTint);
        glView.setNightGain(ISO_NIGHT_GAIN[isoIdx]);
        hudView.setGuides(proGuides);
        hudView.setInfoLevel(savedInfoLevel);
        levelSensor = new LevelSensor(this, new LevelSensor.Listener() {
            @Override public void onLevel(float deg, boolean valid) { hudView.setLevel(deg, valid); }
        });
        applyInfoScreenLayout();
        refreshAllUi();
        ImageProcessor.prewarmThumbsAsync(dcimDir, busy);
        if (stockCamDisabled) BootAndButtonReceiver.arm(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            dimSystemNavBar();
            receivedWindowFocus=true;
            BootAndButtonReceiver.arrived();
        }
    }

    private void dimSystemNavBar() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LOW_PROFILE);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleLaunchIntent(intent);
        refreshAllUi();
    }

    private void handleLaunchIntent(Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (BootAndButtonReceiver.OPEN.equals(act)) {
            long now=android.os.SystemClock.uptimeMillis();
            launchAt=intent.getLongExtra("requested",now);
            String source=intent.getStringExtra("source");
            fromStock="stock".equals(source) || "boot".equals(source);
            Log.i("ECamLaunch","intentMs="+(now-launchAt));
            if (reviewLayer!=null) removeReview();
            if (qOverlay!=null && qOverlay.getVisibility()==View.VISIBLE) toggleQMenu(false);
            if (activeTray!=TRAY_NONE) closeTray();
        }
        if (MediaStore.INTENT_ACTION_VIDEO_CAMERA.equals(act) || MediaStore.ACTION_VIDEO_CAPTURE.equals(act)) {
            currentMode = MODE_VIDEO;
        } else if (MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA.equals(act) || MediaStore.ACTION_IMAGE_CAPTURE.equals(act)) {
            if (currentMode == MODE_VIDEO) currentMode = MODE_PHOTO;
        }
    }

    // --- Instant Persistent Memory ---

    private void loadPrefs() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        currentMode = clampIdx(sp.getInt("mode", MODE_PHOTO), MODE_SHORT.length);
        currentLook = clampIdx(sp.getInt("look", FilmLooks.LOOK_STD), FilmLooks.LOOK_NAMES.length);
        isoIdx = clampIdx(sp.getInt("iso", 0), ISO_VALS.length);
        wbIdx = clampIdx(sp.getInt("wb", 0), WB_LABELS.length);
        afModeIdx = clampIdx(sp.getInt("af", 0), AF_LABELS.length);
        timerIdx = clampIdx(sp.getInt("timer", 0), TIMER_SECS.length);
        steadyMode = clampIdx(sp.getInt("steady", 0), STEADY_LABELS.length);
        hiRes16Mp = sp.getBoolean("hires_16mp", true);
        tvIdx = clampIdx(sp.getInt("tv_idx", 0), TV_LABELS.length);
        // SAFETY: Always default Xenon to OFF on cold launch so forgotten NIGHT flash
        // can never silently disable electronic rolling shutter in bright daylight!
        xenonMode = 0;
        flashPowerIdx = clampIdx(sp.getInt("flash_pwr", 3), FLASH_PWR_LABELS.length);
        slitVertical = sp.getBoolean("slit_v", false);
        shutterSound = sp.getBoolean("sound", false);
        bootLaunch = sp.getBoolean("boot_launch", true);
        stockCamDisabled = isStockCameraDisabled();
        dr400 = sp.getBoolean("dr400", true);
        sharpMode = clampIdx(sp.getInt("sharp_mode", 0), SHARP_LABELS.length);
        wbShiftAB = Math.max(-6, Math.min(6, sp.getInt("wb_ab", 0)));
        wbShiftGM = Math.max(-6, Math.min(6, sp.getInt("wb_gm", 0)));
        grainLevel = clampIdx(sp.getInt("grain_lvl", 0), FilmLooks.GRAIN_LABELS.length);
        toneIdx = clampIdx(sp.getInt("tone_idx", 1), FilmLooks.TONE_LABELS.length);
        bwTint = clampIdx(sp.getInt("bw_tint", 0), FilmLooks.BW_TINT_LABELS.length);
        ecoIdleEnabled = sp.getBoolean("eco_idle", true);
        minTvIdx = clampIdx(sp.getInt("min_tv_idx", 1), MIN_TV_LABELS.length);
        maxAutoIsoIdx = clampIdx(sp.getInt("max_iso_idx", 1), MAX_ISO_LABELS.length);
        savedInfoLevel = clampIdx(sp.getInt("info", HudOverlayView.INFO_CLEAN), 3);
        proGuides = sp.getInt("pro_guides", HudOverlayView.GUIDES_DEFAULT) & 31;
    }

    private boolean isStockCameraDisabled() {
        try {
            // Self-healing safety check: NEVER leave com.sec.android.app.camera package disabled
            // (disabling the package hangs EK-GC100 ActivityManagerService on the Samsung boot logo).
            int pkgSt = getPackageManager().getApplicationEnabledSetting("com.sec.android.app.camera");
            if (pkgSt == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || pkgSt == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) {
                Log.w(TAG, "SAFETY: com.sec.android.app.camera package was disabled! Auto-re-enabling for boot safety...");
                ensureStockPackageEnabledAsync();
            }
            android.content.ComponentName cbir = new android.content.ComponentName(
                    "com.sec.android.app.camera",
                    "com.sec.android.app.camera.CameraButtonIntentReceiver");
            int st = getPackageManager().getComponentEnabledSetting(cbir);
            return st == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || st == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
        } catch (Throwable t) {
            return false;
        }
    }

    private void ensureStockPackageEnabledAsync() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Process p = Runtime.getRuntime().exec("su");
                    DataOutputStream os = new DataOutputStream(p.getOutputStream());
                    os.writeBytes("pm enable com.sec.android.app.camera\n"
                            + "pm enable com.sec.android.app.camera/.BootCamera\nexit\n");
                    os.flush();
                    p.waitFor();
                } catch (Throwable ignored) {}
            }
        }).start();
    }

    private void savePrefs() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt("mode", currentMode)
                .putInt("look", currentLook)
                .putInt("iso", isoIdx)
                .putInt("wb", wbIdx)
                .putInt("af", afModeIdx)
                .putInt("timer", timerIdx)
                .putInt("steady", steadyMode)
                .putBoolean("hires_16mp", hiRes16Mp)
                .putInt("tv_idx", tvIdx)
                .putInt("xenon_mode", xenonMode)
                .putInt("flash_pwr", flashPowerIdx)
                .putBoolean("slit_v", slitVertical)
                .putBoolean("sound", shutterSound)
                .putBoolean("boot_launch", bootLaunch)
                .putBoolean("stock_disabled", stockCamDisabled)
                .putBoolean("dr400", dr400)
                .putInt("sharp_mode", sharpMode)
                .putInt("wb_ab", wbShiftAB)
                .putInt("wb_gm", wbShiftGM)
                .putInt("grain_lvl", grainLevel)
                .putInt("tone_idx", toneIdx)
                .putInt("bw_tint", bwTint)
                .putBoolean("eco_idle", ecoIdleEnabled)
                .putInt("min_tv_idx", minTvIdx)
                .putInt("max_iso_idx", maxAutoIsoIdx)
                .putInt("info", hudView != null ? hudView.getInfoLevel() : savedInfoLevel)
                .putInt("pro_guides", proGuides)
                .apply();
    }

    private static int clampIdx(int v, int len) {
        return (v < 0 || v >= len) ? 0 : v;
    }

    // =========================================================================
    // FLAGSHIP v7.0 OBSIDIAN GLASS UI
    // =========================================================================

    private void buildUi() {
        cameraRoot=new FrameLayout(this);
        cameraRoot.setBackgroundColor(Color.BLACK);
        FrameLayout root=shootingControls=new FrameLayout(this);

        // 1. Live GPU Film-Look Viewfinder (gallery-aligned left of right rail!)
        glView = new CameraGlView(this);
        glView.setRightInset(RIGHT_RAIL_W);
        glView.setPreviewAspect(currentMode == MODE_PHOTO ? (4f / 3f) : (16f / 9f));
        glView.setSurfaceListener(new CameraGlView.SurfaceListener() {
            @Override
            public void onSurfaceTextureReady(SurfaceTexture st) {
                boundSurfaceTexture = st;
                syncHudViewport();
                openCameraAsync();
            }
        });
        cameraRoot.addView(glView,new FrameLayout.LayoutParams(-1,-1));
        cameraRoot.addView(shootingControls,new FrameLayout.LayoutParams(-1,-1));

        // 2. Canon EOS R5 HUD Overlay + Smart Viewfinder Gestures (Tap=AF, DoubleTap=Center CAF, SwipeUp=Filmstrip!)
        hudView = new HudOverlayView(this);
        hudView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    vfDismissGesture = false;
                    if (qOverlay.getVisibility() == View.VISIBLE) {
                        toggleQMenu(false);
                        vfDismissGesture = true;
                        return true;
                    }
                    if (activeTray != TRAY_NONE) {
                        closeTray();
                        vfDismissGesture = true;
                        return true;
                    }
                    vfDownX = event.getX();
                    vfDownY = event.getY();
                    return true;
                } else if (event.getAction() == MotionEvent.ACTION_CANCEL) {
                    vfDismissGesture = false;
                    return true;
                } else if (event.getAction() == MotionEvent.ACTION_UP) {
                    if (vfDismissGesture) {
                        vfDismissGesture = false;
                        return true;
                    }
                    float dx = event.getX() - vfDownX;
                    float dy = event.getY() - vfDownY;
                    if (dy < -95f && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                        // Swipe UP -> instant Live Film Stock Filmstrip!
                        if (hudView.getInfoLevel() != HudOverlayView.INFO_PURE) {
                            openTray(TRAY_FILM);
                        }
                        return true;
                    }
                    if (Math.hypot(dx, dy) < 28f) {
                        long now = System.currentTimeMillis();
                        if (now - lastVfTapMs < 320L) {
                            // Double-tap -> Reset to Center CAF
                            lastVfTapMs = 0L;
                            triggerTouchFocus(0.5f, 0.5f);
                            showToast("Center AF");
                        } else {
                            lastVfTapMs = now;
                            float[] norm = glView.mapTouchToViewport(event.getX(), event.getY());
                            triggerTouchFocus(norm[0], norm[1]);
                        }
                    }
                    return true;
                }
                return false;
            }
        });
        root.addView(hudView, new FrameLayout.LayoutParams(-1, -1));

        // 3. Top Floating Row: Mode/Film Pill + Clean PRO Status Chips (zero overlap with top-right histogram!)
        topBarRow = new LinearLayout(this);
        topBarRow.setOrientation(LinearLayout.HORIZONTAL);
        topBarRow.setGravity(Gravity.CENTER_VERTICAL);

        topModePill = new LinearLayout(this);
        topModePill.setOrientation(LinearLayout.HORIZONTAL);
        topModePill.setGravity(Gravity.CENTER_VERTICAL);
        topModePill.setPadding(20, 0, 22, 0);
        topModePill.setBackgroundDrawable(makeGlassPill(26, false));

        topModeDot = new View(this);
        GradientDrawable dotD = new GradientDrawable();
        dotD.setShape(GradientDrawable.OVAL);
        dotD.setColor(AMBER);
        topModeDot.setBackgroundDrawable(dotD);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(9, 9);
        dotLp.rightMargin = 10;
        topModePill.addView(topModeDot, dotLp);

        topModeTxt = new TextView(this);
        topModeTxt.setTextColor(AMBER);
        topModeTxt.setTextSize(15.5f);
        topModeTxt.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        topModePill.addView(topModeTxt);

        TextView sep = new TextView(this);
        sep.setText("  /  ");
        sep.setTextColor(Color.argb(95, 255, 255, 255));
        sep.setTextSize(14f);
        topModePill.addView(sep);

        topLookTxt = new TextView(this);
        topLookTxt.setTextColor(Color.WHITE);
        topLookTxt.setTextSize(15.5f);
        topLookTxt.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        topModePill.addView(topLookTxt);

        attachPressFeel(topModePill);
        topModePill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleTray(TRAY_FILM); }
        });
        topModePill.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { toggleQMenu(true); return true; }
        });
        topBarRow.addView(topModePill, new LinearLayout.LayoutParams(-2, 52));

        // 1-Tap Main-Screen Flash Pill (always accessible in Clean & Pro HUD; tap=Flash Tray, long-press=quick cycle!)
        topFlashPill = new LinearLayout(this);
        topFlashPill.setOrientation(LinearLayout.HORIZONTAL);
        topFlashPill.setGravity(Gravity.CENTER_VERTICAL);
        topFlashPill.setPadding(14, 0, 16, 0);
        topFlashPill.setBackgroundDrawable(makeGlassPill(24, false));

        topFlashIcon = new FlashBoltView(this);
        LinearLayout.LayoutParams fiLp = new LinearLayout.LayoutParams(22, 24);
        fiLp.rightMargin = 6;
        topFlashPill.addView(topFlashIcon, fiLp);

        topFlashTxt = new TextView(this);
        topFlashTxt.setText("OFF");
        topFlashTxt.setTextColor(SLATE_TXT);
        topFlashTxt.setTextSize(13.5f);
        topFlashTxt.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        topFlashTxt.setSingleLine(true);
        topFlashPill.addView(topFlashTxt);

        attachPressFeel(topFlashPill);
        topFlashPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleTray(TRAY_FLASH); }
        });
        topFlashPill.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { cycleXenonMode(); return true; }
        });
        LinearLayout.LayoutParams flLp = new LinearLayout.LayoutParams(-2, 52);
        flLp.leftMargin = 10;
        topBarRow.addView(topFlashPill, flLp);

        // Self-timer reminder: appears only while a timer is set, so it never surprises you
        topTimerPill = new TextView(this);
        topTimerPill.setTextColor(AMBER);
        topTimerPill.setTextSize(13f);
        topTimerPill.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        topTimerPill.setGravity(Gravity.CENTER);
        topTimerPill.setSingleLine(true);
        topTimerPill.setPadding(16, 0, 16, 0);
        topTimerPill.setBackgroundDrawable(makeGlassPill(24, true));
        topTimerPill.setVisibility(View.GONE);
        attachPressFeel(topTimerPill);
        topTimerPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleTimer(); }
        });
        topTimerPill.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { timerIdx = 0; savePrefs(); refreshAllUi(); showToast("Self-timer off"); return true; }
        });
        LinearLayout.LayoutParams tmLp = new LinearLayout.LayoutParams(-2, 52);
        tmLp.leftMargin = 10;
        topBarRow.addView(topTimerPill, tmLp);

        // Pro shortcuts: focus and white balance, one tap away (hold to reset)
        proStatusPill = new LinearLayout(this);
        proStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        proStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        proStatusPill.setBackgroundDrawable(makeGlassPill(24, false));

        proChipAf = makeMiniStatusChip("CAF", Color.WHITE);
        proChipAf.setTextSize(13f);
        proChipAf.setPadding(18, 0, 14, 0);
        proChipAf.setGravity(Gravity.CENTER);
        attachPressFeel(proChipAf);
        proChipAf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selectAfMode((afModeIdx + 1) % AF_LABELS.length); }
        });
        proChipAf.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { selectAfMode(0); return true; }
        });

        proChipWb = makeMiniStatusChip("AWB", Color.WHITE);
        proChipWb.setTextSize(13f);
        proChipWb.setPadding(14, 0, 18, 0);
        proChipWb.setGravity(Gravity.CENTER);
        attachPressFeel(proChipWb);
        proChipWb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleTray(TRAY_WB); }
        });
        proChipWb.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { resetWhiteBalance(); return true; }
        });

        proStatusPill.addView(proChipAf, new LinearLayout.LayoutParams(-2, -1));
        View chipDiv = new View(this);
        chipDiv.setBackgroundColor(Color.argb(46, 255, 255, 255));
        proStatusPill.addView(chipDiv, new LinearLayout.LayoutParams(1, 24));
        proStatusPill.addView(proChipWb, new LinearLayout.LayoutParams(-2, -1));

        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(-2, 52);
        psLp.leftMargin = 10;
        topBarRow.addView(proStatusPill, psLp);

        FrameLayout.LayoutParams topRowLp = new FrameLayout.LayoutParams(-2, -2);
        topRowLp.gravity = Gravity.TOP | Gravity.LEFT;
        topRowLp.setMargins(52, 16, 0, 0);
        root.addView(topBarRow, topRowLp);

        // 4. Live Video Recording Pill (top center)
        recBanner = new TextView(this);
        recBanner.setTextColor(Color.WHITE);
        recBanner.setTextSize(16f);
        recBanner.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        recBanner.setPadding(24, 9, 24, 9);
        recBanner.setBackgroundDrawable(makeFlatPill(Color.argb(232, 198, 40, 40), 24, Color.argb(145, 255, 255, 255)));
        recBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams recLp = new FrameLayout.LayoutParams(-2, -2);
        recLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        recLp.topMargin = 16;
        recLp.rightMargin = RIGHT_RAIL_W / 2;
        root.addView(recBanner, recLp);

        // 5. Ephemeral Top Toast (sleek dark hairline pill)
        toastText = new TextView(this);
        toastText.setTextColor(Color.WHITE);
        toastText.setTextSize(14f);
        toastText.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        toastText.setPadding(22, 9, 22, 9);
        toastText.setBackgroundDrawable(makeGlassPill(20, false));
        toastText.setVisibility(View.GONE);
        FrameLayout.LayoutParams toastLp = new FrameLayout.LayoutParams(-2, -2);
        toastLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        toastLp.topMargin = 76;
        toastLp.rightMargin = RIGHT_RAIL_W / 2;
        root.addView(toastText, toastLp);

        // 6. Clean Standalone Canon EV Meter (INFO_PRO only, centered gracefully above dock!)
        proEvMeterWrap = new FrameLayout(this);
        proEvMeterWrap.setPadding(18, 2, 18, 2);
        proEvMeterWrap.setBackgroundDrawable(makeGlassPill(20, false));
        evScaleView = new CanonEvScaleView(this);
        proEvMeterWrap.addView(evScaleView, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout.LayoutParams evmLp = new FrameLayout.LayoutParams(520, 42);
        evmLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        evmLp.bottomMargin = 114;
        evmLp.rightMargin = RIGHT_RAIL_W / 2;
        root.addView(proEvMeterWrap, evmLp);

        // 7. Floating Bottom 2-Line Leica/Hasselblad Exposure Dock (88px tall, zero clipping, swipe left/right to scrub EV!)
        bottomDock = new LinearLayout(this);
        bottomDock.setOrientation(LinearLayout.HORIZONTAL);
        bottomDock.setGravity(Gravity.CENTER_VERTICAL);
        bottomDock.setPadding(12, 4, 12, 6);
        bottomDock.setBackgroundDrawable(makeGlassPill(44, false));

        LinearLayout segTv = makeDockTwoLine("SHUTTER", "--", Color.WHITE, 15.5f);
        dockLblTv = (TextView) segTv.getChildAt(0);
        dockValTv = (TextView) segTv.getChildAt(1);
        attachDockControl(segTv, new Runnable() {
            @Override public void run() {
                if (currentMode == MODE_PHOTO && hiRes16Mp) toggleTray(TRAY_TV);
                else showToast("Manual shutter needs 16 MP photo mode");
            }
        }, new Runnable() {
            @Override public void run() {
                if (currentMode == MODE_PHOTO && hiRes16Mp && tvIdx != 0) selectShutterSpeed(0);
            }
        }, false);

        LinearLayout segF = makeDockTwoLine("IRIS", "F2.8", Color.parseColor("#B0BEC5"), 15.0f);
        dockLblFnum = (TextView) segF.getChildAt(0);
        dockValFnum = (TextView) segF.getChildAt(1);
        attachDockControl(segF, new Runnable() {
            @Override public void run() { showToast("Aperture is fixed wide open"); }
        }, null, false);

        LinearLayout segIso = makeDockTwoLine("ISO", "100", Color.WHITE, 15.5f);
        dockValIso = (TextView) segIso.getChildAt(1);
        attachDockControl(segIso, new Runnable() {
            @Override public void run() { toggleTray(TRAY_ISO); }
        }, new Runnable() {
            @Override public void run() { if (isoIdx != 0) { selectIso(0); showToast("ISO auto"); } }
        }, false);

        LinearLayout segEv = makeDockTwoLine("EV", "0.0", Color.WHITE, 15.5f);
        dockValEv = (TextView) segEv.getChildAt(1);
        // EV is the only dock control that scrubs: drag sideways, hold to zero
        attachDockControl(segEv, new Runnable() {
            @Override public void run() { toggleTray(TRAY_EV); }
        }, new Runnable() {
            @Override public void run() { if (currentEv != 0) { setEv(0); showToast("EV 0"); } }
        }, true);

        LinearLayout segMm = makeDockTwoLine("FOCAL", "23mm", CYAN, 15.5f);
        dockValFocal = (TextView) segMm.getChildAt(1);
        attachDockControl(segMm, new Runnable() {
            @Override public void run() { jumpNextPrimeFocal(); }
        }, new Runnable() {
            @Override public void run() { jumpToZoomStep(PRIME_STEPS[0]); }
        }, false);

        bottomDock.addView(segTv, new LinearLayout.LayoutParams(0, -1, 1.15f));
        bottomDock.addView(makeDockDivider());
        bottomDock.addView(segF, new LinearLayout.LayoutParams(0, -1, 0.85f));
        bottomDock.addView(makeDockDivider());
        bottomDock.addView(segIso, new LinearLayout.LayoutParams(0, -1, 1.05f));
        bottomDock.addView(makeDockDivider());
        bottomDock.addView(segEv, new LinearLayout.LayoutParams(0, -1, 1.0f));
        bottomDock.addView(makeDockDivider());
        bottomDock.addView(segMm, new LinearLayout.LayoutParams(0, -1, 1.05f));

        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(-1, 88);
        dockLp.gravity = Gravity.BOTTOM;
        dockLp.setMargins(52, 0, RIGHT_RAIL_W + 26, 16);
        root.addView(bottomDock, dockLp);

        // 8. Animated Slide-Up Tactile Tray (Filmstrip / Precision Scrubbers)
        bottomTray = new LinearLayout(this);
        bottomTray.setOrientation(LinearLayout.VERTICAL);
        bottomTray.setPadding(16, 10, 16, 12);
        bottomTray.setBackgroundDrawable(makeGlassPill(26, false));
        bottomTray.setVisibility(View.GONE);
        bottomTray.setClickable(true);

        LinearLayout trayHdr = new LinearLayout(this);
        trayHdr.setOrientation(LinearLayout.HORIZONTAL);
        trayHdr.setGravity(Gravity.CENTER_VERTICAL);
        trayTitle = new TextView(this);
        trayTitle.setTextColor(AMBER);
        trayTitle.setTextSize(13f);
        trayTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        trayHdr.addView(trayTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        trayBtn1 = makePillButton("GRAIN: OFF", Color.parseColor("#222936"), Color.WHITE, 12f);
        trayBtn1.setPadding(14, 6, 14, 6);
        trayBtn1.setVisibility(View.GONE);
        LinearLayout.LayoutParams tb1Lp = new LinearLayout.LayoutParams(-2, -2);
        tb1Lp.rightMargin = 8;
        trayHdr.addView(trayBtn1, tb1Lp);

        trayBtn2 = makePillButton("TONE: STD", Color.parseColor("#222936"), Color.WHITE, 12f);
        trayBtn2.setPadding(14, 6, 14, 6);
        trayBtn2.setVisibility(View.GONE);
        LinearLayout.LayoutParams tb2Lp = new LinearLayout.LayoutParams(-2, -2);
        tb2Lp.rightMargin = 8;
        trayHdr.addView(trayBtn2, tb2Lp);

        trayActionBtn = makePillButton("WB SHIFT ▸", Color.parseColor("#2A2218"), GOLD, 12f);
        trayActionBtn.setPadding(14, 6, 14, 6);
        trayActionBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams taLp = new LinearLayout.LayoutParams(-2, -2);
        taLp.rightMargin = 8;
        trayHdr.addView(trayActionBtn, taLp);

        Button trayClose = makePillButton("DONE", Color.parseColor("#252C38"), Color.WHITE, 13f);
        trayClose.setPadding(22, 6, 22, 6);
        trayClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeTray(); }
        });
        trayHdr.addView(trayClose);
        bottomTray.addView(trayHdr, marginLpFull(4, 0, 2, 8));

        // Fujifilm 12-bit 2D WB Shift Pad (shown cleanly inside TRAY_WB beside Kelvin stops!)
        wbShiftPanel = new LinearLayout(this);
        wbShiftPanel.setOrientation(LinearLayout.HORIZONTAL);
        wbShiftPanel.setGravity(Gravity.CENTER_VERTICAL);
        wbShiftPanel.setVisibility(View.GONE);

        wbShiftGrid = new WbShiftGridView(this);
        wbShiftGrid.setListener(new WbShiftGridView.OnShiftListener() {
            @Override public void onShiftChanged(int ab, int gm, boolean finalRelease) {
                wbShiftAB = ab;
                wbShiftGM = gm;
                wbShiftReadout.setText(WbShiftGridView.formatShift(ab, gm));
                wbShiftReadout.setTextColor((ab == 0 && gm == 0) ? Color.WHITE : AMBER);
                if (finalRelease) {
                    savePrefs();
                    refreshAllUi();
                }
                applyFujiIspAsync();
            }
        });
        wbShiftPanel.addView(wbShiftGrid, new LinearLayout.LayoutParams(204, 132));

        LinearLayout wbInfoCol = new LinearLayout(this);
        wbInfoCol.setOrientation(LinearLayout.VERTICAL);
        wbInfoCol.setGravity(Gravity.CENTER_HORIZONTAL);
        wbInfoCol.setPadding(14, 0, 14, 0);

        TextView wbLbl = new TextView(this);
        wbLbl.setText("2D WB SHIFT");
        wbLbl.setTextColor(SLATE_TXT);
        wbLbl.setTextSize(10.5f);
        wbLbl.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        wbInfoCol.addView(wbLbl);

        wbShiftReadout = new TextView(this);
        wbShiftReadout.setText("0, 0");
        wbShiftReadout.setTextColor(Color.WHITE);
        wbShiftReadout.setTextSize(15f);
        wbShiftReadout.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        wbShiftReadout.setPadding(0, 6, 0, 10);
        wbInfoCol.addView(wbShiftReadout);

        Button wbResetBtn = makePillButton("RESET 0,0", Color.parseColor("#252C38"), Color.WHITE, 11.5f);
        wbResetBtn.setPadding(14, 6, 14, 6);
        wbResetBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                wbShiftAB = 0; wbShiftGM = 0;
                wbShiftGrid.setShift(0, 0);
                wbShiftReadout.setText("0, 0");
                wbShiftReadout.setTextColor(Color.WHITE);
                savePrefs();
                refreshAllUi();
                applyFujiIspAsync();
                showToast("WB shift reset");
            }
        });
        wbInfoCol.addView(wbResetBtn);
        wbShiftPanel.addView(wbInfoCol, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout trayBody = new LinearLayout(this);
        trayBody.setOrientation(LinearLayout.HORIZONTAL);
        trayBody.setGravity(Gravity.CENTER_VERTICAL);
        trayBody.addView(wbShiftPanel, new LinearLayout.LayoutParams(-2, -2));

        trayScroll = new HorizontalScrollView(this);
        trayScroll.setHorizontalScrollBarEnabled(false);
        trayItems = new LinearLayout(this);
        trayItems.setOrientation(LinearLayout.HORIZONTAL);
        trayItems.setGravity(Gravity.CENTER_VERTICAL);
        trayScroll.addView(trayItems);
        trayBody.addView(trayScroll, new LinearLayout.LayoutParams(0, -2, 1f));
        bottomTray.addView(trayBody, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams trayLp = new FrameLayout.LayoutParams(-1, -2);
        trayLp.gravity = Gravity.BOTTOM;
        trayLp.setMargins(44, 0, RIGHT_RAIL_W + 20, 14);
        root.addView(bottomTray, trayLp);

        // 9. Smooth Translucent-Gradient Right Tactile Rail (122px wide)
        rightRail = new LinearLayout(this);
        rightRail.setOrientation(LinearLayout.VERTICAL);
        rightRail.setGravity(Gravity.CENTER_HORIZONTAL);
        rightRail.setPadding(14, 10, 14, 18);
        rightRail.setBackgroundDrawable(makeRightRailGradient());

        // Battery: small and out of the frame, at the top of the shutter rail.
        // Tap for details, hold for standby.
        railBattRow = new LinearLayout(this);
        railBattRow.setOrientation(LinearLayout.HORIZONTAL);
        railBattRow.setGravity(Gravity.CENTER);
        railBattIcon = new BatteryIconView(this);
        LinearLayout.LayoutParams biLp = new LinearLayout.LayoutParams(24, 13);
        biLp.rightMargin = 6;
        railBattRow.addView(railBattIcon, biLp);
        railBattTxt = new TextView(this);
        railBattTxt.setText("--%");
        railBattTxt.setTextColor(Color.argb(210, 228, 234, 239));
        railBattTxt.setTextSize(11.5f);
        railBattTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        railBattTxt.setSingleLine(true);
        railBattRow.addView(railBattTxt);
        railBattRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showToast("Battery " + battPct + "%" + (battCharging ? " · charging" : "")
                        + " · Eco-idle " + (ecoIdleEnabled ? "on" : "off") + " · Hold for standby");
            }
        });
        railBattRow.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                if (!videoRecorder.isRecording() && !busy.get() && !slitActive) {
                    enterEcoSleep();
                }
                return true;
            }
        });
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-1, 30);
        brLp.bottomMargin = 8;
        rightRail.addView(railBattRow, brLp);

        // True BitmapShader Rounded-Squircle Playback Thumbnail (zero square-corner bleed!)
        thumbView = new RoundedThumbView(this);
        attachPressFeel(thumbView);
        thumbView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPlayback(); }
        });
        rightRail.addView(thumbView, new LinearLayout.LayoutParams(86, 68));

        rightRail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        // Iconic 90x90px Precision Metallic Dual-Ring Shutter Button (tactile depression on press!)
        shutterBtn = new FrameLayout(this);
        shutterBtn.setBackgroundDrawable(makeOuterShutterRing());
        shutterCore = new View(this);
        FrameLayout.LayoutParams coreLp = new FrameLayout.LayoutParams(68, 68);
        coreLp.gravity = Gravity.CENTER;
        shutterBtn.addView(shutterCore, coreLp);
        attachPressFeel(shutterBtn);
        shutterBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onShutterPressed(); }
        });
        rightRail.addView(shutterBtn, new LinearLayout.LayoutParams(90, 90));

        rightRail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        // Big Sculpted Q Pill (88x56px, Canon Amber Gradient!)
        qBtn = makePillButton("Q", AMBER, Color.BLACK, 21f);
        qBtn.setBackgroundDrawable(makeAmberPill(18));
        qBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                closeTray();
                toggleQMenu(qOverlay.getVisibility() != View.VISIBLE);
            }
        });
        rightRail.addView(qBtn, new LinearLayout.LayoutParams(88, 56));

        rightRail.addView(new View(this), new LinearLayout.LayoutParams(1, 12));

        // Big Sculpted INFO Toggle (88x48px)
        infoBtn = makePillButton("INFO", Color.argb(210, 26, 31, 40), Color.WHITE, 13.5f);
        infoBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleInfoScreen(); }
        });
        rightRail.addView(infoBtn, new LinearLayout.LayoutParams(88, 48));

        FrameLayout.LayoutParams railLp = new FrameLayout.LayoutParams(RIGHT_RAIL_W, -1);
        railLp.gravity = Gravity.RIGHT;
        root.addView(rightRail, railLp);

        // 10. Modern Animated Big-Tile Q Dashboard Overlay
        qOverlay = buildModernQDashboard();
        root.addView(qOverlay, new FrameLayout.LayoutParams(-1, -1));

        // 11. Minimal Obsidian Eco-Idle Standby Overlay (pauses preview/GL/gyro to stretch battery!)
        ecoSleepOverlay = new FrameLayout(this);
        ecoSleepOverlay.setBackgroundColor(Color.argb(248, 0, 0, 0));
        ecoSleepOverlay.setVisibility(View.GONE);
        ecoSleepOverlay.setClickable(true);
        LinearLayout ecoBox = new LinearLayout(this);
        ecoBox.setOrientation(LinearLayout.VERTICAL);
        ecoBox.setGravity(Gravity.CENTER);
        TextView ecoTitle = new TextView(this);
        ecoTitle.setText("ECO STANDBY");
        ecoTitle.setTextColor(Color.argb(170, 105, 240, 174));
        ecoTitle.setTextSize(14f);
        ecoTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        ecoTitle.setGravity(Gravity.CENTER);
        ecoBox.addView(ecoTitle);
        ecoSleepPctTxt = new TextView(this);
        ecoSleepPctTxt.setText("BATTERY 100%");
        ecoSleepPctTxt.setTextColor(Color.argb(150, 255, 255, 255));
        ecoSleepPctTxt.setTextSize(12.5f);
        ecoSleepPctTxt.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        ecoSleepPctTxt.setGravity(Gravity.CENTER);
        ecoSleepPctTxt.setPadding(0, 8, 0, 12);
        ecoBox.addView(ecoSleepPctTxt);
        TextView ecoHint = new TextView(this);
        ecoHint.setText("Tap or half-press to wake · Display timeout active");
        ecoHint.setTextColor(Color.argb(110, 190, 200, 212));
        ecoHint.setTextSize(12f);
        ecoHint.setGravity(Gravity.CENTER);
        ecoBox.addView(ecoHint);
        FrameLayout.LayoutParams ecoLp = new FrameLayout.LayoutParams(-2, -2);
        ecoLp.gravity = Gravity.CENTER;
        ecoSleepOverlay.addView(ecoBox, ecoLp);
        buildCaptureView();
        cameraRoot.addView(ecoSleepOverlay, new FrameLayout.LayoutParams(-1, -1));

        setContentView(cameraRoot);
    }

    // --- Flagship 2-Page Modern Q Dashboard ---

    private FrameLayout buildModernQDashboard() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.argb(185, 4, 6, 10));
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQMenu(false); }
        });

        qCardWrap = new FrameLayout(this);
        qCardWrap.setPadding(24, 20, 24, 22);
        qCardWrap.setBackgroundDrawable(makeGlassPill(28, false));
        qCardWrap.setClickable(true);

        // PAGE 1: MAIN SHOOTING CONTROLS
        qMainPage = new LinearLayout(this);
        qMainPage.setOrientation(LinearLayout.VERTICAL);

        LinearLayout hdr1 = new LinearLayout(this);
        hdr1.setOrientation(LinearLayout.HORIZONTAL);
        hdr1.setGravity(Gravity.CENTER_VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText("QUICK MENU");
        t1.setTextColor(AMBER);
        t1.setTextSize(16.5f);
        t1.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        hdr1.addView(t1, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView hint1 = new TextView(this);
        hint1.setText("Amber = changed · Hold a tile to reset");
        hint1.setTextColor(SLATE_TXT);
        hint1.setTextSize(11.5f);
        hint1.setSingleLine(true);
        hdr1.addView(hint1, marginLp(0, 0, 16, 0));
        Button done1 = makePillButton("DONE", Color.parseColor("#252C38"), Color.WHITE, 14f);
        done1.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQMenu(false); }
        });
        hdr1.addView(done1, new LinearLayout.LayoutParams(112, 48));
        qMainPage.addView(hdr1, marginLpFull(4, 0, 0, 14));

        // Modern Recessed Segmented Mode Track (16MP | VIDEO | RAPID | 2X | SLIT)
        LinearLayout modeTrack = new LinearLayout(this);
        modeTrack.setOrientation(LinearLayout.HORIZONTAL);
        modeTrack.setPadding(6, 6, 6, 6);
        modeTrack.setBackgroundDrawable(makeFlatPill(Color.parseColor("#0B0E13"), 20, Color.argb(38, 255, 255, 255)));
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            Button mb = makePillButton(MODE_SHORT[i], Color.TRANSPARENT, Color.WHITE, 14.5f);
            mb.setSingleLine(true);
            mb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchMode(idx); toggleQMenu(false); }
            });
            qModeBtns[i] = mb;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 56, 1f);
            if (i < 4) lp.rightMargin = 6;
            modeTrack.addView(mb, lp);
        }
        qMainPage.addView(modeTrack, marginLpFull(0, 0, 0, 16));

        // Row 1: 4 Big Cards -> Live Scrubbers
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        tileLook = makeBigTile(row1, "FILM LOOK", "STD", true, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQMenu(false); openTray(TRAY_FILM); }
        });
        qValLook = (TextView) tileLook.getChildAt(1);
        attachTileReset(tileLook, new Runnable() {
            @Override public void run() {
                selectFilmLook(FilmLooks.LOOK_STD);
                showToast("Film look reset · " + FilmLooks.LOOK_NAMES[FilmLooks.LOOK_STD]);
            }
        });

        tileTv = makeBigTile(row1, "SHUTTER Tv", "AUTO", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleQMenu(false);
                if (currentMode == MODE_PHOTO && hiRes16Mp) openTray(TRAY_TV);
                else showToast("Manual shutter needs 16 MP photo mode");
            }
        });
        qValTv = (TextView) tileTv.getChildAt(1);
        attachTileReset(tileTv, new Runnable() {
            @Override public void run() { selectShutterSpeed(0); }
        });

        tileIso = makeBigTile(row1, "ISO", "AUTO", true, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQMenu(false); openTray(TRAY_ISO); }
        });
        qValIso = (TextView) tileIso.getChildAt(1);
        attachTileReset(tileIso, new Runnable() {
            @Override public void run() { selectIso(0); showToast("ISO auto"); }
        });

        tileWb = makeBigTile(row1, "WHITE BAL", "AWB", false, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQMenu(false); openTray(TRAY_WB); }
        });
        qValWb = (TextView) tileWb.getChildAt(1);
        attachTileReset(tileWb, new Runnable() {
            @Override public void run() { resetWhiteBalance(); }
        });
        qMainPage.addView(row1, marginLpFull(0, 0, 0, 12));

        // Row 2: 4 Big Cards -> Instant Cycles + System Page
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        tileAf = makeBigTile(row2, "FOCUS", "CAF", true, new View.OnClickListener() {
            @Override public void onClick(View v) { selectAfMode((afModeIdx + 1) % AF_LABELS.length); }
        });
        qValAf = (TextView) tileAf.getChildAt(1);
        attachTileReset(tileAf, new Runnable() {
            @Override public void run() { selectAfMode(0); }
        });

        tileXenon = makeBigTile(row2, "XENON FLASH", "OFF", true, new View.OnClickListener() {
            @Override public void onClick(View v) { cycleXenonMode(); }
        });
        qValXenon = (TextView) tileXenon.getChildAt(1);
        attachTileReset(tileXenon, new Runnable() {
            @Override public void run() { setXenonMode(0); }
        });

        tileSteady = makeBigTile(row2, "GYRO STEADY", "AUTO", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                steadyMode = (steadyMode + 1) % STEADY_LABELS.length;
                savePrefs();
                refreshAllUi();
                showToast("Steady trigger: " + STEADY_LABELS[steadyMode]);
            }
        });
        qValSteady = (TextView) tileSteady.getChildAt(1);
        attachTileReset(tileSteady, new Runnable() {
            @Override public void run() { steadyMode = 0; savePrefs(); refreshAllUi(); showToast("Steady trigger: AUTO"); }
        });

        makeBigTile(row2, "SYSTEM", "MORE ▸", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                qMainPage.setVisibility(View.GONE);
                qSysPage.setVisibility(View.VISIBLE);
            }
        });
        qMainPage.addView(row2, marginLpFull(0, 0, 0, 0));

        // PAGE 2: SYSTEM & HARDWARE
        qSysPage = new LinearLayout(this);
        qSysPage.setOrientation(LinearLayout.VERTICAL);
        qSysPage.setVisibility(View.GONE);

        LinearLayout hdr2 = new LinearLayout(this);
        hdr2.setOrientation(LinearLayout.HORIZONTAL);
        hdr2.setGravity(Gravity.CENTER_VERTICAL);
        Button backBtn = makePillButton("◀ BACK", Color.parseColor("#252C38"), Color.WHITE, 14f);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                qSysPage.setVisibility(View.GONE);
                qMainPage.setVisibility(View.VISIBLE);
            }
        });
        hdr2.addView(backBtn, new LinearLayout.LayoutParams(120, 48));
        TextView t2 = new TextView(this);
        t2.setText("   SYSTEM & HARDWARE");
        t2.setTextColor(AMBER);
        t2.setTextSize(16.5f);
        t2.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        hdr2.addView(t2, new LinearLayout.LayoutParams(0, -2, 1f));
        Button done2 = makePillButton("DONE", Color.parseColor("#252C38"), Color.WHITE, 14f);
        done2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQMenu(false); }
        });
        hdr2.addView(done2, new LinearLayout.LayoutParams(112, 48));
        qSysPage.addView(hdr2, marginLpFull(0, 0, 0, 16));

        LinearLayout sRow1 = new LinearLayout(this);
        sRow1.setOrientation(LinearLayout.HORIZONTAL);
        tileRes = makeBigTile(sRow1, "PHOTO ENGINE", "16MP", true, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleResolutionEngine(); }
        });
        qValRes = (TextView) tileRes.getChildAt(1);

        tileDr = makeBigTile(sRow1, "DR RANGE", "DR400", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                dr400 = !dr400;
                savePrefs();
                refreshAllUi();
                applyFujiIspAsync();
                showToast(dr400 ? "Dynamic range DR400" : "Dynamic range DR100");
            }
        });
        qValDr = (TextView) tileDr.getChildAt(1);

        tileSharp = makeBigTile(sRow1, "RENDER SHARP", "ORGANIC", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                sharpMode = (sharpMode + 1) % SHARP_LABELS.length;
                savePrefs();
                refreshAllUi();
                applyFujiIspAsync();
                showToast("Sharpness: " + SHARP_LABELS[sharpMode]);
            }
        });
        qValSharp = (TextView) tileSharp.getChildAt(1);

        tileTimer = makeBigTile(sRow1, "SELF-TIMER", "OFF", false, new View.OnClickListener() {
            @Override public void onClick(View v) { cycleTimer(); }
        });
        qValTimer = (TextView) tileTimer.getChildAt(1);
        qSysPage.addView(sRow1, marginLpFull(0, 0, 0, 12));

        LinearLayout sRow2 = new LinearLayout(this);
        sRow2.setOrientation(LinearLayout.HORIZONTAL);
        tileDefCam = makeBigTile(sRow2, "DEFAULT CAM", "ACTIVE", true, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDefaultCameraRoot(); }
        });
        qValDefCam = (TextView) tileDefCam.getChildAt(1);

        tileBoot = makeBigTile(sRow2, "BOOT LAUNCH", "ON", true, new View.OnClickListener() {
            @Override public void onClick(View v) {
                bootLaunch = !bootLaunch;
                savePrefs();
                refreshAllUi();
                showToast(bootLaunch ? "Open on boot: on" : "Open on boot: off");
            }
        });
        qValBoot = (TextView) tileBoot.getChildAt(1);

        tileSlit = makeBigTile(sRow2, "SLIT DIR", "HORIZ", true, new View.OnClickListener() {
            @Override public void onClick(View v) { slitVertical = !slitVertical; savePrefs(); refreshAllUi(); }
        });
        qValSlit = (TextView) tileSlit.getChildAt(1);

        tileSound = makeBigTile(sRow2, "SHUTTER BEEP", "OFF", false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                shutterSound = !shutterSound;
                savePrefs();
                refreshAllUi();
                camExec.execute(new Runnable() {
                    @Override public void run() { if (cam != null) cam.setShutterSoundEnable(shutterSound); }
                });
            }
        });
        qValSound = (TextView) tileSound.getChildAt(1);
        qSysPage.addView(sRow2, marginLpFull(0, 0, 0, 12));

        // Pro display: choose which guides the Pro screen shows (Fujifilm-style custom display)
        LinearLayout gRow = new LinearLayout(this);
        gRow.setOrientation(LinearLayout.HORIZONTAL);
        gRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView gLbl = new TextView(this);
        gLbl.setText("PRO DISPLAY");
        gLbl.setTextColor(SLATE_TXT);
        gLbl.setTextSize(11f);
        gLbl.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        gLbl.setSingleLine(true);
        gRow.addView(gLbl, new LinearLayout.LayoutParams(130, -2));
        for (int i = 0; i < GUIDE_BITS.length; i++) {
            final int bit = GUIDE_BITS[i];
            Button gb = makePillButton(GUIDE_NAMES[i], Color.parseColor("#1B2330"), Color.WHITE, 12f);
            gb.setSingleLine(true);
            gb.setPadding(6, 4, 6, 4);
            gb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { toggleGuide(bit); }
            });
            guideBtns[i] = gb;
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, -1, 1f);
            if (i < GUIDE_BITS.length - 1) glp.rightMargin = 8;
            gRow.addView(gb, glp);
        }
        qSysPage.addView(gRow, new LinearLayout.LayoutParams(-1, 46));
        View gGap = new View(this);
        qSysPage.addView(gGap, new LinearLayout.LayoutParams(1, 12));

        // Compact bottom utility row (Wi-Fi ADB + Hack Lab + Superfine+ badge)
        LinearLayout sRow3 = new LinearLayout(this);
        sRow3.setOrientation(LinearLayout.HORIZONTAL);
        sRow3.setGravity(Gravity.CENTER_VERTICAL);
        Button adbBtn = makePillButton("WI-FI ADB :5555", Color.parseColor("#1B2330"), CYAN, 13f);
        adbBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { enableWifiAdb(); }
        });
        sRow3.addView(adbBtn, marginLp(0, 0, 10, 0));

        Button labBtn = makePillButton("M-9MO HACK LAB ▸", Color.parseColor("#1B2330"), Color.WHITE, 13f);
        labBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleQMenu(false);
                startActivity(new Intent(MainActivity.this, LabActivity.class));
            }
        });
        sRow3.addView(labBtn, marginLp(0, 0, 10, 0));

        sysEcoBtn = makePillButton("ECO-IDLE: ON", Color.parseColor("#1B2330"), MINT, 13f);
        sysEcoBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ecoIdleEnabled = !ecoIdleEnabled;
                savePrefs();
                refreshAllUi();
                showToast(ecoIdleEnabled ? "Eco-idle on · dims at 25 s, standby at 90 s" : "Eco-idle off");
            }
        });
        sRow3.addView(sysEcoBtn, marginLp(0, 0, 10, 0));

        TextView sfBadge = new TextView(this);
        sfBadge.setText("SUPERFINE+ 0x64");
        sfBadge.setTextColor(MINT);
        sfBadge.setTextSize(11.5f);
        sfBadge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        sfBadge.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        sRow3.addView(sfBadge, new LinearLayout.LayoutParams(0, -2, 1f));
        qSysPage.addView(sRow3, new LinearLayout.LayoutParams(-1, 46));

        qCardWrap.addView(qMainPage, new FrameLayout.LayoutParams(884, -2));
        qCardWrap.addView(qSysPage, new FrameLayout.LayoutParams(884, -2));

        FrameLayout.LayoutParams wrapLp = new FrameLayout.LayoutParams(-2, -2);
        wrapLp.gravity = Gravity.CENTER;
        scrim.addView(qCardWrap, wrapLp);
        return scrim;
    }

    private LinearLayout makeBigTile(LinearLayout row, String title, String value, boolean rightGap, View.OnClickListener click) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(8, 8, 8, 8);
        tile.setBackgroundDrawable(makeTileBg(false));
        attachPressFeel(tile);
        tile.setOnClickListener(click);

        TextView lbl = new TextView(this);
        lbl.setText(title);
        lbl.setTextColor(SLATE_TXT);
        lbl.setTextSize(11f);
        lbl.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        lbl.setGravity(Gravity.CENTER);
        lbl.setSingleLine(true);
        tile.addView(lbl);

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(Color.WHITE);
        val.setTextSize(15.5f);
        val.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        val.setGravity(Gravity.CENTER);
        val.setSingleLine(true);
        val.setPadding(0, 5, 0, 0);
        tile.addView(val);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 110, 1f);
        if (rightGap) lp.rightMargin = 12;
        row.addView(tile, lp);
        return tile;
    }

    // --- Animated Slide-Up Filmstrip & Precision Dial Trays ---

    private void toggleTray(int which) {
        if (activeTray == which) closeTray();
        else openTray(which);
    }

    private void closeTray() {
        if (activeTray == TRAY_NONE) return;
        activeTray = TRAY_NONE;
        bottomTray.animate().translationY(48f).alpha(0f).setDuration(140)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        bottomTray.setVisibility(View.GONE);
                        bottomTray.setTranslationY(0f);
                        bottomTray.setAlpha(1f);
                        applyInfoScreenLayout();
                    }
                }).start();
    }

    private void openTray(int which) {
        boolean wasHidden = (activeTray == TRAY_NONE);
        activeTray = which;
        trayItems.removeAllViews();
        bottomDock.setVisibility(View.GONE);
        proEvMeterWrap.setVisibility(View.GONE);

        int activeIdx = 0;
        wbShiftPanel.setVisibility(which == TRAY_WB ? View.VISIBLE : View.GONE);
        trayBtn1.setVisibility(View.GONE);
        trayBtn2.setVisibility(View.GONE);
        trayActionBtn.setVisibility(View.GONE);
        if (which == TRAY_FILM) {
            trayBtn1.setVisibility(View.VISIBLE);
            trayBtn1.setText("GRAIN: " + FilmLooks.GRAIN_LABELS[grainLevel]);
            trayBtn1.setTextColor(grainLevel > 0 ? AMBER : Color.WHITE);
            trayBtn1.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    grainLevel = (grainLevel + 1) % FilmLooks.GRAIN_LABELS.length;
                    glView.setGrainLevel(grainLevel);
                    savePrefs();
                    refreshAllUi();
                    openTray(TRAY_FILM);
                    showToast("Grain: " + FilmLooks.GRAIN_LABELS[grainLevel]);
                }
            });
            trayBtn2.setVisibility(View.VISIBLE);
            trayBtn2.setText("TONE: " + FilmLooks.TONE_LABELS[toneIdx]);
            trayBtn2.setTextColor(toneIdx != 1 ? AMBER : Color.WHITE);
            trayBtn2.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    toneIdx = (toneIdx + 1) % FilmLooks.TONE_LABELS.length;
                    glView.setToneIndex(toneIdx);
                    savePrefs();
                    refreshAllUi();
                    applyFujiIspAsync();
                    openTray(TRAY_FILM);
                    showToast("Tone: " + FilmLooks.TONE_LABELS[toneIdx]);
                }
            });
            trayActionBtn.setVisibility(View.VISIBLE);
            if (currentLook == FilmLooks.LOOK_ACROS) {
                trayActionBtn.setText("TINT: " + FilmLooks.BW_TINT_LABELS[bwTint]);
                trayActionBtn.setTextColor(bwTint == 1 ? GOLD : (bwTint == 2 ? CYAN : Color.WHITE));
                trayActionBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        bwTint = (bwTint + 1) % FilmLooks.BW_TINT_LABELS.length;
                        glView.setBwTint(bwTint);
                        savePrefs();
                        refreshAllUi();
                        openTray(TRAY_FILM);
                        showToast("ACROS tint: " + FilmLooks.BW_TINT_LABELS[bwTint]);
                    }
                });
            } else {
                trayActionBtn.setText("WB SHIFT ▸");
                trayActionBtn.setTextColor(GOLD);
                trayActionBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { openTray(TRAY_WB); }
                });
            }
            trayTitle.setText("FILM RECIPES");
            // Stable IDs keep previously stored looks intact.
            int[] order={0,FilmCube.CHROME,FilmCube.NEG,1,2,3,4,5,6,7};
            for (int pos=0;pos<order.length;pos++) {
                int i=order[pos];
                if (i==currentLook) activeIdx=pos;
                final int idx = i;
                boolean sel = (i == currentLook);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER_HORIZONTAL);
                card.setBackgroundDrawable(makeTileBg(sel));

                View bar = new View(this);
                GradientDrawable bd = new GradientDrawable();
                bd.setColor(FILM_ACCENTS[i]);
                bd.setCornerRadii(new float[]{16, 16, 16, 16, 0, 0, 0, 0});
                bar.setBackgroundDrawable(bd);
                card.addView(bar, new LinearLayout.LayoutParams(-1, 8));

                TextView name = new TextView(this);
                name.setText(FilmLooks.LOOK_NAMES[i]);
                name.setTextColor(sel ? AMBER : Color.WHITE);
                name.setTextSize(13.5f);
                name.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                name.setSingleLine(true);
                name.setPadding(6, 10, 6, 2);
                card.addView(name);

                TextView sub = new TextView(this);
                sub.setText(FILM_SUBTITLES[i]);
                sub.setTextColor(SLATE_TXT);
                sub.setTextSize(11f);
                sub.setSingleLine(true);
                sub.setPadding(6, 0, 6, 8);
                card.addView(sub);

                attachPressFeel(card);
                card.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        selectFilmLook(idx);
                        openTray(TRAY_FILM);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(160, 100);
                lp.rightMargin = 10;
                trayItems.addView(card, lp);
            }
        } else if (which == TRAY_TV) {
            configureAutoIsoFloorHeaderButtons(TRAY_TV);
            trayTitle.setText("SHUTTER Tv  •  ANTI-BLUR FLOOR");
            activeIdx = tvIdx;
            for (int i = 0; i < TV_LABELS.length; i++) {
                final int idx = i;
                addDialStopCard(TV_LABELS[i], i == tvIdx, 118, new View.OnClickListener() {
                    @Override public void onClick(View v) { selectShutterSpeed(idx); openTray(TRAY_TV); }
                });
            }
        } else if (which == TRAY_ISO) {
            configureAutoIsoFloorHeaderButtons(TRAY_ISO);
            trayTitle.setText("ISO SENSITIVITY  (HW MAX 5000)");
            activeIdx = isoIdx;
            for (int i = 0; i < ISO_VALS.length; i++) {
                final int idx = i;
                addDialStopCard(ISO_VALS[i].toUpperCase(Locale.US), i == isoIdx, 120, new View.OnClickListener() {
                    @Override public void onClick(View v) { selectIso(idx); openTray(TRAY_ISO); }
                });
            }
        } else if (which == TRAY_EV) {
            trayTitle.setText("EXPOSURE COMPENSATION  (EV)");
            activeIdx = currentEv + 6;
            for (int e = -6; e <= 6; e++) {
                final int val = e;
                String lbl = (e == 0) ? "0.0" : String.format(Locale.US, "%+.1f", e / 3f);
                addDialStopCard(lbl, e == currentEv, 108, new View.OnClickListener() {
                    @Override public void onClick(View v) { setEv(val); openTray(TRAY_EV); }
                });
            }
        } else if (which == TRAY_WB) {
            trayTitle.setText("WHITE BALANCE + 12-BIT 2D WB SHIFT  (DRAG PAD)");
            wbShiftGrid.setShift(wbShiftAB, wbShiftGM);
            wbShiftReadout.setText(WbShiftGridView.formatShift(wbShiftAB, wbShiftGM));
            wbShiftReadout.setTextColor((wbShiftAB == 0 && wbShiftGM == 0) ? Color.WHITE : AMBER);
            activeIdx = wbIdx;
            for (int i = 0; i < WB_LABELS.length; i++) {
                final int idx = i;
                addDialStopCard(WB_LABELS[i], i == wbIdx, 114, new View.OnClickListener() {
                    @Override public void onClick(View v) { selectWb(idx); openTray(TRAY_WB); }
                });
            }
        } else if (which == TRAY_FLASH) {
            trayTitle.setText("XENON FLASH CONTROL");
            trayBtn1.setVisibility(View.VISIBLE);
            trayBtn1.setText("POWER: " + FLASH_PWR_LABELS[flashPowerIdx]);
            trayBtn1.setTextColor(AMBER);
            trayBtn1.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    flashPowerIdx = (flashPowerIdx + 1) % FLASH_PWR_LABELS.length;
                    savePrefs();
                    refreshAllUi();
                    setXenonMode(xenonMode);
                    openTray(TRAY_FLASH);
                }
            });
            trayBtn2.setVisibility(View.VISIBLE);
            trayBtn2.setText("CHECKING FLASH...");
            trayBtn2.setTextColor(SLATE_TXT);
            trayBtn2.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openTray(TRAY_FLASH); }
            });
            camExec.execute(new Runnable() {
                @Override public void run() {
                    if (cam == null) return;
                    final int pop = cam.getXenonPopUpState();
                    final int chg = cam.getXenonChargeState();
                    uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (activeTray != TRAY_FLASH) return;
                            if (pop <= 0) {
                                trayBtn2.setText("POP UP FLASH ↑");
                                trayBtn2.setTextColor(GOLD);
                            } else if (chg > 0) {
                                trayBtn2.setText("FLASH CHARGED ✓");
                                trayBtn2.setTextColor(MINT);
                            } else {
                                trayBtn2.setText("CHARGING...");
                                trayBtn2.setTextColor(CYAN);
                            }
                        }
                    });
                }
            });
            activeIdx = xenonMode;
            for (int i = 0; i < XENON_LABELS.length; i++) {
                final int idx = i;
                boolean sel = (i == xenonMode);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER);
                card.setBackgroundDrawable(makeTileBg(sel));
                TextView name = new TextView(this);
                name.setText(XENON_LABELS[i]);
                name.setTextColor(sel ? AMBER : Color.WHITE);
                name.setTextSize(15.5f);
                name.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                name.setSingleLine(true);
                card.addView(name);
                TextView sub = new TextView(this);
                sub.setText(XENON_SUBS[i]);
                sub.setTextColor(SLATE_TXT);
                sub.setTextSize(11.5f);
                sub.setSingleLine(true);
                sub.setPadding(0, 4, 0, 0);
                card.addView(sub);
                attachPressFeel(card);
                card.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        setXenonMode(idx);
                        openTray(TRAY_FLASH);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(224, 92);
                lp.rightMargin = 12;
                trayItems.addView(card, lp);
            }
        }

        if (wasHidden) {
            bottomTray.setVisibility(View.VISIBLE);
            bottomTray.setTranslationY(44f);
            bottomTray.setAlpha(0f);
            bottomTray.animate().translationY(0f).alpha(1f).setDuration(175)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } else {
            bottomTray.setVisibility(View.VISIBLE);
        }

        final int scrollTarget = Math.max(0, activeIdx * (which==TRAY_FILM?170:124) - 320);
        trayScroll.post(new Runnable() {
            @Override public void run() { trayScroll.smoothScrollTo(scrollTarget, 0); }
        });
    }

    /** Precision dial-stop card with etched mechanical tick marks along its bottom rim! */
    private void addDialStopCard(String text, boolean active, int widthPx, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackgroundDrawable(active ? makeAmberPill(18) : makeTileBg(false));
        attachPressFeel(card);
        card.setOnClickListener(click);

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(active ? Color.BLACK : Color.WHITE);
        tv.setTextSize(15.5f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        card.addView(tv, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Etched precision dial tick indicator along bottom
        View tick = new View(this);
        GradientDrawable td = new GradientDrawable();
        td.setCornerRadius(3);
        td.setColor(active ? Color.argb(180, 0, 0, 0) : Color.argb(70, 255, 255, 255));
        tick.setBackgroundDrawable(td);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(active ? 28 : 14, 4);
        tlp.bottomMargin = 8;
        card.addView(tick, tlp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(widthPx, 82);
        lp.rightMargin = 10;
        trayItems.addView(card, lp);
    }

    // --- Modern Tactile UI Primitives ---

    private LinearLayout makeDockTwoLine(String label, String value, int valColor, float valSp) {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.VERTICAL);
        seg.setGravity(Gravity.CENTER);
        seg.setPadding(4, 2, 4, 2);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(SLATE_TXT);
        lbl.setTextSize(9.0f);
        lbl.setIncludeFontPadding(false);
        lbl.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        lbl.setGravity(Gravity.CENTER);
        lbl.setSingleLine(true);
        seg.addView(lbl);

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(valColor);
        val.setTextSize(valSp);
        val.setIncludeFontPadding(false);
        val.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        val.setGravity(Gravity.CENTER);
        val.setSingleLine(true);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-2, -2);
        vlp.topMargin = 4;
        seg.addView(val, vlp);
        return seg;
    }

    /**
     * Dock segment touch: tap opens its control, hold resets it to auto, and only
     * the EV segment scrubs exposure when dragged sideways (no accidental EV
     * changes from brushing the shutter or ISO readouts).
     */
    private void attachDockControl(final View v, final Runnable onTap, final Runnable onHold, final boolean scrubEv) {
        final Runnable holdTask = new Runnable() {
            @Override public void run() {
                dockHeld = true;
                v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                if (onHold != null) onHold.run();
            }
        };
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                int a = e.getAction();
                if (a == MotionEvent.ACTION_DOWN) {
                    dockSwipeDownX = e.getRawX();
                    dockSwipeDownY = e.getRawY();
                    dockSwipeStartEv = currentEv;
                    dockSwiped = false;
                    dockHeld = false;
                    view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(70).start();
                    if (onHold != null) uiHandler.postDelayed(holdTask, 550L);
                    return true;
                } else if (a == MotionEvent.ACTION_MOVE) {
                    float dx = e.getRawX() - dockSwipeDownX;
                    float dy = e.getRawY() - dockSwipeDownY;
                    if (Math.hypot(dx, dy) > 18f) uiHandler.removeCallbacks(holdTask);
                    if (scrubEv && !dockHeld && Math.abs(dx) > 28f) {
                        dockSwiped = true;
                        int nextEv = Math.max(-6, Math.min(6, dockSwipeStartEv + Math.round(dx / 42f)));
                        if (nextEv != currentEv) setEv(nextEv);
                    }
                    return true;
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    uiHandler.removeCallbacks(holdTask);
                    view.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                    float dx = e.getRawX() - dockSwipeDownX;
                    float dy = e.getRawY() - dockSwipeDownY;
                    if (a == MotionEvent.ACTION_UP && !dockSwiped && !dockHeld && Math.hypot(dx, dy) < 40f) {
                        onTap.run();
                    }
                    return true;
                }
                return false;
            }
        });
    }

    /** Q tiles: hold to return the setting to its default. */
    private void attachTileReset(View tile, final Runnable reset) {
        tile.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { reset.run(); return true; }
        });
    }

    private void resetWhiteBalance() {
        wbShiftAB = 0;
        wbShiftGM = 0;
        if (wbShiftGrid != null) wbShiftGrid.setShift(0, 0);
        selectWb(0);
        if (activeTray == TRAY_WB) openTray(TRAY_WB);
        showToast("White balance reset · AWB");
    }

    private void cycleTimer() {
        timerIdx = (timerIdx + 1) % TIMER_SECS.length;
        savePrefs();
        refreshAllUi();
        int ts = TIMER_SECS[timerIdx];
        showToast(ts == 0 ? "Self-timer off" : ("Self-timer " + ts + " s"));
    }

    private void toggleGuide(int bit) {
        proGuides ^= bit;
        hudView.setGuides(proGuides);
        savePrefs();
        refreshAllUi();
        applyInfoScreenLayout();
        if (bit == HudOverlayView.GUIDE_HIST) syncPreviewFeed();
        boolean on = (proGuides & bit) != 0;
        if (on && bit == HudOverlayView.GUIDE_LEVEL && levelSensor != null && !levelSensor.available()) {
            showToast("No motion sensor for the level");
        } else if (on && hudView.getInfoLevel() != HudOverlayView.INFO_PRO) {
            showToast("Shown on the Pro display · press INFO");
        }
    }

    /** Preview frames are copied only while the histogram needs them (16 MP photo). */
    private void syncPreviewFeed() {
        if (currentMode != MODE_PHOTO || cam == null || busy.get()) return;
        final boolean needPrevCb = hudView.showsGuide(HudOverlayView.GUIDE_HIST);
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    if (needPrevCb) attachPreviewBuffers(cam);
                    else cam.setPreviewCallbackWithBuffer(null);
                } catch (Throwable ignored) {}
            }
        });
    }

    /** The accelerometer runs only while the level is actually on screen. */
    private void syncLevelSensor() {
        if (levelSensor == null || hudView == null) return;
        boolean want = resumed && !ecoSleeping && (reviewLayer == null || reopening != null)
                && hudView.showsGuide(HudOverlayView.GUIDE_LEVEL);
        if (want) levelSensor.start(getWindowManager().getDefaultDisplay().getRotation());
        else levelSensor.stop();
    }

    private void attachPressFeel(View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(65).start();
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                }
                return false;
            }
        });
    }

    private View makeDockDivider() {
        View v = new View(this);
        v.setBackgroundColor(Color.argb(36, 255, 255, 255));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(1, 34);
        lp.setMargins(2, 0, 2, 0);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView makeMiniStatusChip(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setSingleLine(true);
        return tv;
    }

    private Button makePillButton(String text, int fill, int textColor, float sp) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(textColor);
        b.setTextSize(sp);
        b.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        b.setPadding(12, 4, 12, 4);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setBackgroundDrawable(makeFlatPill(fill, 18, Color.argb(48, 255, 255, 255)));
        attachPressFeel(b);
        return b;
    }

    private LinearLayout.LayoutParams marginLp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private LinearLayout.LayoutParams marginLpFull(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    /** Flagship Obsidian vertical-gradient frosted glass with 1px specular hairline border. */
    private GradientDrawable makeGlassPill(int radius, boolean amberTint) {
        int[] cols = amberTint
                ? new int[]{Color.argb(235, 44, 30, 16), Color.argb(235, 26, 18, 10)}
                : new int[]{Color.argb(228, 24, 29, 38), Color.argb(232, 13, 16, 22)};
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, cols);
        d.setCornerRadius(radius);
        d.setStroke(1, amberTint ? Color.argb(210, 255, 109, 0) : Color.argb(56, 255, 255, 255));
        return d;
    }

    private GradientDrawable makeTileBg(boolean activeGlow) {
        int[] cols = activeGlow
                ? new int[]{Color.parseColor("#2E2114"), Color.parseColor("#1D150D")}
                : new int[]{Color.parseColor("#212733"), Color.parseColor("#171C24")};
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, cols);
        d.setCornerRadius(18);
        d.setStroke(activeGlow ? 2 : 1, activeGlow ? AMBER : Color.argb(44, 255, 255, 255));
        return d;
    }

    private GradientDrawable makeAmberPill(int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#FF8A1E"), Color.parseColor("#E65C00")});
        d.setCornerRadius(radius);
        d.setStroke(1, Color.argb(120, 255, 255, 255));
        return d;
    }

    private GradientDrawable makeCrimsonPill(int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#EF5350"), Color.parseColor("#C62828")});
        d.setCornerRadius(radius);
        d.setStroke(1, Color.argb(120, 255, 255, 255));
        return d;
    }

    private GradientDrawable makeFlatPill(int fill, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        if (stroke != 0) d.setStroke(1, stroke);
        return d;
    }

    private GradientDrawable makeRightRailGradient() {
        return new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.argb(0, 6, 8, 12), Color.argb(175, 8, 10, 14), Color.argb(230, 8, 10, 14)});
    }

    private GradientDrawable makeOuterShutterRing() {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.argb(75, 0, 0, 0));
        d.setStroke(4, Color.argb(230, 235, 240, 248));
        return d;
    }

    private void toggleQMenu(boolean show) {
        if (show) {
            qMainPage.setVisibility(View.VISIBLE);
            qSysPage.setVisibility(View.GONE);
            refreshAllUi();
            qOverlay.setVisibility(View.VISIBLE);
            qOverlay.setAlpha(0f);
            qCardWrap.setScaleX(0.95f);
            qCardWrap.setScaleY(0.95f);
            qOverlay.animate().alpha(1f).setDuration(150).start();
            qCardWrap.animate().scaleX(1f).scaleY(1f).setDuration(170)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } else {
            qOverlay.animate().alpha(0f).setDuration(120).withEndAction(new Runnable() {
                @Override public void run() { qOverlay.setVisibility(View.GONE); }
            }).start();
        }
    }

    // --- Canon-Style 3-Screen INFO Toggle (CLEAN / PRO HUD / PURE ZERO-HUD) ---

    private void cycleInfoScreen() {
        closeTray();
        int next = (hudView.getInfoLevel() + 1) % 3;
        hudView.setInfoLevel(next);
        savePrefs();
        applyInfoScreenLayout();
        String[] names = {"Display · Standard", "Display · Pro", "Display · Clean"};
        showToast(names[next]);
        // NV21 preview copies run only while the histogram is visible (0 CPU copy otherwise)
        syncPreviewFeed();
    }

    private void configureAutoIsoFloorHeaderButtons(final int reopenTray) {
        trayBtn1.setVisibility(View.VISIBLE);
        trayBtn1.setText("MIN Tv: " + MIN_TV_LABELS[minTvIdx]);
        trayBtn1.setTextColor(minTvIdx > 0 ? MINT : Color.WHITE);
        trayBtn1.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                minTvIdx = (minTvIdx + 1) % MIN_TV_LABELS.length;
                savePrefs();
                refreshAllUi();
                openTray(reopenTray);
                showToast("Minimum shutter: " + MIN_TV_LABELS[minTvIdx]);
            }
        });
        trayBtn2.setVisibility(View.VISIBLE);
        trayBtn2.setText("MAX ISO: " + MAX_ISO_LABELS[maxAutoIsoIdx]);
        trayBtn2.setTextColor(maxAutoIsoIdx > 0 ? AMBER : Color.WHITE);
        trayBtn2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                maxAutoIsoIdx = (maxAutoIsoIdx + 1) % MAX_ISO_LABELS.length;
                savePrefs();
                refreshAllUi();
                openTray(reopenTray);
                showToast("Auto ISO limit: " + MAX_ISO_LABELS[maxAutoIsoIdx]);
            }
        });
    }

    private void applyInfoScreenLayout() {
        int lvl = hudView.getInfoLevel();
        boolean pure = (lvl == HudOverlayView.INFO_PURE);
        boolean pro = (lvl == HudOverlayView.INFO_PRO);
        boolean trayOpen = (activeTray != TRAY_NONE);

        // Adjust gallery-centered viewfinder framing for pure stealth vs normal rail
        glView.setRightInset(pure ? 0 : RIGHT_RAIL_W);
        syncHudViewport();

        topBarRow.setVisibility(pure ? View.GONE : View.VISIBLE);
        proStatusPill.setVisibility(pro ? View.VISIBLE : View.GONE);
        bottomDock.setVisibility((pure || trayOpen) ? View.GONE : View.VISIBLE);
        proEvMeterWrap.setVisibility((hudView.showsGuide(HudOverlayView.GUIDE_EV) && !trayOpen) ? View.VISIBLE : View.GONE);
        updateBatteryUi();
        syncLevelSensor();

        rightRail.setBackgroundDrawable(pure ? null : makeRightRailGradient());
        qBtn.setVisibility(pure ? View.INVISIBLE : View.VISIBLE);
        thumbView.setVisibility(pure ? View.INVISIBLE : View.VISIBLE);
        infoBtn.setText(pure ? "HUD" : "INFO");
        infoBtn.setBackgroundDrawable(makeFlatPill(
                pure ? Color.argb(115, 18, 22, 28) : Color.argb(210, 26, 31, 40),
                18, Color.argb(pure ? 55 : 65, 255, 255, 255)));
    }

    private void refreshAllUi() {
        // Top pill
        String mStr = (currentMode == MODE_PHOTO) ? (hiRes16Mp ? "16MP" : "4MP") : MODE_SHORT[currentMode];
        int modeCol = (currentMode == MODE_VIDEO) ? CRIMSON : AMBER;
        topModeTxt.setText(mStr);
        topModeTxt.setTextColor(modeCol);
        ((GradientDrawable) topModeDot.getBackground()).setColor(modeCol);
        String lookDisp = FilmLooks.LOOK_NAMES[currentLook];
        if (currentLook == FilmLooks.LOOK_ACROS && bwTint > 0) {
            lookDisp = bwTint == 1 ? "ACROS·W" : "ACROS·C";
        }
        topLookTxt.setText(lookDisp);
        topLookTxt.setTextColor(currentLook == 0 ? Color.WHITE : GOLD);

        // Floating Exposure Dock
        updateDockTelemetry();
        dockValEv.setText(currentEv == 0 ? "0.0" : String.format(Locale.US, "%+.1f", currentEv / 3f));
        dockValEv.setTextColor(currentEv == 0 ? Color.WHITE : AMBER);
        int mm = Math.round(23f * ZOOM_RATIOS[currentZoomLevel] / 100f);
        dockValFocal.setText(mm + "mm");

        // Top Main-Screen Flash Pill (custom crisp vector bolt + state)
        boolean flashOn = (xenonMode > 0);
        topFlashPill.setBackgroundDrawable(makeGlassPill(24, flashOn));
        topFlashIcon.setFlashState(xenonMode);
        // Flash off is just a quiet icon; the label appears only when it fires
        topFlashTxt.setText(flashOn ? (XENON_LABELS[xenonMode] + " " + FLASH_PWR_LABELS[flashPowerIdx]) : "");
        topFlashTxt.setVisibility(flashOn ? View.VISIBLE : View.GONE);
        topFlashTxt.setTextColor(xenonMode == 1 ? AMBER : GOLD);
        topFlashPill.setPadding(flashOn ? 14 : 15, 0, flashOn ? 16 : 15, 0);

        int ts0 = TIMER_SECS[timerIdx];
        topTimerPill.setText("SELF " + ts0 + "s");
        topTimerPill.setVisibility(ts0 > 0 ? View.VISIBLE : View.GONE);

        // Pro shortcuts: white when default, amber when you've overridden it
        proChipAf.setText(AF_LABELS[afModeIdx]);
        proChipAf.setTextColor(afModeIdx == 0 ? Color.WHITE : AMBER);
        boolean wbChanged = wbIdx > 0 || wbShiftAB != 0 || wbShiftGM != 0;
        String wbShiftStr = (wbShiftAB == 0 && wbShiftGM == 0) ? "" : (" " + WbShiftGridView.formatShift(wbShiftAB, wbShiftGM));
        proChipWb.setText(WB_LABELS[wbIdx] + wbShiftStr);
        proChipWb.setTextColor(wbChanged ? AMBER : Color.WHITE);
        evScaleView.invalidate();

        for (int i = 0; i < guideBtns.length; i++) {
            if (guideBtns[i] == null) continue;
            boolean on = (proGuides & GUIDE_BITS[i]) != 0;
            guideBtns[i].setTextColor(on ? AMBER : SLATE_TXT);
            guideBtns[i].setBackgroundDrawable(makeFlatPill(
                    on ? Color.parseColor("#2A2014") : Color.parseColor("#151A22"), 18,
                    on ? Color.argb(200, 255, 109, 0) : Color.argb(40, 255, 255, 255)));
        }

        // Segmented Mode Bar
        qModeBtns[0].setText(hiRes16Mp ? "16MP" : "4MP");
        for (int i = 0; i < qModeBtns.length; i++) {
            boolean act = (i == currentMode);
            if (act) {
                qModeBtns[i].setBackgroundDrawable(i == MODE_VIDEO ? makeCrimsonPill(15) : makeAmberPill(15));
                qModeBtns[i].setTextColor(i == MODE_VIDEO ? Color.WHITE : Color.BLACK);
            } else {
                qModeBtns[i].setBackgroundDrawable(makeFlatPill(Color.TRANSPARENT, 15, 0));
                qModeBtns[i].setTextColor(Color.parseColor("#B0BEC5"));
            }
        }

        // Q Dashboard tiles + subtle amber active override glow!
        setTileState(tileLook, qValLook, FilmLooks.LOOK_NAMES[currentLook], currentLook != 0, currentLook != 0 ? AMBER : Color.WHITE);
        String tvTileVal = (tvIdx > 0) ? TV_LABELS[tvIdx] : (minTvIdx > 0 ? ("AUTO ≥" + MIN_TV_SHORT[minTvIdx]) : "AUTO");
        setTileState(tileTv, qValTv, tvTileVal, tvIdx > 0 || minTvIdx > 0, tvIdx > 0 ? AMBER : (minTvIdx > 0 ? MINT : Color.WHITE));
        String isoTileVal = (isoIdx == 0 && minTvIdx > 0) ? ("AUTO ≤" + MAX_ISO_LABELS[maxAutoIsoIdx]) : ISO_VALS[isoIdx].toUpperCase(Locale.US);
        setTileState(tileIso, qValIso, isoTileVal, isoIdx > 0, isoIdx > 0 ? AMBER : Color.WHITE);
        boolean wbMod = wbIdx > 0 || wbShiftAB != 0 || wbShiftGM != 0;
        String wbTileVal = (wbShiftAB == 0 && wbShiftGM == 0)
                ? WB_LABELS[wbIdx] : (WB_LABELS[wbIdx] + " " + WbShiftGridView.formatShift(wbShiftAB, wbShiftGM));
        setTileState(tileWb, qValWb, wbTileVal, wbMod, wbMod ? AMBER : Color.WHITE);
        setTileState(tileAf, qValAf, AF_LABELS[afModeIdx], afModeIdx != 0, afModeIdx != 0 ? AMBER : Color.WHITE);
        setTileState(tileXenon, qValXenon, XENON_LABELS[xenonMode], xenonMode > 0, xenonMode > 0 ? AMBER : Color.WHITE);
        setTileState(tileSteady, qValSteady, STEADY_LABELS[steadyMode], steadyMode != 0, steadyMode != 0 ? AMBER : Color.WHITE);

        setTileState(tileRes, qValRes, hiRes16Mp ? "16MP ROLL" : "4MP DUAL", hiRes16Mp, hiRes16Mp ? AMBER : CYAN);
        setTileState(tileDr, qValDr, dr400 ? "DR400 WDR" : "DR100 STD", dr400, dr400 ? GOLD : Color.WHITE);
        setTileState(tileSharp, qValSharp, SHARP_LABELS[sharpMode], sharpMode == 0, sharpMode == 0 ? MINT : Color.WHITE);
        int ts = TIMER_SECS[timerIdx];
        setTileState(tileTimer, qValTimer, ts == 0 ? "OFF" : ts + " SEC", ts > 0, ts > 0 ? AMBER : Color.WHITE);
        setTileState(tileSlit, qValSlit, slitVertical ? "VERTICAL" : "HORIZ", slitVertical, slitVertical ? AMBER : Color.WHITE);
        setTileState(tileSound, qValSound, shutterSound ? "ON" : "OFF", shutterSound, shutterSound ? AMBER : Color.WHITE);
        setTileState(tileDefCam, qValDefCam, stockCamDisabled ? "ACTIVE" : "SET DEF", stockCamDisabled, stockCamDisabled ? MINT : AMBER);
        setTileState(tileBoot, qValBoot, bootLaunch ? "ON" : "OFF", bootLaunch, bootLaunch ? MINT : SLATE_TXT);
        if (sysEcoBtn != null) {
            sysEcoBtn.setText(ecoIdleEnabled ? "ECO-IDLE: ON" : "ECO-IDLE: OFF");
            sysEcoBtn.setTextColor(ecoIdleEnabled ? MINT : SLATE_TXT);
        }
        updateBatteryUi();

        updateShutterVisual();
    }

    private void setTileState(LinearLayout tile, TextView valView, String text, boolean activeGlow, int textColor) {
        tile.setBackgroundDrawable(makeTileBg(activeGlow));
        valView.setText(text);
        valView.setTextColor(textColor);
    }

    private void updateDockTelemetry() {
        if (currentMode == MODE_VIDEO) {
            glView.setNightGain(ISO_NIGHT_GAIN[isoIdx]);
            dockLblTv.setText("VIDEO");
            dockValTv.setText(videoRecorder.isRecording() ? "REC" : "1080p");
            dockValTv.setTextColor(videoRecorder.isRecording() ? CRIMSON : Color.WHITE);
            dockLblFnum.setText("RATE");
            dockValFnum.setText("30fps");
            if (isoIdx == 0) {
                dockValIso.setText(String.valueOf(liveAutoIso));
                dockValIso.setTextColor(Color.WHITE);
            } else {
                dockValIso.setText(ISO_VALS[isoIdx]);
                dockValIso.setTextColor(AMBER);
            }
        } else {
            boolean manualTv = (currentMode == MODE_PHOTO && hiRes16Mp && tvIdx > 0);
            int effMinDenom = (!manualTv && isoIdx == 0 && currentMode == MODE_PHOTO && hiRes16Mp)
                    ? computeEffectiveMinDenom(minTvIdx, currentZoomLevel) : 0;
            double meteredSec = parseShutterSeconds(liveShutter);
            boolean antiBlurLive = (xenonMode == 0 && effMinDenom > 0 && meteredSec > 0 && (1.0 / meteredSec) < effMinDenom * 0.92);

            if (!antiBlurLive) glView.setNightGain(ISO_NIGHT_GAIN[isoIdx]);
            if (manualTv) {
                dockLblTv.setText("TV LOCK");
                dockValTv.setText(TV_LABELS[tvIdx]);
                dockValTv.setTextColor(AMBER);
            } else if (antiBlurLive) {
                int[] pred = computeAutoIsoFloorPlan(meteredSec, liveAutoIso, effMinDenom, MAX_ISO_VALS[maxAutoIsoIdx]);
                // Mirror the exact digital push chosen by capturePhoto at the ISO ceiling.
                glView.setNightGain(pred[2]>=10000 ? 1.65f : ISO_NIGHT_GAIN[isoIdx]);
                dockLblTv.setText("MIN " + MIN_TV_SHORT[minTvIdx]);
                dockValTv.setText("1/" + pred[0]);
                dockValTv.setTextColor(MINT);
                dockLblFnum.setText("IRIS");
                dockValFnum.setText(String.format(Locale.US, "F%.1f", liveFNum));
                dockValIso.setText(pred[2] >= 10000 ? "H10K" : String.valueOf(pred[1]));
                dockValIso.setTextColor(MINT);
                return;
            } else {
                dockLblTv.setText(effMinDenom > 0 ? ("≥1/" + effMinDenom) : "SHUTTER");
                dockValTv.setText(liveShutter);
                dockValTv.setTextColor(Color.WHITE);
            }
            dockLblFnum.setText("IRIS");
            dockValFnum.setText(String.format(Locale.US, "F%.1f", liveFNum));
            if (isoIdx == 0) {
                dockValIso.setText(String.valueOf(liveAutoIso));
                dockValIso.setTextColor(Color.WHITE);
            } else {
                dockValIso.setText(ISO_VALS[isoIdx]);
                dockValIso.setTextColor(AMBER);
            }
        }
    }

    private void updateShutterVisual() {
        GradientDrawable d = new GradientDrawable();
        if (videoRecorder.isRecording()) {
            d.setShape(GradientDrawable.RECTANGLE);
            d.setCornerRadius(12);
            d.setColor(CRIMSON);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(40, 40);
            lp.gravity = Gravity.CENTER;
            shutterCore.setLayoutParams(lp);
        } else {
            d.setShape(GradientDrawable.OVAL);
            int c = Color.WHITE;
            if (slitActive || currentMode == MODE_VIDEO) c = CRIMSON;
            else if (currentMode == MODE_DOUBLE && doubleExpFirst != null) c = MINT;
            else if (currentMode == MODE_SLIT) c = AMBER;
            else if (currentMode == MODE_RAPID) c = CYAN;
            d.setColor(c);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(68, 68);
            lp.gravity = Gravity.CENTER;
            shutterCore.setLayoutParams(lp);
        }
        shutterCore.setBackgroundDrawable(d);
    }

    private void showToast(final String msg) {
        uiHandler.post(new Runnable() {
            @Override public void run() {
                toastText.animate().cancel();
                toastText.setText(msg);
                toastText.setAlpha(1f);
                toastText.setVisibility(View.VISIBLE);
                uiHandler.removeCallbacks(hideToastTask);
                uiHandler.postDelayed(hideToastTask, 2100L);
            }
        });
    }

    private void syncHudViewport() {
        uiHandler.postDelayed(new Runnable() {
            @Override public void run() {
                hudView.setViewport(glView.getViewportX(), glView.getViewportY(),
                        glView.getViewportW(), glView.getViewportH());
            }
        }, 60L);
    }

    // =========================================================================
    // LIFECYCLE & CAMERA ENGINE
    // =========================================================================

    @Override
    protected void onResume() {
        super.onResume();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        glView.pace(null,0);
        isForeground = true;
        receivedWindowFocus=false;
        resumed = true;
        if (launchAt>0) Log.i("ECamLaunch","resumeMs="+(android.os.SystemClock.uptimeMillis()-launchAt));
        dimSystemNavBar();
        lastInteractionMs = System.currentTimeMillis();
        ecoDimmed = false;
        ecoSleeping = false;
        setWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);
        if (ecoSleepOverlay != null) ecoSleepOverlay.setVisibility(View.GONE);
        try { registerReceiver(battReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)); } catch (Throwable ignored) {}
        uiHandler.removeCallbacks(ecoCheckTask);
        uiHandler.postDelayed(ecoCheckTask, 4000L);
        glView.onResume();
        if (reviewLayer==null) gyroTrigger.start();
        loadLatestThumbnailAsync();
        if (boundSurfaceTexture != null) openCameraAsync();
        syncLevelSensor();
    }

    @Override
    protected void onPause() {
        resumed=false;
        isForeground = false;
        if (reopening!=null) removeReview();
        hideCaptureView();
        reviewRequested=false;
        thumbView.invalidate();
        super.onPause();
        uiHandler.removeCallbacks(ecoCheckTask);
        if (levelSensor != null) levelSensor.stop();
        try { unregisterReceiver(battReceiver); } catch (Throwable ignored) {}
        if (ecoDimmed || ecoSleeping) {
            ecoDimmed = false;
            ecoSleeping = false;
            setWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);
            if (ecoSleepOverlay != null) ecoSleepOverlay.setVisibility(View.GONE);
        }
        if (videoRecorder.isRecording()) stopVideoRecordingSync();
        cancelCreativeState();
        stopZoomImmediately();
        gyroTrigger.stop();
        closeCameraSync();
        glView.onPause();
        boundSurfaceTexture=null;
    }

    @Override protected void onDestroy() {
        removeReview();
        super.onDestroy();
    }

    private void updateBatteryUi() {
        if (railBattIcon == null || railBattTxt == null) return;
        boolean low = battPct <= 15 && !battCharging;
        railBattIcon.setBattery(battPct, battCharging);
        railBattTxt.setText(battPct + "%");
        int col = battCharging ? MINT
                : (low ? CRIMSON : (battPct <= 35 ? GOLD : Color.argb(210, 228, 234, 239)));
        railBattTxt.setTextColor(col);
        // The Clean display hides the battery until it actually needs attention
        boolean pure = hudView != null && hudView.getInfoLevel() == HudOverlayView.INFO_PURE;
        railBattRow.setVisibility((!pure || low) ? View.VISIBLE : View.INVISIBLE);
        if (ecoSleepPctTxt != null) {
            ecoSleepPctTxt.setText("BATTERY " + battPct + "%" + (battCharging ? "  •  CHARGING" : ""));
        }
    }

    private void setWindowBrightness(float b) {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            if (lp.screenBrightness != b) {
                lp.screenBrightness = b;
                getWindow().setAttributes(lp);
            }
        } catch (Throwable ignored) {}
    }

    private void checkEcoIdleState() {
        if (!ecoIdleEnabled || !isForeground) return;
        if (reviewRequested || reopening!=null || pendingSavePath!=null ||
                videoRecorder.isRecording() || busy.get() || focusBusy.get() || slitActive) {
            glView.pace(null,0);
            lastInteractionMs = System.currentTimeMillis();
            return;
        }
        long idle = System.currentTimeMillis() - lastInteractionMs;
        if (reviewLayer==null && currentMode==MODE_PHOTO && !ecoSleeping && idle>=5000) {
            glView.pace(gyroTrigger,idle>=ECO_DIM_MS ? 180 : 55);
        } else glView.pace(null,0);
        if (!ecoSleeping && idle >= ECO_SLEEP_MS) {
            enterEcoSleep();
        } else if (!ecoDimmed && !ecoSleeping && idle >= ECO_DIM_MS) {
            ecoDimmed = true;
            setWindowBrightness(0.06f);
        }
    }

    private void enterEcoSleep() {
        if (ecoSleeping || reviewRequested || reopening!=null || busy.get() || focusBusy.get()
                || videoRecorder.isRecording() || slitActive || pendingSavePath!=null) return;
        ecoSleeping = true;
        ecoDimmed = true;
        glView.pace(null,0);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Log.i("ECamEco","Standby, released display hold");
        setWindowBrightness(0.02f);
        if (ecoSleepOverlay != null) {
            updateBatteryUi();
            ecoSleepOverlay.bringToFront();
            ecoSleepOverlay.setVisibility(View.VISIBLE);
        }
        gyroTrigger.stop();
        if (levelSensor != null) levelSensor.stop();
        // CameraGlView uses RENDERMODE_WHEN_DIRTY, so stopping preview drops GPU to 0 fps cleanly
        // without tearing down the bound SurfaceTexture EGL context (enables <150ms instant wake!)
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get() || videoRecorder.isRecording()) return;
                try {
                    cam.stopContinuousAF();
                    cam.setPreviewCallbackWithBuffer(null);
                    cam.stopPreview();
                } catch (Throwable ignored) {}
            }
        });
    }

    private void wakeFromEcoIdle() {
        if (glView!=null) glView.pace(null,0);
        if (ecoSleeping) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            Log.i("ECamEco","Resumed, restored display hold");
        }
        lastInteractionMs = System.currentTimeMillis();
        if (!ecoDimmed && !ecoSleeping) return;
        boolean wasSleeping = ecoSleeping;
        ecoDimmed = false;
        ecoSleeping = false;
        setWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE);
        if (wasSleeping) {
            if (ecoSleepOverlay != null) ecoSleepOverlay.setVisibility(View.GONE);
            if (reviewLayer!=null) return;
            gyroTrigger.start();
            syncLevelSensor();
            camExec.execute(new Runnable() {
                @Override public void run() {
                    if (cam == null || busy.get()) return;
                    try {
                        boolean isVideo = (currentMode == MODE_VIDEO);
                        boolean needPrevCb = !isVideo && (currentMode != MODE_PHOTO || hudView.showsGuide(HudOverlayView.GUIDE_HIST));
                        if (needPrevCb) attachPreviewBuffers(cam);
                        cam.startPreview();
                        engageContinuousAfIfEnabled(cam);
                    } catch (Throwable ignored) {}
                }
            });
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null && ev.getAction() == MotionEvent.ACTION_DOWN) {
            boolean wasSleeping = ecoSleeping;
            wakeFromEcoIdle();
            if (wasSleeping) return true; // consume wake tap so it doesn't accidentally fire AF/buttons
        } else {
            lastInteractionMs = System.currentTimeMillis();
        }
        return super.dispatchTouchEvent(ev);
    }

    private boolean wantsCamera() {
        return resumed && (reviewLayer==null || reopening!=null);
    }

    private void openCameraAsync() {
        if (!wantsCamera()) return;
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (!wantsCamera() || cam != null || boundSurfaceTexture == null) return;
                final ReturnToShoot transition=reopening;
                if (transition!=null) Log.i("ECamReview","openStartMs="+transition.elapsed());
                final long request=launchAt;
                if (request>0) Log.i("ECamLaunch","surfaceMs="+(android.os.SystemClock.uptimeMillis()-request));
                try {
                    // ActivityManager may resume us before Samsung has finished retracting.
                    // Only the camera worker waits. Never open a second session during handoff.
                    if (fromStock || BootAndButtonReceiver.stockResumed(MainActivity.this)
                            || BootAndButtonReceiver.property("service.camera.running")) {
                        long deadline=android.os.SystemClock.uptimeMillis()+4500;
                        while (wantsCamera() && (BootAndButtonReceiver.stockResumed(MainActivity.this)
                                || BootAndButtonReceiver.property("service.camera.running"))) {
                            if (android.os.SystemClock.uptimeMillis()>=deadline) {
                                throw new IllegalStateException("Samsung camera still busy");
                            }
                            android.os.SystemClock.sleep(40);
                        }
                        if (!wantsCamera()) return;
                    }
                    if (request>0) Log.i("ECamLaunch","openMs="+(android.os.SystemClock.uptimeMillis()-request));
                    SecCameraBridge c = new SecCameraBridge();
                    Throwable openErr = null;
                    for (int attempt = 0; attempt < 6; attempt++) {
                        if (!wantsCamera()) return;
                        try {
                            c.open(0);
                            openErr = null;
                            break;
                        } catch (Throwable t) {
                            openErr = t;
                            Log.w(TAG, "SecCamera.open attempt " + (attempt + 1) + " busy, retrying...", t);
                            try { Thread.sleep(400); } catch (InterruptedException ignored) {}
                        }
                    }
                    if (openErr != null) throw openErr;
                    if (!wantsCamera()) { c.release(); return; }
                    cam=c;
                    c.setShutterSoundEnable(shutterSound);
                    c.setZoomStepListener(new SecCameraBridge.ZoomLevelListener() {
                        @Override public void onZoomLevel(int level) { updateZoomDisplay(level); }
                    });
                    c.setTelemetryListener(new SecCameraBridge.TelemetryListener() {
                        @Override public void onTelemetry(String shutterStr, float fNum, int iso, float lv, int p1, int p2) {
                            liveShutter = shutterStr;
                            if (fNum >= 2.0f && fNum <= 16.0f) liveFNum = fNum;
                            liveAutoIso = iso;
                            uiHandler.post(new Runnable() {
                                @Override public void run() { updateDockTelemetry(); }
                            });
                        }
                    });
                    configureAndStartPreview(c);
                    if (transition!=null && reopening==transition && resumed) {
                        updateZoomDisplay(c.getCurrentZoomLevel());
                        Log.i("ECamReview","previewStartedMs="+transition.elapsed());
                        glView.afterNextFrame(transition);
                    } else if (request>0 && resumed && reopening==null) {
                        glView.afterNextFrame(new Runnable() {
                            public void run() {
                                if (!resumed || launchAt!=request) return;
                                Log.i("ECamLaunch","liveFrameMs="+(android.os.SystemClock.uptimeMillis()-request));
                                launchAt=0;
                            }
                        });
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "openCamera failed", t);
                    releaseCameraOnWorker();
                    if (transition==null) showToast("Camera open failed");
                    else uiHandler.post(transition.failed);
                }
            }
        });
    }

    private void configureAndStartPreview(SecCameraBridge c) throws Exception {
        boolean isPhoto43 = (currentMode == MODE_PHOTO);
        boolean isVideo = (currentMode == MODE_VIDEO);
        boolean use16Mp = isPhoto43 && hiRes16Mp;

        if (isPhoto43) {
            curPrevW = 960; curPrevH = 720; curPrevFps = 30;
        } else if (isVideo) {
            curPrevW = 1920; curPrevH = 1080; curPrevFps = 30;
        } else {
            curPrevW = 1280; curPrevH = 720; curPrevFps = 60;
        }

        glView.setPreviewAspect(isPhoto43 ? (4f / 3f) : (16f / 9f));
        syncHudViewport();

        Object p = c.getParameters();
        c.setParam(p, "cam_mode", use16Mp ? 0 : 1);
        c.setPreviewSize(p, curPrevW, curPrevH);
        c.setParam(p, "preview-frame-rate", curPrevFps);
        c.setPictureSize(p, use16Mp ? PIC16_W : PIC4_W, use16Mp ? PIC16_H : PIC4_H);
        c.setParam(p, "jpeg-thumbnail-width", 0);
        c.setParam(p, "jpeg-thumbnail-height", 0);
        c.setJpegQuality(p, 94);
        c.setParam(p, "whitebalance", WB_MODES[wbIdx]);
        if (WB_KELVINS[wbIdx] > 0) c.setParam(p, "wb-k", WB_KELVINS[wbIdx]);
        c.setParam(p, "ois", use16Mp ? "still" : "vss_mode");
        if (isVideo || !use16Mp) {
            // Video & 4MP DualCap MUST use video-mode + recording-hint=true so M-9MO runs pure
            // electronic video AE (matching stock Video Snapshot 1:1 instead of leftover still Av mode!)
            c.setParam(p, "mode", "video-mode");
            c.setParam(p, "recording-hint", "true");
        } else {
            c.setParam(p, "recording-hint", "false");
        }
        applyExposureParamsToObj(c, p, use16Mp);
        applyXenonParamsToObj(c, p);
        applyAfParamToObj(c, p);
        c.setParameters(p);

        c.setPreviewTexture(boundSurfaceTexture);
        boolean needPrevCb = !isVideo && (currentMode != MODE_PHOTO || hudView.showsGuide(HudOverlayView.GUIDE_HIST));
        if (needPrevCb) attachPreviewBuffers(c);
        else c.setPreviewCallbackWithBuffer(null);
        c.startPreview();
        applyFujiIspRegisters(c, true);
        if (use16Mp && ISO_ISPD_BOOST[isoIdx] > 0) c.setElectronicIsoValue(ISO_ISPD_BOOST[isoIdx]);
        engageContinuousAfIfEnabled(c);
        if (xenonMode > 0 && use16Mp) applyXenonIspRegisters(c, true);
    }

    private void applyExposureParamsToObj(SecCameraBridge c, Object p, boolean use16Mp) throws Exception {
        if (use16Mp) {
            // ALWAYS request wide-open f2.8 (SecCameraHardware::findMinFnumber clamps cleanly
            // to the lens's true physical wide-open aperture at every zoom step, never a stopped-down value!)
            if (tvIdx == 0) {
                c.setParam(p, "mode", "a");
                c.setParam(p, "aperture", "f2.8");
                c.setParam(p, "iso", ISO_HAL_VALS[isoIdx]);
                c.setExposureCompensation(p, currentEv);
            } else {
                c.setParam(p, "mode", "m");
                c.setParam(p, "aperture", "f2.8");
                c.setParam(p, "shutter-speed", TV_INDICES[tvIdx]);
                c.setParam(p, "iso", isoIdx == 0 ? nearestIsoStr(liveAutoIso) : ISO_HAL_VALS[isoIdx]);
            }
        } else {
            c.setParam(p, "iso", ISO_HAL_VALS[isoIdx]);
            c.setExposureCompensation(p, currentEv);
        }
    }

    private void applyXenonParamsToObj(SecCameraBridge c, Object p) throws Exception {
        boolean on = (xenonMode > 0);
        c.setParam(p, "flash-low-battery", "false");
        c.setParam(p, "flash-standby", on ? "on" : "off");
        c.setParam(p, "flash-mode", on ? "fillin" : "off");
        if (on) c.setParam(p, "flash-step", flashPowerIdx + 1);
    }

    private void applyXenonIspRegisters(SecCameraBridge c, boolean on) {
        c.clearXenonBatteryLock();
        c.setXenonStrobeRegister(on);
        if (on) c.writeIspReg(0x0B, 0x28, flashPowerIdx + 1);
        c.setXenonManualCharge(on);
        if (on) c.setFlashChargingStatus();
    }

    private static String nearestIsoStr(int rawIso) {
        int[] steps = {50, 100, 200, 400, 800, 1600, 3200};
        int best = 100, bestDist = Integer.MAX_VALUE;
        for (int s : steps) {
            int d = Math.abs(rawIso - s);
            if (d < bestDist) { bestDist = d; best = s; }
        }
        return String.valueOf(best);
    }

    private static int parseShutterDenom(String s) {
        if (s == null) return 0;
        if (s.startsWith("1/")) {
            try { return Integer.parseInt(s.substring(2).trim()); } catch (Throwable ignored) {}
        }
        return 0;
    }

    /** Parses ANY M-9MO shutter string ("1/40", "0.5\"", "2\"") into seconds (>0 on success). */
    private static double parseShutterSeconds(String s) {
        if (s == null || s.isEmpty() || "--".equals(s) || "AUTO".equals(s)) return 0.0;
        try {
            if (s.startsWith("1/")) {
                int d = Integer.parseInt(s.substring(2).trim());
                return d > 0 ? (1.0 / d) : 0.0;
            }
            if (s.endsWith("\"")) {
                return Double.parseDouble(s.substring(0, s.length() - 1).trim());
            }
            return Double.parseDouble(s.trim());
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    /** Computes the effective minimum shutter denominator for the chosen MIN Tv mode & live zoom focal length. */
    private static int computeEffectiveMinDenom(int minIdx, int zoomLevel) {
        if (minIdx <= 0 || minIdx >= MIN_TV_DENOMS.length) return 0;
        int fixed = MIN_TV_DENOMS[minIdx];
        if (fixed > 0) return fixed;
        // 1/f AUTO reciprocal rule (scales cleanly from 1/40 at 23mm up to 1/500 at 483mm!)
        int z = Math.max(0, Math.min(ZOOM_RATIOS.length - 1, zoomLevel));
        int focalMm = Math.round(23f * ZOOM_RATIOS[z] / 100f);
        int raw = Math.round(focalMm * 1.35f);
        int[] stops = {40, 50, 60, 80, 100, 125, 160, 200, 250, 320, 400, 500};
        for (int s : stops) {
            if (s >= raw) return s;
        }
        return 500;
    }

    /**
     * Plans exact anti-blur shutter & ISO when M-9MO AE picks a shutter slower than the user's MIN Tv floor.
     * Returns int[4]: { finalDenom, displayIso (100..5000), exifIsoOverride (0 or 10000), ispdIsoOverride (0 or 6400) }.
     */
    private static int[] computeAutoIsoFloorPlan(double meteredSec, int meteredIso, int minDenom, int maxIso) {
        int baseIso = Math.max(100, meteredIso);
        double leafFactor = (minDenom >= 500) ? 1.55 : (minDenom >= 200 ? 1.25 : 1.0);
        double origNeededIso = baseIso * (minDenom * meteredSec) * leafFactor;
        double neededIso = origNeededIso;
        int finalDenom = minDenom;
        if (neededIso > maxIso) {
            // Respect MAX ISO ceiling cleanly: maximize shutter up to MAX ISO without black underexposure!
            finalDenom = Math.max(15, (int) Math.round(minDenom * (maxIso / Math.max(1.0, origNeededIso))));
            neededIso = maxIso;
        }
        if (neededIso > 5500 && maxIso >= 10000) {
            // Uses real unlocked Hardware ISO 5000 + 1 EV filmic H10K push
            return new int[]{ Math.max(15, Math.min(8000, finalDenom)), 5000, 10000, 6400 };
        }
        if (neededIso > 3400 && maxIso >= 5000) {
            // Unlocked Hardware ISO 5000 (0x1900): fine-tune denominator proportionally for dead-on brightness!
            int adjDenom = Math.max(15, Math.min(8000, (int) Math.round(finalDenom * (5000.0 / neededIso))));
            return new int[]{ adjDenom, 5000, 0, 6400 };
        }
        // Standard HAL ISO steps (100..3200): pick nearest step and fine-tune exact shutter denominator!
        int[] steps = {100, 200, 400, 800, 1600, 3200};
        int chosen = 3200;
        for (int s : steps) {
            if (s >= neededIso * 0.85) { chosen = s; break; }
        }
        if (chosen > maxIso) chosen = Math.min(3200, maxIso);
        int adjDenom = Math.max(15, Math.min(8000, (int) Math.round(finalDenom * (chosen / Math.max(1.0, neededIso)))));
        return new int[]{ adjDenom, chosen, 0, 0 };
    }

    /** Maps a shutter denominator (1..8000) to the closest Samsung M-9MO HAL shutter-speed index (13..46). */
    private static int denomToHalShutterIdx(int denom) {
        int[] halDenoms = {
                1, 2, 3, 4, 5, 6, 8, 10, 13, 15, 20, 25,
                30, 40, 50, 60, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000
        };
        int[] halIndices = {
                13, 16, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27,
                28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46
        };
        int bestIdx = 34, bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < halDenoms.length; i++) {
            int d = Math.abs(halDenoms[i] - denom);
            if (d < bestDist) { bestDist = d; bestIdx = halIndices[i]; }
        }
        return bestIdx;
    }

    private void applyAfParamToObj(SecCameraBridge c, Object p) throws Exception {
        if (afModeIdx == 0) c.setParam(p, "focus-mode", "continuous");
        else if (afModeIdx == 1) c.setParam(p, "focus-mode", "auto");
        else if (afModeIdx == 2) c.setParam(p, "focus-mode", "macro");
        else c.setParam(p, "focus-mode", "infinity");
    }

    private void engageContinuousAfIfEnabled(SecCameraBridge c) {
        if (afModeIdx == 0 && c != null) c.startContinuousAF();
    }

    private void attachPreviewBuffers(final SecCameraBridge c) {
        try {
            int bufSize = curPrevW * curPrevH * 3 / 2;
            if (prevBuf1 == null || prevBuf1.length != bufSize) {
                prevBuf1 = new byte[bufSize];
                prevBuf2 = new byte[bufSize];
            }
            c.setPreviewCallbackWithBuffer(new SecCameraBridge.PreviewListener() {
                @Override
                public void onPreviewFrame(byte[] nv21) {
                    if (nv21 == null) return;
                    prevFrameCounter++;
                    // Only copy 1MB NV21 frames in modes that actually snap from preview buffer (saves 31 MB/s in 16MP!)
                    if (currentMode == MODE_RAPID || currentMode == MODE_DOUBLE) {
                        synchronized (frameLock) {
                            if (latestNv21 == null || latestNv21.length != nv21.length) {
                                latestNv21 = new byte[nv21.length];
                            }
                            System.arraycopy(nv21, 0, latestNv21, 0, nv21.length);
                        }
                    }
                    if (hudView.showsGuide(HudOverlayView.GUIDE_HIST) && (prevFrameCounter % 6 == 0) && !busy.get()) {
                        hudView.updateFromNv21(nv21, curPrevW, curPrevH);
                    }
                    if (slitActive) processSlitFrame(nv21);
                    try {
                        if (cam != null) cam.addCallbackBuffer(nv21);
                    } catch (Throwable ignored) {}
                }
            });
            c.addCallbackBuffer(prevBuf1);
            c.addCallbackBuffer(prevBuf2);
        } catch (Throwable t) {
            Log.w(TAG, "attachPreviewBuffers err", t);
        }
    }

    // camExec serializes capture, teardown and reopen. A fast return cannot
    // reverse the motor while the preceding normal release is still running.
    private void releaseCameraOnWorker() {
        if (cam==null) return;
        try { cam.setTelemetryListener(null); } catch (Throwable ignored) {}
        try { cam.setZoomAction("zoom-stop"); } catch (Throwable ignored) {}
        try { cam.stopContinuousAF(); } catch (Throwable ignored) {}
        try { cam.setPreviewCallbackWithBuffer(null); } catch (Throwable ignored) {}
        try { cam.stopPreview(); } catch (Throwable ignored) {}
        cam.release();
        cam=null;
        focusLockedRecently=false;
        focusLockUntilMs=0;
    }

    private void releaseForReview() {
        gyroTrigger.stop();
        if (levelSensor != null) levelSensor.stop();
        final long tap=reviewTap;
        camExec.execute(new Runnable() {
            public void run() {
                long start=android.os.SystemClock.elapsedRealtime();
                boolean hadCamera=cam!=null;
                Log.i("ECamReview","releaseStartMs="+(start-tap)+" hadCamera="+hadCamera);
                releaseCameraOnWorker();
                long end=android.os.SystemClock.elapsedRealtime();
                Log.i("ECamReview","releaseEndMs="+(end-tap)+" durationMs="+(end-start));
            }
        });
    }

    private void closeCameraSync() {
        final CountDownLatch done = new CountDownLatch(1);
        camExec.execute(new Runnable() {
            @Override public void run() {
                try { releaseCameraOnWorker(); } finally { done.countDown(); }
            }
        });
        try { done.await(3000, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
    }

    // =========================================================================
    // CONTROLS & MODE SWITCHING
    // =========================================================================

    private void cycleXenonMode() {
        setXenonMode((xenonMode + 1) % XENON_LABELS.length);
    }

    private void setXenonMode(int targetMode) {
        xenonMode = clampIdx(targetMode, XENON_LABELS.length);
        savePrefs();
        refreshAllUi();
        final int mode = xenonMode;
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null) return;
                try {
                    Object p = cam.getParameters();
                    applyXenonParamsToObj(cam, p);
                    cam.setParameters(p);
                    applyXenonIspRegisters(cam, mode > 0);
                    if (mode == 0) {
                        showToast("Flash off");
                    } else {
                        int pop = cam.getXenonPopUpState();
                        int chg = cam.getXenonChargeState();
                        String hint = (pop == 0) ? " · raise the flash" : (chg > 0 ? " · ready" : " · charging");
                        showToast("Flash " + XENON_LABELS[mode] + " " + FLASH_PWR_LABELS[flashPowerIdx] + hint);
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private void toggleResolutionEngine() {
        hiRes16Mp = !hiRes16Mp;
        if (!hiRes16Mp) tvIdx = 0;
        savePrefs();
        refreshAllUi();
        showToast(hiRes16Mp ? "16 MP electronic shutter" : "4 MP dual capture");
        if (currentMode == MODE_PHOTO && cam != null) reconfigureCameraAsync();
    }

    private void selectShutterSpeed(int idx) {
        tvIdx = clampIdx(idx, TV_LABELS.length);
        savePrefs();
        refreshAllUi();
        showToast(tvIdx == 0 ? ("Shutter auto" + (minTvIdx > 0 ? " · min " + MIN_TV_LABELS[minTvIdx] : "")) : "Shutter " + TV_LABELS[tvIdx]);
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get() || currentMode != MODE_PHOTO || !hiRes16Mp) return;
                try {
                    if (tvIdx > 0) {
                        String halIso = (isoIdx == 0) ? nearestIsoStr(liveAutoIso) : ISO_HAL_VALS[isoIdx];
                        cam.lockExactManualExposure(TV_INDICES[tvIdx], TV_ISPD_DENOM[tvIdx], halIso, ISO_ISPD_BOOST[isoIdx]);
                    } else {
                        Object p = cam.getParameters();
                        applyExposureParamsToObj(cam, p, true);
                        cam.setParameters(p);
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private void reconfigureCameraAsync() {
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    cam.stopContinuousAF();
                    cam.setPreviewCallbackWithBuffer(null);
                    cam.stopPreview();
                    configureAndStartPreview(cam);
                } catch (Throwable t) { Log.e(TAG, "reconfigureCamera err", t); }
            }
        });
    }

    private void switchMode(int newMode) {
        if (videoRecorder.isRecording()) stopVideoRecordingAsync();
        closeTray();
        cancelCreativeState();
        int oldMode = currentMode;
        currentMode = newMode;
        savePrefs();
        refreshAllUi();

        if (newMode == MODE_PHOTO) showToast(hiRes16Mp ? "Photo · 16 MP" : "Photo · 4 MP");
        else if (newMode == MODE_VIDEO) showToast("Video · 1080p 30 fps");
        else if (newMode == MODE_RAPID) showToast("Rapid · instant capture from preview");
        else if (newMode == MODE_DOUBLE) showToast("Double exposure · shoot the first frame");
        else if (newMode == MODE_SLIT) showToast("Slit-scan · " + (slitVertical ? "vertical" : "horizontal"));

        boolean needReconfig = (oldMode != newMode) && (oldMode == MODE_PHOTO || newMode == MODE_PHOTO
                || oldMode == MODE_VIDEO || newMode == MODE_VIDEO);
        if (needReconfig && cam != null) reconfigureCameraAsync();
    }

    private void cancelCreativeState() {
        slitActive = false;
        if (doubleExpFirst != null) { doubleExpFirst.recycle(); doubleExpFirst = null; }
        hudView.setGhostOverlay(null, 0);
        hudView.setLiveSlit(null, -1f, false);
        updateShutterVisual();
    }

    private void applyFujiIspRegisters(SecCameraBridge c) {
        applyFujiIspRegisters(c, false);
    }

    private void applyFujiIspRegisters(SecCameraBridge c, boolean force) {
        if (c == null) return;
        int effAB = FilmLooks.ISP_BASE_AB[currentLook] + wbShiftAB;
        int effGM = FilmLooks.ISP_BASE_GM[currentLook] + wbShiftGM;
        int effTone = Math.max(1, Math.min(5, FilmLooks.ISP_BASE_TONE[currentLook] + (toneIdx - 1)));
        c.applyFujiIspRecipe(
                dr400,
                SHARP_REGS[sharpMode],
                effTone,
                FilmLooks.ISP_BASE_CHROMA[currentLook],
                effAB,
                effGM,
                force
        );
    }

    private void applyFujiIspAsync() {
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam != null && !busy.get()) applyFujiIspRegisters(cam);
            }
        });
    }

    private void selectFilmLook(int idx) {
        currentLook = idx;
        glView.setFilmLook(idx);
        savePrefs();
        refreshAllUi();
        applyFujiIspAsync();
    }

    private void selectIso(int idx) {
        isoIdx = idx;
        glView.setNightGain(ISO_NIGHT_GAIN[idx]);
        savePrefs();
        refreshAllUi();
        if (idx == 8) showToast("ISO 5000 · sensor maximum");
        else if (idx == 9) showToast("H10K · ISO 5000 + 1 EV push");
        else if (idx == 10) showToast("H20K · ISO 5000 + 2 EV push");
        final int ispdIso = ISO_ISPD_BOOST[idx];
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    Object p = cam.getParameters();
                    applyExposureParamsToObj(cam, p, currentMode == MODE_PHOTO && hiRes16Mp);
                    cam.setParameters(p);
                    if (ispdIso > 0) cam.setElectronicIsoValue(ispdIso);
                } catch (Throwable ignored) {}
            }
        });
    }

    private void selectWb(int idx) {
        wbIdx = idx;
        savePrefs();
        refreshAllUi();
        final String mode = WB_MODES[idx];
        final int k = WB_KELVINS[idx];
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    Object p = cam.getParameters();
                    cam.setParam(p, "whitebalance", mode);
                    if (k > 0) cam.setParam(p, "wb-k", k);
                    cam.setParameters(p);
                    applyFujiIspRegisters(cam, true);
                } catch (Throwable ignored) {}
            }
        });
    }

    private void selectAfMode(int idx) {
        afModeIdx = idx;
        savePrefs();
        refreshAllUi();
        showToast("Focus: " + AF_LABELS[idx]);
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    cam.stopContinuousAF();
                    cam.cancelAutoFocus();
                    Object p = cam.getParameters();
                    applyAfParamToObj(cam, p);
                    cam.setParameters(p);
                    engageContinuousAfIfEnabled(cam);
                } catch (Throwable ignored) {}
            }
        });
    }

    private void setEv(int target) {
        final int clamped = Math.max(-6, Math.min(6, target));
        if (clamped == currentEv) return;
        currentEv = clamped;
        uiHandler.post(new Runnable() { @Override public void run() { refreshAllUi(); } });
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try { Object p = cam.getParameters(); cam.setExposureCompensation(p, clamped); cam.setParameters(p); }
                catch (Throwable ignored) {}
            }
        });
    }

    // --- Prime Focal Stops ---

    private void jumpNextPrimeFocal() {
        int nextStep = PRIME_STEPS[0];
        for (int s : PRIME_STEPS) {
            if (s > currentZoomLevel) { nextStep = s; break; }
        }
        jumpToZoomStep(nextStep);
    }

    private void jumpToZoomStep(final int target) {
        int mm = Math.round(23f * ZOOM_RATIOS[target] / 100f);
        showToast(mm + " mm");
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    cam.setZoomStep(target);
                    updateZoomDisplay(target);
                    focusLockedRecently = false;
                    engageContinuousAfIfEnabled(cam);
                } catch (Throwable ignored) {}
            }
        });
    }

    // --- Tack-Sharp Autofocus ---

    private void triggerTouchFocus(final float nx, final float ny) {
        if (busy.get() || !focusBusy.compareAndSet(false, true)) return;
        hudView.setAfState(HudOverlayView.AF_FOCUSING, nx, ny);
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null) { focusBusy.set(false); return; }
                try {
                    cam.stopContinuousAF();
                    cam.cancelAutoFocus();
                    if (afModeIdx != 2 && afModeIdx != 3) cam.setTouchFocusArea(nx, ny);
                    final CountDownLatch latch = new CountDownLatch(1);
                    final AtomicBoolean okRef = new AtomicBoolean(false);
                    cam.autoFocus(new SecCameraBridge.AfListener() {
                        @Override public void onAutoFocus(boolean ok) { okRef.set(ok); latch.countDown(); }
                    });
                    latch.await(2500, TimeUnit.MILLISECONDS);
                    boolean locked = okRef.get();
                    hudView.setAfState(locked ? HudOverlayView.AF_LOCKED : HudOverlayView.AF_FAILED);
                    if (locked) {
                        focusLockedRecently = true;
                        focusLockUntilMs = System.currentTimeMillis() + 4000L;
                    }
                } catch (Throwable t) {
                    hudView.setAfState(HudOverlayView.AF_IDLE);
                } finally {
                    focusBusy.set(false);
                }
                uiHandler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (!focusBusy.get() && !busy.get() && System.currentTimeMillis() >= focusLockUntilMs) {
                            hudView.setAfState(HudOverlayView.AF_IDLE);
                            focusLockedRecently = false;
                            if (afModeIdx == 0) {
                                camExec.execute(new Runnable() {
                                    @Override public void run() {
                                        if (cam != null && !busy.get()) {
                                            try {
                                                Object p = cam.getParameters();
                                                cam.setParam(p, "focus-mode", "continuous");
                                                cam.setParameters(p);
                                                cam.startContinuousAF();
                                            } catch (Throwable ignored) {}
                                        }
                                    }
                                });
                            }
                        }
                    }
                }, 4100L);
            }
        });
    }

    // --- Continuous Two-Speed Optical Zoom ---

    private void updateContinuousZoomMotor() {
        String desired = "zoom-stop";
        if (teleFastHeld) desired = "optical-tele-start";
        else if (teleSlowHeld) desired = "slow-tele-start";
        else if (wideFastHeld) desired = "optical-wide-start";
        else if (wideSlowHeld) desired = "slow-wide-start";

        if (desired.equals(activeZoomAction)) return;
        activeZoomAction = desired;
        final String act = desired;

        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    cam.setZoomAction(act);
                    if ("zoom-stop".equals(act)) {
                        updateZoomDisplay(cam.getCurrentZoomLevel());
                        focusLockedRecently = false;
                        engageContinuousAfIfEnabled(cam);
                    }
                } catch (Throwable ignored) {}
            }
        });

        uiHandler.removeCallbacks(zoomPollTask);
        if (!"zoom-stop".equals(act)) uiHandler.postDelayed(zoomPollTask, 115L);
    }

    private void stopZoomImmediately() {
        teleSlowHeld = teleFastHeld = wideSlowHeld = wideFastHeld = false;
        updateContinuousZoomMotor();
    }

    private void updateZoomDisplay(int level) {
        final int clamped = Math.max(0, Math.min(ZOOM_RATIOS.length - 1, level));
        currentZoomLevel = clamped;
        final int mm = Math.round(23f * ZOOM_RATIOS[clamped] / 100f);
        uiHandler.post(new Runnable() {
            @Override public void run() { dockValFocal.setText(mm + "mm"); }
        });
    }

    // =========================================================================
    // SHUTTER DISPATCH: 16MP PHOTO, 1080p VIDEO, RAPID, 2X, SLIT-SCAN
    // =========================================================================

    private void onShutterPressed() {
        if (qOverlay.getVisibility() == View.VISIBLE) { toggleQMenu(false); return; }
        if (activeTray != TRAY_NONE) { closeTray(); return; }
        if (currentMode == MODE_VIDEO) {
            if (videoRecorder.isRecording()) stopVideoRecordingAsync();
            else startVideoRecordingAsync();
            return;
        }
        if (slitActive) { finishSlitScan(); return; }
        int delay = TIMER_SECS[timerIdx];
        if (delay > 0) runCountdownThenShoot(delay);
        else dispatchShoot();
    }

    private void runCountdownThenShoot(final int secs) {
        if (!busy.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    for (int s = secs; s >= 1; s--) {
                        hudView.setCenterCountdown(String.valueOf(s));
                        Thread.sleep(1000L);
                    }
                    hudView.setCenterCountdown(null);
                } catch (InterruptedException ignored) {}
                busy.set(false);
                uiHandler.post(new Runnable() { @Override public void run() { dispatchShoot(); } });
            }
        }).start();
    }

    private void dispatchShoot() {
        if (!isForeground || reviewLayer!=null || reviewRequested) return;
        if (currentMode == MODE_PHOTO) capturePhoto();
        else if (currentMode == MODE_RAPID) captureRapidSnap();
        else if (currentMode == MODE_DOUBLE) handleDoubleExposure();
        else if (currentMode == MODE_SLIT) startSlitScan();
    }

    // --- 1080p Barebones Video Recording ---

    private void startVideoRecordingAsync() {
        if (!busy.compareAndSet(false, true)) return;
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null) { busy.set(false); return; }
                try {
                    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                    File out = new File(dcimDir, "VID_" + ts + ".mp4");
                    boolean ok = videoRecorder.start(cam, out, 1920, 1080, 30, 14000000);
                    if (!ok) ok = videoRecorder.start(cam, out, 1280, 720, 30, 8000000);
                    if (ok) {
                        recStartMs = System.currentTimeMillis();
                        uiHandler.post(new Runnable() {
                            @Override public void run() {
                                recBanner.setText("● REC  00:00");
                                recBanner.setVisibility(View.VISIBLE);
                                updateShutterVisual();
                                updateDockTelemetry();
                                uiHandler.postDelayed(recTimerTask, 500L);
                            }
                        });
                    } else {
                        showToast("Video start failed");
                        configureAndStartPreview(cam);
                    }
                } catch (Throwable t) {
                    Log.e(TAG, "startVideo err", t);
                    showToast("Video error: " + t.getMessage());
                } finally {
                    busy.set(false);
                }
            }
        });
    }

    private void stopVideoRecordingAsync() {
        if (!busy.compareAndSet(false, true)) return;
        uiHandler.removeCallbacks(recTimerTask);
        camExec.execute(new Runnable() {
            @Override public void run() {
                File saved = null;
                try {
                    saved = videoRecorder.stop(MainActivity.this, cam);
                    if (cam != null) engageContinuousAfIfEnabled(cam);
                } catch (Throwable t) { Log.e(TAG, "stopVideo err", t); }
                finally { busy.set(false); }
                final File f = saved;
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        recBanner.setVisibility(View.GONE);
                        updateShutterVisual();
                        updateDockTelemetry();
                        if (f != null) {
                            ensureMonotonicNewest(f);
                            lastSavedPath = f.getAbsolutePath();
                            showToast(String.format(Locale.US, "VIDEO saved (%.1f MB)", f.length() / (1024f * 1024f)));
                            updateThumbFromFile(f);
                        } else {
                            showToast("Video discarded");
                        }
                    }
                });
            }
        });
    }

    private void stopVideoRecordingSync() {
        uiHandler.removeCallbacks(recTimerTask);
        final CountDownLatch done = new CountDownLatch(1);
        camExec.execute(new Runnable() {
            @Override public void run() {
                try { videoRecorder.stop(MainActivity.this, cam); } catch (Throwable ignored) {}
                done.countDown();
            }
        });
        try { done.await(3000, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
    }

    // --- 16MP Electronic Rolling Shutter Capture + Xenon Modes ---

    private File nextPhotoFile(int look,int grain,int tone,float gain) {
        String prefix=FilmLooks.needsCpuPass(look,grain,tone,gain)
                ? "IMG_"+FilmLooks.LOOK_NAMES[look].replace(".","").replace(" ","")+"_" : "IMG_";
        String stem=prefix+new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date());
        File file=new File(dcimDir,stem+".jpg");
        for (int i=1;file.exists() || file.getAbsolutePath().equals(pendingSavePath);i++)
            file=new File(dcimDir,stem+"_"+i+".jpg");
        return file;
    }

    private void capturePhoto() {
        if (!busy.compareAndSet(false, true)) return;
        final int shot=++shotId;
        awaitingPreview=true;
        thumbView.invalidate();
        reviewRequested=false;
        final long pressed=android.os.SystemClock.elapsedRealtime();
        final boolean use16Mp = hiRes16Mp;
        final boolean useSteady = (steadyMode == 1) || (steadyMode == 0 && currentZoomLevel >= 7);
        final long steadyBudget=GyroSteadyTrigger.budgetMs(currentZoomLevel);
        final int xMode = xenonMode;
        final int look = currentLook;
        final int grain = grainLevel;
        final int tone = toneIdx;
        final int tint = bwTint;
        final int lockedTvIdx = tvIdx;
        final int lockedIsoIdx = isoIdx;
        final int lockedMinTvIdx = minTvIdx;
        final int lockedMaxIso = MAX_ISO_VALS[maxAutoIsoIdx];
        final int lockedIspdIso = ISO_ISPD_BOOST[lockedIsoIdx];
        final float lockedNightGain = ISO_NIGHT_GAIN[lockedIsoIdx];
        final int lockedExifIso = ISO_EXIF_OVERRIDE[lockedIsoIdx];
        final boolean prepareEarly=use16Mp && xMode==0 && FilmLooks.needsCpuPass(look,grain,tone,lockedNightGain);
        if (prepareEarly) {
            try { procExec.execute(ImageProcessor.PREPARE_SAVE); }
            catch (RuntimeException ignored) { /* Save path can initialize lazily. */ }
        }

        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null) { busy.set(false); failedShot(shot,null); return; }
                boolean holderNotSubmitted=true;
                try {
                    final long entered=android.os.SystemClock.elapsedRealtime();
                    GyroSteadyTrigger.Result steadyRes = null;
                    if (useSteady && gyroTrigger.isAvailable()) {
                        steadyRes = gyroTrigger.waitForSteadyValley(0.85f, steadyBudget);
                    }

                    final long focusStart=android.os.SystemClock.elapsedRealtime();
                    if (afModeIdx == 1 && !focusLockedRecently) {
                        hudView.setAfState(HudOverlayView.AF_FOCUSING, 0.5f, 0.5f);
                        final CountDownLatch afL = new CountDownLatch(1);
                        cam.autoFocus(new SecCameraBridge.AfListener() {
                            @Override public void onAutoFocus(boolean ok) {
                                hudView.setAfState(ok ? HudOverlayView.AF_LOCKED : HudOverlayView.AF_FAILED);
                                afL.countDown();
                            }
                        });
                        afL.await(1500, TimeUnit.MILLISECONDS);
                    }

                    try { cam.setPreviewCallbackWithBuffer(null); } catch (Throwable ignored) {}

                    final long configuredAt=android.os.SystemClock.elapsedRealtime();
                    long t0 = System.currentTimeMillis();
                    boolean manualOverrideUsed = false;
                    int overrideDenom = 0;
                    int overrideDispIso = 0;
                    boolean antiBlurUsed = false;
                    float effNightGain = lockedNightGain;
                    int effExifIso = lockedExifIso;

                    final File out;
                    final SecCameraBridge.JpegListener early;
                    if (use16Mp) {
                        int customIspdDenom = (lockedTvIdx > 0 && lockedTvIdx < TV_ISPD_DENOM.length)
                                ? TV_ISPD_DENOM[lockedTvIdx] : 0;

                        if (lockedTvIdx > 0 && isoIdx == 0) {
                            try {
                                Object p = cam.getParameters();
                                applyExposureParamsToObj(cam, p, true);
                                cam.setParameters(p);
                            } catch (Throwable ignored) {}
                        }

                        // v8.5 VERIFIED 2-STEP M-MODE ENGINE:
                        // (1) Anti-Blur Auto-ISO Minimum Shutter (prioritizes high ISO up to MAX ISO over slow blurry Tv)
                        // (2) Bright-Sun Overdrive (up to 1/8000s + ISO 50) & Daylight Leaf-Tail Calibration
                        if (lockedTvIdx == 0 && xMode == 0) {
                            double meteredSec = parseShutterSeconds(liveShutter);
                            int meteredDenom = (meteredSec > 0 && meteredSec < 0.99) ? (int) Math.round(1.0 / meteredSec) : 0;
                            int realZoom = cam.getCurrentZoomLevel();
                            int zIdx = Math.max(0, Math.min(WIDE_OPEN_F.length - 1, realZoom));
                            float realF = WIDE_OPEN_F[zIdx];
                            int minDenom = (lockedIsoIdx == 0) ? computeEffectiveMinDenom(lockedMinTvIdx, realZoom) : 0;

                            if (minDenom > 0 && meteredSec > 0 && (1.0 / meteredSec) < minDenom * 0.92) {
                                // ANTI-BLUR AUTO-ISO MIN SHUTTER TRIGGERED!
                                try {
                                    int[] plan = computeAutoIsoFloorPlan(meteredSec, liveAutoIso, minDenom, lockedMaxIso);
                                    int fDenom = plan[0];
                                    int dIso = plan[1];
                                    int exifOv = plan[2];
                                    int ispdIsoOv = plan[3];
                                    String halIsoStr = (dIso >= 3200) ? "3200" : String.valueOf(dIso);
                                    cam.lockExactManualExposure(denomToHalShutterIdx(fDenom), fDenom, halIsoStr, ispdIsoOv);
                                    Thread.sleep(75L);
                                    manualOverrideUsed = true;
                                    antiBlurUsed = true;
                                    overrideDenom = fDenom;
                                    overrideDispIso = (exifOv >= 10000) ? 10000 : dIso;
                                    if (exifOv >= 10000) {
                                        effNightGain = 1.65f;
                                        effExifIso = 10000;
                                    }
                                } catch (Throwable t) {
                                    Log.w(TAG, "Auto-ISO Min-Tv fallback to Av", t);
                                }
                            } else if (meteredDenom >= 100) {
                                // DAYLIGHT LEAF-TAIL CALIBRATION + BRIGHT-SUN OVERDRIVE
                                float irisExcess = (meteredDenom >= 1800 && liveFNum > realF + 0.6f)
                                        ? (liveFNum / realF) * (liveFNum / realF) : 1.0f;
                                float leafComp = 1.0f;
                                if (meteredDenom >= 500) leafComp = 2.0f;
                                else if (meteredDenom >= 200) leafComp = 1.6f;
                                else if (meteredDenom >= 100) leafComp = 1.25f;
                                try {
                                    int targetDenom = Math.round((meteredDenom * irisExcess) / leafComp);
                                    int baseIso = (lockedIsoIdx == 0)
                                            ? Integer.parseInt(nearestIsoStr(liveAutoIso))
                                            : Integer.parseInt(ISO_HAL_VALS[lockedIsoIdx]);
                                    if (lockedIsoIdx == 0 && targetDenom > 2000 && baseIso > 100) {
                                        targetDenom = Math.round(targetDenom * 100f / baseIso);
                                        baseIso = 100;
                                    }
                                    if (lockedIsoIdx == 0 && targetDenom > 8000) {
                                        baseIso = 50;
                                        targetDenom = targetDenom / 2;
                                    }
                                    int odDenom = Math.max(30, Math.min(8000, targetDenom));
                                    cam.lockExactManualExposure(denomToHalShutterIdx(odDenom), odDenom,
                                            String.valueOf(baseIso), lockedIspdIso);
                                    Thread.sleep(75L);
                                    manualOverrideUsed = true;
                                    overrideDenom = odDenom;
                                } catch (Throwable t) {
                                    Log.w(TAG, "Leaf-tail cal fallback to Av", t);
                                }
                            }
                        } else if (customIspdDenom > 0) {
                            cam.setElectronicShutterDenominator(customIspdDenom);
                        }
                        if (!manualOverrideUsed && lockedIspdIso > 0) {
                            cam.setElectronicIsoValue(lockedIspdIso);
                        }
                        // Only writes ISPD if Fuji recipe actually changed (all 11 regs verified persistent across captures!)
                        applyFujiIspRegisters(cam, false);

                        // Establish a single identity for both callbacks before
                        // the shutter pulse. Only the JPEG is ever saved.
                        final float previewGain=effNightGain;
                        out=nextPhotoFile(look,grain,tone,previewGain);
                        early=(xMode!=0 || ParallelJpeg.headroom()<64) ? null : new SecCameraBridge.JpegListener() {
                            public void onJpeg(byte[] data) {
                                if (shotId!=shot || !awaitingPreview) return;
                                final long arrived=android.os.SystemClock.elapsedRealtime();
                                try {
                                    ImageProcessor.earlyPreview(data,look,grain,tone,previewGain,tint,new ImageProcessor.Preview() {
                                        public void ready(Bitmap b) {
                                            publishPreview(shot,out.getAbsolutePath(),b,pressed,arrived,true);
                                        }
                                    });
                                } catch (Throwable ignored) { /* Use the normal JPEG callback. */ }
                            }
                        };
                        // IRONCLAD ROLLING SHUTTER GUARD:
                        boolean skipRollingForFlash = (xMode == 1 && cam.getXenonPopUpState() > 0);
                        if (skipRollingForFlash) {
                            applyXenonIspRegisters(cam, true);
                        } else {
                            if (xMode == 2) applyXenonIspRegisters(cam, true);
                            cam.enableRollingShutterForNextShot();
                        }
                    } else {
                        out=nextPhotoFile(look,grain,tone,effNightGain);
                        early=null;
                        cam.enableRollingShutterForNextShot();
                        cam.recordingTakePicture();
                    }
                    hudView.triggerShutterFlash();

                    final byte[][] holder = new byte[1][];
                    final CountDownLatch latch = new CountDownLatch(1);
                    final long fire=android.os.SystemClock.elapsedRealtime();
                    final long[] delivered=new long[1];
                    cam.takePicture(early,new SecCameraBridge.JpegListener() {
                        @Override public void onJpeg(byte[] data) {
                            delivered[0]=android.os.SystemClock.elapsedRealtime();
                            holder[0] = data;
                            latch.countDown();
                        }
                    });
                    final long returned=android.os.SystemClock.elapsedRealtime();
                    if (use16Mp && xMode == 2) {
                        new Thread(new Runnable() {
                            @Override public void run() {
                                try {
                                    Thread.sleep(160L);
                                    if (cam != null) cam.pulseXenonManualFire();
                                } catch (Throwable ignored) {}
                            }
                        }).start();
                    }

                    if (!prepareEarly && use16Mp && xMode==0 && FilmLooks.needsCpuPass(look,grain,tone,effNightGain)) {
                        try { procExec.execute(ImageProcessor.PREPARE_SAVE); }
                        catch (RuntimeException ignored) { /* Save path can initialize lazily. */ }
                    }
                    long timeoutMs = (use16Mp && lockedTvIdx >= 12) ? 24000L : 8000L;
                    latch.await(timeoutMs, TimeUnit.MILLISECONDS);
                    final long dt = System.currentTimeMillis() - t0;

                    Log.i("ECamReview","preCaptureMs="+(android.os.SystemClock.elapsedRealtime()-pressed-dt)+" captureMs="+dt);
                    final byte[] jpeg = holder[0];
                    if (jpeg!=null) Log.i("ECamReview","queueMs="+(entered-pressed)+" steadyBudgetMs="+(useSteady ? steadyBudget : 0)+" steadyMs="+(focusStart-entered)
                            +" afMs="+(configuredAt-focusStart)+" setupMs="+(fire-configuredAt)
                            +" callMs="+(returned-fire)+" commandToJpegMs="+(delivered[0]-fire)
                            +" shutterToJpegMs="+(delivered[0]-pressed));
                    if (jpeg == null || jpeg.length == 0) {
                        failedShot(shot,null);
                        showToast("Capture timed out · try again");
                    } else {
                        final GyroSteadyTrigger.Result sRes = steadyRes;
                        final String expTag;
                        if (antiBlurUsed) {
                            expTag = " 1/" + overrideDenom + " ISO" + (overrideDispIso >= 10000 ? " H10K" : overrideDispIso);
                        } else if (manualOverrideUsed && overrideDenom > 2000) {
                            expTag = " SUN 1/" + overrideDenom;
                        } else if (manualOverrideUsed) {
                            expTag = " 1/" + overrideDenom;
                        } else if (lockedIspdIso > 0) {
                            expTag = " " + ISO_VALS[lockedIsoIdx];
                        } else {
                            expTag = "";
                        }
                        final float finalNightGain = effNightGain;
                        final int finalExifIso = effExifIso;
                        final boolean graded = FilmLooks.needsCpuPass(look, grain, tone, finalNightGain);
                        final String path=out.getAbsolutePath();
                        final long received=android.os.SystemClock.elapsedRealtime();
                        Log.i("ECamReview","jpegReadyMs="+(received-pressed));
                        // Register pending save BEFORE corner thumbnail appears so tapping Playback NEVER opens #2!
                        uiHandler.post(new Runnable() {
                            public void run() { if (shotId==shot) pendingSavePath=path; }
                        });
                        procExec.execute(new Runnable() {
                            @Override public void run() {
                                try {
                                    ImageProcessor.Preview corner=new ImageProcessor.Preview() {
                                        @Override public void ready(Bitmap b) {
                                            publishPreview(shot,path,b,pressed,received,false);
                                        }
                                    };
                                    // Halation maps are derived from the JPEG preview in the
                                    // original encoder. Keep that path byte-for-byte identical.
                                    if (graded && !FilmLooks.hasHalation(look) && earlyShot==shot) corner=null;
                                    long tp0 = System.currentTimeMillis();
                                    boolean ok = ImageProcessor.processJpegBytesFast(
                                            MainActivity.this, jpeg, out, look, grain, tone, finalNightGain, finalExifIso,
                                            null, true, true, corner, true, tint,new Runnable() {
                                                public void run() {
                                                    uiHandler.post(new Runnable() {
                                                        public void run() {
                                                            if (shotId==shot && review!=null && reopening==null)
                                                                review.onJpegPublished(path);
                                                        }
                                                    });
                                                }
                                            });
                                    if (!ok) ImageProcessor.saveJpeg(MainActivity.this, out, jpeg);
                                    long procMs = System.currentTimeMillis() - tp0;

                                    ensureMonotonicNewest(out);
                                    lastSavedPath=path;
                                    Log.i("ECamReview","savedMs="+(android.os.SystemClock.elapsedRealtime()-received));
                                    uiHandler.post(new Runnable() {
                                        public void run() {
                                            if (shotId==shot) {
                                                pendingSavePath=null;
                                                if (awaitingPreview) {
                                                    awaitingPreview=false;
                                                    thumbView.invalidate();
                                                    loadLatestThumbnailAsync();
                                                    openRequestedReview();
                                                }
                                            }
                                            if (pendingSaveListener!=null) pendingSaveListener.run();
                                        }
                                    });
                                    String resTag = (use16Mp ? "16MP" : "4MP") + expTag;
                                    String steadyTag = (sRes != null && sRes.waitMs > 0)
                                            ? String.format(Locale.US, " • %.1f→%.1f°/s", sRes.startDegPerSec, sRes.fireDegPerSec)
                                            : "";
                                    String timeTag = graded
                                            ? String.format(Locale.US, " (%.1fs+%.1fs)", dt / 1000f, procMs / 1000f)
                                            : (" (" + dt + "ms)");
                                    if (graded && ok && earlyShot!=shot) upgradeReview(out,shot);
                                    showToast(resTag + " " + FilmLooks.LOOK_NAMES[look] + timeTag + steadyTag);
                                } catch (Throwable t) {
                                    Log.e(TAG, "save jpeg err", t);
                                    failedShot(shot,path);
                                }
                            }
                        });
                        holderNotSubmitted=false;
                    }
                    // Restart the viewfinder concurrently with the independent
                    // JPEG save. Keep all HAL operations on camExec in order.
                    if (manualOverrideUsed) {
                        try {
                            Object pr = cam.getParameters();
                            applyExposureParamsToObj(cam, pr, true);
                            cam.setParameters(pr);
                        } catch (Throwable ignored) {}
                    }
                    if (hudView.showsGuide(HudOverlayView.GUIDE_HIST)) {
                        attachPreviewBuffers(cam);
                    }
                    cam.startPreview();
                    if (use16Mp && lockedIspdIso > 0) cam.setElectronicIsoValue(lockedIspdIso);
                    focusLockedRecently = false;
                    hudView.setAfState(HudOverlayView.AF_IDLE);
                    engageContinuousAfIfEnabled(cam);
                    if (xMode > 0 && use16Mp) applyXenonIspRegisters(cam, true);

                } catch (Throwable t) {
                    Log.e(TAG, "capturePhoto err", t);
                    if (holderNotSubmitted) failedShot(shot,null);
                    try { if (cam != null) { attachPreviewBuffers(cam); cam.startPreview(); } } catch (Throwable ignored) {}
                } finally {
                    busy.set(false);
                }
            }
        });
    }

    // --- RAPID, 2X Double Exposure, Ultra-Fine 60fps Slit-Scan ---

    private byte[] grabLiveNv21Copy() {
        synchronized (frameLock) {
            if (latestNv21 == null) return null;
            byte[] copy = new byte[latestNv21.length];
            System.arraycopy(latestNv21, 0, copy, 0, latestNv21.length);
            return copy;
        }
    }

    private void captureRapidSnap() {
        final long t0 = System.currentTimeMillis();
        final byte[] nv21 = grabLiveNv21Copy();
        if (nv21 == null) return;
        final int w = curPrevW, h = curPrevH, look = currentLook, grain = grainLevel, tone = toneIdx, tint = bwTint;
        hudView.triggerShutterFlash();
        final long dt = System.currentTimeMillis() - t0;
        final String ts = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        procExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    Bitmap bmp = FilmLooks.nv21ToBitmap(nv21, w, h, look, grain, tone, tint);
                    File out = new File(dcimDir, "RAPID_" + ts + ".jpg");
                    ImageProcessor.saveBitmap(MainActivity.this, out, bmp, 95);
                    ImageProcessor.saveThumbPreviewFromBitmap(out, bmp);
                    bmp.recycle();
                    onPhotoSaved(out, "RAPID " + FilmLooks.LOOK_NAMES[look] + " (" + dt + "ms)");
                } catch (Throwable t) { Log.e(TAG, "rapid err", t); }
            }
        });
    }

    private void handleDoubleExposure() {
        final byte[] nv21 = grabLiveNv21Copy();
        if (nv21 == null) return;
        final int w = curPrevW, h = curPrevH;
        hudView.triggerShutterFlash();
        if (doubleExpFirst == null) {
            Bitmap f1 = FilmLooks.nv21ToBitmap(nv21, w, h, currentLook, grainLevel, toneIdx, bwTint);
            doubleExpFirst = f1;
            hudView.setGhostOverlay(f1, 115);
            updateShutterVisual();
            showToast("First frame set · shoot the second");
        } else {
            final Bitmap f1 = doubleExpFirst;
            doubleExpFirst = null;
            hudView.setGhostOverlay(null, 0);
            updateShutterVisual();
            final int look = currentLook, grain = grainLevel, tone = toneIdx;
            procExec.execute(new Runnable() {
                @Override public void run() {
                    try {
                        Bitmap f2 = FilmLooks.nv21ToBitmap(nv21, w, h, FilmLooks.LOOK_STD, 0, 1);
                        Bitmap blended = FilmLooks.blendDoubleExposure(f1, f2, look, grain, tone);
                        f1.recycle(); f2.recycle();
                        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                        File out = new File(dcimDir, "DOUBLE_" + ts + ".jpg");
                        ImageProcessor.saveBitmap(MainActivity.this, out, blended, 95);
                        ImageProcessor.saveThumbPreviewFromBitmap(out, blended);
                        blended.recycle();
                        onPhotoSaved(out, "2X Double Exposure saved");
                    } catch (Throwable t) { Log.e(TAG, "2x err", t); }
                }
            });
        }
    }

    private void startSlitScan() {
        slitPixels = new int[curPrevW * curPrevH];
        slitBitmap = Bitmap.createBitmap(curPrevW, curPrevH, Bitmap.Config.ARGB_8888);
        slitPos = 0;
        slitActive = true;
        updateShutterVisual();
        showToast("Scanning · press the shutter to finish");
    }

    private void processSlitFrame(byte[] nv21) {
        if (!slitActive || slitPixels == null) return;
        int w = curPrevW, h = curPrevH, frameSize = w * h;
        if (!slitVertical) {
            int endX = Math.min(w, slitPos + 3);
            for (int y = 0; y < h; y++) {
                int rowOff = y * w, uvpRow = frameSize + (y >> 1) * w;
                for (int x = slitPos; x < endX; x++) {
                    slitPixels[rowOff + x] = yuvPixel(nv21, rowOff + x, uvpRow + (x & ~1));
                }
            }
            slitBitmap.setPixels(slitPixels, slitPos, w, slitPos, 0, endX - slitPos, h);
            slitPos = endX;
            hudView.setLiveSlit(slitBitmap, (float) slitPos / w, false);
            if (slitPos >= w) finishSlitScan();
        } else {
            int endY = Math.min(h, slitPos + 2);
            for (int y = slitPos; y < endY; y++) {
                int rowOff = y * w, uvpRow = frameSize + (y >> 1) * w;
                for (int x = 0; x < w; x++) {
                    slitPixels[rowOff + x] = yuvPixel(nv21, rowOff + x, uvpRow + (x & ~1));
                }
            }
            slitBitmap.setPixels(slitPixels, slitPos * w, w, 0, slitPos, w, endY - slitPos);
            slitPos = endY;
            hudView.setLiveSlit(slitBitmap, (float) slitPos / h, true);
            if (slitPos >= h) finishSlitScan();
        }
    }

    private static int yuvPixel(byte[] nv21, int yIdx, int uvIdx) {
        int yy = (0xff & nv21[yIdx]) - 16; if (yy < 0) yy = 0;
        int v = (0xff & nv21[uvIdx]) - 128;
        int u = (0xff & nv21[uvIdx + 1]) - 128;
        int y1192 = 1192 * yy;
        int r = y1192 + 1634 * v, g = y1192 - 833 * v - 400 * u, b = y1192 + 2066 * u;
        if (r < 0) r = 0; else if (r > 262143) r = 262143;
        if (g < 0) g = 0; else if (g > 262143) g = 262143;
        if (b < 0) b = 0; else if (b > 262143) b = 262143;
        return 0xff000000 | ((r << 6) & 0xff0000) | ((g >> 2) & 0xff00) | ((b >> 10) & 0xff);
    }

    private void finishSlitScan() {
        if (!slitActive) return;
        slitActive = false;
        final int[] px = slitPixels;
        final Bitmap bmpRef = slitBitmap;
        final int w = curPrevW, h = curPrevH, look = currentLook, grain = grainLevel, tone = toneIdx, tint = bwTint;
        slitPixels = null; slitBitmap = null;
        hudView.setLiveSlit(null, -1f, false);
        uiHandler.post(new Runnable() { @Override public void run() { updateShutterVisual(); } });
        showToast("Saving slit-scan…");
        procExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (px != null) {
                        Bitmap outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                        Bitmap hm = null;
                        if (FilmLooks.hasHalation(look)) {
                            outBmp.setPixels(px, 0, w, 0, 0, w, h);
                            hm = FilmLooks.buildHalationMap(outBmp, look);
                        }
                        if (FilmLooks.needsCpuPass(look, grain, tone, 1.0f)) {
                            FilmLooks.applyRecipeBand(px, w, h, 0, look, grain, tone, null, 256, tint);
                        }
                        outBmp.setPixels(px, 0, w, 0, 0, w, h);
                        if (hm != null) {
                            FilmLooks.applyHalationToBitmap(outBmp, 0, h, hm);
                            hm.recycle();
                        }
                        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                        File out = new File(dcimDir, "SLIT_" + ts + ".jpg");
                        ImageProcessor.saveBitmap(MainActivity.this, out, outBmp, 95);
                        ImageProcessor.saveThumbPreviewFromBitmap(out, outBmp);
                        outBmp.recycle();
                        onPhotoSaved(out, "SLIT-SCAN saved");
                    }
                    if (bmpRef != null) bmpRef.recycle();
                } catch (Throwable t) { Log.e(TAG, "slit save err", t); }
            }
        });
    }

    // --- Thumbnail, Playback, Default Camera Switch & Wi-Fi ADB ---

    private void loadLatestThumbnailAsync() {
        procExec.execute(new Runnable() {
            @Override public void run() {
                java.util.List<File> list=MediaIndex.scan();
                if (!list.isEmpty()) updateThumbFromFile(list.get(0));
                else uiHandler.post(new Runnable() {
                    public void run() {
                        if (!awaitingPreview && pendingSavePath==null) {
                            lastSavedPath=null;
                            recent=null;
                            thumbView.setThumb(null,false);
                        }
                    }
                });
            }
        });
    }

    private void ensureMonotonicNewest(File f) {
        try {
            if (f == null || !f.exists()) return;
            File[] list = dcimDir.listFiles();
            if (list == null) return;
            long maxOther = 0L;
            String selfPath = f.getAbsolutePath();
            for (File o : list) {
                if (o.isFile() && !o.getAbsolutePath().equals(selfPath)) {
                    long m = o.lastModified();
                    if (m > maxOther) maxOther = m;
                }
            }
            // If battery pull reset the camera RTC clock (e.g. back to 2012), bump lastModified
            // strictly past the newest existing file so this photo ALWAYS appears #1 in gallery!
            if (f.lastModified() <= maxOther) {
                f.setLastModified(maxOther + 1000L);
            }
        } catch (Throwable ignored) {}
    }

    private void onPhotoSaved(final File f, final String msg) {
        ensureMonotonicNewest(f);
        if (f != null) lastSavedPath = f.getAbsolutePath();
        showToast(msg);
        updateThumbFromFile(f);
    }

    private void updateThumbFromFile(final File f) {
        try {
            if (f != null) {
                File prev = (lastSavedPath != null) ? new File(lastSavedPath) : null;
                if (prev == null || !prev.exists() || f.lastModified() >= prev.lastModified()) {
                    lastSavedPath = f.getAbsolutePath();
                }
            }
            final boolean isVid = f.getName().toLowerCase(Locale.US).endsWith(".mp4");
            final Bitmap thumb;
            if (isVid) {
                thumb = ThumbnailUtils.createVideoThumbnail(f.getAbsolutePath(), MediaStore.Images.Thumbnails.MICRO_KIND);
            } else {
                // Fast <5ms boot thumbnail via .thumbs/ sidecar cache (falls back to inSampleSize=16 RGB_565)
                File tf = ImageProcessor.getThumbCacheFile(f);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                if (tf != null && tf.exists()) {
                    o.inSampleSize = 1;
                    thumb = BitmapFactory.decodeFile(tf.getAbsolutePath(), o);
                } else {
                    o.inSampleSize = 16;
                    thumb = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                }
            }
            if (thumb != null) {
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (awaitingPreview || pendingSavePath!=null || !f.getAbsolutePath().equals(lastSavedPath)) {
                            thumb.recycle();
                            return;
                        }
                        remember(f.getAbsolutePath(),thumb);
                        thumbView.setThumb(thumb,isVid);
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private static boolean remember(String path, Bitmap b) {
        try {
            Bitmap copy=b.copy(Bitmap.Config.RGB_565,false);
            if (copy!=null) { recent=new ReviewImage(path,copy); return true; }
        } catch (OutOfMemoryError ignored) { /* Viewer can still use the sidecar. */ }
        return false;
    }

    // Keep the 640px graded sidecar ready for a later tap without decoding
    // the whole JPEG or replacing a newer photo.
    private void upgradeReview(final File file,final int shot) {
        try {
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inPreferredConfig=Bitmap.Config.RGB_565;
            final Bitmap b=BitmapFactory.decodeFile(ImageProcessor.getThumbCacheFile(file).getPath(),opts);
            if (b!=null) uiHandler.post(new Runnable() {
                public void run() {
                    String path=file.getAbsolutePath();
                    if (shot==shotId && path.equals(lastSavedPath)) recent=new ReviewImage(path,b);
                    else b.recycle();
                }
            });
        } catch (Throwable ignored) { /* Initial preview remains usable. */ }
    }

    private void publishPreview(final int shot,final String path,final Bitmap b,
                                final long pressed,final long received,final boolean early) {
        if (b==null) return;
        if (!uiHandler.post(new Runnable() {
            public void run() {
                if (shot!=shotId || !awaitingPreview) { b.recycle(); return; }
                Bitmap corner=b;
                if (early) {
                    // Keep the full-color postview for the viewer. Only the small
                    // corner copy is owned and recycled by RoundedThumbView.
                    try { corner=Bitmap.createScaledBitmap(b,144,108,true); }
                    catch (OutOfMemoryError err) { b.recycle(); return; }
                    if (corner==null || corner==b) { b.recycle(); return; }
                    recent=new ReviewImage(path,b);
                } else remember(path,b);
                pendingSavePath=path;
                thumbView.setThumb(corner,false);
                awaitingPreview=false;
                if (early) earlyShot=shot;
                long now=android.os.SystemClock.elapsedRealtime();
                Log.i("ECamReview","cornerFromShutterMs="+(now-pressed)
                        +(early ? " postviewMs="+(received-pressed)+" convertMs=" : " cornerFromJpegMs=")
                        +(now-received)+" width="+b.getWidth());
                openRequestedReview();
            }
        })) b.recycle();
    }

    private void failedShot(final int shot,final String path) {
        uiHandler.post(new Runnable() {
            public void run() {
                if (shot!=shotId) return;
                awaitingPreview=false;
                thumbView.invalidate();
                reviewRequested=false;
                hideCaptureView();
                pendingSavePath=null;
                if (path!=null || earlyShot==shot) {
                    recent=null;
                    thumbView.setThumb(null,false);
                    if (reviewLayer!=null) android.widget.Toast.makeText(MainActivity.this,
                            "Photo could not be saved",android.widget.Toast.LENGTH_LONG).show();
                    if (pendingSaveListener!=null) pendingSaveListener.run();
                    loadLatestThumbnailAsync();
                    showToast("Could not save photo");
                }
            }
        });
    }

    // Before Samsung delivers a captured frame, reveal the same viewfinder
    // surface under the controls. This stage owns no saved file or bitmap.
    private void buildCaptureView() {
        FrameLayout stage=captureView=new FrameLayout(this) {
            long lastTap=-1;
            @Override protected void dispatchDraw(Canvas canvas) {
                super.dispatchDraw(canvas);
                if (lastTap!=reviewTap) {
                    lastTap=reviewTap;
                    Log.i("ECamReview","viewfinderStageMs="+(android.os.SystemClock.elapsedRealtime()-reviewTap));
                }
            }
        };
        stage.setClickable(true);
        TextView back=new TextView(this);
        back.setText("◀ SHOOT");
        back.setGravity(Gravity.CENTER);
        back.setTextColor(Color.WHITE);
        back.setTextSize(13f);
        back.setTypeface(Typeface.DEFAULT_BOLD);
        back.setBackgroundDrawable(makeGlassPill(22,false));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { cancelReviewRequest(); }
        });
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(146,56,Gravity.TOP|Gravity.LEFT);
        lp.leftMargin=28; lp.topMargin=20;
        stage.addView(back,lp);
        TextView status=new TextView(this) {
            final Paint arc=new Paint(Paint.ANTI_ALIAS_FLAG);
            final RectF ring=new RectF();
            {
                arc.setStrokeWidth(3.5f);
                arc.setStyle(Paint.Style.STROKE);
                arc.setStrokeCap(Paint.Cap.ROUND);
            }
            @Override protected void onDraw(Canvas c) {
                super.onDraw(c);
                float mid=getHeight()/2f;
                ring.set(19,mid-10,39,mid+10);
                arc.setColor(0x55ffffff);
                c.drawOval(ring,arc);
                arc.setColor(AMBER);
                c.drawArc(ring,(android.os.SystemClock.elapsedRealtime()%1000L)*0.36f,108,false,arc);
                if (isShown()) postInvalidateDelayed(40);
            }
        };
        status.setText("Capturing…");
        status.setTextColor(Color.WHITE);
        status.setTextSize(14f);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setBackgroundDrawable(makeGlassPill(26,false));
        status.setPadding(52,10,24,10);
        lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin=26;
        stage.addView(status,lp);
        stage.setVisibility(View.INVISIBLE);
        cameraRoot.addView(stage,new FrameLayout.LayoutParams(-1,-1));
    }

    private void showCaptureView() {
        if (currentMode!=MODE_PHOTO) return;
        shootingControls.setVisibility(View.INVISIBLE);
        glView.setRightInset(0);
        captureView.setVisibility(View.VISIBLE);
    }

    private void hideCaptureView() {
        if (captureView==null || captureView.getVisibility()!=View.VISIBLE) return;
        captureView.setVisibility(View.INVISIBLE);
        glView.setRightInset(hudView.getInfoLevel()==HudOverlayView.INFO_PURE ? 0 : RIGHT_RAIL_W);
        shootingControls.setVisibility(View.VISIBLE);
    }

    private void cancelReviewRequest() {
        reviewRequested=false;
        hideCaptureView();
        thumbView.invalidate();
    }

    private void openPlayback() {
        if (reviewLayer!=null || reviewRequested || !isForeground) return;
        if (videoRecorder.isRecording()) {
            stopVideoRecordingSync();
        }
        reviewTap=android.os.SystemClock.elapsedRealtime();
        reviewRequested=true;
        if (awaitingPreview) { stopZoomImmediately(); thumbView.invalidate(); showCaptureView(); }
        openRequestedReview();
    }

    private void openRequestedReview() {
        if (!reviewRequested || awaitingPreview || !isForeground) return;
        hideCaptureView();
        reviewRequested=false;
        final String path=pendingSavePath!=null ? pendingSavePath : lastSavedPath;
        if (currentMode!=MODE_PHOTO) {
            Intent it=new Intent(this,PlaybackActivity.class);
            if (path!=null) it.putExtra("start_path",path);
            startActivity(it);
            return;
        }
        stopZoomImmediately();
        final long start=android.os.SystemClock.elapsedRealtime();
        final FrameLayout layer=reviewLayer=new FrameLayout(this);
        // Fire and forget. Gallery startup and JPEG publishing have no
        // dependency on the end of the lens movement.
        releaseForReview();
        layer.setClickable(true);
        layer.setBackgroundColor(Color.BLACK);
        final Bitmap photo=reviewBitmap(path);
        final Runnable controls=new Runnable() {
            public void run() {
                if (layer!=reviewLayer || reopening!=null) return;
                review=new PlaybackPanel(MainActivity.this,new Runnable() {
                    public void run() { returnToShoot(); }
                },reviewTap);
                View panel=review.open(path);
                layer.removeAllViews();
                layer.addView(panel,new FrameLayout.LayoutParams(-1,-1));
            }
        };
        // Present the matching RAM image before inflating tools or reading DCIM.
        if (photo!=null && !photo.isRecycled()) {
            android.widget.ImageView immediate=new android.widget.ImageView(this) {
                boolean first=true;
                @Override protected void onDraw(Canvas canvas) {
                    super.onDraw(canvas);
                    if (first) {
                        first=false;
                        long now=android.os.SystemClock.elapsedRealtime();
                        Log.i("ECamReview","firstDrawMs="+(now-reviewTap)+" readyToDrawMs="+(now-start)
                                +" width="+photo.getWidth()+" pending="+(pendingSavePath!=null));
                        post(controls);
                    }
                }
            };
            immediate.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            immediate.setImageBitmap(photo);
            layer.addView(immediate,new FrameLayout.LayoutParams(-1,-1));
        } else controls.run();
        cameraRoot.addView(layer,new FrameLayout.LayoutParams(-1,-1));
    }

    // Leave the photo visible until the live view is actually drawing again.
    private final class ReturnToShoot implements Runnable {
        final long start=android.os.SystemClock.elapsedRealtime();
        final FrameLayout shield=new FrameLayout(MainActivity.this);
        long elapsed() { return android.os.SystemClock.elapsedRealtime()-start; }

        public void run() {
            if (reopening!=this || !resumed) return;
            Log.i("ECamReview","liveFrameMs="+elapsed());
            removeReview();
            hudView.setAfState(HudOverlayView.AF_IDLE);
            wakeFromEcoIdle();
            syncLevelSensor();
            loadLatestThumbnailAsync();
        }

        final Runnable failed=new Runnable() {
            public void run() {
                if (reopening!=ReturnToShoot.this || !resumed) return;
                Log.w("ECamReview","Preview unavailable after "+elapsed()+"ms");
                reopening=null;
                glView.afterNextFrame(null);
                uiHandler.removeCallbacks(this);
                gyroTrigger.stop();
                syncLevelSensor();
                camExec.execute(new Runnable() {
                    public void run() { releaseCameraOnWorker(); }
                });
                reviewLayer.removeView(shield);
                android.widget.Toast.makeText(MainActivity.this,
                        "Camera unavailable. Tap SHOOT to retry.",android.widget.Toast.LENGTH_SHORT).show();
            }
        };
    }

    private void returnToShoot() {
        if (!resumed || reviewLayer==null || reopening!=null) return;
        final ReturnToShoot r=new ReturnToShoot();
        reopening=r;
        Log.i("ECamReview","returnRequested");
        wakeFromEcoIdle();
        gyroTrigger.start();
        openCameraAsync();
        r.shield.setClickable(true);
        r.shield.setBackgroundColor(Color.argb(75,0,0,0));
        TextView message=new TextView(this);
        message.setText("Opening camera…");
        message.setTextColor(Color.WHITE);
        message.setTextSize(16f);
        message.setPadding(26,12,26,12);
        message.setBackgroundDrawable(makeGlassPill(28,false));
        r.shield.addView(message,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        reviewLayer.addView(r.shield,new FrameLayout.LayoutParams(-1,-1));
        uiHandler.postDelayed(r.failed,12000L);
    }

    private void removeReview() {
        if (reviewLayer==null) return;
        if (reopening!=null) uiHandler.removeCallbacks(reopening.failed);
        glView.afterNextFrame(null);
        cameraRoot.removeView(reviewLayer);
        reviewLayer=null;
        reopening=null;
        if (review!=null) { review.close(); review=null; }
    }

    private void toggleDefaultCameraRoot() {
        final boolean disableStock = !stockCamDisabled;
        showToast(disableStock ? "Setting Boot-Safe Default Camera..." : "Restoring Stock Shutter Button...");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    // BOOT-SAFE: ALWAYS keep com.sec.android.app.camera & .BootCamera ENABLED
                    // so EK-GC100 ActivityManager never hangs on the Samsung boot logo.
                    // Only toggle CameraButtonIntentReceiver + our BOOT_COMPLETED handoff.
                    String cmd = disableStock
                            ? "pm enable com.sec.android.app.camera\n"
                              + "pm enable com.sec.android.app.camera/.BootCamera\n"
                              + "pm disable com.sec.android.app.camera/.CameraButtonIntentReceiver\n"
                            : "pm enable com.sec.android.app.camera\n"
                              + "pm enable com.sec.android.app.camera/.BootCamera\n"
                              + "pm enable com.sec.android.app.camera/.CameraButtonIntentReceiver\n";
                    Process p = Runtime.getRuntime().exec("su");
                    DataOutputStream os = new DataOutputStream(p.getOutputStream());
                    os.writeBytes(cmd + "exit\n");
                    os.flush();
                    p.waitFor();
                    if (BootAndButtonReceiver.enabled(MainActivity.this)!=disableStock)
                        throw new IllegalStateException("Camera button setting did not change");
                    stockCamDisabled = disableStock;
                    if (disableStock) bootLaunch = true;
                    savePrefs();
                    try {
                        if (disableStock) startService(new Intent(MainActivity.this, ShutterKeyService.class));
                        else stopService(new Intent(MainActivity.this, ShutterKeyService.class));
                    } catch (Throwable ignored) {}
                    uiHandler.post(new Runnable() {
                        @Override public void run() {
                            refreshAllUi();
                            showToast(disableStock ? "Default Camera: GC100 E-Cam (Boot-Safe)" : "Stock Camera Button Restored");
                        }
                    });
                } catch (Throwable t) { showToast("Root required for default switch"); }
            }
        }).start();
    }

    private void enableWifiAdb() {
        showToast("Enabling Wi-Fi ADB :5555...");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Process p = Runtime.getRuntime().exec("su");
                    DataOutputStream os = new DataOutputStream(p.getOutputStream());
                    os.writeBytes("setprop service.adb.tcp.port 5555\nstop adbd\nstart adbd\nexit\n");
                    os.flush();
                    p.waitFor();
                    showToast("Wi-Fi ADB ON: " + getDeviceIp() + ":5555");
                } catch (Throwable t) { showToast("Root ADB failed"); }
            }
        }).start();
    }

    private String getDeviceIp() {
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
        return "unknown";
    }

    // --- Hardware Controls ---

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            boolean wasSleeping = ecoSleeping;
            wakeFromEcoIdle();
            if (wasSleeping && (event.getKeyCode() == KeyEvent.KEYCODE_FOCUS
                    || event.getKeyCode() == KeyEvent.KEYCODE_CAMERA
                    || event.getKeyCode() == KeyEvent.KEYCODE_BACK)) {
                return true;
            }
        }
        int code = event.getKeyCode();
        int scan = event.getScanCode();
        int action = event.getAction();
        if ((code==KeyEvent.KEYCODE_CAMERA || code==KeyEvent.KEYCODE_FOCUS)
                && ShutterKeyService.gate.launchKey(event.getDownTime(),android.os.SystemClock.uptimeMillis())) {
            return true;
        }

        if (reviewLayer!=null) {
            if (reopening==null && review!=null && review.dispatchKeyEvent(event)) return true;
            if (code==KeyEvent.KEYCODE_BACK || code==KeyEvent.KEYCODE_FOCUS || code==KeyEvent.KEYCODE_CAMERA) {
                if (action==KeyEvent.ACTION_DOWN) returnToShoot();
                return true;
            }
            if (code==KeyEvent.KEYCODE_ZOOM_IN || code==KeyEvent.KEYCODE_ZOOM_OUT ||
                    code==KeyEvent.KEYCODE_VOLUME_UP || code==KeyEvent.KEYCODE_VOLUME_DOWN) return true;
            return super.dispatchKeyEvent(event);
        }
        if (reviewRequested) {
            if (code==KeyEvent.KEYCODE_BACK || code==KeyEvent.KEYCODE_FOCUS || code==KeyEvent.KEYCODE_CAMERA) {
                if (action==KeyEvent.ACTION_DOWN) cancelReviewRequest();
                return true;
            }
            if (code==KeyEvent.KEYCODE_ZOOM_IN || code==KeyEvent.KEYCODE_ZOOM_OUT ||
                    code==KeyEvent.KEYCODE_VOLUME_UP || code==KeyEvent.KEYCODE_VOLUME_DOWN) return true;
        }
        if (code == KeyEvent.KEYCODE_FOCUS) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (qOverlay.getVisibility() == View.VISIBLE) toggleQMenu(false);
                if (activeTray != TRAY_NONE) closeTray();
                triggerTouchFocus(0.5f, 0.5f);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_CAMERA) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                onShutterPressed();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_ZOOM_IN || code == KeyEvent.KEYCODE_VOLUME_UP) {
            boolean down = (action == KeyEvent.ACTION_DOWN);
            if (scan == 545) teleFastHeld = down;
            else if (scan == 533) teleSlowHeld = down;
            else teleFastHeld = down;
            updateContinuousZoomMotor();
            return true;
        }
        if (code == KeyEvent.KEYCODE_ZOOM_OUT || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            boolean down = (action == KeyEvent.ACTION_DOWN);
            if (scan == 546) wideFastHeld = down;
            else if (scan == 534) wideSlowHeld = down;
            else wideFastHeld = down;
            updateContinuousZoomMotor();
            return true;
        }
        if (code == KeyEvent.KEYCODE_BACK && action == KeyEvent.ACTION_DOWN) {
            if (qOverlay.getVisibility() == View.VISIBLE) { toggleQMenu(false); return true; }
            if (activeTray != TRAY_NONE) { closeTray(); return true; }
            if (videoRecorder.isRecording()) { stopVideoRecordingAsync(); return true; }
            if (doubleExpFirst != null || slitActive) {
                cancelCreativeState();
                showToast("Cancelled");
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** Crisp vector lightning-bolt icon (zero Unicode font dependency on Android 4.1.2!) */
    private static class FlashBoltView extends View {
        private final Paint boltPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint slashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path bolt = new android.graphics.Path();
        private int mode = 0;

        FlashBoltView(Context ctx) {
            super(ctx);
            boltPaint.setStyle(Paint.Style.FILL);
            slashPaint.setStyle(Paint.Style.STROKE);
            slashPaint.setStrokeWidth(2.4f);
            slashPaint.setStrokeCap(Paint.Cap.ROUND);
            slashPaint.setColor(Color.parseColor("#8C99A8"));
        }

        void setFlashState(int m) {
            this.mode = m;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            boltPaint.setColor(mode == 0 ? Color.parseColor("#8C99A8")
                    : (mode == 1 ? Color.parseColor("#FF6D00") : Color.parseColor("#FFD54F")));
            bolt.reset();
            bolt.moveTo(w * 0.58f, h * 0.06f);
            bolt.lineTo(w * 0.18f, h * 0.54f);
            bolt.lineTo(w * 0.48f, h * 0.54f);
            bolt.lineTo(w * 0.36f, h * 0.94f);
            bolt.lineTo(w * 0.82f, h * 0.42f);
            bolt.lineTo(w * 0.52f, h * 0.42f);
            bolt.close();
            c.drawPath(bolt, boltPaint);
            if (mode == 0) {
                c.drawLine(w * 0.14f, h * 0.14f, w * 0.86f, h * 0.86f, slashPaint);
            }
        }
    }

    /** Crisp vector battery indicator (zero Android 4.1.2 emoji/font dependency!) */
    private static class BatteryIconView extends View {
        private final Paint shellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint boltPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF shell = new RectF();
        private final RectF fill = new RectF();
        private final android.graphics.Path bolt = new android.graphics.Path();
        private int pct = 100;
        private boolean charging = false;

        BatteryIconView(Context ctx) {
            super(ctx);
            shellPaint.setStyle(Paint.Style.STROKE);
            shellPaint.setStrokeWidth(1.8f);
            fillPaint.setStyle(Paint.Style.FILL);
            boltPaint.setStyle(Paint.Style.FILL);
            boltPaint.setColor(Color.BLACK);
        }

        void setBattery(int p, boolean chg) {
            this.pct = Math.max(0, Math.min(100, p));
            this.charging = chg;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 4 || h <= 4) return;
            float bodyW = w - 4f;
            int col = charging ? Color.parseColor("#69F0AE")
                    : (pct <= 15 ? Color.parseColor("#EF5350")
                    : (pct <= 35 ? Color.parseColor("#FFD54F") : Color.parseColor("#E4EAEF")));
            shellPaint.setColor(col);
            fillPaint.setColor(col);
            shell.set(1f, 1.2f, bodyW, h - 1.2f);
            c.drawRoundRect(shell, 3f, 3f, shellPaint);
            // Positive terminal nub
            c.drawRoundRect(new RectF(bodyW + 0.5f, h * 0.28f, w - 0.5f, h * 0.72f), 1.5f, 1.5f, fillPaint);
            // Proportional charge bar
            float innerL = 3.2f, innerR = bodyW - 2.2f;
            float fillW = Math.max(2f, (innerR - innerL) * (pct / 100f));
            fill.set(innerL, 3.2f, innerL + fillW, h - 3.2f);
            c.drawRoundRect(fill, 1.5f, 1.5f, fillPaint);
            if (charging) {
                float cx = bodyW * 0.5f;
                bolt.reset();
                bolt.moveTo(cx + 1.5f, 1.5f);
                bolt.lineTo(cx - 3.5f, h * 0.54f);
                bolt.lineTo(cx - 0.2f, h * 0.54f);
                bolt.lineTo(cx - 1.8f, h - 1.5f);
                bolt.lineTo(cx + 3.5f, h * 0.46f);
                bolt.lineTo(cx + 0.2f, h * 0.46f);
                bolt.close();
                c.drawPath(bolt, boltPaint);
            }
        }
    }

    // --- Custom BitmapShader True-Rounded Playback Thumbnail ---

    private class RoundedThumbView extends View {
        private Bitmap bmp;
        private BitmapShader shader;
        private boolean isVideo = false;
        private final Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Matrix mat = new Matrix();

        RoundedThumbView(Context ctx) {
            super(ctx);
            bgPaint.setColor(Color.parseColor("#1A2029"));
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(2.2f);
            rimPaint.setColor(Color.argb(140, 255, 255, 255));
            badgePaint.setColor(Color.argb(190, 0, 0, 0));
            txtPaint.setColor(Color.WHITE);
            txtPaint.setTextSize(11.5f);
            txtPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            txtPaint.setTextAlign(Paint.Align.CENTER);
        }

        void setThumb(Bitmap b, boolean vid) {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            bmp = b;
            isVideo = vid;
            shader = (b != null) ? new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) : null;
            imgPaint.setShader(shader);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 4 || h <= 4) return;
            rect.set(2f, 2f, w - 2f, h - 2f);
            float r = 16f;
            c.drawRoundRect(rect, r, r, bgPaint);
            if (bmp != null && !bmp.isRecycled() && shader != null) {
                float bw = bmp.getWidth(), bh = bmp.getHeight();
                float scale = Math.max((w - 4f) / bw, (h - 4f) / bh);
                float dx = (w - bw * scale) * 0.5f;
                float dy = (h - bh * scale) * 0.5f;
                mat.reset();
                mat.setScale(scale, scale);
                mat.postTranslate(dx, dy);
                shader.setLocalMatrix(mat);
                c.drawRoundRect(rect, r, r, imgPaint);
            }
            c.drawRoundRect(rect, r, r, rimPaint);
            if (awaitingPreview) {
                c.drawRoundRect(rect, r, r, badgePaint);
                c.drawText(reviewRequested ? "OPENING…" : "CAPTURE…",w/2f,h/2f+4f,txtPaint);
            } else if (isVideo) {
                RectF br = new RectF(w - 42f, h - 22f, w - 6f, h - 6f);
                c.drawRoundRect(br, 6f, 6f, badgePaint);
                c.drawText("VID", br.centerX(), br.bottom - 3.5f, txtPaint);
            }
        }
    }

    // --- Interactive Canon Exposure Level Scale (INFO_PRO) ---

    private class CanonEvScaleView extends View {
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pointerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CanonEvScaleView(Context ctx) {
            super(ctx);
            tickPaint.setColor(Color.argb(175, 220, 228, 238));
            tickPaint.setStrokeWidth(2f);
            labelPaint.setColor(Color.argb(225, 238, 242, 248));
            labelPaint.setTextSize(11.5f);
            labelPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            labelPaint.setTextAlign(Paint.Align.CENTER);
            pointerPaint.setColor(AMBER);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN || e.getAction() == MotionEvent.ACTION_MOVE) {
                float pad = 24f;
                float span = Math.max(1f, getWidth() - 2f * pad);
                float norm = (e.getX() - pad) / span;
                setEv(Math.round((norm * 12f) - 6f));
                return true;
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 56) return;
            float pad = 24f;
            float span = w - 2f * pad;
            float baseY = h - 11f;
            for (int i = -6; i <= 6; i++) {
                float x = pad + ((i + 6) / 12f) * span;
                boolean major = (i % 3 == 0);
                c.drawLine(x, baseY - (major ? 10f : 5f), x, baseY, tickPaint);
                if (major) {
                    String s = (i == 0) ? "0" : ((i > 0 ? "+" : "") + (i / 3));
                    c.drawText(s, x, baseY - 13f, labelPaint);
                }
            }
            float px = pad + ((currentEv + 6) / 12f) * span;
            c.drawRoundRect(new RectF(px - 5f, baseY + 1f, px + 5f, baseY + 9f), 3f, 3f, pointerPaint);
        }
    }
}
