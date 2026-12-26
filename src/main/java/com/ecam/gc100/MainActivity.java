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
 *  - Quiet by default: automatic values keep their usual colors; anything you have
 *    changed from its default turns amber.
 *  - One touch to change, one hold to reset: dock readouts, Q tiles and Pro chips.
 *  - Only the EV readout scrubs exposure; other readouts are tap-only.
 *  - INFO cycles Standard, Pro (your chosen guides: grid, level, histogram, EV scale,
 *    center mark) and Clean. Status that needs attention (timer, low battery) appears
 *    only when it applies.
 *  - A tap that closes a panel never also focuses.
 */
public class MainActivity extends Activity {

    private static final String TAG = "GC100V7";
    static final String PREFS = "ecam_v6_prefs";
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

    private static final int MODE_PANO = 5;   // Panorama from separate 16 MP photos

    private static final String[] MODE_NAMES = {"Photo", "Video", "Rapid", "Double", "Slit scan", "Pano"};

    private static final int[] PRIME_STEPS = {0, 2, 4, 6, 10, 15};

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
    private static final String[] AF_LABELS = {"CAF", "AF-S", "Macro", "INF"};
    private static final String[] AF_NAMES = {"Always", "Once", "Macro", "Infinity"};
    private static final String[] AF_HINTS = {"Keeps focusing on the middle", "Focuses when you press, then holds", "For things right in front of the lens", "For landscapes and the night sky"};
    private static final String[] WB_NAMES = {"Auto", "Daylight", "Cloudy", "3200K", "4500K", "5500K", "7000K"};
    private static final int[] TIMER_SECS = {0, 2, 5};
    private static final String[] STEADY_LABELS = {"Auto", "On", "Off"};
    private static final String[] XENON_LABELS = {"Off", "Night", "E-sync"};
    private static final String[] XENON_HINTS = {"Never fires", "For dark rooms. Raise the flash first", "Experimental. Fires with the silent shutter"};
    private static final String[] FLASH_PWR_LABELS = {"1/4", "1/2", "3/4", "Full"};

    // Keep the two extended electronic speeds and expose every native stop.
    private static final int[] LEGACY_TV_HAL={0,46,46,46,43,40,37,34,31,28,25,19,13,7,4,1};
    private static final int TV_COUNT=SecCameraBridge.SHUTTER_TABLE.length+2;
    private static final String[] TV_LABELS=new String[TV_COUNT];
    private static final int[] TV_INDICES=new int[TV_COUNT], TV_ISPD_DENOM=new int[TV_COUNT];
    static {
        TV_LABELS[0]="Auto";
        TV_ISPD_DENOM[1]=8000;
        TV_ISPD_DENOM[2]=4000;
        for(int i=1;i<TV_COUNT;i++){
            TV_INDICES[i]=TV_COUNT-Math.max(3,i);
            TV_LABELS[i]=i<3?"1/"+TV_ISPD_DENOM[i]:SecCameraBridge.SHUTTER_TABLE[TV_INDICES[i]];
        }
    }

    private static final String[] SHARP_LABELS = {"Organic", "Standard", "Crisp"};
    private static final int[] SHARP_REGS = {1, 3, 5};
    private static final String[] MIN_TV_LABELS = {"Off", "Auto", "1/60", "1/125", "1/250", "1/500"};
    private static final String[] PROGRAMS={"Auto","Shutter","ISO","Manual"};
    private static final String[] PROGRAM_HINTS={"The camera picks both","You pick the shutter speed","You pick the ISO","You pick both"};
    private static final String[] MAX_ISO_LABELS = {"3200", "5000", "H10K", "400", "800", "1600"};
    private static final int[] MAX_ISO_VALS = {3200, 5000, 10000, 400, 800, 1600};
    private static final int[] MAX_ISO_ORDER = {3, 4, 5, 0, 1, 2}; // From low to high. Saved settings keep their numbers.

    private static final int TRAY_NONE = 0;
    private static final int TRAY_FILM = 1;
    private static final int TRAY_TV = 2;
    private static final int TRAY_ISO = 3;
    private static final int TRAY_EV = 4;
    private static final int TRAY_WB = 5;
    private static final int TRAY_FLASH = 6;
    private static final int TRAY_EXPOSURE = 7;
    private static final int TRAY_FOCUS = 8;

    private static final int PIC16_W = 4608, PIC16_H = 3456;
    private static final int PIC4_W = 2304, PIC4_H = 1728;
    private static final int RIGHT_RAIL_W = 112;
    private static final int WB_PAD_W = 204, WB_INFO_W = 156, TRAY_GAP = 10;

    // Warm paper, dark graphite and amber overrides.
    private static final int AMBER = Color.parseColor("#FFB763");
    private static final int GOLD = Color.parseColor("#FFD54F");
    private static final int CYAN = Color.parseColor("#B4D6EA");
    private static final int MINT = Color.parseColor("#92E2C2");
    private static final int CRIMSON = Color.parseColor("#E53935");
    private static final int PAPER = Color.parseColor("#F6F2E9");
    private static final int SLATE_TXT = Color.parseColor("#B1BFBE");

    private CameraGlView glView;
    private HudOverlayView hudView;
    private GyroSteadyTrigger gyroTrigger;
    private final SecVideoRecorder videoRecorder = new SecVideoRecorder();

    // Floating modern top bar (Mode/Film pill + Always-On Flash Pill + optional PRO status chips)
    private LinearLayout topBarRow;
    private FinderControls.ZoomRing zoomRing;
    private final Button[] recipeButtons = new Button[3];
    private volatile int proofGeneration;
    private int[] filmSample;
    private FinderControls.FilmFrame[] filmFrames;
    private int filmReturnX=-1;
    private TextView modeKey, topLookTxt;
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
    private static final String[] GUIDE_NAMES = {"Grid", "Level", "Histogram", "EV scale", "Center"};
    private static final String[] FRAMES={"Full","1:1","3:2","2.39:1"};
    private int frameIdx;
    private boolean zebra;
    private int proGuides = HudOverlayView.GUIDES_DEFAULT;
    private LevelSensor levelSensor;
    private TextView recBanner;
    private TextView toastText;

    // Auto Eco-Idle Power Saver (v10.0)
    private FrameLayout ecoSleepOverlay;
    private TextView ecoSleepPctTxt;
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
    private TextView dockValIso, dockValEv, dockValFocal, dockLblEv, dockLblFocal;
    private float displayEv;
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
    private FinderControls.TrayStrip trayScroll;
    private LinearLayout trayItems;
    private int activeTray = TRAY_NONE;

    // Right Gradient Tactile Rail
    private LinearLayout rightRail;
    private RoundedThumbView thumbView;
    private FrameLayout shutterBtn;
    private View shutterCore;
    private Button qBtn;
    private FinderControls.RailKey infoBtn;

    // Settings, the choice of mode, and help share one drawer.
    private FrameLayout qOverlay;
    private FrameLayout qCardWrap;
    private SettingsPanel settings;
    private SettingsPanel.Modes modes;
    private View helpPage;
    private static final int PAGE_EXPOSURE=1, PAGE_SCREEN=3;

    // Viewfinder gesture tracking (Swipe-Up for Filmstrip, Double-Tap for Center CAF)
    private float vfDownX = 0f, vfDownY = 0f;
    private FinderTools.Loupe loupe;
    private final Runnable inspectFocus=new Runnable() {
        @Override public void run() {
            if (!resumed || vfDismissGesture || busy.get() || !photoView() || panorama!=null ||
                    ecoSleeping || reviewRequested || reviewLayer!=null || activeTray!=TRAY_NONE ||
                    qOverlay.getVisibility()==View.VISIBLE || halfHeld || shutterHeld) return;
            lastVfTapMs=0;
            moveLoupe(vfDownX,vfDownY);
        }
    };

    private void moveLoupe(float x,float y) {
        loupe=new FinderTools.Loupe(glView.getViewportX(),glView.getViewportY(),
                glView.getViewportW(),glView.getViewportH(),Math.round(x),Math.round(y),loupe);
        glView.setLoupe(loupe);
        hudView.setLoupe(loupe);
    }

    private void cancelInspection() {
        uiHandler.removeCallbacks(inspectFocus);
        if (loupe!=null) {
            loupe=null;
            glView.setLoupe(null);
            hudView.setLoupe(null);
            vfDismissGesture=true;
        }
    }
    private long lastVfTapMs = 0L;
    // Touch shutter, and the focus point a tap leaves behind for every later shot. The point returns to
    // the center when the camera opens or the mode changes.
    private boolean touchShutter;
    private FinderControls.RailKey touchKey;
    private volatile float afX=.5f, afY=.5f;
    private volatile boolean afMoved; // Not focused there yet.
    private boolean onePhoto; // The latest press was a tap on the picture.
    // Panorama. The guide says when the camera is aimed, and every photo takes the normal 16 MP path.
    private volatile PanoShoot panorama;
    private volatile AimGuide aim;
    private TurnSensor turnSensor;
    private volatile float tilt;
    private volatile boolean tiltKnown;
    private final AtomicBoolean aimQueued=new AtomicBoolean();
    private final java.util.LinkedList<PanoramaJob> joinQueue=new java.util.LinkedList<PanoramaJob>();
    private boolean joining;
    private volatile int joinPercent=-1;
    private float lastVfX, lastVfY;
    // A tap that only dismisses a panel must not also focus or open the filmstrip.
    private boolean vfDismissGesture = false;

    // Camera engine state
    private volatile SecCameraBridge cam;
    private volatile SurfaceTexture boundSurfaceTexture;
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicBoolean focusBusy = new AtomicBoolean(false);
    private volatile boolean focusLockedRecently = false;
    private volatile long focusLockUntilMs = 0L;

    private int curPrevW = 960, curPrevH = 720, curPrevFps = 30;
    private volatile int currentZoomLevel = 0;
    private volatile ExposurePlanner.Meter meter;
    private volatile long acceptMeterAt;
    private final int[] equivalentMm=ExposurePlanner.MM.clone();

    private int settlePolls;
    private int lastLoggedStep=-1;

    // Live M-9MO telemetry
    private volatile String liveShutter = "--";
    private volatile float liveFNum = 2.8f;
    private volatile int liveAutoIso = 100;

    // Persisted preferences
    private int currentMode = MODE_PHOTO;
    private int currentLook = FilmLooks.LOOK_STD;
    private int previousLook=-1;
    private int beforeClean=HudOverlayView.INFO_CLEAN;
    private int currentEv = 0;
    private int isoIdx = 0;
    private int wbIdx = 0;
    private int afModeIdx = 0;
    private int timerIdx = 0;
    private int steadyMode = 0;
    private int driveMode = DrivePolicy.QUICK;
    private volatile boolean fastReady; // The direct ISP line is open, which needs root.
    // One press during a capture is kept and fired as soon as the camera is ready.
    private volatile boolean capturing, pendingShot, shutterHeld;
    private volatile QuickBurst activeBurst;
    private int quickStalls;
    // Half-press locks exposure for a Quick shot, so the full press can fire at once.
    private volatile QuickBurst armedBurst;
    private volatile ExposurePlanner.Plan armedPlan;
    private volatile boolean halfHeld;
    private int armedFrames;
    private long armedAt;
    private volatile long focusedAt, focusTriedAt;
    private volatile int focusedZoom;
    private ExposurePlanner.Plan lastPlan;
    // The last reading, for a shot fired before the camera has measured again.
    private volatile ExposurePlanner.Meter lastMeter;
    private volatile int lastMeterEv;
    private long meterWaitUntil; // A press waits for the meter until then, or 0.
    private int zoomRetries;
    private static final long METER_WAIT_MS=1200;
    private static final String[] MAINS_LABELS={"Auto","50 Hz","60 Hz"};
    private int mainsIdx;
    // Focus ahead of the press. See DrivePolicy.focusAhead.
    private boolean focusAhead=true;
    private volatile boolean dropFocusAhead, aheadFresh;
    private volatile long aheadAt, zoomMovedAt;
    private final AtomicBoolean aheadQueued=new AtomicBoolean();
    private volatile boolean glimpsed; // The corner already shows the viewfinder's copy of this photo.
    private String lastPlanKey;
    private long lastPlanAt;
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
            if (cam != null && (!"zoom-stop".equals(activeZoomAction) || settlePolls>0)) {
                final boolean settled="zoom-stop".equals(activeZoomAction) && settlePolls==1;
                if (settlePolls>0 && !busy.get()) settlePolls--;
                camExec.execute(new Runnable() {
                    @Override public void run() {
                        if (cam != null && !busy.get()){
                            int step=cam.getCurrentZoomLevel();
                            updateZoomDisplay(step);
                            if(settled)readFocal(cam,step);
                        }
                    }
                });
                uiHandler.postDelayed(this, 150L);
            } else settlePolls=0;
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
        UiType.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        dimSystemNavBar();

        dcimDir = MediaIndex.folder(this);
        dcimDir.mkdirs();

        loadPrefs();
        recoverQuickFrames();
        recoverPanoramas();
        turnSensor=new TurnSensor(this,onTurn);
        handleLaunchIntent(getIntent());
        gyroTrigger = new GyroSteadyTrigger(this);
        if (MediaIndex.studio(this)) gyroTrigger.whenStill(focusAheadCheck);
        buildUi();
        glView.setFilmLook(currentLook);
        glView.setGrainLevel(grainLevel);
        glView.setToneIndex(toneIdx);
        glView.setBwTint(bwTint);
        glView.setNightGain(ISO_NIGHT_GAIN[isoIdx]);
        hudView.setGuides(proGuides);
        hudView.setInfoLevel(savedInfoLevel);
        levelSensor = new LevelSensor(this, new LevelSensor.Listener() {
            @Override public void onLevel(float deg, boolean valid) { tilt=deg; tiltKnown=valid; hudView.setLevel(deg, valid); }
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
        currentMode = clampIdx(sp.getInt("mode", MODE_PHOTO), MODE_NAMES.length);
        currentLook = clampIdx(sp.getInt("look", FilmLooks.LOOK_STD), FilmLooks.LOOK_NAMES.length);
        previousLook=sp.getInt("previous_look",-1);
        if (previousLook<0 || previousLook>=FilmLooks.LOOK_NAMES.length || previousLook==currentLook)
            previousLook=-1;
        beforeClean=sp.getBoolean("clean_from_pro",false) ? HudOverlayView.INFO_PRO : HudOverlayView.INFO_CLEAN;
        isoIdx = clampIdx(sp.getInt("iso", 0), ISO_VALS.length);
        wbIdx = clampIdx(sp.getInt("wb", 0), WB_LABELS.length);
        afModeIdx = clampIdx(sp.getInt("af", 0), AF_LABELS.length);
        timerIdx = clampIdx(sp.getInt("timer", 0), TIMER_SECS.length);
        steadyMode = clampIdx(sp.getInt("steady", 0), STEADY_LABELS.length);
        driveMode = clampIdx(sp.getInt("shot_drive", DrivePolicy.QUICK), DrivePolicy.LABELS.length);
        hiRes16Mp = sp.getBoolean("hires_16mp", true);
        int oldTv=clampIdx(sp.getInt("tv_idx",0),LEGACY_TV_HAL.length);
        tvIdx=clampIdx(sp.getInt("tv_full_idx",oldTv<3?oldTv:TV_COUNT-LEGACY_TV_HAL[oldTv]),TV_COUNT);
        // SAFETY: Always default Xenon to OFF on cold launch so forgotten NIGHT flash
        // can never silently disable electronic rolling shutter in bright daylight!
        xenonMode = 0;
        flashPowerIdx = clampIdx(sp.getInt("flash_pwr", 3), FLASH_PWR_LABELS.length);
        slitVertical = sp.getBoolean("slit_v", false);
        shutterSound = sp.getBoolean("sound", false);
        bootLaunch = !MediaIndex.studio(this) && sp.getBoolean("boot_launch", true);
        stockCamDisabled = !MediaIndex.studio(this) && isStockCameraDisabled();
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
        frameIdx=clampIdx(sp.getInt("frame_guide",0),FRAMES.length);
        zebra=sp.getBoolean("zebra",false);
        mainsIdx=clampIdx(sp.getInt("mains",0),MAINS_LABELS.length);
        focusAhead=sp.getBoolean("focus_ahead",true);
        touchShutter=sp.getBoolean("touch_shutter",false);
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
                .putInt("previous_look",previousLook)
                .putBoolean("clean_from_pro",beforeClean==HudOverlayView.INFO_PRO)
                .putInt("iso", isoIdx)
                .putInt("wb", wbIdx)
                .putInt("af", afModeIdx)
                .putInt("timer", timerIdx)
                .putInt("steady", steadyMode)
                .putInt("shot_drive", driveMode)
                .putBoolean("hires_16mp", hiRes16Mp)
                .putInt("tv_full_idx", tvIdx)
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
                .putInt("frame_guide",frameIdx)
                .putBoolean("zebra",zebra)
                .putInt("mains",mainsIdx)
                .putBoolean("focus_ahead",focusAhead)
                .putBoolean("touch_shutter",touchShutter)
                .apply();
    }

    private static int clampIdx(int v, int len) {
        return (v < 0 || v >= len) ? 0 : v;
    }

    // =========================================================================
    // Shooting controls
    // =========================================================================

    private void buildUi() {
        cameraRoot=new FrameLayout(this);
        cameraRoot.setBackgroundColor(Color.BLACK);
        FrameLayout root=shootingControls=new FrameLayout(this);

        // 1. Live GPU Film-Look Viewfinder (gallery-aligned left of right rail!)
        glView = new CameraGlView(this);
        glView.setRightInset(0);
        glView.setPreviewAspect(photoView() ? (4f / 3f) : (16f / 9f));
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

        // Disambiguate tap focus, a held detail check, and directional gestures.
        hudView = new HudOverlayView(this);
        hudView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action=event.getActionMasked();
                if (action==MotionEvent.ACTION_POINTER_DOWN) {
                    cancelInspection();
                    vfDismissGesture=true;
                    return true;
                }
                if (action == MotionEvent.ACTION_DOWN) {
                    cancelInspection();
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
                    int x=glView.getViewportX(), y=glView.getViewportY();
                    if (photoView() && panorama==null && vfDownX>=x && vfDownY>=y &&
                            vfDownX<x+glView.getViewportW() && vfDownY<y+glView.getViewportH())
                        uiHandler.postDelayed(inspectFocus,420);
                    return true;
                } else if (action==MotionEvent.ACTION_MOVE) {
                    if (loupe!=null) moveLoupe(event.getX(),event.getY());
                    else if (Math.hypot(event.getX()-vfDownX,event.getY()-vfDownY)>24)
                        uiHandler.removeCallbacks(inspectFocus);
                    return true;
                } else if (action==MotionEvent.ACTION_CANCEL) {
                    cancelInspection();
                    vfDismissGesture = false;
                    return true;
                } else if (action==MotionEvent.ACTION_UP) {
                    cancelInspection();
                    if (vfDismissGesture) {
                        vfDismissGesture = false;
                        return true;
                    }
                    float dx = event.getX() - vfDownX;
                    float dy = event.getY() - vfDownY;
                    int gesture=FinderTools.gesture(dx,dy,event.getEventTime()-event.getDownTime());
                    if (gesture!=FinderTools.TAP) {
                        lastVfTapMs=0;
                        if (busy.get() || videoRecorder.isRecording() || slitActive || panorama!=null || halfHeld) return true;
                        if (gesture==FinderTools.CLEAN) toggleCleanView();
                        else if (gesture==FinderTools.FILM && hudView.getInfoLevel()!=HudOverlayView.INFO_PURE)
                            openTray(TRAY_FILM,true);
                        else if (gesture==FinderTools.SWAP && photoView()) {
                            if (previousLook<0) openTray(TRAY_FILM);
                            else {
                                selectFilmLook(previousLook);
                                if (hudView.getInfoLevel()==HudOverlayView.INFO_PURE)
                                    showToast(FilmLooks.DISPLAY_NAMES[currentLook]);
                            }
                        }
                        return true;
                    }
                    if (panorama!=null) return true;
                    if (FinderTools.shoots(touchShutter,touchShoots(),event.getX(),event.getY(),glView.getViewportX(),
                            glView.getViewportY(),glView.getViewportW(),glView.getViewportH())) {
                        lastVfTapMs=0;
                        float[] at=glView.mapTouchToViewport(event.getX(),event.getY());
                        // The photo waits behind the focus on the camera's own thread.
                        if (afModeIdx!=3) triggerTouchFocus(at[0],at[1]);
                        onShutterPressed(true);
                        return true;
                    }
                    long now = event.getEventTime();
                    if (lastVfTapMs>0 && now-lastVfTapMs<320L &&
                            Math.hypot(event.getX()-lastVfX,event.getY()-lastVfY)<60f) {
                        // Double-tap -> Reset to Center CAF
                        lastVfTapMs = 0L;
                        triggerTouchFocus(0.5f, 0.5f);
                        showToast("Center AF");
                    } else {
                        lastVfTapMs = now;
                        lastVfX=event.getX();
                        lastVfY=event.getY();
                        float[] norm = glView.mapTouchToViewport(event.getX(), event.getY());
                        triggerTouchFocus(norm[0], norm[1]);
                    }
                    return true;
                }
                return false;
            }
        });
        root.addView(hudView, new FrameLayout.LayoutParams(-1, -1));

        // Film identification and one-touch shooting controls.
        topBarRow = new LinearLayout(this);
        topBarRow.setOrientation(LinearLayout.HORIZONTAL);
        topBarRow.setGravity(Gravity.TOP);
        topBarRow.setPadding(0,12,0,0);
        topBarRow.setBackgroundDrawable(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xa6000000,0x58000000,0}));

        // What is being shot, then on which film. Both open a choice.
        modeKey=new DropKey(this);
        modeKey.setContentDescription("Mode");
        modeKey.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPanel(modes); }
        });
        LinearLayout.LayoutParams mkLp=new LinearLayout.LayoutParams(-2,54);
        mkLp.leftMargin=12;
        topBarRow.addView(modeKey,mkLp);
        attachPressFeel(modeKey);

        topLookTxt=new DropKey(this);
        topLookTxt.setContentDescription("Film");
        topLookTxt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleTray(TRAY_FILM); }
        });
        LinearLayout.LayoutParams tlLp=new LinearLayout.LayoutParams(-2,54);
        tlLp.leftMargin=10;
        topBarRow.addView(topLookTxt,tlLp);
        attachPressFeel(topLookTxt);

        // 1-Tap Main-Screen Flash Pill (always accessible in Clean & Pro HUD; tap=Flash Tray, long-press=quick cycle!)
        topFlashPill = new LinearLayout(this);
        topFlashPill.setOrientation(LinearLayout.HORIZONTAL);
        topFlashPill.setGravity(Gravity.CENTER_VERTICAL);
        topFlashPill.setPadding(14, 0, 16, 0);

        topFlashIcon = new FlashBoltView(this);
        LinearLayout.LayoutParams fiLp = new LinearLayout.LayoutParams(22, 24);
        fiLp.rightMargin = 6;
        topFlashPill.addView(topFlashIcon, fiLp);

        topFlashTxt = new TextView(this);
        topFlashTxt.setText("Off");
        topFlashTxt.setTextColor(SLATE_TXT);
        topFlashTxt.setTextSize(13.5f);
        topFlashTxt.setTypeface(UiType.bold);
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

        // Fixed timer position on the rail.
        topTimerPill = new FinderControls.RailKey(this,FinderControls.RailKey.TIMER,"Timer");
        topTimerPill.setTextColor(AMBER);

        topTimerPill.setVisibility(View.GONE);
        attachPressFeel(topTimerPill);
        topTimerPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleTimer(); }
        });
        topTimerPill.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { timerIdx = 0; savePrefs(); refreshAllUi(); showToast("Self-timer off"); return true; }
        });


        // Pro shortcuts: focus and white balance, one tap away (hold to reset)
        proStatusPill = new LinearLayout(this);
        proStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        proStatusPill.setGravity(Gravity.CENTER_VERTICAL);

        proChipAf = makeMiniStatusChip("CAF", MINT);
        proChipAf.setTextSize(13f);
        proChipAf.setPadding(18, 0, 14, 0);
        proChipAf.setGravity(Gravity.CENTER);
        attachPressFeel(proChipAf);
        proChipAf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleTray(TRAY_FOCUS); }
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

        FrameLayout.LayoutParams topRowLp = new FrameLayout.LayoutParams(-1, 108);
        topRowLp.gravity = Gravity.TOP | Gravity.LEFT;
        topRowLp.setMargins(0,0,0,0);
        root.addView(topBarRow, topRowLp);

        // 4. Live Video Recording Pill (top center)
        recBanner = new TextView(this);
        recBanner.setTextColor(Color.WHITE);
        recBanner.setTextSize(16f);
        recBanner.setTypeface(UiType.bold);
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
        toastText.setTextSize(12f);
        toastText.setMaxWidth(630);
        toastText.setGravity(Gravity.CENTER);
        toastText.setTypeface(UiType.bold);
        toastText.setPadding(22, 9, 22, 9);
        toastText.setBackgroundDrawable(makeGlassPill(20, false));
        toastText.setVisibility(View.GONE);
        FrameLayout.LayoutParams toastLp = new FrameLayout.LayoutParams(-2, -2);
        toastLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        toastLp.topMargin = 88;
        toastLp.rightMargin = RIGHT_RAIL_W / 2;
        root.addView(toastText, toastLp);

        // 6. Clean Standalone Canon EV Meter (INFO_PRO only, centered gracefully above dock!)
        proEvMeterWrap = new FrameLayout(this);
        proEvMeterWrap.setPadding(18, 2, 18, 2);
        proEvMeterWrap.setBackgroundDrawable(makeGlassPill(20, false));
        evScaleView = new CanonEvScaleView(this);
        proEvMeterWrap.addView(evScaleView, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout.LayoutParams evmLp = new FrameLayout.LayoutParams(382, 44);
        evmLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        evmLp.bottomMargin = 14;
        evmLp.rightMargin = RIGHT_RAIL_W / 2;
        root.addView(proEvMeterWrap, evmLp);

        // Exposure controls. Only EV accepts a drag.
        bottomDock = new LinearLayout(this);
        bottomDock.setOrientation(LinearLayout.HORIZONTAL);
        bottomDock.setGravity(Gravity.CENTER_VERTICAL);
        bottomDock.setPadding(4, 1, 4, 1);
        bottomDock.setBackgroundDrawable(makeGlassPill(44, false));

        LinearLayout segTv = makeReadout("Shutter", "--");
        dockLblTv = (TextView) segTv.getChildAt(0);
        dockValTv = (TextView) segTv.getChildAt(1);
        attachDockControl(segTv, new Runnable() {
            @Override public void run() {
                if (stillControls()) toggleTray(TRAY_TV);
                else showToast("Manual shutter needs 16 MP photo mode");
            }
        }, new Runnable() {
            @Override public void run() {
                if (stillControls() && tvIdx != 0) { selectShutterSpeed(0); showToast("Shutter auto"); }
            }
        }, false);

        LinearLayout segF = makeReadout("IRIS", "f/2.8");
        dockLblFnum = (TextView) segF.getChildAt(0);
        dockValFnum = (TextView) segF.getChildAt(1);
        attachDockControl(segF, new Runnable() {
            @Override public void run() { if (stillControls()) toggleTray(TRAY_EXPOSURE); else showToast("Automatic in this mode"); }
        }, new Runnable() {
            @Override public void run() { if (stillControls() && program() != 0) selectProgram(0); }
        }, false);

        LinearLayout segIso = makeReadout("ISO", "100");
        dockValIso = (TextView) segIso.getChildAt(1);
        attachDockControl(segIso, new Runnable() {
            @Override public void run() { toggleTray(TRAY_ISO); }
        }, new Runnable() {
            @Override public void run() { if (isoIdx != 0 && !busy.get()) { selectIso(0); showToast("ISO auto"); } }
        }, false);

        LinearLayout segEv = makeReadout("EV", "0.0");
        dockValEv = (TextView) segEv.getChildAt(1);
        dockLblEv = (TextView) segEv.getChildAt(0);
        // EV scrubs along the rail. Hold to zero.
        attachDockControl(segEv, new Runnable() {
            @Override public void run() { if (isManual()) toggleTray(TRAY_EXPOSURE); else toggleTray(TRAY_EV); }
        }, new Runnable() {
            @Override public void run() {
                if (currentEv != 0 && !isManual() && !busy.get()) { setEv(0); showToast("EV 0"); }
            }
        }, true);

        LinearLayout segMm = makeReadout("Lens", "23mm");
        dockLblFocal = (TextView) segMm.getChildAt(0);
        dockValFocal = (TextView) segMm.getChildAt(1);
        attachDockControl(segMm, new Runnable() {
            @Override public void run() { jumpNextPrimeFocal(); }
        }, new Runnable() {
            @Override public void run() { jumpToZoomStep(PRIME_STEPS[0]); }
        }, false);

        bottomDock.addView(segTv, new LinearLayout.LayoutParams(0, -1, 1.15f));
        bottomDock.addView(segF, new LinearLayout.LayoutParams(0, -1, 0.85f));
        bottomDock.addView(segIso, new LinearLayout.LayoutParams(0, -1, 1.05f));
        bottomDock.addView(segEv, new LinearLayout.LayoutParams(0, -1, 1.0f));
        bottomDock.addView(segMm, new LinearLayout.LayoutParams(0, -1, 1.05f));

        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(-1, 76);
        dockLp.gravity = Gravity.BOTTOM;
        dockLp.setMargins(26, 0, RIGHT_RAIL_W + 24, 12);
        root.addView(bottomDock, dockLp);

        // Touch shutter, in the lower left of the picture as on Canon's screens.
        touchKey=new FinderControls.RailKey(this,FinderControls.RailKey.TOUCH,"Touch shutter");
        attachPressFeel(touchKey);
        touchKey.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                touchShutter=!touchShutter;
                lastVfTapMs=0;
                savePrefs();
                updateTouchKey();
                showToast(touchShutter ? "Touch shutter on · tap to focus and shoot" : "Touch shutter off · tap to focus");
            }
        });
        touchKey.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                centerFocusPoint();
                showToast("Center AF");
                return true;
            }
        });
        root.addView(touchKey,new FrameLayout.LayoutParams(84,84,Gravity.BOTTOM | Gravity.LEFT));

        // 8. Animated Slide-Up Tactile Tray (Filmstrip / Precision Scrubbers)
        bottomTray = new LinearLayout(this) {
            // The tray stays on screen for a moment while it slides away.
            @Override public boolean dispatchTouchEvent(MotionEvent e) {
                if (activeTray==TRAY_NONE && e.getActionMasked()==MotionEvent.ACTION_DOWN) return true;
                return super.dispatchTouchEvent(e);
            }
        };
        bottomTray.setOrientation(LinearLayout.VERTICAL);
        bottomTray.setPadding(16, 2, 16, 12);
        bottomTray.setBackgroundColor(0xfa0d0d0c);
        bottomTray.setVisibility(View.GONE);
        bottomTray.setClickable(true);

        LinearLayout trayHdr = new LinearLayout(this);
        trayHdr.setOrientation(LinearLayout.HORIZONTAL);
        trayHdr.setGravity(Gravity.CENTER_VERTICAL);
        trayTitle = new TextView(this);
        trayTitle.setTextColor(PAPER);

        trayTitle.setSingleLine(true);
        trayTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        trayTitle.setTypeface(UiType.heading);
        trayTitle.setTextSize(15f);
        trayHdr.addView(trayTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        trayBtn1 = textAction("GRAIN: OFF",Color.WHITE, 12f);
        trayBtn1.setPadding(14, 6, 14, 6);
        trayBtn1.setVisibility(View.GONE);
        LinearLayout.LayoutParams tb1Lp = new LinearLayout.LayoutParams(-2, 62);
        tb1Lp.rightMargin = 8;
        trayHdr.addView(trayBtn1, tb1Lp);

        trayBtn2 = textAction("TONE: STD",Color.WHITE, 12f);
        trayBtn2.setPadding(14, 6, 14, 6);
        trayBtn2.setVisibility(View.GONE);
        LinearLayout.LayoutParams tb2Lp = new LinearLayout.LayoutParams(-2, 62);
        tb2Lp.rightMargin = 8;
        trayHdr.addView(trayBtn2, tb2Lp);

        trayActionBtn = textAction("",Color.WHITE, 12f);
        trayActionBtn.setPadding(14, 6, 14, 6);
        trayActionBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams taLp = new LinearLayout.LayoutParams(-2, 62);
        taLp.rightMargin = 8;
        trayHdr.addView(trayActionBtn, taLp);

        Button trayClose = textAction("Done",Color.WHITE, 13f);
        trayClose.setPadding(22, 6, 22, 6);
        trayClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finishTray(); }
        });
        trayHdr.addView(trayClose, new LinearLayout.LayoutParams(-2, 62));
        bottomTray.addView(trayHdr, marginLpFull(4, 0, 2, 0));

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
        wbShiftPanel.addView(wbShiftGrid, new LinearLayout.LayoutParams(WB_PAD_W, 132));

        LinearLayout wbInfoCol = new LinearLayout(this);
        wbInfoCol.setOrientation(LinearLayout.VERTICAL);
        wbInfoCol.setGravity(Gravity.CENTER_VERTICAL);
        wbInfoCol.setPadding(14, 0, 14, 0);

        TextView wbLbl = new TextView(this);
        wbLbl.setText("WB shift");
        wbLbl.setTextColor(SLATE_TXT);
        wbLbl.setTextSize(10.5f);
        wbLbl.setTypeface(UiType.bold);
        wbInfoCol.addView(wbLbl);

        wbShiftReadout = new TextView(this);
        wbShiftReadout.setText("0, 0");
        wbShiftReadout.setTextColor(Color.WHITE);
        wbShiftReadout.setTextSize(15f);
        wbShiftReadout.setTypeface(UiType.bold);
        wbShiftReadout.setPadding(0, 4, 0, 0);
        wbInfoCol.addView(wbShiftReadout);

        Button wbResetBtn = textAction("Reset",Color.WHITE, 11.5f);
        wbResetBtn.setPadding(0, 0, 0, 0);
        wbResetBtn.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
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
        wbInfoCol.addView(wbResetBtn, new LinearLayout.LayoutParams(-1, 56));
        wbShiftPanel.addView(wbInfoCol, new LinearLayout.LayoutParams(WB_INFO_W, -2));

        LinearLayout trayBody = new LinearLayout(this);
        trayBody.setOrientation(LinearLayout.HORIZONTAL);
        trayBody.setGravity(Gravity.CENTER_VERTICAL);
        trayBody.addView(wbShiftPanel, new LinearLayout.LayoutParams(-2, -2));

        trayScroll = new FinderControls.TrayStrip(this);
        trayScroll.setHorizontalScrollBarEnabled(false);
        trayItems = new LinearLayout(this);
        trayItems.setOrientation(LinearLayout.HORIZONTAL);
        trayItems.setGravity(Gravity.CENTER_VERTICAL);
        trayScroll.addView(trayItems);
        trayBody.addView(trayScroll, new LinearLayout.LayoutParams(0, -2, 1f));
        bottomTray.addView(trayBody, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout.LayoutParams trayLp = new FrameLayout.LayoutParams(-1, -2);
        trayLp.gravity = Gravity.BOTTOM;
        trayLp.setMargins(0, 0, RIGHT_RAIL_W, 0);
        root.addView(bottomTray, trayLp);

        // Right thumb controls.
        rightRail = new LinearLayout(this);
        rightRail.setOrientation(LinearLayout.VERTICAL);
        rightRail.setGravity(Gravity.CENTER_HORIZONTAL);
        rightRail.setPadding(4, 10, 4, 18);
        rightRail.setBackgroundColor(photoView() ? Color.BLACK : 0x79000000);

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
        railBattTxt.setTextSize(9.5f);
        railBattTxt.setTypeface(UiType.body);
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
                if (!videoRecorder.isRecording() && !busy.get() && !slitActive && panorama==null) {
                    enterEcoSleep();
                }
                return true;
            }
        });
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(-1, 42);
        brLp.bottomMargin = 8;
        rightRail.addView(railBattRow, brLp);

        // True BitmapShader Rounded-Squircle Playback Thumbnail (zero square-corner bleed!)
        thumbView = new RoundedThumbView(this);
        thumbView.setContentDescription("Gallery");
        attachPressFeel(thumbView);
        thumbView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPlayback(); }
        });
        rightRail.addView(thumbView, new LinearLayout.LayoutParams(88, 68));
        LinearLayout.LayoutParams timerLp = new LinearLayout.LayoutParams(92,66);
        timerLp.topMargin=22;
        rightRail.addView(topTimerPill,timerLp);

        rightRail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, .8f));

        // Optical zoom scale around the shutter.
        shutterBtn = new FrameLayout(this);
        zoomRing = new FinderControls.ZoomRing(this);
        shutterBtn.addView(zoomRing,new FrameLayout.LayoutParams(-1,-1));
        shutterBtn.setContentDescription("Shutter");
        shutterCore = new View(this);
        FrameLayout.LayoutParams coreLp = new FrameLayout.LayoutParams(68, 68);
        coreLp.gravity = Gravity.CENTER;
        shutterBtn.addView(shutterCore, coreLp);
        attachPressFeel(shutterBtn);
        shutterBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!holdToShoot()) onShutterPressed(); }
        });
        final View.OnTouchListener pressFeel=pressFeel();
        shutterBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v,MotionEvent e) {
                if (e.getAction()==MotionEvent.ACTION_DOWN && !holdToShoot()) { halfHeld=true; armQuick(); }
                else if ((e.getAction()==MotionEvent.ACTION_UP || e.getAction()==MotionEvent.ACTION_CANCEL) && halfHeld)
                    // After the click that this release delivers.
                    uiHandler.postDelayed(new Runnable() { public void run() { releaseHalfPress(); } },60);
                if (holdToShoot() || shutterHeld) {
                    if (e.getAction()==MotionEvent.ACTION_DOWN && holdToShoot()) { shutterHeld=true; onShutterPressed(); }
                    else if (e.getAction()==MotionEvent.ACTION_UP || e.getAction()==MotionEvent.ACTION_CANCEL) releaseShutter();
                }
                return pressFeel.onTouch(v,e);
            }
        });
        rightRail.addView(shutterBtn, new LinearLayout.LayoutParams(112, 112));

        rightRail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        qBtn = new FinderControls.RailKey(this,FinderControls.RailKey.ADJUST,"Settings");
        attachPressFeel(qBtn);
        qBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                closeTray();
                toggleQMenu(qOverlay.getVisibility() != View.VISIBLE);
            }
        });
        rightRail.addView(qBtn, new LinearLayout.LayoutParams(96, 80));

        rightRail.addView(new View(this), new LinearLayout.LayoutParams(1, 12));

        // Display mode.
        infoBtn = new FinderControls.RailKey(this,FinderControls.RailKey.DISPLAY,"INFO");
        attachPressFeel(infoBtn);
        infoBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cycleInfoScreen(); }
        });
        infoBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                closeTray();
                openPanel(settings);
                settings.show(PAGE_SCREEN);
                return true;
            }
        });
        rightRail.addView(infoBtn, new LinearLayout.LayoutParams(96,80));

        FrameLayout.LayoutParams railLp = new FrameLayout.LayoutParams(RIGHT_RAIL_W, -1);
        railLp.gravity = Gravity.RIGHT;
        root.addView(rightRail, railLp);

        // Shooting drawer.
        qOverlay = buildShootingDrawer();
        root.addView(qOverlay, new FrameLayout.LayoutParams(-1, -1));

        // Keep feedback legible above the Q panel. A TextView is not touchable.
        toastText.bringToFront();
        // Standby.
        ecoSleepOverlay = new FrameLayout(this);
        ecoSleepOverlay.setBackgroundColor(Color.BLACK);
        ecoSleepOverlay.setVisibility(View.GONE);
        ecoSleepOverlay.setClickable(true);
        LinearLayout ecoBox = new LinearLayout(this);
        ecoBox.setOrientation(LinearLayout.VERTICAL);
        ecoBox.setGravity(Gravity.CENTER);
        TextView ecoTitle = new TextView(this);
        ecoTitle.setText("Standby");
        ecoTitle.setTextColor(Color.argb(170, 105, 240, 174));
        ecoTitle.setTextSize(14f);
        ecoTitle.setTypeface(UiType.heading);
        ecoTitle.setGravity(Gravity.CENTER);
        ecoBox.addView(ecoTitle);
        ecoSleepPctTxt = new TextView(this);
        ecoSleepPctTxt.setText("Battery 100%");
        ecoSleepPctTxt.setTextColor(Color.argb(150, 255, 255, 255));
        ecoSleepPctTxt.setTextSize(12.5f);
        ecoSleepPctTxt.setTypeface(UiType.bold);
        ecoSleepPctTxt.setGravity(Gravity.CENTER);
        ecoSleepPctTxt.setPadding(0, 8, 0, 12);
        ecoBox.addView(ecoSleepPctTxt);
        TextView ecoHint = new TextView(this);
        ecoHint.setTypeface(UiType.body);
        ecoHint.setText("Tap or half-press to wake");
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

    // The drawer on the right.

    private FrameLayout buildShootingDrawer() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x55000000);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleQMenu(false); }
        });

        qCardWrap = new FrameLayout(this);
        qCardWrap.setPadding(34,20,34,24);
        qCardWrap.setBackgroundColor(0xff141413);
        qCardWrap.setClickable(true);

        View.OnClickListener done=new View.OnClickListener() { @Override public void onClick(View v) { toggleQMenu(false); } };
        settings=buildSettings(done);
        modes=new SettingsPanel.Modes(this,done);
        SettingsPanel.Picked pick=new SettingsPanel.Picked() {
            @Override public void mode(int id) { toggleQMenu(false); if (id!=currentMode) switchMode(id); }
        };
        modes.add(MODE_PHOTO,SettingsPanel.ICON_PHOTO,"Photo","16 MP with every control",pick);
        modes.add(MODE_PANO,SettingsPanel.ICON_PANO,"Pano","Aim at the dots. The photos become one wide picture",pick);
        modes.add(MODE_VIDEO,SettingsPanel.ICON_VIDEO,"Video","1080p with sound",pick);
        modes.add(MODE_RAPID,SettingsPanel.ICON_RAPID,"Rapid","Small photos without any delay",pick);
        modes.add(MODE_DOUBLE,SettingsPanel.ICON_DOUBLE,"Double","Two photos on top of each other",pick);
        modes.add(MODE_SLIT,SettingsPanel.ICON_SLIT,"Slit scan","Draws the scene line by line, so movement bends",pick);
        helpPage=SettingsPanel.help(this,new View.OnClickListener() {
            @Override public void onClick(View v) { SettingsPanel.swap(qCardWrap,settings); }
        },new String[][]{
            {"Tap","Focus there. Later photos use the same point."},
            {"Tap twice","Focus in the middle again."},
            {"Hold and drag","Look closer at 3×. Mint marks sharp edges."},
            {"Swipe up","Films, your pinned ones first. Hold a film to pin it."},
            {"Swipe sideways","Switch between your last two films."},
            {"Swipe down","Hide everything but the picture, and back."},
            {"Hold a readout","Put shutter, ISO, EV or lens back to normal."},
            {"Drag EV","Brighter or darker."},
            {"Hold A, B or C","Save the look you have now (Settings, Picture)."}
        });
        for (View v:new View[]{settings,modes,helpPage})
            qCardWrap.addView(v,new FrameLayout.LayoutParams(SettingsPanel.WIDTH,-2,Gravity.CENTER_VERTICAL));
        SettingsPanel.swap(qCardWrap,settings);
        FrameLayout.LayoutParams wrapLp = new FrameLayout.LayoutParams(788,-1,Gravity.RIGHT);
        scrim.addView(qCardWrap, wrapLp);
        return scrim;
    }

    private static final String[] OFF_ON={"Off","On"};

    /** Only choices that belong to the chosen mode are shown. The readouts beside the picture have the rest. */
    private SettingsPanel buildSettings(View.OnClickListener done) {
        final boolean studio=MediaIndex.studio(this);
        SettingsPanel p=new SettingsPanel(this,done);
        p.page("Shooting",
            new SettingsPanel.Choice("Shutter button","Quick","Best","Burst") {
                @Override boolean shown() { return stillControls(); }
                @Override int now() { return driveMode; }
                @Override void choose(int i) { selectDrive(i); }
                @Override String hint() {
                    if (driveMode!=DrivePolicy.QUALITY && !fastReady) return "Needs root. Tap the other one, then this again";
                    if (currentMode==MODE_PANO) return driveMode==DrivePolicy.QUALITY ? "Least noise, about 2 s for each photo" : "Each photo is taken quickly";
                    return driveMode==DrivePolicy.QUICK ? "One photo, ready again right away" : driveMode==DrivePolicy.QUALITY ? "One photo with the least noise, about 2 s" : "Hold it down for up to 10 photos";
                }
            },
            new SettingsPanel.Choice("Focus",AF_NAMES) {
                @Override int now() { return afModeIdx; }
                @Override void choose(int i) { selectAfMode(i); }
                @Override String hint() { return AF_HINTS[afModeIdx]; }
            },
            new SettingsPanel.Choice("Flash",XENON_LABELS) {
                @Override boolean shown() { return flashAllowed(); }
                @Override int now() { return xenonMode; }
                @Override void choose(int i) { setXenonMode(i); }
                @Override String hint() { return XENON_HINTS[xenonMode]; }
            },
            new SettingsPanel.Choice("Wait for steady hands",STEADY_LABELS) {
                @Override boolean shown() { return stillControls(); }
                @Override int now() { return steadyMode; }
                @Override void choose(int i) { steadyMode=i; settingChanged(); }
                @Override String hint() { return steadyMode==0 ? "Up to 0.4 s, only when zoomed in" : steadyMode==1 ? "Fires in a calm moment, up to 0.4 s later" : "Fires at once"; }
            },
            new SettingsPanel.Choice("Focus before you press",OFF_ON) {
                @Override boolean shown() { return studio && photoView(); }
                @Override int usual() { return 1; }
                @Override int now() { return focusAhead ? 1 : 0; }
                @Override void choose(int i) { focusAhead=i==1; settingChanged(); }
                @Override String hint() { return afModeIdx!=1 ? "Works when Focus is set to Once" : focusAhead ? "As soon as you hold still. Quicker photos" : "Only when you press"; }
            },
            new SettingsPanel.Choice("Tap to shoot",OFF_ON) {
                @Override boolean shown() { return touchShoots(); }
                @Override int now() { return touchShutter ? 1 : 0; }
                @Override void choose(int i) { touchShutter=i==1; updateTouchKey(); settingChanged(); }
                @Override String hint() { return touchShutter ? "A tap focuses there and takes a photo" : "A tap only focuses"; }
            },
            new SettingsPanel.Choice("Scan",new String[]{"Sideways","Downward"}) {
                @Override boolean shown() { return currentMode==MODE_SLIT; }
                @Override int now() { return slitVertical ? 1 : 0; }
                @Override void choose(int i) { slitVertical=i==1; settingChanged(); }
                @Override String hint() { return "Which way the line moves"; }
            });
        p.page("Exposure",
            new SettingsPanel.Choice("Who decides",PROGRAMS) {
                @Override boolean shown() { return stillControls(); }
                @Override int now() { return program(); }
                @Override void choose(int i) { selectProgram(i); }
                @Override String hint() { return PROGRAM_HINTS[program()]; }
            },
            new SettingsPanel.Choice("Slowest shutter",MIN_TV_LABELS) {
                @Override boolean shown() { return stillControls(); }
                @Override int usual() { return 1; }
                @Override int now() { return minTvIdx; }
                @Override void choose(int i) { minTvIdx=i; settingChanged(); }
                @Override String hint() { return minTvIdx==0 ? "The camera's own choice" : minTvIdx==1 ? "Faster as you zoom in" : "In Auto. Raises the ISO first"; }
            },
            new SettingsPanel.Choice("Highest ISO","400","800","1600","3200","5000","10K") {
                @Override boolean shown() { return stillControls(); }
                @Override int usual() { return 4; }
                @Override int now() { for (int i=0;i<MAX_ISO_ORDER.length;i++) if (MAX_ISO_ORDER[i]==maxAutoIsoIdx) return i; return 4; }
                @Override void choose(int i) { maxAutoIsoIdx=MAX_ISO_ORDER[i]; settingChanged(); }
                @Override String hint() { int iso=MAX_ISO_VALS[maxAutoIsoIdx]; return iso<1600 ? "In Auto. Clean, but needs light" : iso<=5000 ? "In Auto. Higher is brighter but grainier" : "Brightened afterwards. Very grainy"; }
            },
            new SettingsPanel.Choice("Lamp flicker",MAINS_LABELS) {
                @Override boolean shown() { return studio; }
                @Override int now() { return mainsIdx; }
                @Override void choose(int i) {
                    mainsIdx=i;
                    settingChanged();
                    camExec.execute(new Runnable() {
                        @Override public void run() {
                            if (cam==null || busy.get()) return;
                            applyMains(cam);
                            invalidateMeter();
                        }
                    });
                }
                @Override String hint() { return mainsIdx==0 ? "Avoids stripes under lamps. Now "+mains()+" Hz" : mainsIdx==1 ? "Europe and most of Asia" : "North America, Korea, Taiwan"; }
            });
        p.page("Picture",
            new SettingsPanel.Link("Film") {
                @Override String hint() { return "Color and contrast of a classic film"; }
                @Override String value() { return FilmLooks.DISPLAY_NAMES[currentLook]; }
                @Override boolean changed() { return currentLook!=0; }
                @Override void open() { toggleQMenu(false); openTray(TRAY_FILM); }
            },
            new SettingsPanel.Link("White balance") {
                @Override String hint() { return "Warmer or cooler colors"; }
                @Override String value() { return WB_NAMES[wbIdx]+(changedShift() ? "  "+WbShiftGridView.formatShift(wbShiftAB,wbShiftGM) : ""); }
                private boolean changedShift() { return wbShiftAB!=0 || wbShiftGM!=0; }
                @Override boolean changed() { return wbIdx!=0 || changedShift(); }
                @Override void open() { toggleQMenu(false); openTray(TRAY_WB); }
            },
            new SettingsPanel.Choice("Protect highlights",OFF_ON) {
                @Override int usual() { return 1; }
                @Override int now() { return dr400 ? 1 : 0; }
                @Override void choose(int i) { dr400=i==1; settingChanged(); applyFujiIspAsync(); }
                @Override String hint() { return dr400 ? "Keeps bright skies from turning white" : "More contrast"; }
            },
            new SettingsPanel.Choice("Sharpness",new String[]{"Natural","Standard","Crisp"}) {
                @Override int now() { return sharpMode; }
                @Override void choose(int i) { sharpMode=i; settingChanged(); applyFujiIspAsync(); }
                @Override String hint() { return sharpMode==0 ? "Like film, no hard edges" : sharpMode==1 ? "A little stronger edges" : "Strong edges"; }
            },
            new SettingsPanel.Choice("Photo size","16 MP","4 MP") {
                @Override boolean shown() { return currentMode==MODE_PHOTO; }
                @Override int now() { return hiRes16Mp ? 0 : 1; }
                @Override void choose(int i) { toggleResolutionEngine(); }
                @Override String hint() { return hiRes16Mp ? "Full detail" : "Small files, automatic exposure only"; }
            },
            new SettingsPanel.Row("My looks") {
                @Override String hint() { return "Tap to use. Hold to save film, color and grain"; }
                @Override View control(android.content.Context c) { return recipeKeys(); }
                @Override void refresh() { updateRecipeButtons(); }
            });
        p.page("Screen",
            new SettingsPanel.Choice("View","Standard","Pro","Clean") {
                @Override int now() { return hudView.getInfoLevel(); }
                @Override void choose(int i) {
                    if (i==HudOverlayView.INFO_PURE) beforeClean=hudView.getInfoLevel();
                    hudView.setInfoLevel(i);
                    applyInfoScreenLayout();
                    syncPreviewFeed();
                    settingChanged();
                }
                @Override String hint() { return "Also the key at the bottom right"; }
            },
            new SettingsPanel.Toggles("Pro view shows",GUIDE_NAMES) {
                @Override String hint() { return "Any of these"; }
                @Override boolean on(int i) { return (proGuides&GUIDE_BITS[i])!=0; }
                @Override void flip(int i) { toggleGuide(GUIDE_BITS[i]); }
            },
            new SettingsPanel.Choice("Frame lines",FRAMES) {
                @Override boolean shown() { return studio; }
                @Override int now() { return frameIdx; }
                @Override void choose(int i) { frameIdx=i; changeProTools(); }
                @Override String hint() { return "In Pro view. The whole photo is saved"; }
            },
            new SettingsPanel.Choice("Mark bright and dark",OFF_ON) {
                @Override boolean shown() { return studio; }
                @Override int now() { return zebra ? 1 : 0; }
                @Override void choose(int i) { zebra=i==1; changeProTools(); }
                @Override String hint() { return "In Pro view. Orange too bright, blue too dark"; }
            });
        p.page("Camera",
            new SettingsPanel.Choice("Shutter sound",OFF_ON) {
                @Override int now() { return shutterSound ? 1 : 0; }
                @Override void choose(int i) {
                    shutterSound=i==1;
                    settingChanged();
                    camExec.execute(new Runnable() { @Override public void run() { if (cam!=null) cam.setShutterSoundEnable(shutterSound); } });
                }
                @Override String hint() { return shutterSound ? "Clicks with every photo" : "Silent"; }
            },
            new SettingsPanel.Choice("Save battery",OFF_ON) {
                @Override int usual() { return 1; }
                @Override int now() { return ecoIdleEnabled ? 1 : 0; }
                @Override void choose(int i) { ecoIdleEnabled=i==1; settingChanged(); }
                @Override String hint() { return ecoIdleEnabled ? "Dims after 25 s, sleeps after 90 s" : "The screen stays on"; }
            },
            new SettingsPanel.Link("Default camera") {
                @Override boolean shown() { return !studio; }
                @Override String hint() { return "The camera button opens E-Cam"; }
                @Override String value() { return stockCamDisabled ? "On" : "Off"; }
                @Override void open() { toggleDefaultCameraRoot(); }
            },
            new SettingsPanel.Choice("Open when turned on",OFF_ON) {
                @Override boolean shown() { return !studio; }
                @Override int usual() { return 1; }
                @Override int now() { return bootLaunch ? 1 : 0; }
                @Override void choose(int i) { bootLaunch=i==1; settingChanged(); }
                @Override String hint() { return "Starts E-Cam with the camera"; }
            },
            new SettingsPanel.Link("Touch shortcuts") {
                @Override String hint() { return "What taps, swipes and holds do"; }
                @Override String value() { return "Show"; }
                @Override void open() { SettingsPanel.swap(qCardWrap,helpPage); }
            },
            new SettingsPanel.Toggles("For developers","Wi-Fi ADB","Lab test") {
                @Override String hint() { return "Not needed for photos"; }
                @Override boolean on(int i) { return false; }
                @Override void flip(int i) {
                    if (i==0) { enableWifiAdb(); return; }
                    toggleQMenu(false);
                    startActivity(new Intent(MainActivity.this,LabActivity.class).putExtra("test","verify"));
                }
            });
        return p;
    }

    private void settingChanged() {
        savePrefs();
        refreshAllUi();
    }

    private boolean flashAllowed() { return currentMode==MODE_PHOTO && hiRes16Mp; }

    private View recipeKeys() {
        LinearLayout box=new LinearLayout(this);
        for (int i=0;i<recipeButtons.length;i++) {
            final int slot=i;
            Button b=textAction("",Color.WHITE,11f);
            b.setSingleLine(true);
            b.setPadding(4,0,4,0);
            GradientDrawable d=new GradientDrawable();
            d.setColor(0x14ffffff);
            d.setCornerRadius(8);
            b.setBackgroundDrawable(d);
            b.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { storeRecipe(slot); return true; }
            });
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { recallRecipe(slot); }
            });
            recipeButtons[i]=b;
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,58,1);
            if (i>0) lp.leftMargin=6;
            box.addView(b,lp);
        }
        return box;
    }

    // --- Animated Slide-Up Filmstrip & Precision Dial Trays ---

    static String titleCase(String label) {
        return label.substring(0,1)+label.substring(1).toLowerCase(Locale.US);
    }

    private void toggleTray(int which) {
        if (activeTray == which) closeTray();
        else openTray(which);
    }

    // Grade a shared thumbnail off both the GL and camera threads. Changing
    // trays invalidates pending work before another thumbnail can be posted.
    private void requestFilmProofs() {
        final int generation=proofGeneration;
        glView.requestProof(new CameraGlView.ProofListener() {
            @Override public void onProof(final int[] pixels) {
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (generation!=proofGeneration) return;
                        filmSample=pixels;
                        gradeFilmSample();
                    }
                });
            }
        });
    }

    private void gradeFilmSample() {
        if (filmSample==null || filmFrames==null) return;
        final int[] pixels=filmSample;
        final FinderControls.FilmFrame[] cards=filmFrames;
        final int generation=++proofGeneration, tone=toneIdx, tint=bwTint;
        final boolean grain=grainLevel!=0;
        procExec.execute(new Runnable() {
            @Override public void run() {
                int[] out=new int[pixels.length];
                for(int i=0;i<cards.length && proofGeneration==generation;i++) {
                    int[] lut=FilmLooks.previewTable(i,tone,tint,grain,1f);
                    for(int j=0;j<out.length;j++) {
                        int p=pixels[j];
                        out[j]=0xff000000|FilmCube.sample(lut,(p>>16)&255,(p>>8)&255,p&255);
                    }
                    final FinderControls.FilmFrame card=cards[i];
                    final Bitmap bitmap=Bitmap.createBitmap(out,CameraGlView.PROOF_W,
                            CameraGlView.PROOF_H,Bitmap.Config.RGB_565);
                    uiHandler.post(new Runnable() {
                        @Override public void run() {
                            if (generation==proofGeneration) card.show(bitmap);
                        }
                    });
                }
            }
        });
    }

    private void endProofs() {
        proofGeneration++;
        filmSample=null;
        filmFrames=null;
        glView.requestProof(null);
    }

    private void closeTray() {
        if (activeTray == TRAY_NONE) return;
        filmReturnX=-1;
        endProofs();
        activeTray = TRAY_NONE;
        bottomTray.animate().cancel();
        bottomTray.animate().translationY(48f).alpha(0f).setDuration(140)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        if (activeTray!=TRAY_NONE) return;
                        bottomTray.setVisibility(View.GONE);
                        bottomTray.setTranslationY(0f);
                        bottomTray.setAlpha(1f);
                        applyInfoScreenLayout();
                    }
                }).start();
    }

    private void configureFilmTools() {
        trayBtn1.setVisibility(View.VISIBLE);
        trayBtn1.setText("Grain  " + titleCase(FilmLooks.GRAIN_LABELS[grainLevel]));
        trayBtn1.setTextColor(grainLevel > 0 ? AMBER : Color.WHITE);
        trayBtn1.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                grainLevel = (grainLevel + 1) % FilmLooks.GRAIN_LABELS.length;
                glView.setGrainLevel(grainLevel);
                savePrefs();
                refreshAllUi();
                configureFilmTools();
                gradeFilmSample();
            }
        });
        trayBtn2.setVisibility(View.VISIBLE);
        trayBtn2.setText("Tone  " + titleCase(FilmLooks.TONE_LABELS[toneIdx]));
        trayBtn2.setTextColor(toneIdx != 1 ? AMBER : Color.WHITE);
        trayBtn2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toneIdx = (toneIdx + 1) % FilmLooks.TONE_LABELS.length;
                glView.setToneIndex(toneIdx);
                savePrefs();
                refreshAllUi();
                applyFujiIspAsync();
                configureFilmTools();
                gradeFilmSample();
            }
        });
        trayActionBtn.setVisibility(View.VISIBLE);
        if (currentLook == FilmLooks.LOOK_ACROS) {
            trayActionBtn.setText("Tint  " + titleCase(FilmLooks.BW_TINT_LABELS[bwTint]));
            trayActionBtn.setTextColor(bwTint != 0 ? AMBER : Color.WHITE);
            trayActionBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    bwTint = (bwTint + 1) % FilmLooks.BW_TINT_LABELS.length;
                    glView.setBwTint(bwTint);
                    savePrefs();
                    refreshAllUi();
                    configureFilmTools();
                    gradeFilmSample();
                }
            });
        } else {
            boolean shifted = wbShiftAB != 0 || wbShiftGM != 0;
            trayActionBtn.setText("WB  " + WB_NAMES[wbIdx]
                    + (shifted ? " " + WbShiftGridView.formatShift(wbShiftAB, wbShiftGM) : ""));
            trayActionBtn.setTextColor(shifted || wbIdx != 0 ? AMBER : Color.WHITE);
            trayActionBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { filmReturnX=trayScroll.getScrollX(); openTray(TRAY_WB); }
            });
        }
    }

    private void finishTray() {
        if (activeTray==TRAY_WB && filmReturnX>=0) openTray(TRAY_FILM);
        else closeTray();
    }

    private void openTray(int which) { openTray(which,false); }

    private void openTray(int which,boolean showPins) {
        if ((which==TRAY_FLASH && !flashAllowed() || which==TRAY_TV || which==TRAY_EXPOSURE) && !stillControls()) return;
        lastVfTapMs=0;
        boolean wasHidden = (activeTray == TRAY_NONE);
        final int restoreX = which==TRAY_FILM ? filmReturnX :
                which==activeTray ? trayScroll.getScrollX() : -1;
        if (which!=TRAY_WB) filmReturnX=-1;
        endProofs();
        trayScroll.setPitch(0);
        if (wasHidden) bottomTray.animate().cancel();
        activeTray = which;
        trayItems.removeAllViews();
        bottomDock.setVisibility(View.GONE);
        updateTouchKey();
        proEvMeterWrap.setVisibility(View.GONE);

        int activeIdx = 0;
        wbShiftPanel.setVisibility(which == TRAY_WB ? View.VISIBLE : View.GONE);
        trayBtn1.setVisibility(View.GONE);
        trayBtn2.setVisibility(View.GONE);
        trayActionBtn.setVisibility(View.GONE);
        if (which == TRAY_FILM) {
            trayTitle.setText("Film");
            configureFilmTools();
            int[] order=FinderControls.filmOrder(this);
            int pinned=getSharedPreferences(PREFS,MODE_PRIVATE).getInt(FinderControls.PINS,0);
            filmFrames=new FinderControls.FilmFrame[order.length];
            final int cardW=fitTray(160);
            for (int pos=0;pos<order.length;pos++) {
                final int idx=order[pos];
                if (idx==currentLook && !(showPins && pinned!=0)) activeIdx=pos;
                FinderControls.FilmFrame card=new FinderControls.FilmFrame(this,idx,
                        idx==currentLook);
                filmFrames[idx]=card;
                card.setPinned((pinned & (1<<idx))!=0);
                attachPressFeel(card);
                card.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) {
                        if (filmFrames==null || filmFrames[idx]!=v) return true;
                        SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
                        int pins=prefs.getInt(FinderControls.PINS,0) ^ (1<<idx);
                        boolean pin=(pins & (1<<idx))!=0;
                        prefs.edit().putInt(FinderControls.PINS,pins).apply();
                        // Move on next open so that a held thumbnail never slides away.
                        filmFrames[idx].setPinned(pin);
                        showToast((pin?"Pinned ":"Unpinned ")+FilmLooks.DISPLAY_NAMES[idx]);
                        return true;
                    }
                });
                card.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (busy.get() || filmFrames==null) return;
                        if (idx==currentLook) { closeTray(); return; }
                        filmFrames[currentLook].setSelected(false);
                        selectFilmLook(idx);
                        filmFrames[idx].setSelected(true);
                        configureFilmTools();
                    }
                });
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(cardW,cardW*3/4+40);
                lp.rightMargin=TRAY_GAP;
                trayItems.addView(card,lp);
            }
            requestFilmProofs();
        } else if (which==TRAY_FOCUS) {
            trayTitle.setText("Focus");
            activeIdx=afModeIdx;
            for (int i=0;i<AF_LABELS.length;i++) {
                final int idx=i;
                addChoiceCard(AF_NAMES[i],AF_HINTS[i],i==afModeIdx,new View.OnClickListener() {
                    @Override public void onClick(View v) { selectAfMode(idx); closeTray(); }
                });
            }
        } else if (which == TRAY_EXPOSURE) {
            trayTitle.setText("Who decides the exposure");
            activeIdx=program();
            for(int i=0;i<4;i++){
                final int index=i;
                addChoiceCard(PROGRAMS[i],PROGRAM_HINTS[i],program()==i,new View.OnClickListener(){
                    public void onClick(View v){ selectProgram(index); }
                });
            }
        } else if (which == TRAY_TV) {
            showLimitsKey();
            trayTitle.setText("Shutter speed");
            activeIdx = tvIdx;
            for (int i = 0; i < TV_LABELS.length; i++) {
                final int idx = i;
                addDialStopCard(TV_LABELS[i], i == tvIdx, fitTray(118), new View.OnClickListener() {
                    @Override public void onClick(View v) { selectShutterSpeed(idx); openTray(TRAY_TV); }
                });
            }
        } else if (which == TRAY_ISO) {
            showLimitsKey();
            trayTitle.setText("ISO");
            activeIdx = isoIdx;
            for (int i = 0; i < (stillControls()?ISO_VALS.length:8); i++) {
                final int idx = i;
                addDialStopCard(ISO_VALS[i].toUpperCase(Locale.US), i == isoIdx, fitTray(118), new View.OnClickListener() {
                    @Override public void onClick(View v) { selectIso(idx); openTray(TRAY_ISO); }
                });
            }
        } else if (which == TRAY_EV) {
            trayTitle.setText("Brighter or darker");
            activeIdx = currentEv + 6;
            for (int e = -6; e <= 6; e++) {
                final int val = e;
                String lbl = (e == 0) ? "0.0" : String.format(Locale.US, "%+.1f", e / 3f);
                addDialStopCard(lbl, e == currentEv, fitTray(108), new View.OnClickListener() {
                    @Override public void onClick(View v) { setEv(val); openTray(TRAY_EV); }
                });
            }
        } else if (which == TRAY_WB) {
            trayTitle.setText("White balance");
            wbShiftGrid.setShift(wbShiftAB, wbShiftGM);
            wbShiftReadout.setText(WbShiftGridView.formatShift(wbShiftAB, wbShiftGM));
            wbShiftReadout.setTextColor((wbShiftAB == 0 && wbShiftGM == 0) ? Color.WHITE : AMBER);
            activeIdx = wbIdx;
            for (int i = 0; i < WB_LABELS.length; i++) {
                final int idx = i;
                addDialStopCard(WB_NAMES[i], i == wbIdx, fitTray(116), new View.OnClickListener() {
                    @Override public void onClick(View v) { selectWb(idx); openTray(TRAY_WB); }
                });
            }
        } else if (which == TRAY_FLASH) {
            trayTitle.setText("Flash");
            trayBtn1.setVisibility(View.VISIBLE);
            trayBtn1.setText("Power  " + FLASH_PWR_LABELS[flashPowerIdx]);
            trayBtn1.setTextColor(flashPowerIdx!=3?AMBER:Color.WHITE);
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
            trayBtn2.setText("Checking…");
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
                                trayBtn2.setText("Raise flash");
                                trayBtn2.setTextColor(GOLD);
                            } else if (chg > 0) {
                                trayBtn2.setText("Ready");
                                trayBtn2.setTextColor(MINT);
                            } else {
                                trayBtn2.setText("Charging…");
                                trayBtn2.setTextColor(CYAN);
                            }
                        }
                    });
                }
            });
            activeIdx = xenonMode;
            for (int i = 0; i < XENON_LABELS.length; i++) {
                final int idx = i;
                addChoiceCard(XENON_LABELS[i],XENON_HINTS[i],i==xenonMode,new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        setXenonMode(idx);
                        openTray(TRAY_FLASH);
                    }
                });
            }
        }

        View lastCard=trayItems.getChildAt(trayItems.getChildCount()-1);
        ((LinearLayout.LayoutParams)lastCard.getLayoutParams()).rightMargin=0;
        if (wasHidden) {
            bottomTray.setVisibility(View.VISIBLE);
            bottomTray.setTranslationY(44f);
            bottomTray.setAlpha(0f);
            bottomTray.animate().translationY(0f).alpha(1f).setDuration(175)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } else {
            bottomTray.setVisibility(View.VISIBLE);
        }

        final int selectedIndex=activeIdx;
        final int tray=which;
        trayScroll.post(new Runnable() {
            @Override public void run() {
                if (activeTray!=tray) return;
                if (restoreX>=0) { trayScroll.scrollTo(restoreX,0); return; }
                View item=trayItems.getChildAt(selectedIndex);
                if (item==null) return;
                int target=Math.max(0,item.getLeft()+(item.getWidth()-trayScroll.getWidth())/2);
                trayScroll.scrollTo(trayScroll.snap(target),0);
            }
        });
    }

    /** Widens cards so the strip always shows whole ones, and snaps scrolling to them. */
    private int fitTray(int minWidth) {
        int screen=shootingControls.getWidth();
        if (screen==0) screen=getResources().getDisplayMetrics().widthPixels;
        int room=screen-RIGHT_RAIL_W-bottomTray.getPaddingLeft()-bottomTray.getPaddingRight();
        if (activeTray==TRAY_WB) room-=WB_PAD_W+WB_INFO_W;
        int pitch=(room+TRAY_GAP)/Math.max(1,(room+TRAY_GAP)/(minWidth+TRAY_GAP));
        trayScroll.setPitch(pitch);
        return pitch-TRAY_GAP;
    }

    /** A choice with a line that says what it does. The cards share the width of the tray. */
    private void addChoiceCard(String name,String hint,boolean chosen,View.OnClickListener click) {
        LinearLayout card=new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(12,0,12,0);
        GradientDrawable d=new GradientDrawable();
        d.setCornerRadius(9);
        d.setColor(chosen ? 0x2effb763 : 0x10ffffff);
        card.setBackgroundDrawable(d);
        for (int i=0;i<2;i++) {
            TextView t=new TextView(this);
            t.setText(i==0 ? name : hint);
            t.setTypeface(i==0 ? UiType.bold : UiType.body);
            t.setTextSize(i==0 ? 14.5f : 10f);
            t.setTextColor(i==0 ? chosen ? AMBER : Color.WHITE : SLATE_TXT);
            t.setGravity(Gravity.CENTER);
            t.setMaxLines(2);
            t.setIncludeFontPadding(false);
            if (i>0) t.setPadding(0,7,0,0);
            card.addView(t);
        }
        attachPressFeel(card);
        card.setOnClickListener(click);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(choiceWidth(),112);
        lp.rightMargin=TRAY_GAP;
        trayItems.addView(card,lp);
    }
    private int choiceWidth() { return fitTray(activeTray==TRAY_FLASH ? 300 : 222); }

    /** Precision dial-stop card with etched mechanical tick marks along its bottom rim! */
    private void addDialStopCard(String text, boolean active, int widthPx, View.OnClickListener click) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        attachPressFeel(card);
        card.setOnClickListener(click);

        TextView tv = new TextView(this);
        tv.setText("AUTO".equals(text)?"Auto":text);
        tv.setTextColor(active ? AMBER : Color.WHITE);
        tv.setTextSize(widthPx>200?13.5f:15.5f);
        tv.setTypeface(active ? UiType.bold : UiType.body);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        card.addView(tv, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Etched precision dial tick indicator along bottom
        View tick = new View(this);
        GradientDrawable td = new GradientDrawable();
        td.setCornerRadius(3);
        td.setColor(active ? AMBER : 0x66ffffff);
        tick.setBackgroundDrawable(td);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(active ? 28 : 14, 4);
        tlp.bottomMargin = 8;
        card.addView(tick, tlp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(widthPx, 82);
        lp.rightMargin = TRAY_GAP;
        trayItems.addView(card, lp);
    }

    // --- Modern Tactile UI Primitives ---

    private LinearLayout makeReadout(String label, String value) {
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.VERTICAL);
        seg.setGravity(Gravity.CENTER);
        seg.setPadding(4, 2, 4, 2);

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(SLATE_TXT);
        lbl.setTextSize(9.5f);
        lbl.setIncludeFontPadding(false);
        lbl.setTypeface(UiType.body);
        lbl.setGravity(Gravity.CENTER);
        lbl.setSingleLine(true);
        seg.addView(lbl);

        TextView val = new TextView(this);
        val.setText(value);
        val.setTextColor(Color.WHITE);
        val.setTextSize(14f);
        val.setIncludeFontPadding(false);
        val.setTypeface(UiType.body);
        val.setGravity(Gravity.CENTER);
        val.setSingleLine(true);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-2, -2);
        vlp.topMargin = 4;
        seg.addView(val, vlp);
        return seg;
    }

    /**
     * Dock segment touch: tap opens its control, hold resets it to auto, and only
     * the EV segment scrubs exposure along the rail (no accidental EV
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
                    // The side readout is close to the left bezel. Slide up/down
                    // there for the full range, left/right on the wide layout.
                    float travel = photoView() ? -dy : dx;
                    if (scrubEv && !dockHeld && Math.abs(travel) > 28f) {
                        dockSwiped = true;
                        int nextEv = Math.max(-6, Math.min(6, dockSwipeStartEv + Math.round(travel / 32f)));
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

    private void changeProTools() {
        if (hudView.getInfoLevel()!=HudOverlayView.INFO_PRO) {
            hudView.setInfoLevel(HudOverlayView.INFO_PRO);
            syncPreviewFeed();
        }
        savePrefs();
        applyInfoScreenLayout();
        refreshAllUi();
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
            sayChange("Shown in Pro view");
        }
    }

    /** Preview frames are copied only while the histogram needs them (16 MP photo). */
    private void syncPreviewFeed() {
        if (!photoView() || cam == null || busy.get()) return;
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
                && (currentMode==MODE_PANO || hudView.showsGuide(HudOverlayView.GUIDE_LEVEL));
        if (want) levelSensor.start(getWindowManager().getDefaultDisplay().getRotation());
        else levelSensor.stop();
        syncTurnSensor();
    }

    private void attachPressFeel(View v) { v.setOnTouchListener(pressFeel()); }

    private View.OnTouchListener pressFeel() {
        return new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(65).start();
                } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                }
                return false;
            }
        };
    }


    private TextView makeMiniStatusChip(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(12f);
        tv.setTypeface(UiType.body);
        tv.setShadowLayer(5,0,1,Color.BLACK);
        tv.setSingleLine(true);
        return tv;
    }

    private Button textAction(String text, int textColor, float sp) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextColor(textColor);
        b.setTextSize(sp);
        b.setTypeface(UiType.body);
        b.setPadding(12, 4, 12, 4);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setBackgroundDrawable(null);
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

    private GradientDrawable makeGlassPill(int radius, boolean amberTint) {
        return makeFlatPill(amberTint ? 0xf337291c : 0xe8101719,Math.min(radius,10),
                amberTint ? AMBER : 0x365a7374);
    }

    private GradientDrawable makeFlatPill(int fill, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(Math.min(radius,9));
        if (stroke != 0) d.setStroke(1, stroke);
        return d;
    }


    private void toggleQMenu(boolean show) {
        if (show) { openPanel(settings); return; }
        qOverlay.animate().cancel();
        qCardWrap.animate().cancel();
        qOverlay.animate().alpha(0f).setDuration(120).withEndAction(new Runnable() {
            @Override public void run() { qOverlay.setVisibility(View.GONE); }
        }).start();
    }

    private void openPanel(View panel) {
        if (panorama!=null || videoRecorder.isRecording() || slitActive) return;
        qOverlay.animate().cancel();
        qCardWrap.animate().cancel();
        if (activeTray!=TRAY_NONE) closeTray();
        SettingsPanel.swap(qCardWrap,panel);
        modes.choose(currentMode);
        qOverlay.setVisibility(View.VISIBLE);
        settings.show(0);
        qOverlay.setAlpha(0f);
        qCardWrap.setTranslationX(60f);
        qOverlay.animate().alpha(1f).setDuration(130).start();
        qCardWrap.animate().translationX(0f).setDuration(170)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    // --- Canon-Style 3-Screen INFO Toggle (CLEAN / PRO HUD / PURE ZERO-HUD) ---

    private void cycleInfoScreen() {
        closeTray();
        int next = (hudView.getInfoLevel() + 1) % 3;
        if (next==HudOverlayView.INFO_PURE) beforeClean=hudView.getInfoLevel();
        hudView.setInfoLevel(next);
        savePrefs();
        applyInfoScreenLayout();
        String[] names = {"Display · Standard", "Display · Pro", "Display · Clean"};
        showToast(names[next]);
        // NV21 preview copies run only while the histogram is visible (0 CPU copy otherwise)
        syncPreviewFeed();
    }

    private void toggleCleanView() {
        int level=hudView.getInfoLevel();
        if (level==HudOverlayView.INFO_PURE) hudView.setInfoLevel(beforeClean);
        else {
            beforeClean=level;
            hudView.setInfoLevel(HudOverlayView.INFO_PURE);
        }
        savePrefs();
        applyInfoScreenLayout();
        syncPreviewFeed();
    }

    /** Modes with the 4:3 viewfinder of a photo. */
    private boolean photoView() { return currentMode==MODE_PHOTO || currentMode==MODE_PANO; }
    /** Modes that take 16 MP photos, with every exposure control. */
    private boolean stillControls(){return currentMode==MODE_PHOTO && hiRes16Mp || currentMode==MODE_PANO;}
    private int program(){return (tvIdx>0?1:0)+(isoIdx>0?2:0);}
    private boolean isManual(){return stillControls() && program()==3;}

    private void selectProgram(int mode){
        if (!stillControls() || busy.get()) return;
        ExposurePlanner.Plan p=currentPlan();
        if((mode&1)==0)tvIdx=0;
        else if(tvIdx==0){
            tvIdx=TV_COUNT-31; // 1/60 s
            double best=Double.MAX_VALUE;
            if(p!=null)for(int i=1;i<TV_LABELS.length;i++){
                double diff=Math.abs(Math.log(ExposurePlanner.seconds(TV_LABELS[i])/p.sec));
                if(diff<best){best=diff;tvIdx=i;}
            }
        }
        if((mode&2)==0)isoIdx=0;
        else if(isoIdx==0){
            isoIdx=4;
            if(p!=null)for(int i=1;i<=9;i++)if(isoNumber(i)==p.iso)isoIdx=i;
        }
        if(mode==0 || mode==3)currentEv=0;
        if(mode==0 && xenonMode!=0)setXenonMode(0);
        closeTray();
        exposureChanged();
        sayChange(PROGRAMS[mode]+" · "+PROGRAM_HINTS[mode]);
    }

    /** Shutter and ISO share limits for Auto. They are explained in the settings. */
    private void showLimitsKey() {
        if(!stillControls() || program()==3)return;
        trayActionBtn.setVisibility(View.VISIBLE);
        trayActionBtn.setText("Limits for Auto  ›");
        trayActionBtn.setTextColor(minTvIdx!=1 || maxAutoIsoIdx!=1?AMBER:Color.WHITE);
        trayActionBtn.setOnClickListener(new View.OnClickListener(){
            public void onClick(View v){ closeTray(); openPanel(settings); settings.show(PAGE_EXPOSURE); }
        });
    }

    private void layoutReadouts() {
        // At 4:3 the sensor fits the full screen height. Use its two black
        // margins, and keep the actual frame centered across display changes.
        boolean side = photoView();
        FrameLayout.LayoutParams dock=new FrameLayout.LayoutParams(side?RIGHT_RAIL_W:-1,side?-1:78);
        dock.gravity=side?Gravity.LEFT:Gravity.BOTTOM;
        if (!side) dock.rightMargin=RIGHT_RAIL_W;
        bottomDock.setLayoutParams(dock);
        bottomDock.setOrientation(side?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        bottomDock.setPadding(0,side?28:0,0,side?28:0);
        bottomDock.setBackgroundColor(side?Color.BLACK:0xbb000000);
        for(int i=0;i<bottomDock.getChildCount();i++)
            bottomDock.getChildAt(i).setLayoutParams(new LinearLayout.LayoutParams(side?-1:0,side?0:-1,1f));
        FrameLayout.LayoutParams row=(FrameLayout.LayoutParams)topBarRow.getLayoutParams();
        row.leftMargin=side?RIGHT_RAIL_W:0;
        row.rightMargin=RIGHT_RAIL_W;
        topBarRow.setLayoutParams(row);
        FrameLayout.LayoutParams scale=(FrameLayout.LayoutParams)proEvMeterWrap.getLayoutParams();
        scale.rightMargin=side?0:RIGHT_RAIL_W/2;
        scale.bottomMargin=side?14:94;
        proEvMeterWrap.setLayoutParams(scale);
    }

    /** The still modes that have one picture to take. */
    private boolean touchShoots() { return currentMode==MODE_PHOTO || currentMode==MODE_RAPID || currentMode==MODE_DOUBLE; }

    private void updateTouchKey() {
        // While it is on it stays visible even in the Clean view, so a stray tap is no surprise.
        boolean show=touchShoots() && activeTray==TRAY_NONE && (touchShutter || hudView.getInfoLevel()!=HudOverlayView.INFO_PURE);
        touchKey.setVisibility(show ? View.VISIBLE : View.GONE);
        touchKey.setPage(touchShutter ? 1 : 0);
        touchKey.setContentDescription(touchShutter ? "Touch shutter on" : "Touch shutter off");
        boolean side=photoView();
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)touchKey.getLayoutParams();
        lp.leftMargin=side ? RIGHT_RAIL_W+10 : 10;
        lp.bottomMargin=side ? 10 : 84;
        touchKey.setLayoutParams(lp);
    }

    private void updateRailVisibility() {
        boolean pure=hudView.getInfoLevel()==HudOverlayView.INFO_PURE;
        topTimerPill.setVisibility((pure && timerIdx==0) || currentMode==MODE_VIDEO ? View.INVISIBLE : View.VISIBLE);
    }

    private void applyInfoScreenLayout() {
        layoutReadouts();
        updateRailVisibility();
        int lvl = hudView.getInfoLevel();
        boolean pure = (lvl == HudOverlayView.INFO_PURE);
        boolean pro = (lvl == HudOverlayView.INFO_PRO);
        boolean trayOpen = (activeTray != TRAY_NONE);
        glView.setZebra(pro && zebra && currentMode!=MODE_VIDEO);
        hudView.setFrame(frameIdx);

        // Adjust gallery-centered viewfinder framing for pure stealth vs normal rail
        glView.setRightInset(0);
        syncHudViewport();

        topBarRow.setVisibility(pure || videoRecorder.isRecording() || panorama!=null ? View.GONE : View.VISIBLE);
        proStatusPill.setVisibility(pro ? View.VISIBLE : View.GONE);
        bottomDock.setVisibility((pure || trayOpen || panorama!=null) ? View.GONE : View.VISIBLE);
        updateTouchKey();
        proEvMeterWrap.setVisibility((hudView.showsGuide(HudOverlayView.GUIDE_EV) && !trayOpen) ? View.VISIBLE : View.GONE);
        updateBatteryUi();
        syncLevelSensor();

        rightRail.setBackgroundColor(photoView() ? Color.BLACK : 0x79000000);
        qBtn.setVisibility(pure ? View.INVISIBLE : View.VISIBLE);
        thumbView.setVisibility(pure ? View.INVISIBLE : View.VISIBLE);
        showPanorama();
        infoBtn.setPage(lvl);
        infoBtn.setContentDescription(pure ? "Clean view" : pro ? "Pro view" : "Standard view");
    }

    private void updateRecipeButtons() {
        SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
        for(int slot=0;slot<recipeButtons.length;slot++) {
            int look=prefs.getInt("recipe"+slot+"_look",-1);
            boolean saved=look>=0 && look<FilmLooks.LOOK_NAMES.length;
            recipeButtons[slot].setText((char)('A'+slot)+"  "+(saved?FilmLooks.DISPLAY_NAMES[look]:"empty"));
            recipeButtons[slot].setTextColor(saved?FilmLooks.FILM_ACCENTS[look]:SLATE_TXT);
        }
    }

    // A recipe never changes exposure, flash, timer or focus.
    private void storeRecipe(int slot) {
        String key="recipe"+slot+"_";
        getSharedPreferences(PREFS,MODE_PRIVATE).edit()
                .putInt(key+"look",currentLook).putInt(key+"tone",toneIdx)
                .putInt(key+"grain",grainLevel).putInt(key+"tint",bwTint)
                .putInt(key+"wb",wbIdx).putInt(key+"ab",wbShiftAB).putInt(key+"gm",wbShiftGM)
                .putInt(key+"sharp",sharpMode).putBoolean(key+"dr",dr400).apply();
        updateRecipeButtons();
        showToast("Saved as look "+(char)('A'+slot));
    }

    private void recallRecipe(int slot) {
        if (busy.get() || videoRecorder.isRecording()) { showToast("Camera busy"); return; }
        String key="recipe"+slot+"_";
        SharedPreferences p=getSharedPreferences(PREFS,MODE_PRIVATE);
        if (!p.contains(key+"look")) { showToast("Empty · hold it to save the look you have now"); return; }
        rememberFilm(clampIdx(p.getInt(key+"look",0),FilmLooks.LOOK_NAMES.length));
        toneIdx=clampIdx(p.getInt(key+"tone",1),FilmLooks.TONE_LABELS.length);
        grainLevel=clampIdx(p.getInt(key+"grain",0),FilmLooks.GRAIN_LABELS.length);
        bwTint=clampIdx(p.getInt(key+"tint",0),FilmLooks.BW_TINT_LABELS.length);
        sharpMode=clampIdx(p.getInt(key+"sharp",0),SHARP_LABELS.length);
        dr400=p.getBoolean(key+"dr",true);
        wbShiftAB=Math.max(-6,Math.min(6,p.getInt(key+"ab",0)));
        wbShiftGM=Math.max(-6,Math.min(6,p.getInt(key+"gm",0)));
        glView.setFilmLook(currentLook);
        glView.setGrainLevel(grainLevel);
        glView.setToneIndex(toneIdx);
        glView.setBwTint(bwTint);
        selectWb(clampIdx(p.getInt(key+"wb",0),WB_LABELS.length));
        toggleQMenu(false);
        showToast("Look "+(char)('A'+slot)+" · "+FilmLooks.LOOK_NAMES[currentLook]);
    }

    private void refreshAllUi() {
        modeKey.setText(MODE_NAMES[currentMode]+(currentMode==MODE_PHOTO && !hiRes16Mp ? " 4 MP" : ""));
        String lookDisp = FilmLooks.DISPLAY_NAMES[currentLook];
        if (currentLook == FilmLooks.LOOK_ACROS && bwTint > 0) {
            lookDisp = bwTint == 1 ? "Acros · Warm" : "Acros · Cool";
        }
        topLookTxt.setText(lookDisp);
        updateRailVisibility();

        // Floating Exposure Dock
        updateDockTelemetry();
        topFlashPill.setVisibility(flashAllowed()?View.VISIBLE:View.GONE);
        boolean flashOn = (xenonMode > 0);
        topFlashTxt.setShadowLayer(4,0,1,Color.BLACK);
        topFlashIcon.setFlashState(xenonMode);
        // Flash off is just a quiet icon; the label appears only when it fires
        topFlashTxt.setText(flashOn ? (XENON_LABELS[xenonMode] + " " + FLASH_PWR_LABELS[flashPowerIdx]) : "");
        topFlashTxt.setVisibility(flashOn ? View.VISIBLE : View.GONE);
        topFlashTxt.setTextColor(xenonMode == 1 ? AMBER : GOLD);
        topFlashPill.setPadding(flashOn ? 14 : 15, 0, flashOn ? 16 : 15, 0);

        int ts0 = TIMER_SECS[timerIdx];
        topTimerPill.setText(ts0>0 ? String.valueOf(ts0) : "");
        topTimerPill.setTextColor(ts0>0 ? AMBER : 0xffeeeeea);

        // Pro shortcuts: usual colors at default, amber once you've changed them
        proChipAf.setText(AF_LABELS[afModeIdx]);
        proChipAf.setTextColor(afModeIdx == 0 ? Color.WHITE : AMBER);
        boolean wbChanged = wbIdx > 0 || wbShiftAB != 0 || wbShiftGM != 0;
        String wbShiftStr = (wbShiftAB == 0 && wbShiftGM == 0) ? "" : (" " + WbShiftGridView.formatShift(wbShiftAB, wbShiftGM));
        proChipWb.setText(WB_LABELS[wbIdx] + wbShiftStr);
        proChipWb.setTextColor(wbChanged ? AMBER : Color.WHITE);
        evScaleView.invalidate();

        if (qOverlay.getVisibility()==View.VISIBLE) settings.refresh();
        updateBatteryUi();

        updateShutterVisual();
    }

    private static int isoNumber(int idx){
        return idx==0?0:idx==9?10000:idx==10?20000:Integer.parseInt(ISO_VALS[idx]);
    }

    private ExposurePlanner.Meter reading(){
        ExposurePlanner.Meter sample=meter;
        return sample!=null && sample.valid(currentZoomLevel,android.os.SystemClock.elapsedRealtime())?sample:null;
    }

    private ExposurePlanner.Plan currentPlan(){
        PanoShoot pano=panorama;
        ExposurePlanner.Plan held=pano!=null && pano.plan!=null?pano.plan:armedPlan;
        if(held!=null)return held;
        if(!stillControls() || xenonMode!=0)return null;
        return ExposurePlanner.plan(reading(),TV_INDICES[tvIdx],TV_ISPD_DENOM[tvIdx],isoNumber(isoIdx),
                ExposurePlanner.floor(minTvIdx,equivalentMm[currentZoomLevel]),MAX_ISO_VALS[maxAutoIsoIdx]);
    }

    private void fitReadout(TextView value) {
        float maxSize=14f*getResources().getDisplayMetrics().scaledDensity;
        float width=value.getPaint().measureText(value.getText().toString());
        float size=width>0 ? Math.min(maxSize,value.getTextSize()*(RIGHT_RAIL_W-12)/width) : maxSize;
        if (Math.abs(value.getTextSize()-size)>.2f)
            value.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,size);
    }

    private void updateDockTelemetry() {
        boolean still=stillControls(),tv=still && tvIdx>0,manual=isManual();
        ExposurePlanner.Plan p=currentPlan();
        double err=p!=null?p.errorEv:0;
        glView.setNightGain(p!=null?p.push():still?ISO_NIGHT_GAIN[isoIdx]:1f);
        glView.setPreviewEv(ExposurePlanner.previewEv(reading(),p));
        boolean video=currentMode==MODE_VIDEO;
        dockLblTv.setText(video?"Video":p!=null&&p.belowFloor?"Slow shutter":"Shutter");
        dockValTv.setText(video?(videoRecorder.isRecording()?"REC":"1080p"):p!=null?p.timeText():tv?TV_LABELS[tvIdx]:liveShutter);
        dockValTv.setTextColor(video&&videoRecorder.isRecording()?CRIMSON:tv?AMBER:p!=null&&p.belowFloor?GOLD:Color.WHITE);
        dockLblFnum.setText(video?"Rate":still?"Exposure":"Iris");
        String iris=String.format(Locale.US,"f/%.1f",still && (meter==null || liveFNum>6)?ExposurePlanner.APERTURE[currentZoomLevel]:liveFNum);
        dockValFnum.setText(video?"30fps":still?PROGRAMS[program()]:iris);
        dockValFnum.setTextColor(still && program()!=0?AMBER:Color.WHITE);
        dockLblFocal.setText(still?iris:"Lens");
        fitReadout(dockValFnum);
        dockValIso.setText(p!=null?p.isoText():isoIdx>0?ISO_VALS[isoIdx]:liveAutoIso>0?String.valueOf(liveAutoIso):"—");
        dockValIso.setTextColor(isoIdx>0?AMBER:Color.WHITE);
        fitReadout(dockValTv);
        fitReadout(dockValIso);
        zoomRing.update(currentZoomLevel,equivalentMm.length-1);
        dockValFocal.setText(equivalentMm[currentZoomLevel]+"mm");
        fitReadout(dockValFocal);
        boolean showMeter=manual || tv && Math.abs(err)>.55;
        displayEv=showMeter?(float)Math.max(-2,Math.min(2,err)):currentEv/3f;
        evScaleView.invalidate();
        dockLblEv.setText(showMeter?"Meter":"EV");
        if(showMeter){
            dockValEv.setText(reading()==null?"—":String.format(Locale.US,"%+.1f",err));
            dockValEv.setTextColor(Math.abs(err)>.55?GOLD:Color.WHITE);
        }else{
            dockValEv.setText(currentEv==0?"0.0":String.format(Locale.US,"%+.1f",currentEv/3f));
            dockValEv.setTextColor(currentEv==0?Color.WHITE:AMBER);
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
            if (slitActive || panorama!=null || currentMode == MODE_VIDEO) c = CRIMSON;
            else if (currentMode == MODE_DOUBLE && doubleExpFirst != null) c = MINT;
            else if (currentMode == MODE_SLIT || currentMode == MODE_PANO) c = AMBER;
            else if (currentMode == MODE_RAPID) c = CYAN;
            d.setColor(c);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(68, 68);
            lp.gravity = Gravity.CENTER;
            shutterCore.setLayoutParams(lp);
        }
        shutterCore.setBackgroundDrawable(d);
    }

    /** The settings already show what was chosen. */
    private void sayChange(String text) { if (qOverlay.getVisibility()!=View.VISIBLE) showToast(text); }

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
        cancelInspection();
        resumed=false;
        dropFocusAhead=true;
        if (activeTray==TRAY_FILM) closeTray();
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
            ecoSleepPctTxt.setText("Battery  " + battPct + "%" + (battCharging ? "  ·  Charging" : ""));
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
        if (loupe!=null) { lastInteractionMs=System.currentTimeMillis(); return; }
        if (reviewRequested || reopening!=null || pendingSavePath!=null ||
                videoRecorder.isRecording() || busy.get() || focusBusy.get() || slitActive || panorama!=null) {
            glView.pace(null,0);
            lastInteractionMs = System.currentTimeMillis();
            return;
        }
        long idle = System.currentTimeMillis() - lastInteractionMs;
        if (reviewLayer==null && photoView() && !ecoSleeping && idle>=5000) {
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
                || videoRecorder.isRecording() || slitActive || panorama!=null || pendingSavePath!=null) return;
        cancelInspection();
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
                        boolean needPrevCb = !isVideo && (!photoView() || hudView.showsGuide(HudOverlayView.GUIDE_HIST));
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
                    fastReady=driveMode!=DrivePolicy.QUALITY && IspLine.open();
                    // The prompt pauses this screen. Asking on every resume would repeat it forever.
                    if (driveMode!=DrivePolicy.QUALITY && !fastReady && !rootAsked) uiHandler.postDelayed(askForFast,1500);
                    final SecCameraBridge c = new SecCameraBridge();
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
                        @Override public void onZoomLevel(int level) { // This callback reports motion status, not the lens position.
                            if(cam==c) scheduleZoomReadback(); }
                    });
                    c.setTelemetryListener(new SecCameraBridge.TelemetryListener() {
                        @Override public void onTelemetry(String shutterStr, float fNum, int iso, float lv, int p1, int p2) {
                            if (cam!=c)return;
                            if (busy.get() || armedPlan!=null)return; // The meter would report our own lock.
                            long now=android.os.SystemClock.elapsedRealtime();
                            if(now<acceptMeterAt)return;
                            double sec=ExposurePlanner.seconds(shutterStr);
                            if(sec<=0 || iso<=0)return;
                            meter=ExposurePlanner.Meter.next(meter,sec,iso,fNum,currentZoomLevel,now);
                            lastMeter=meter;
                            lastMeterEv=currentEv;
                            liveShutter = shutterStr;
                            if (fNum >= 2.0f && fNum <= 16.0f) liveFNum = fNum;
                            liveAutoIso = iso;
                            uiHandler.post(new Runnable() {
                                @Override public void run() { updateDockTelemetry(); }
                            });
                        }
                    });
                    configureAndStartPreview(c);
                    procExec.execute(ImageProcessor.PREPARE_SAVE);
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
        boolean isPhoto43 = photoView();
        boolean isVideo = (currentMode == MODE_VIDEO);
        boolean use16Mp = stillControls();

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
        boolean needPrevCb = !isVideo && (!photoView() || hudView.showsGuide(HudOverlayView.GUIDE_HIST));
        if (needPrevCb) attachPreviewBuffers(c);
        else c.setPreviewCallbackWithBuffer(null);
        invalidateMeter();
        c.startPreview();
        updateZoomDisplay(c.getCurrentZoomLevel());
        scheduleZoomReadback();
        applyFujiIspRegisters(c, true);
        applyMains(c);
        if (use16Mp && xenonMode!=0 && ISO_ISPD_BOOST[isoIdx] > 0) c.setElectronicIsoValue(ISO_ISPD_BOOST[isoIdx]);
        engageContinuousAfIfEnabled(c);
        if (xenonMode > 0 && use16Mp) applyXenonIspRegisters(c, true);
    }

    private void invalidateMeter(){
        meter=null;
        acceptMeterAt=android.os.SystemClock.elapsedRealtime()+120;
    }

    private void applyExposureParamsToObj(SecCameraBridge c,Object p,boolean use16Mp) throws Exception {
        // Keep metering live, even in Tv and M. Only the capture switches to M.
        // Otherwise AutoParameters reports our lock instead of scene brightness.
        if(use16Mp){
            c.setParam(p,"mode","a");
            c.setParam(p,"aperture","f2.8");
        }
        c.setParam(p,"iso",use16Mp && xenonMode==0?"auto":ISO_HAL_VALS[isoIdx]);
        c.setExposureCompensation(p,use16Mp && isManual()?0:currentEv);
    }

    private int mains() {
        if (mainsIdx!=0) return mainsIdx==1 ? 50 : 60;
        java.util.TimeZone zone=java.util.TimeZone.getDefault();
        return ExposurePlanner.mainsAt(zone.getID(),zone.getRawOffset()/3600000);
    }

    /** The camera library takes the frequency from its sales region and ignores a request, so tell the ISP. Lasts until the camera closes. */
    private void applyMains(SecCameraBridge c) {
        ExposurePlanner.mains=mains();
        if (c.writeIspReg(0x03,0x06,ExposurePlanner.mains==60 ? 2 : 1)) return;
        ExposurePlanner.mains=50;
        Log.w(TAG,"Lamp flicker setting refused");
    }

    private void applyXenonParamsToObj(SecCameraBridge c, Object p) throws Exception {
        boolean on = flashAllowed() && xenonMode>0;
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

    private void applyAfParamToObj(SecCameraBridge c, Object p) throws Exception {
        if (afModeIdx == 0) c.setParam(p, "focus-mode", "continuous");
        else if (afModeIdx == 1) c.setParam(p, "focus-mode", "auto");
        else if (afModeIdx == 2) c.setParam(p, "focus-mode", "macro");
        else c.setParam(p, "focus-mode", "infinity");
    }

    private void engageContinuousAfIfEnabled(SecCameraBridge c) {
        if (afModeIdx == 0 && c != null && panorama==null) c.startContinuousAF(); // A panorama keeps its first focus.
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
        armedBurst=null;
        armedPlan=null;
        focusedAt=0;
        focusTriedAt=0;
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
        if((targetMode!=0?!flashAllowed():!stillControls()) || busy.get())return;
        xenonMode = clampIdx(targetMode, XENON_LABELS.length);
        savePrefs();
        refreshAllUi();
        final int mode = xenonMode;
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null) return;
                try {
                    Object p = cam.getParameters();
                    if(!stillControls() || mode!=xenonMode)return;
                    invalidateMeter();
                    applyExposureParamsToObj(cam,p,true);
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
        if (!hiRes16Mp) { xenonMode=0; if(isoIdx>7)isoIdx=0; }
        savePrefs();
        refreshAllUi();
        sayChange(hiRes16Mp ? "16 MP" : "4 MP");
        if (currentMode == MODE_PHOTO && cam != null) reconfigureCameraAsync();
    }

    private void exposureChanged(){
        invalidateMeter();
        savePrefs();
        refreshAllUi();
        camExec.execute(new Runnable(){
            public void run(){
                if(cam==null)return;
                try{
                    Object p=cam.getParameters();
                    applyExposureParamsToObj(cam,p,stillControls());
                    cam.setParameters(p);
                    if(stillControls() && xenonMode!=0 && ISO_ISPD_BOOST[isoIdx]!=0)
                        cam.setElectronicIsoValue(ISO_ISPD_BOOST[isoIdx]);
                    invalidateMeter();
                }catch(Throwable t){Log.w(TAG,"Exposure setup",t);showToast("Exposure update failed");}
            }
        });
    }

    private void selectShutterSpeed(int idx) {
        if(!stillControls() || busy.get())return;
        tvIdx=clampIdx(idx,TV_LABELS.length);
        if(isManual())currentEv=0;
        exposureChanged();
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
        applyInfoScreenLayout();
        if(!flashAllowed())xenonMode=0;
        if(!stillControls() && isoIdx>7)isoIdx=0;
        savePrefs();
        refreshAllUi();

        if (newMode == MODE_PHOTO) showToast(hiRes16Mp ? "Photo · 16 MP" : "Photo · 4 MP");
        else if (newMode == MODE_VIDEO) showToast("Video · 1080p 30 fps");
        else if (newMode == MODE_RAPID) showToast("Rapid · instant capture from preview");
        else if (newMode == MODE_DOUBLE) showToast("Double exposure · shoot the first frame");
        else if (newMode == MODE_SLIT) showToast("Slit-scan · " + (slitVertical ? "vertical" : "horizontal"));
        if (oldMode!=newMode) centerFocusPoint();

        if (previewKind(oldMode)!=previewKind(newMode) && cam != null) reconfigureCameraAsync();
    }

    /** Modes of one kind share the camera's preview and photo setup. */
    private int previewKind(int mode) {
        return mode==MODE_VIDEO ? 0 : mode==MODE_PANO || mode==MODE_PHOTO && hiRes16Mp ? 1 : mode==MODE_PHOTO ? 2 : 3;
    }

    private void cancelCreativeState() {
        slitActive = false;
        if (doubleExpFirst != null) { doubleExpFirst.recycle(); doubleExpFirst = null; }
        hudView.setGhostOverlay(null, 0);
        hudView.setLiveSlit(null, -1f, false);
        finishPanorama();
        updateShutterVisual();
    }

    private void applyFujiIspRegisters(SecCameraBridge c) {
        applyFujiIspRegisters(c, false);
    }

    private void applyFujiIspRegisters(SecCameraBridge c, boolean force) {
        if (c == null) return;
        int effAB = FilmLooks.ISP_BASE_AB[currentLook] + wbShiftAB;
        int effGM = FilmLooks.ISP_BASE_GM[currentLook] + wbShiftGM;
        int effTone = FilmLooks.ISP_BASE_TONE[currentLook];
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

    private void rememberFilm(int idx) {
        if (currentLook!=idx) previousLook=currentLook;
        currentLook=idx;
    }

    private void selectFilmLook(int idx) {
        rememberFilm(idx);
        glView.setFilmLook(idx);
        savePrefs();
        refreshAllUi();
        applyFujiIspAsync();
    }

    private void selectIso(int idx) {
        if(busy.get())return;
        isoIdx=idx;
        if(isManual())currentEv=0;
        exposureChanged();
        if(idx>=9)showToast("Hardware ISO 5000 + digital push");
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
        focusedAt = 0;
        focusTriedAt = 0;
        savePrefs();
        refreshAllUi();
        sayChange("Focus · " + AF_NAMES[idx]);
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
        if(isManual() || busy.get())return;
        final int clamped = Math.max(-6, Math.min(6, target));
        if (clamped == currentEv) return;
        currentEv = clamped;
        invalidateMeter();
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
        dropFocusAhead=true;
        zoomMovedAt=android.os.SystemClock.elapsedRealtime();
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                try {
                    cam.setZoomStep(target);
                    scheduleZoomReadback();
                    focusLockedRecently = false;
                    engageContinuousAfIfEnabled(cam);
                } catch (Throwable ignored) {}
            }
        });
    }

    // --- Tack-Sharp Autofocus ---

    private void triggerTouchFocus(final float nx, final float ny) { triggerTouchFocus(nx,ny,false); }

    private void aimAt(float x,float y) {
        afMoved=true;
        afX=x;
        afY=y;
        hudView.setFocusPoint(x,y);
    }

    private void centerFocusPoint() {
        if (FinderTools.centered(afX,afY)) return;
        aimAt(.5f,.5f);
        focusTriedAt=0;
    }

    /**
     * @param reuse for the shutter button, which passes its half-press point on every shot. Keeps a
     * focus from the last few seconds if nothing has moved, and the outcome of focusing ahead, good
     * or bad, once.
     */
    private void triggerTouchFocus(final float nx, final float ny, final boolean reuse) {
        if (!reuse) aimAt(nx,ny);
        if (panorama!=null || busy.get() || !focusBusy.compareAndSet(false, true)) return;
        if (!reuse) dropFocusAhead=true;
        hudView.setAfState(HudOverlayView.AF_FOCUSING, nx, ny);
        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null) { focusBusy.set(false); return; }
                try {
                    long now=android.os.SystemClock.elapsedRealtime();
                    boolean still=reuse && !afMoved && DrivePolicy.focusStillGood(now,focusTriedAt,focusedZoom,
                            currentZoomLevel,gyroTrigger.lastMotion(),gyroTrigger.sensing(now));
                    boolean locked=still && focusedAt!=0,keep=locked || still && aheadFresh;
                    aheadFresh=false;
                    if (!keep) {
                        cam.stopContinuousAF();
                        cam.cancelAutoFocus();
                        if (nx==afX && ny==afY) afMoved=false;
                        if (afModeIdx != 2 && afModeIdx != 3) cam.setTouchFocusArea(nx, ny);
                        final CountDownLatch latch = new CountDownLatch(1);
                        final AtomicBoolean okRef = new AtomicBoolean(false);
                        cam.autoFocus(new SecCameraBridge.AfListener() {
                            @Override public void onAutoFocus(boolean ok) { okRef.set(ok); latch.countDown(); }
                        });
                        latch.await(2500, TimeUnit.MILLISECONDS);
                        locked = okRef.get();
                    } else Log.i("ECamReview","half-press kept the focus from "+(now-focusTriedAt)+" ms ago, good="+locked);
                    hudView.setAfState(locked ? HudOverlayView.AF_LOCKED : HudOverlayView.AF_FAILED);
                    if (!keep) noteFocus(locked,currentZoomLevel);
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
                                        if (cam != null && !busy.get() && panorama==null) {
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

        if (panorama!=null) desired="zoom-stop"; // All photos need the same focal length.
        if (desired.equals(activeZoomAction)) return;
        activeZoomAction = desired;
        dropFocusAhead=true;
        zoomMovedAt=android.os.SystemClock.elapsedRealtime();
        final String act = desired;

        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null || busy.get()) return;
                releaseArmed();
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
        settlePolls=0;
        if (!"zoom-stop".equals(act)) uiHandler.postDelayed(zoomPollTask, 115L);
        else scheduleZoomReadback();
    }

    private void stopZoomImmediately() {
        teleSlowHeld = teleFastHeld = wideSlowHeld = wideFastHeld = false;
        updateContinuousZoomMotor();
    }

    private void scheduleZoomReadback(){
        uiHandler.post(new Runnable(){public void run(){
            if(cam==null || !"zoom-stop".equals(activeZoomAction))return;
            if(settlePolls==0){
                uiHandler.removeCallbacks(zoomPollTask);
                uiHandler.postDelayed(zoomPollTask,80);
            }
            settlePolls=6;
        }});
    }

    private void readFocal(SecCameraBridge c,final int step){
        if(step<0 || step>=equivalentMm.length)return;
        final int mm=c.equivalentMm();
        Log.i("ECamMeter","lens="+step+" sensorEq="+mm);
        if(Math.abs(mm-ExposurePlanner.MM[step])<=Math.max(3,ExposurePlanner.MM[step]/10)){
            uiHandler.post(new Runnable(){public void run(){
                equivalentMm[step]=mm;
                if(currentZoomLevel==step)updateDockTelemetry();
            }});
        }
    }

    private void updateZoomDisplay(final int level) {
        if(level<0 || level>=ExposurePlanner.MM.length)return;
        if(currentZoomLevel!=level){
            currentZoomLevel=level;
            zoomMovedAt=android.os.SystemClock.elapsedRealtime();
            // The old reading stays usable, corrected for the lens opening, until a new one arrives.
            ExposurePlanner.Meter m=meter;
            if(m!=null)meter=m.at(level);
            acceptMeterAt=zoomMovedAt+120;
        }
        uiHandler.post(new Runnable(){public void run(){
            if(lastLoggedStep!=level){
                lastLoggedStep=level;
                Log.i("ECamMeter","zoom="+level+" eq="+equivalentMm[level]);
            }
            updateDockTelemetry();
        }});
    }

    // =========================================================================
    // SHUTTER DISPATCH: 16MP PHOTO, 1080p VIDEO, RAPID, 2X, SLIT-SCAN
    // =========================================================================

    private void onShutterPressed() { onShutterPressed(false); }

    /** @param one a tap on the screen, which takes one photo in every drive. A burst needs the button. */
    private void onShutterPressed(boolean one) {
        onePhoto=one;
        cancelInspection();
        if (qOverlay.getVisibility() == View.VISIBLE) { toggleQMenu(false); return; }
        if (activeTray != TRAY_NONE) { closeTray(); return; }
        if (currentMode == MODE_VIDEO) {
            if (videoRecorder.isRecording()) stopVideoRecordingAsync();
            else startVideoRecordingAsync();
            return;
        }
        if (slitActive) { finishSlitScan(); return; }
        if (panorama!=null) { finishPanorama(); return; }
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
        else if (currentMode == MODE_PANO) { if (panorama==null) startPanorama(); else capturePhoto(); }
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
                                topBarRow.setVisibility(View.GONE);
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
                        applyInfoScreenLayout();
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

    private boolean holdToShoot() {
        return fastReady && driveMode==DrivePolicy.BURST && currentMode==MODE_PHOTO && hiRes16Mp && xenonMode==0 && TIMER_SECS[timerIdx]==0;
    }

    private void releaseShutter() {
        shutterHeld=false;
        final QuickBurst burst=activeBurst;
        // The HAL command blocks briefly. Keep it off the UI thread.
        if (burst!=null) new Thread("ECamBurstStop") {
            public void run() { burst.requestStop(); }
        }.start();
    }

    private void selectDrive(final int mode) {
        driveMode=mode;
        quickStalls=0;
        fastReady=mode!=DrivePolicy.QUALITY && IspLine.open();
        savePrefs();
        refreshAllUi();
        if (mode!=DrivePolicy.QUALITY && !fastReady) askForFast.run();
    }

    private static volatile boolean rootAsked; // Once per app start. The Drive tile can ask again.
    private final AtomicBoolean askingRoot=new AtomicBoolean();
    /**
     * Fast drives need root once per boot. Asked while the viewfinder already runs, never at boot,
     * and away from the camera worker, because SuperSU can wait for an answer. Until then every
     * shot uses Quality.
     */
    private final Runnable askForFast=new Runnable() {
        public void run() {
            if (driveMode==DrivePolicy.QUALITY || !wantsCamera() || !askingRoot.compareAndSet(false,true)) return;
            rootAsked=true;
            new Thread("ECamRoot") {
                public void run() {
                    final boolean granted=IspLine.request();
                    askingRoot.set(false);
                    uiHandler.post(new Runnable() {
                        public void run() {
                            if (driveMode==DrivePolicy.QUALITY) return;
                            fastReady=granted;
                            refreshAllUi();
                            // Keep the choice, so a missed prompt is asked again at the next start.
                            if (!granted) showToast("Fast shooting is off · Settings, Shutter button, to allow root");
                        }
                    });
                }
            }.start();
        }
    };

    private boolean suitsQuick(ExposurePlanner.Plan p) {
        return fastReady && p!=null && stillControls() && xenonMode==0 && quickStalls<2
                && DrivePolicy.useBurst(driveMode,p.sec);
    }

    private boolean autoExposure() { return tvIdx==0 && isoIdx==0; }

    /** The exposure to shoot. Automatic ones use speeds the sensor really keeps, and fast drives shorten dim ones. */
    private ExposurePlanner.Plan drivePlan(ExposurePlanner.Plan p) {
        if (p==null || !autoExposure()) return p;
        return fastReady && DrivePolicy.dim(driveMode,true,p.sec)
                ? p.dim(equivalentMm[currentZoomLevel],ExposurePlanner.mains) : p.flickerFree(ExposurePlanner.mains).leveled();
    }

    private void armQuick() {
        if (busy.get() || videoRecorder.isRecording()) return;
        final ExposurePlanner.Plan plan=drivePlan(planForShot());
        if (!suitsQuick(plan)) return;
        camExec.execute(new Runnable() {
            public void run() {
                if (cam==null || armedBurst!=null || !halfHeld || busy.get()) return;
                try { armFor(plan); }
                catch (Throwable t) { Log.w(TAG,"Half-press lock",t); releaseArmed(); }
            }
        });
    }

    // Camera worker only, like the two methods below.
    private QuickBurst armFor(ExposurePlanner.Plan plan) throws Exception {
        QuickBurst burst=new QuickBurst(cam,quickDir(),glView);
        armedBurst=burst;
        applyFujiIspRegisters(cam,false);
        glView.takeLevel();
        burst.arm(plan.hal,plan.denom,String.valueOf(Math.min(3200,plan.iso)),plan.boost(),true,currentZoomLevel);
        armedFrames=glView.framesSeen();
        armedAt=android.os.SystemClock.elapsedRealtime();
        armedPlan=plan;
        return burst;
    }

    private void releaseArmed() {
        QuickBurst burst=armedBurst;
        armedBurst=null;
        armedPlan=null;
        if (burst==null || cam==null) return;
        burst.disarm();
        try {
            Object p=cam.getParameters();
            applyExposureParamsToObj(cam,p,true);
            cam.setParameters(p);
        } catch (Throwable t) { Log.w(TAG,"Release lock",t); }
        invalidateMeter();
    }

    private void releaseHalfPress() {
        halfHeld=false;
        // Runs after a capture that the same press started. That capture takes the lock with it.
        camExec.execute(new Runnable() { public void run() { releaseArmed(); } });
    }

    /** The current plan, or the one from a moment ago while the meter restarts after a shot. */
    private ExposurePlanner.Plan planForShot() {
        String key=tvIdx+":"+isoIdx+":"+minTvIdx+":"+maxAutoIsoIdx+":"+currentEv+":"+currentZoomLevel;
        long now=android.os.SystemClock.elapsedRealtime();
        ExposurePlanner.Plan p=currentPlan();
        if (p!=null) { lastPlan=p; lastPlanKey=key; lastPlanAt=now; return p; }
        if (!stillControls() || xenonMode!=0) return null;
        if (lastPlan!=null && key.equals(lastPlanKey) && now-lastPlanAt<4000) return lastPlan;
        // The lens moved, or a setting changed, since then.
        ExposurePlanner.Meter m=lastMeter;
        if (m==null || now-m.at>4000 || lastMeterEv!=currentEv) return null;
        return ExposurePlanner.plan(m.at(currentZoomLevel),TV_INDICES[tvIdx],TV_ISPD_DENOM[tvIdx],isoNumber(isoIdx),
                ExposurePlanner.floor(minTvIdx,equivalentMm[currentZoomLevel]),MAX_ISO_VALS[maxAutoIsoIdx]);
    }

    private void focusForShot() throws Exception {
        long now=android.os.SystemClock.elapsedRealtime();
        // This press already tried to focus. Shoot rather than hunt again.
        if (!afMoved && now-focusTriedAt<(halfHeld ? 8000 : 1500)) return;
        // Nothing has moved since the last attempt, so another would end the same way, good or bad.
        // Continuous focus watches the center. A point chosen elsewhere has to be focused for the shot.
        boolean aside=!FinderTools.centered(afX,afY);
        if (afModeIdx!=1 && !(afModeIdx==0 && aside)) return;
        if (!afMoved && (focusLockedRecently || DrivePolicy.focusStillGood(now,focusTriedAt,focusedZoom,
                currentZoomLevel,gyroTrigger.lastMotion(),gyroTrigger.sensing(now)))) return;
        if (afModeIdx==0) { cam.stopContinuousAF(); cam.cancelAutoFocus(); }
        if (aside || afMoved) cam.setTouchFocusArea(afX,afY);
        afMoved=false;
        hudView.setAfState(HudOverlayView.AF_FOCUSING, afX, afY);
        final CountDownLatch done=new CountDownLatch(1);
        final int zoom=currentZoomLevel;
        cam.autoFocus(new SecCameraBridge.AfListener() {
            @Override public void onAutoFocus(boolean ok) {
                hudView.setAfState(ok ? HudOverlayView.AF_LOCKED : HudOverlayView.AF_FAILED);
                noteFocus(ok,zoom);
                done.countDown();
            }
        });
        done.await(1500, TimeUnit.MILLISECONDS);
    }

    /** True when nothing else needs the camera and this composition has not been focused yet. */
    private boolean wantsFocusAhead() {
        if (!focusAhead || cam==null || !isForeground || !photoView() || panorama!=null || afModeIdx!=1 || ecoDimmed || ecoSleeping
                || busy.get() || focusBusy.get() || halfHeld || armedBurst!=null || focusLockedRecently || pendingShot
                || reviewLayer!=null || reviewRequested || !"zoom-stop".equals(activeZoomAction) || videoRecorder.isRecording()) return false;
        long now=android.os.SystemClock.elapsedRealtime();
        return DrivePolicy.focusAhead(now,Math.max(aheadAt,focusTriedAt),focusedZoom,currentZoomLevel,zoomMovedAt,
                gyroTrigger.lastMotion(),gyroTrigger.sensing(now));
    }

    // Runs on the main thread about seven times a second while the camera is still.
    private final Runnable focusAheadCheck=new Runnable() {
        public void run() {
            if (!wantsFocusAhead() || !aheadQueued.compareAndSet(false,true)) return;
            dropFocusAhead=false;
            camExec.execute(new Runnable() {
                public void run() {
                    try { if (wantsFocusAhead()) focusAheadNow(); }
                    catch (Throwable t) { Log.w(TAG,"Focus ahead",t); aheadAt=android.os.SystemClock.elapsedRealtime(); }
                    finally { aheadQueued.set(false); }
                }
            });
        }
    };

    /** Camera worker only. Holds it until the lens is focused, so nothing else talks to the camera meanwhile. A zoom ends it. */
    private void focusAheadNow() throws Exception {
        final CountDownLatch done=new CountDownLatch(1);
        final AtomicBoolean good=new AtomicBoolean();
        final int zoom=currentZoomLevel;
        long from=android.os.SystemClock.elapsedRealtime();
        afMoved=false;
        cam.setTouchFocusArea(afX,afY);
        cam.autoFocus(new SecCameraBridge.AfListener() {
            @Override public void onAutoFocus(boolean ok) { good.set(ok); done.countDown(); }
        });
        while (!done.await(12,TimeUnit.MILLISECONDS)) {
            if (!dropFocusAhead && android.os.SystemClock.elapsedRealtime()-from<1600) continue;
            cam.cancelAutoFocus();
            break;
        }
        noteFocus(good.get(),zoom);
        aheadFresh=true;
        aheadAt=focusTriedAt;
        Log.i("ECamReview","focus ahead ok="+good.get()+" ms="+(focusTriedAt-from)+" dropped="+dropFocusAhead+" zoom="+zoom);
        if (dropFocusAhead) { aheadAt=0; focusTriedAt=0; aheadFresh=false; }
    }

    private void noteFocus(boolean ok,int zoom) {
        focusedZoom=zoom;
        focusTriedAt=android.os.SystemClock.elapsedRealtime();
        focusedAt=ok ? focusTriedAt : 0;
    }

    private void finishCapture() {
        capturing=false;
        busy.set(false);
        if (!pendingShot) return;
        pendingShot=false;
        uiHandler.post(new Runnable() { public void run() { dispatchShoot(); } });
    }

    private void capturePhoto() {
        if (!busy.compareAndSet(false, true)) {
            if (capturing && (onePhoto || !holdToShoot())) pendingShot=true;
            return;
        }
        capturing=true;
        pendingShot=false;
        final long pressed=android.os.SystemClock.elapsedRealtime();
        final boolean use16Mp = stillControls();
        final PanoShoot pano=panorama;
        final boolean useSteady = (steadyMode == 1) || (steadyMode == 0 && (currentZoomLevel >= 7 || panorama!=null));
        final long steadyBudget=panorama!=null ? 300 : GyroSteadyTrigger.budgetMs(currentZoomLevel);
        final int xMode = use16Mp?xenonMode:0;
        final int look = currentLook;
        final int grain = grainLevel;
        final int tone = toneIdx;
        final int tint = bwTint;
        final int lockedTvIdx = tvIdx;
        final int lockedIsoIdx = isoIdx;
        final int lockedZoom=currentZoomLevel;
        final ExposurePlanner.Plan lockedPlan=pano!=null && pano.plan!=null ? pano.plan : drivePlan(planForShot());
        final boolean auto=autoExposure() && pano==null; // A panorama has one exact exposure.
        if(use16Mp && xMode==0 && lockedPlan==null){
            // Keep the press and fire as soon as the camera has measured the light.
            finishCapture();
            if(meterWaitUntil==0)meterWaitUntil=pressed+METER_WAIT_MS;
            if(pressed<meterWaitUntil){
                uiHandler.postDelayed(new Runnable(){public void run(){dispatchShoot();}},40);
                return;
            }
            meterWaitUntil=0;
            showToast("Could not measure the light · try again");
            finishPanorama();
            return;
        }
        meterWaitUntil=0;
        if (pano!=null && !aimed(pano,lockedPlan)) { finishCapture(); return; }
        final boolean quick=use16Mp && suitsQuick(lockedPlan);
        final boolean hold=quick && driveMode==DrivePolicy.BURST && !onePhoto && pano==null;
        if (driveMode==DrivePolicy.BURST && !onePhoto && pano==null && use16Mp && lockedPlan!=null && !quick) showToast("Too dark for burst · single shot");
        final int shot=++shotId;
        awaitingPreview=pano==null;
        glimpsed=false;
        thumbView.invalidate();
        reviewRequested=false;
        final int lockedIspdIso = ISO_ISPD_BOOST[lockedIsoIdx];
        final float lockedNightGain = ISO_NIGHT_GAIN[lockedIsoIdx];
        final int lockedExifIso = ISO_EXIF_OVERRIDE[lockedIsoIdx];
        // Quick shots allocate nothing here. A GC pause could upset the burst timing.
        final boolean prepareEarly=use16Mp && !quick && pano==null && xMode==0 && FilmLooks.needsCpuPass(look,grain,tone,lockedNightGain);
        if (prepareEarly) {
            try { procExec.execute(ImageProcessor.PREPARE_SAVE); }
            catch (RuntimeException ignored) { /* Save path can initialize lazily. */ }
        }

        camExec.execute(new Runnable() {
            @Override public void run() {
                if (cam == null) { finishCapture(); failedShot(shot,null); return; }
                boolean holderNotSubmitted=true;
                try {
                    final long entered=android.os.SystemClock.elapsedRealtime();
                    if(lockedPlan!=null){
                        int step=cam.getCurrentZoomLevel();
                        if(step>=0 && step!=lockedZoom){
                            // The lens was still moving. Plan again for where it is now.
                            updateZoomDisplay(step);
                            failedShot(shot,null);
                            if(++zoomRetries<=6)pendingShot=true;
                            else { zoomRetries=0; showToast("Lens still moving · try again"); }
                            return;
                        }
                        zoomRetries=0;
                    }
                    if (quick) {
                        shootQuick(shot,pressed,lockedPlan,hold,auto,useSteady ? steadyBudget : 0,look,grain,tone,tint,pano);
                        holderNotSubmitted=false;
                        return;
                    }
                    releaseArmed();
                    GyroSteadyTrigger.Result steadyRes = null;
                    if (useSteady && gyroTrigger.isAvailable()) {
                        steadyRes = gyroTrigger.waitForSteadyValley(0.85f, steadyBudget);
                    }

                    final long focusStart=android.os.SystemClock.elapsedRealtime();
                    if (pano==null || pano.first()) focusForShot();

                    try { cam.setPreviewCallbackWithBuffer(null); } catch (Throwable ignored) {}

                    final long configuredAt=android.os.SystemClock.elapsedRealtime();
                    long t0 = System.currentTimeMillis();
                    boolean manualOverrideUsed = false;
                    float effNightGain = lockedNightGain;
                    int effExifIso = lockedExifIso;

                    final File out;
                    final SecCameraBridge.JpegListener early;
                    if (use16Mp) {
                        if(lockedPlan!=null){
                            ExposurePlanner.Plan p=lockedPlan;
                            manualOverrideUsed=true;
                            cam.lockExactManualExposure(p.hal,p.denom,String.valueOf(Math.min(3200,p.iso)),p.boost());
                            // The still pipeline reads these registers at capture. No settling needed.
                            effNightGain=p.push();
                            effExifIso=p.exif();
                            Log.i("ECamMeter","shot="+p.timeText()+" iso="+p.iso+" step="+currentZoomLevel
                                    +" metered="+liveShutter+"/"+liveAutoIso+" iris="+liveFNum+" ev="+p.errorEv);
                        }else if(xMode!=0 && lockedTvIdx>0){
                            cam.lockExactManualExposure(TV_INDICES[lockedTvIdx],TV_ISPD_DENOM[lockedTvIdx],
                                    lockedIsoIdx==0?String.valueOf(Math.min(3200,liveAutoIso)):ISO_HAL_VALS[lockedIsoIdx],lockedIspdIso);
                            manualOverrideUsed=true;
                            Thread.sleep(75L);
                        }
                        // Only writes ISPD if Fuji recipe actually changed (all 11 regs verified persistent across captures!)
                        applyFujiIspRegisters(cam, false);

                        // Establish a single identity for both callbacks before
                        // the shutter pulse. Only the JPEG is ever saved.
                        final float previewGain=effNightGain;
                        out=nextPhotoFile(look,grain,tone,previewGain);
                        early=(xMode!=0 || pano!=null || ParallelJpeg.headroom()<64) ? null : new SecCameraBridge.JpegListener() {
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
                            if(!cam.enableRollingShutterForNextShot())throw new IllegalStateException("Rolling shutter unavailable");
                        }
                    } else {
                        out=nextPhotoFile(look,grain,tone,effNightGain);
                        early=null;
                        cam.enableRollingShutterForNextShot();
                        cam.recordingTakePicture();
                    }
                    hudView.triggerShutterFlash();
                    if (pano!=null) pano.turn=pano.guide.where();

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

                    if (!prepareEarly && pano==null && use16Mp && xMode==0 && FilmLooks.needsCpuPass(look,grain,tone,effNightGain)) {
                        try { procExec.execute(ImageProcessor.PREPARE_SAVE); }
                        catch (RuntimeException ignored) { /* Save path can initialize lazily. */ }
                    }
                    long timeoutMs = (use16Mp && (lockedTvIdx>0 && TV_INDICES[lockedTvIdx]<=13 || lockedPlan!=null && lockedPlan.sec>=1)) ? 24000L : 8000L;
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
                    } else if (pano!=null) {
                        pano.accept(jpeg);
                    } else {
                        final GyroSteadyTrigger.Result sRes = steadyRes;
                        String actual="";
                        if(lockedPlan!=null){
                            String time=lockedPlan.timeText();
                            JpegMetadata exif=JpegMetadata.read(jpeg);
                            int n=cam.imageTimeNum(),d=cam.imageTimeDen();
                            boolean verified=exif!=null && exif.useSensorTime(n,d,lockedPlan.sec);
                            if(verified && Math.abs(n/(d*lockedPlan.sec)-1)>.04)
                                time=n*2<=d?"1/"+Math.round((double)d/n):String.format(Locale.US,"%.2f\"", (double)n/d);
                            Log.i("ECamMeter","sensor="+n+"/"+d+" verified="+verified);
                            actual=" "+time+" ISO"+lockedPlan.isoText();
                        }
                        final String expTag=actual;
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
                                            },null);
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
                    invalidateMeter();
                    glView.expectLive(pressed,null);
                    cam.startPreview();
                    if (use16Mp && xMode!=0 && lockedIspdIso > 0) cam.setElectronicIsoValue(lockedIspdIso);
                    focusLockedRecently = false;
                    hudView.setAfState(HudOverlayView.AF_IDLE);
                    engageContinuousAfIfEnabled(cam);
                    if (xMode > 0 && use16Mp) applyXenonIspRegisters(cam, true);

                } catch (Throwable t) {
                    Log.e(TAG, "capturePhoto err", t);
                    showToast("Capture failed. Check exposure and retry.");
                    if(use16Mp && cam!=null)try{
                        Object pr=cam.getParameters();applyExposureParamsToObj(cam,pr,true);cam.setParameters(pr);
                        invalidateMeter();
                    }catch(Throwable restore){Log.w(TAG,"Restore meter",restore);}
                    if (holderNotSubmitted) failedShot(shot,null);
                    try { if (cam != null) { attachPreviewBuffers(cam); cam.startPreview(); } } catch (Throwable ignored) {}
                } finally {
                    Runnable next=pano!=null ? photoTaken(pano) : null;
                    finishCapture();
                    if (next!=null) uiHandler.post(next); // Once the camera is free again.
                }
            }
        });
    }

    // --- Fast 16 MP frames from the ISP's burst pipeline ---

    private static final long VIEW_FIRST_MS=1500;

    // Camera worker only. The HAL writes complete JPEGs into a hidden folder, so every
    // frame is on storage before its film look is developed.
    private void shootQuick(final int shot,final long pressed,final ExposurePlanner.Plan wanted,final boolean hold,final boolean auto,
            long steadyBudget,final int look,final int grain,final int tone,final int tint,final PanoShoot pano) throws Exception {
        final java.util.TreeMap<Integer,File> frames=new java.util.TreeMap<Integer,File>();
        // A half-press locks automatic exposure. Manual settings must match what it locked.
        final boolean ready=armedBurst!=null && armedPlan!=null && (auto || armedPlan.same(wanted));
        final ExposurePlanner.Plan plan=ready ? armedPlan : wanted;
        if (!ready) { releaseArmed(); armFor(plan); }
        final QuickBurst burst=armedBurst;
        final int first=armedFrames;
        final long armed=armedAt;
        final CountDownLatch viewBack=new CountDownLatch(1);
        final File base=nextPhotoFile(look,grain,tone,plan.push());
        final AtomicBoolean thumbReady=new AtomicBoolean();
        final FirstFrame verdict=new FirstFrame();
        armedBurst=null;
        int taken=0;
        final SensorTime time=new SensorTime(plan.sec);
        final AtomicBoolean developing=new AtomicBoolean();
        final int count=hold ? DrivePolicy.BURST_FRAMES : DrivePolicy.quickFrames(plan.sec);
        final Glimpse glimpse=new Glimpse(shot,pressed,armed,plan.errorEv);
        try {
            try { cam.setPreviewCallbackWithBuffer(null); } catch (Throwable ignored) {}
            // Focus while the exposure settles. The burst uses the viewfinder's exposure.
            if (pano==null || pano.first()) focusForShot();
            long focused=android.os.SystemClock.elapsedRealtime();
            while (!auto && !DrivePolicy.settled(glView.framesSeen()-first,
                    android.os.SystemClock.elapsedRealtime()-armed)) Thread.sleep(4);
            if (steadyBudget>0 && gyroTrigger.isAvailable()) {
                GyroSteadyTrigger.Result r=gyroTrigger.waitForSteadyValley(0.85f,steadyBudget);
                Log.i("ECamReview",String.format(Locale.US,"steady waitMs=%d from=%.2f to=%.2f",r.waitMs,r.startDegPerSec,r.fireDegPerSec));
            }
            long fire=android.os.SystemClock.elapsedRealtime();
            Log.i("ECamReview",String.format(Locale.US,"quick plan %s iso=%d ev=%.2f auto=%b meter=%s/%d zoom=%d",plan.timeText(),plan.iso,plan.errorEv,auto,liveShutter,liveAutoIso,currentZoomLevel));
            hudView.triggerShutterFlash();
            if (pano!=null) pano.turn=pano.guide.where();
            if (hold) {
                activeBurst=burst;
                if (!shutterHeld) burst.requestStop();
            }
            if (count==1) verdict.giveUp(); // Nothing to compare it with.
            glView.photoShown(glimpse);
            taken=burst.shoot(count,new QuickBurst.Listener() {
                public void onFrame(File f,int index) {
                    if (DrivePolicy.keepFrame(index)) synchronized (frames) { frames.put(index,f); }
                    else f.delete();
                    if (pano!=null) {
                        if (count>1 && (index==1 || index==3)) verdict.measure(index,f);
                        return;
                    }
                    if (index==1 && count==1) {
                        // The only frame, so there is nothing to choose or to wait for.
                        developing.set(true);
                        developQuick(f,null,false,base,shot,1,1,plan,glimpse.correction(),time,pressed,thumbReady,look,grain,tone,tint);
                    } else if (index==1) {
                        showQuickThumb(f,base,shot,pressed,thumbReady,verdict,viewBack,plan.push(),look,grain,tone,tint);
                    }
                    if (index==1 || index==3) {
                        if (count>1) {
                            verdict.measure(index,f);
                            if (index==1 && (plan.iso>=800 || FilmLooks.needsCpuPass(look,grain,tone,plan.push())))
                                startFirstFrame(verdict,f,base,pressed,plan,time,look,grain,tone,tint);
                        }
                        Log.i("ECamReview","quick frame "+index+" storedMs="+(android.os.SystemClock.elapsedRealtime()-pressed));
                    }
                }
            });
            activeBurst=null;
            Log.i("ECamReview","quick half="+ready+" armMs="+(armed-pressed)+" focusedMs="+(focused-pressed)+" fireMs="+(fire-pressed)+" doneMs="+(android.os.SystemClock.elapsedRealtime()-pressed)+" frames="+taken);
        } finally {
            activeBurst=null;
            armedPlan=null;
            burst.disarm();
        }
        boolean live=false;
        if (!burst.stalled()) {
            // The waiting work starts with the first live frame.
            glView.expectLive(pressed,new Runnable() { public void run() { viewBack.countDown(); } });
            live=burst.startPreview();
        }
        if (!live) viewBack.countDown();
        // Reading these takes 40 ms. They keep the photo's values after the view restarts.
        if (taken>0 && live) time.set(cam.imageTimeNum(),cam.imageTimeDen());
        else time.unknown();
        final java.util.TreeMap<Integer,File> got;
        synchronized (frames) { got=new java.util.TreeMap<Integer,File>(frames); }
        if (!got.containsKey(1) || !got.containsKey(3)) verdict.giveUp();
        verdict.captured(got.get(1));
        if (got.isEmpty()) { failedShot(shot,null); showToast("Shot missed · try again"); }
        else if (pano!=null && glimpse.excess>1 && !pano.again) {
            // The start missed its moment and this photo is too bright. The camera is still aimed, so take it again.
            Log.i("ECamPano","too bright by "+glimpse.excess+", again");
            pano.again=true;
            for (File f:got.values()) f.delete();
        } else if (pano!=null) { pano.again=false; pano.accept(got,verdict); }
        else if (!developing.get()) {
            final String path=base.getAbsolutePath();
            uiHandler.post(new Runnable() { public void run() { if (shotId==shot) pendingSavePath=path; } });
            procExec.execute(new Runnable() {
                public void run() {
                    try { viewBack.await(VIEW_FIRST_MS,TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                    java.util.ArrayList<File> kept=chooseFrames(got,verdict,hold);
                    String stem=base.getName().substring(0,base.getName().length()-4);
                    ImageProcessor.BurstInput input=kept.size()>1 ? new ImageProcessor.BurstInput(kept) : null;
                    for (int i=0;i<kept.size();i++) {
                        File out=i==0 ? base : new File(dcimDir,stem+String.format(Locale.US,"_%02d.jpg",i+1));
                        developQuick(kept.get(i),input,i==0 && verdict.saved,out,i==0 ? shot : -1,i+1,kept.size(),plan,1f,time,pressed,thumbReady,look,grain,tone,tint);
                    }
                }
            });
        }
        if (burst.stalled()) {
            // A driver timeout leaves preview unable to restart. Reopen, and give up on Quick after two of these.
            quickStalls++;
            Log.w(TAG,"Quick burst stalled, count="+quickStalls);
            if (quickStalls>1) showToast("Using Quality for now");
        }
        if (!live) {
            // After a stall preview cannot restart. After a slow restart the next photo would hang.
            Log.w(TAG,"Reopening after the shot");
            releaseCameraOnWorker();
            uiHandler.postDelayed(new Runnable() { public void run() { openCameraAsync(); } },300);
            return;
        }
        Object pr=cam.getParameters();
        applyExposureParamsToObj(cam,pr,true);
        cam.setParameters(pr);
        if (hudView.showsGuide(HudOverlayView.GUIDE_HIST)) attachPreviewBuffers(cam);
        invalidateMeter();
        focusLockedRecently=false;
        hudView.setAfState(HudOverlayView.AF_IDLE);
        engageContinuousAfIfEnabled(cam);
        Log.i("ECamReview","quick readyMs="+(android.os.SystemClock.elapsedRealtime()-pressed));
    }

    /**
     * The viewfinder shows the photo itself for a moment, 0.3 s after firing. Copies it to the corner
     * and finds out whether the photo got the planned light.
     */
    private final class Glimpse implements CameraGlView.PhotoListener {
        private final int shot;
        private final long pressed,armed;
        private final double errorEv;
        private volatile double excess=1;
        Glimpse(int shot,long pressed,long armed,double errorEv) { this.shot=shot; this.pressed=pressed; this.armed=armed; this.errorEv=errorEv; }

        /** Factor for developing. One, unless the start missed its moment. */
        float correction() { return (float)Math.pow(excess,-1/2.2); }

        @Override public void onPhoto(int[] pixels,double level) {
            long now=android.os.SystemClock.elapsedRealtime();
            double finder=glView.levelSince(armed-300);
            // The comparison needs the same view: a recent lock and no movement since.
            boolean same=now-armed<2500 && gyroTrigger.sensing(now) && gyroTrigger.lastMotion()<armed;
            if (same) excess=DrivePolicy.excess(finder,level,errorEv);
            Log.i("ECamReview",String.format(Locale.US,"level finder=%.4f photo=%.4f plannedEv=%.2f same=%b excess=%.2f",finder,level,errorEv,same,excess));
            final Bitmap b=Bitmap.createBitmap(pixels,CameraGlView.GLIMPSE_W,CameraGlView.GLIMPSE_H,Bitmap.Config.ARGB_8888);
            uiHandler.post(new Runnable() {
                public void run() {
                    if (shot!=shotId || !awaitingPreview) { b.recycle(); return; }
                    glimpsed=true;
                    thumbView.setThumb(b,false);
                    Log.i("ECamReview","glimpseMs="+(android.os.SystemClock.elapsedRealtime()-pressed));
                }
            });
        }
    }

    /** The exposure time the sensor used. The camera can tell only after the view is back, when developing has begun. */
    private static final class SensorTime implements ImageProcessor.LateDetails {
        private final double planned;
        private final CountDownLatch known=new CountDownLatch(1);
        private volatile int num,den;
        SensorTime(double planned) { this.planned=planned; }
        void set(int num,int den) { this.num=num; this.den=den; known.countDown(); }
        void unknown() { known.countDown(); }
        boolean ready() { return known.getCount()==0; }
        @Override public boolean apply(JpegMetadata meta) {
            try { known.await(900,TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
            return meta.useSensorTime(num,den,planned);
        }
        String shown(ExposurePlanner.Plan plan) {
            boolean usable=den==20000 && num>.5*den*planned && num<1.5*den*planned && num*2<=den;
            return usable && Math.abs(num/(den*planned)-1)>.04 ? "1/"+Math.round((double)den/num) : plan.timeText();
        }
    }

    /** Compares the first burst frame with the third, away from the camera worker. See DrivePolicy.firstFrameGood. */
    private static final class FirstFrame {
        private final double[] level={-1,-1};
        private final CountDownLatch measured=new CountDownLatch(2);
        volatile File third;
        private final CountDownLatch read=new CountDownLatch(1),finished=new CountDownLatch(1);
        private byte[] first;
        private File confirmed;
        private Bitmap provisional;
        private boolean previewTaken;
        synchronized void offerPreview(Bitmap b) {
            if (previewTaken || provisional!=null) b.recycle();
            else provisional=b;
        }
        synchronized Bitmap takePreview() {
            previewTaken=true;
            Bitmap b=provisional;
            provisional=null;
            return b;
        }
        boolean saved; // Accessed only on procExec.
        void captured(File file) { confirmed=file; finished.countDown(); }

        byte[] candidate() throws InterruptedException {
            // Give the measuring thread sole ownership until its read is done.
            if (finished.getCount()==0 || !read.await(2,TimeUnit.SECONDS)) return null;
            byte[] data=first;
            first=null;
            return data;
        }
        boolean accept(File raw) {
            try {
                return finished.await(8,TimeUnit.SECONDS) && raw.equals(confirmed)
                        && measured.await(4,TimeUnit.SECONDS) && good();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        void measure(final int index,final File f) {
            if (index==3) third=f;
            new Thread("ECamLevel") {
                public void run() {
                    try {
                        byte[] data=ImageProcessor.readFile(f);
                        level[index==1 ? 0 : 1]=ImageProcessor.brightness(data);
                        if (index==1 && data.length<=8*1024*1024 && ParallelJpeg.headroom()>96) first=data;
                    }
                    catch (Throwable t) { Log.w(TAG,"frame level",t); }
                    if (index==1) read.countDown();
                    measured.countDown();
                }
            }.start();
        }
        /** A frame is missing, so there is nothing to compare. */
        void giveUp() { measured.countDown(); measured.countDown(); }
        boolean good() {
            try { measured.await(4,TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return level[0]<0 || level[1]<0 || DrivePolicy.firstFrameGood(level[0],level[1]);
        }
        @Override public String toString() { return String.format(Locale.US,"first=%.1f settled=%.1f",level[0],level[1]); }
    }

    // Overlap the first development with the rest of capture. No camera or UI
    // thread waits for this. The regular queue still owns deletion and review.
    private void startFirstFrame(final FirstFrame verdict,final File raw,final File out,final long pressed,
            final ExposurePlanner.Plan plan,final SensorTime time,final int look,final int grain,final int tone,final int tint) {
        procExec.execute(new Runnable() {
            public void run() {
                try {
                    byte[] jpeg=verdict.candidate();
                    if (jpeg==null || ParallelJpeg.headroom()<80 || out.exists()) return;
                    Log.i("ECamReview","lead startMs="+(android.os.SystemClock.elapsedRealtime()-pressed));
                    ImageProcessor.Candidate candidate=new ImageProcessor.Candidate() {
                        public boolean keep() { return verdict.accept(raw); }
                        public boolean apply(JpegMetadata meta) { return time.apply(meta); }
                    };
                    verdict.saved=ImageProcessor.processJpegBytesFast(MainActivity.this,jpeg,out,look,grain,tone,
                            plan.push(),saveIso(plan),null,true,true,new ImageProcessor.Preview() {
                                public void ready(Bitmap b) { verdict.offerPreview(b); }
                            },true,tint,null,candidate,plan.iso);
                    Log.i("ECamReview","lead saved="+verdict.saved+" ms="+(android.os.SystemClock.elapsedRealtime()-pressed));
                } catch (Throwable t) { Log.w(TAG,"Defer first frame",t); }
            }
        });
    }

    private static int saveIso(ExposurePlanner.Plan plan) {
        return plan.exif()>0 ? plan.exif() : plan.iso>3200 ? plan.iso : 0;
    }

    /** Quick keeps one photo. Burst keeps every frame except a first one with too much gain. */
    private java.util.ArrayList<File> chooseFrames(java.util.TreeMap<Integer,File> got,FirstFrame verdict,boolean all) {
        boolean good=verdict.good();
        Log.i("ECamReview","quick keeps "+(good ? 1 : 3)+" "+verdict);
        File only=all ? null : got.get(good && got.containsKey(1) || !got.containsKey(3) ? got.firstKey() : (Integer)3);
        java.util.ArrayList<File> kept=new java.util.ArrayList<File>();
        for (java.util.Map.Entry<Integer,File> e:got.entrySet()) {
            if (all ? good || e.getKey()!=1 : e.getValue()==only) kept.add(e.getValue());
            else e.getValue().delete();
        }
        return kept;
    }

    // The thumbnail does not wait for the develop queue, only for the choice of frame.
    private void showQuickThumb(final File raw,final File out,final int shot,final long pressed,final AtomicBoolean done,
            final FirstFrame verdict,final CountDownLatch viewBack,final float gain,final int look,final int grain,final int tone,final int tint) {
        new Thread("ECamThumb") {
            public void run() {
                try {
                    viewBack.await(VIEW_FIRST_MS,TimeUnit.MILLISECONDS); // Decoding would compete with the restart.
                    long t=android.os.SystemClock.elapsedRealtime();
                    boolean good=verdict.good();
                    Bitmap b=verdict.takePreview();
                    if (!good && b!=null) { b.recycle(); b=null; }
                    if (b==null) b=ImageProcessor.quickPreview(ImageProcessor.readFile(good ? raw : verdict.third),look,grain,tone,gain,tint);
                    if (b==null) return;
                    done.set(true);
                    publishPreview(shot,out.getAbsolutePath(),b,pressed,t,false);
                } catch (Throwable e) { Log.w(TAG,"quick thumbnail",e); }
            }
        }.start();
    }

    private File quickDir() {
        File dir=new File(dcimDir,".quick");
        if (dir.mkdirs()) try { new File(dir,".nomedia").createNewFile(); } catch (java.io.IOException ignored) {}
        return dir;
    }

    private void developQuick(final File raw,final ImageProcessor.BurstInput input,final boolean saved,final File out,final int shot,final int number,final int total,
            final ExposurePlanner.Plan plan,final float correction,final SensorTime time,final long pressed,final AtomicBoolean thumbReady,
            final int look,final int grain,final int tone,final int tint) {
        final float gain=plan.push()*correction;
        final String path=out.getAbsolutePath();
        final long received=android.os.SystemClock.elapsedRealtime();
        if (shot>=0) uiHandler.post(new Runnable() {
            public void run() { if (shotId==shot) pendingSavePath=path; }
        });
        procExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    long readStart=android.os.SystemClock.elapsedRealtime();
                    Runnable published=new Runnable() {
                        public void run() {
                            if (shot<0) return;
                            uiHandler.post(new Runnable() {
                                public void run() {
                                    if (shotId==shot && review!=null && reopening==null) review.onJpegPublished(path);
                                }
                            });
                        }
                    };
                    long readMs=0;
                    if (saved) {
                        if (input!=null) input.prefetch(1);
                        published.run();
                    } else {
                        byte[] jpeg=input==null ? ImageProcessor.readFile(raw) : input.read(number-1);
                        readMs=android.os.SystemClock.elapsedRealtime()-readStart;
                        boolean graded=FilmLooks.needsCpuPass(look,grain,tone,gain);
                        // Decide once. Sensor readback may finish while the corner is being set up.
                        boolean late=graded && !time.ready();
                        if (!late) {
                            JpegMetadata exif=JpegMetadata.read(jpeg);
                            if (exif!=null) time.apply(exif);
                        }
                        ImageProcessor.Preview corner=shot<0 || thumbReady.get() ? null : new ImageProcessor.Preview() {
                            @Override public void ready(Bitmap b) { publishPreview(shot,path,b,pressed,received,false); }
                        };
                        if (!ImageProcessor.processJpegBytesFast(MainActivity.this,jpeg,out,look,grain,tone,gain,saveIso(plan),
                                null,true,true,corner,true,tint,published,late ? time : null,plan.iso))
                            ImageProcessor.saveJpeg(MainActivity.this,out,jpeg);
                    }
                    raw.delete();
                    Log.i("ECamReview","quick saved "+number+"/"+total+" ms="+(android.os.SystemClock.elapsedRealtime()-pressed)+" readMs="+readMs);
                    String tag="16MP "+time.shown(plan)+" ISO"+plan.isoText()+" "+FilmLooks.LOOK_NAMES[look]+(total>1 ? " · "+number+"/"+total : "");
                    if (shot<0) { onPhotoSaved(out,tag); return; }
                    ensureMonotonicNewest(out);
                    lastSavedPath=path;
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
                    showToast(tag);
                } catch (Throwable t) {
                    // The undeveloped frame stays in the hidden folder and is recovered at the next start.
                    Log.e(TAG,"develop quick frame",t);
                    if (shot>=0) failedShot(shot,path); else showToast("Could not develop a burst frame");
                }
            }
        });
    }

    /** Frames left undeveloped by a crash or an empty battery go into the album as shot. */
    private void recoverQuickFrames() {
        procExec.execute(new Runnable() {
            public void run() {
                File[] left=new File(dcimDir,".quick").listFiles();
                if (left==null) return;
                int saved=0;
                for (File f:left) {
                    int index=DrivePolicy.frameIndex(f.getName());
                    if (index==0) continue;
                    File out=new File(dcimDir,"IMG_"+f.getName().substring(0,f.getName().length()-4)+".jpg");
                    if (!DrivePolicy.keepFrame(index) || !ImageProcessor.completeJpeg(f)) f.delete();
                    else if (!out.exists() && f.renameTo(out)) { ImageProcessor.scanFile(MainActivity.this,out); saved++; }
                }
                if (saved>0) { showToast("Recovered "+saved+" photo"+(saved>1?"s":"")); loadLatestThumbnailAsync(); }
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

    // --- Panorama: separate photos, led by a dot ---

    private static final int PANORAMA_MM=85;       // Longer lenses would need the hand to be steadier than the dot.
    private static final long PANORAMA_ROOM_MB=120; // Photos and the joined picture side by side.

    /** One panorama while its photos are being taken. */
    private final class PanoShoot {
        final AimGuide guide;
        volatile ExposurePlanner.Plan plan; // The first photo's exposure, for all of them.
        volatile PanoramaJob job;
        volatile double[] turn;
        private volatile boolean arrived;
        boolean again; // Camera worker. This photo is a second try.
        private volatile Bitmap small;
        PanoShoot(AimGuide guide) { this.guide=guide; }
        boolean first() { return guide.view.count==0; }

        void accept(final byte[] jpeg) {
            final File to=job.next(turn);
            arrived=true;
            procExec.execute(new Runnable() { public void run() {
                try { ImageProcessor.storeJpeg(to,jpeg); } catch (Throwable t) { Log.e(TAG,"Panorama photo",t); }
            } });
        }
        /** The burst's files. Deciding between them takes a moment. */
        void accept(final java.util.TreeMap<Integer,File> got,final FirstFrame verdict) {
            final File to=job.next(turn);
            arrived=true;
            procExec.execute(new Runnable() { public void run() {
                java.util.ArrayList<File> kept=got.size()>1 ? chooseFrames(got,verdict,false) : new java.util.ArrayList<File>(got.values());
                for (int i=0;i<kept.size();i++) if (i>0 || !kept.get(i).renameTo(to)) kept.get(i).delete();
            } });
        }
    }

    private double panoramaFocal() { return Stitch.FOCAL*equivalentMm[currentZoomLevel]/23; }

    /** The guide listens from the moment the mode is chosen, to learn the gyroscope's error first. */
    private void syncTurnSensor() {
        if (turnSensor==null) return;
        boolean want=currentMode==MODE_PANO && resumed && !ecoSleeping && (reviewLayer==null || reopening!=null);
        if (!want) {
            turnSensor.stop();
            AimGuide g=aim;
            aim=null;
            if (g==null) return;
            float[] b=g.bias();
            getSharedPreferences(PREFS,MODE_PRIVATE).edit().putFloat("gyro_x",b[0]).putFloat("gyro_y",b[1]).putFloat("gyro_z",b[2]).apply();
            return;
        }
        if (aim==null) {
            SharedPreferences sp=getSharedPreferences(PREFS,MODE_PRIVATE);
            aim=new AimGuide(panoramaFocal(),sp.contains("gyro_x") ? new float[]{sp.getFloat("gyro_x",0),sp.getFloat("gyro_y",0),sp.getFloat("gyro_z",0)} : null);
        }
        turnSensor.start(aim,getWindowManager().getDefaultDisplay().getRotation());
    }

    private void showPanorama() {
        if (hudView==null) return;
        PanoShoot p=panorama;
        hudView.setPanorama(currentMode==MODE_PANO,p!=null ? p.guide : aim);
    }

    private final TurnSensor.Listener onTurn=new TurnSensor.Listener() {
        @Override public void onReady() {
            if (panorama==null || !aimQueued.compareAndSet(false,true)) return;
            uiHandler.post(new Runnable() { public void run() {
                aimQueued.set(false);
                PanoShoot p=panorama;
                if (p!=null && (p.guide.view.state==AimGuide.HOLD || p.guide.view.state==AimGuide.TURN) && !busy.get() && isForeground) capturePhoto();
            } });
        }
        @Override public void onMoved() {
            if (panorama==null) return;
            hudView.setUpright(FinderTools.uprightTurn(tilt,tiltKnown));
            hudView.postInvalidate();
        }
    };

    private void startPanorama() {
        String problem=null;
        if (turnSensor==null || !turnSensor.available()) problem="No motion sensor for panoramas";
        else if (!ParallelJpeg.available()) problem="Not enough memory for a panorama · try again";
        else if (joining) problem="Still joining the last panorama";
        else if (equivalentMm[currentZoomLevel]>PANORAMA_MM) problem="Zoom out first · panoramas work up to "+PANORAMA_MM+" mm";
        else try {
            android.os.StatFs disk=new android.os.StatFs(dcimDir.getPath());
            if ((long)disk.getAvailableBlocks()*disk.getBlockSize()>>20<PANORAMA_ROOM_MB) problem="Storage is almost full · free "+PANORAMA_ROOM_MB+" MB";
        } catch (RuntimeException e) { Log.w(TAG,"Storage",e); }
        if (problem!=null) { showToast(problem); return; }
        AimGuide g=new AimGuide(panoramaFocal(),aim==null ? null : aim.bias());
        aim=g;
        turnSensor.start(g,getWindowManager().getDefaultDisplay().getRotation());
        g.begin();
        panorama=new PanoShoot(g);
        hudView.addTaken(null,0);
        hudView.setUpright(FinderTools.uprightTurn(tilt,tiltKnown));
        applyInfoScreenLayout();
        updateShutterVisual();
        camExec.execute(new Runnable() { public void run() {
            if (cam==null) return;
            // One white balance for all photos.
            try { cam.setAEAWBLockState(0,1); } catch (Throwable t) { Log.w(TAG,"Panorama color lock",t); }
        } });
        capturePhoto();
    }

    /** Main thread, just before a photo of the panorama. */
    private boolean aimed(final PanoShoot p,ExposurePlanner.Plan plan) {
        if (p.job==null) try {
            p.plan=plan;
            int mm=equivalentMm[currentZoomLevel];
            p.job=new PanoramaJob(dcimDir,new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date()),currentLook,grainLevel,toneIdx,bwTint,
                    plan.iso,plan.push(),panoramaFocal(),Stitch.BEND*23*23/(double)(mm*mm),plan.sec);
            p.guide.exposure(plan.sec);
            Log.i("ECamPano","start "+plan.timeText()+" iso="+plan.iso+" gain="+plan.push()+" mm="+mm);
        } catch (Exception e) {
            Log.e(TAG,"Panorama start",e);
            showToast("Panorama could not start");
            finishPanorama();
            return false;
        }
        p.arrived=false;
        p.turn=null;
        p.small=null;
        p.guide.shoot();
        glView.requestProof(new CameraGlView.ProofListener() {
            @Override public void onProof(int[] pixels) {
                p.small=Bitmap.createBitmap(pixels,CameraGlView.PROOF_W,CameraGlView.PROOF_H,Bitmap.Config.RGB_565);
            }
        });
        return true;
    }

    /** Camera worker, after every photo of the panorama, good or not. */
    private Runnable photoTaken(final PanoShoot p) {
        final boolean good=p.arrived && p.turn!=null;
        p.guide.done(p.turn,good);
        Log.i("ECamPano",String.format(Locale.US,"photo %d good=%b yaw=%.1f",p.guide.view.count,good,p.turn==null ? 0 : Math.toDegrees(Stitch.yawOf(p.turn))));
        final double[] turn=p.turn;
        return new Runnable() { public void run() {
            if (panorama!=p) return;
            if (good && p.small!=null) hudView.addTaken(p.small,(float)Math.toDegrees(Stitch.yawOf(turn)));
            if (p.guide.view.state==AimGuide.FULL) finishPanorama();
            else if (!good && p.guide.view.count==0) {
                // The first one has no dot that would fire it again.
                if (p.again) dispatchShoot(); else if (!pendingShot && !busy.get()) finishPanorama();
            }
            else hudView.postInvalidate();
        } };
    }

    /** Ends the shooting. Photos already taken are joined, a single one becomes a normal photo. */
    private void finishPanorama() {
        final PanoShoot p=panorama;
        if (p==null) { showPanorama(); return; }
        panorama=null;
        aim=new AimGuide(panoramaFocal(),p.guide.bias());
        syncTurnSensor();
        hudView.addTaken(null,0);
        applyInfoScreenLayout();
        updateShutterVisual();
        camExec.execute(new Runnable() { public void run() {
            if (cam!=null) {
                try { cam.setAEAWBLockState(0,0); } catch (Throwable t) { Log.w(TAG,"Panorama color release",t); }
                invalidateMeter();
                engageContinuousAfIfEnabled(cam);
            }
            // After the last photo is on storage.
            procExec.execute(new Runnable() { public void run() { settlePanorama(p); } });
        } });
    }

    private void settlePanorama(PanoShoot p) {
        final PanoramaJob job=p.job;
        if (job==null) return;
        int n=job.count();
        if (n>1) {
            try { job.seal(); } catch (java.io.IOException e) { Log.e(TAG,"Panorama notes",e); }
            uiHandler.post(new Runnable() { public void run() { joinQueue.add(job); joinNext(); } });
            return;
        }
        if (n==1) {
            SensorTime time=new SensorTime(p.plan.sec);
            time.unknown();
            developQuick(job.only(),null,false,nextPhotoFile(job.look,job.grain,job.tone,job.gain),-1,1,1,p.plan,1f,time,
                    android.os.SystemClock.elapsedRealtime(),new AtomicBoolean(true),job.look,job.grain,job.tone,job.tint);
            showToast("One photo · saved as a normal photo");
        }
        procExec.execute(new Runnable() { public void run() { job.discard(); } });
    }

    // Main thread. One at a time, because each needs most of the memory.
    private void joinNext() {
        if (joining || joinQueue.isEmpty()) return;
        joining=true;
        joinPercent=0;
        thumbView.invalidate();
        final PanoramaJob job=joinQueue.remove();
        showToast("Joining "+job.count()+" photos · you can keep shooting");
        new Thread("ECamPanorama") {
            public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND-1);
                try {
                    job.join(MainActivity.this,new PanoramaJob.Progress() {
                        public void at(int percent) { joinPercent=percent; thumbView.postInvalidate(); }
                    });
                    onPhotoSaved(job.out,String.format(Locale.US,"Panorama saved · %d × %d · %d MP",job.width,job.height,Math.round(job.width*(float)job.height/1e6f)));
                } catch (Throwable t) {
                    Log.e(TAG,"Panorama",t);
                    int kept=PanoramaJob.keepSingles(MainActivity.this,job.dir);
                    showToast("Could not join them · kept "+kept+" single photos");
                    loadLatestThumbnailAsync();
                }
                uiHandler.post(new Runnable() { public void run() {
                    joining=false;
                    joinPercent=-1;
                    thumbView.invalidate();
                    joinNext();
                } });
            }
        }.start();
    }

    /** Panoramas interrupted by a crash or an empty battery. */
    private void recoverPanoramas() {
        procExec.execute(new Runnable() { public void run() {
            final java.util.List<PanoramaJob> left=PanoramaJob.unfinished(MainActivity.this,dcimDir);
            if (!left.isEmpty()) uiHandler.postDelayed(new Runnable() { public void run() { joinQueue.addAll(left); joinNext(); } },4000);
        } });
    }

    // --- Thumbnail, Playback, Default Camera Switch & Wi-Fi ADB ---

    private void loadLatestThumbnailAsync() {
        procExec.execute(new Runnable() {
            @Override public void run() {
                java.util.List<File> list=MediaIndex.scan(MainActivity.this);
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
        back.setText("‹ Shoot");
        back.setGravity(Gravity.CENTER);
        back.setTextColor(Color.WHITE);
        back.setTextSize(13f);
        back.setTypeface(UiType.bold);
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
        status.setTypeface(UiType.bold);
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
        glView.setRightInset(0);
        shootingControls.setVisibility(View.VISIBLE);
    }

    private void cancelReviewRequest() {
        reviewRequested=false;
        hideCaptureView();
        thumbView.invalidate();
    }

    private void openPlayback() {
        cancelInspection();
        if (reviewLayer!=null || reviewRequested || !isForeground) return;
        finishPanorama();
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
        if (!photoView()) {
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
        message.setTypeface(UiType.body);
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
        if (MediaIndex.studio(this)) return;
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
            boolean inspecting=loupe!=null;
            cancelInspection();
            if (inspecting && event.getKeyCode()==KeyEvent.KEYCODE_BACK) return true;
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
                halfHeld=true;
                armQuick();
                triggerTouchFocus(afX, afY, true);
            } else if (action == KeyEvent.ACTION_UP) releaseHalfPress();
            return true;
        }
        if (code == KeyEvent.KEYCODE_CAMERA) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                shutterHeld=true;
                onShutterPressed();
            } else if (action == KeyEvent.ACTION_UP) releaseShutter();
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
            if (qOverlay.getVisibility() == View.VISIBLE) {
                if (helpPage.getVisibility()==View.VISIBLE) SettingsPanel.swap(qCardWrap,settings);
                else toggleQMenu(false);
                return true;
            }
            if (activeTray != TRAY_NONE) { finishTray(); return true; }
            if (videoRecorder.isRecording()) { stopVideoRecordingAsync(); return true; }
            if (panorama!=null) { finishPanorama(); return true; }
            if (doubleExpFirst != null || slitActive) {
                cancelCreativeState();
                showToast("Cancelled");
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** A word with a small arrow, on the picture. Tapping it opens a choice. */
    private static final class DropKey extends TextView {
        private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path arrow=new android.graphics.Path();
        DropKey(Context c) {
            super(c);
            setTextColor(Color.WHITE);
            setTextSize(14);
            setTypeface(UiType.heading);
            setSingleLine(true);
            setIncludeFontPadding(false);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(18,0,42,0);
            GradientDrawable d=new GradientDrawable();
            d.setColor(0x73000000);
            d.setCornerRadius(9);
            setBackgroundDrawable(d);
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float x=getWidth()-24,y=getHeight()/2f+1;
            ink.setColor(0xffb1bfbe);
            arrow.reset();
            arrow.moveTo(x-7,y-4); arrow.lineTo(x+7,y-4); arrow.lineTo(x,y+5); arrow.close();
            c.drawPath(arrow,ink);
        }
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
            slashPaint.setColor(Color.parseColor("#B1BFBE"));
        }

        void setFlashState(int m) {
            this.mode = m;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            boltPaint.setColor(mode == 0 ? Color.parseColor("#B1BFBE")
                    : (mode == 1 ? Color.parseColor("#FFB763") : Color.parseColor("#FFD54F")));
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
            int col = charging ? Color.parseColor("#92E2C2")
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
            txtPaint.setTypeface(UiType.bold);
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
            float r = 7f;
            if (bmp==null && !awaitingPreview) {
                float x=w*.5f, y=h*.5f;
                rect.set(x-20,y-16,x+20,y+16);
                c.drawRoundRect(rect,4,4,rimPaint);
                c.drawCircle(x+9,y-6,3,txtPaint);
                c.drawLine(x-19,y+9,x-7,y-4,rimPaint);
                c.drawLine(x-7,y-4,x+12,y+15,rimPaint);
                return;
            }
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

            if (awaitingPreview && (reviewRequested || !glimpsed)) {
                c.drawRoundRect(rect, r, r, badgePaint);
                c.drawText(reviewRequested ? "OPENING…" : "CAPTURE…",w/2f,h/2f+4f,txtPaint);
            } else if (joinPercent>=0) {
                c.drawRoundRect(rect,r,r,badgePaint);
                txtPaint.setTextSize(17);
                c.drawText(joinPercent+"%",w/2f,h/2f+6,txtPaint);
                txtPaint.setTextSize(11.5f);
                bgPaint.setColor(AMBER);
                c.drawRect(8,h-13,8+(w-16)*joinPercent/100f,h-9,bgPaint);
                bgPaint.setColor(Color.parseColor("#1A2029"));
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
            labelPaint.setTypeface(UiType.bold);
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
            float px = pad + ((displayEv + 2) / 4f) * span;
            c.drawRoundRect(new RectF(px - 5f, baseY + 1f, px + 5f, baseY + 9f), 3f, 3f, pointerPaint);
        }
    }
}
