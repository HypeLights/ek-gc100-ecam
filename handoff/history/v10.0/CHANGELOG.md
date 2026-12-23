# Changelog

## v10.0 — Battery/Eco-Idle Power Saver, Optical Halation + ACROS Toning, Fuji Re-Develop Studio, EXIF Frames & Live Wi-Fi Auto-Tether
- **Live Vector Battery % Pill + Auto Eco-Idle Power Saver:**
  - Added custom Canvas `BatteryIconView` + live `%` pill right beside the Flash pill on the top bar (emerald charging bolt, gold `≤35%`, crimson alert `≤15%`; tap for status, hold for instant Eco Standby).
  - Added automatic 2-stage **Eco-Idle Power Saver** (`Q → SYSTEM → ECO-IDLE: ON`, default ON): dims the 4.8" LCD at `25s` idle and enters **Eco Standby** at `90s` (pausing sensor preview, Mali-400 GPU rendering & 100Hz gyro while keeping the 21× lens extended & EGL SurfaceTexture alive for `<150ms` instant wake on touch or physical shutter/zoom press).
- **True Optical Highlight Halation (`800T` & `NOST.NEG`) + `ACROS` Warm/Cool B&W Toning:**
  - Added hardware-accelerated **128×64 FBO 2-pass Kawase Bloom** live in `CameraGlView` (GLSL ES 2.0, locked native 30/60fps on Mali-400!) and seamless `160×120` 2-pass separable Gaussian bloom composited via Skia `PorterDuff.Mode.SCREEN` across every `ParallelJpeg` 16MP strip: fiery CineStill red-orange halation on **`800T`** and golden-amber bloom on **`NOST.NEG`**.
  - Added midtone-weighted archival **`ACROS` Warm Sepia (`WARM`) & Cool Selenium (`COOL`)** toning across `FilmLooks.java`, `grade.rs` (both RenderScript & Zig-compiled ARMv7 `libecam.so`), `StripGrader.java`, `ParallelJpeg.java`, and `CameraGlView.java` (`TINT: NEUT/WARM/COOL` toggle right in the Filmstrip header when `ACROS` is active). Verified bit-exact C-vs-Java parity across all 90 recipe/tone/grain/tint combinations!
- **In-Viewer Fujifilm Re-Develop Studio + Leica/Fuji EXIF Gallery Frame Export:**
  - Added **`EDIT`** button & slide-up **Fuji Re-Develop Studio Drawer** inside `PlaybackActivity` with instant live preview (`Recipe`, `GRAIN`, `TONE`, `ACROS TINT`, and **`FRAME: NONE / WHITE / BLACK`** museum borders stamped with real focal/aperture/shutter/ISO EXIF metadata) plus non-destructive **`SAVE COPY`** (`IMG_EDIT_<STOCK>_*.jpg`).
- **Canon Grid Filters (`ALL` / `★ FAV` / `VID`) + Multi-Select Batch Delete & Batch Star:**
  - Added filter cycle button and **`SELECT`** batch mode (or long-press any Grid tile) with crisp vector mint checkmarks, batch **`★ (N)`** favorite toggle, and 2-tap confirmed batch **`DEL (N)`**.
- **Upgraded Live Wi-Fi Auto-Tether Companion Web App (`WifiPhotoServer.java`, `:8080`):**
  - Serves `.thumbs/` directly in `/thumb/<fn>`, adds `GET /api/list` JSON manifest + `GET /api/star` bidirectional star sync + `GET /api/zip?mode=favs` / `?files=...` zero-compression (`ZipEntry.STORED`) streaming `.zip` downloads (`32 KB` RAM!), a compact **left-side scannable QR code card** (`QrCodeGen.java`, pure-Java ISO/IEC 18004 Version 3-M) right inside `PlaybackActivity`, and a dark Leica/Fuji responsive web UI with **`● LIVE TETHER`** 2.5s auto-refresh, Lightbox, `★ FAVS` filter, and 1-tap `.zip` export.

## v9.0 — Flagship Canon-Style Playback Viewer, Guaranteed #1 Handoff, Main-Screen Flash & Native v8.6 Engine
- **Fixed Immediate Preview Opening Image #2 (Guaranteed #1 Handoff):** Added live pending-save handoff (`MainActivity.pendingSavePath` / `pendingPreviewBmp` / `pendingSaveListener`) + video `lastSavedPath` sync so tapping the corner thumbnail right after shooting ALWAYS opens `#1` (even mid-save, seamlessly upgrading to full 16MP the instant saving finishes).
- **1-Tap Main-Screen Flash Control:** Added a custom vector lightning-bolt **Flash Pill** right beside the top-left Mode/Film pill (visible in both Clean & Pro HUD). Tap opens **`TRAY_FLASH`** with `OFF` / `NIGHT` / `E-SYNC`, **`POWER: 1/4 / 1/2 / 3/4 / FULL`** (`flash-step` + `0x0B:0x28`), and live hardware flash pop-up & capacitor charge readback; long-press quick-cycles modes.
- **Smooth 2-Finger Pinch-to-Zoom (`1× → 8×`), Double-Tap `3.5×` & True 1:1 16MP Pixel Peeping:** Wired `ScaleGestureDetector` focal-anchored zoom, animated double-tap focus check, smooth 60fps physical Zoom Rocker (slow & fast twist), draggable vertical **Zoom Scroller rail**, and 3-tier sharpness (`1152×864` → `2304×1728` → `BitmapRegionDecoder` true **1:1 native 16MP crop** above `3×`).
- **Canon Multi-Photo Index Grid Zoom-Out (`1× ↔ 2×2 ↔ 3×3 ↔ 4×4` 16-Up):** Twist Zoom-Out at `1×`, pinch out, or tap `GRID` to view 4, 9, or 16 photos at once with smooth `OverScroller` vertical fling, glowing amber selection border, `VID` & `★` badges, and 48-tile `.thumbs/` cache.
- **3-Stage Playback HUD Show/Hide + Pro Viewer Tools:** Cycle `FULL HUD` → `CLEAN` → `PURE FULLSCREEN` (hides all bars; tap anywhere to restore), plus bottom **Quick Filmstrip Scrubber**, **Star Favorites (`★`)**, **Highlight Clipping Blinkies (`CLIP`)**, and **Canon Mini Zoom Navigator**.
- **Faster Past-Image Loading (`ImageProcessor.prewarmThumbsAsync`):** Quiet background `.thumbs/` pre-warmer builds fast `640×480` previews for all older photos & videos (pausing whenever capture is active), paired with 10-photo `LruCache` and `±2` speculative preloading.
- **Integrated GPT Astra v8.6 Native ARMv7 Streaming JPEG Accelerator (`libecam.so`):** Preserves the full 1.7–2.2s streaming 16MP Fujifilm save pipeline (`ParallelJpeg.java`, `JpegMetadata.java`, `StripGrader.java`, `grade.rs`, `src/main/native/`).

## v8.5 — Auto-ISO Minimum Shutter (`MIN Tv`), Authentic Fujifilm X-Series Color Science & Major Speedups
- **Anti-Blur Auto-ISO Minimum Shutter (`MIN Tv`) + `MAX ISO` Ceiling (Hardware-Verified):**
  - Added 6 shutter-floor presets right in the `SHUTTER Tv` and `ISO` tray headers: **`OFF`**, **`1/f AUTO`** (default — scales automatically from `1/40s` at 23mm up to `1/500s` at 483mm), **`1/60`**, **`1/125`**, **`1/250`**, **`1/500`**, plus **`MAX ISO: 3200 / 5000 / H10K`**.
  - Discovered and implemented Samsung's deterministic **2-step `mode=m` HAL lock** (`mode=m` first → then `aperture`/`shutter-speed`/`iso` + ISPD `0x03:0x39–3A` & `0x03:0x3B–3C` up to `ISO 5000`), verified live on hardware (`1/40s @ ISO 320, mean=97.5` → crisp `1/125s @ ISO 800, mean=97.2` with zero motion blur!).
  - Floating Exposure Dock predicts the exact anti-blur shutter & boosted ISO live in emerald mint before you press the shutter.
- **Upgraded Fujifilm X-Series Emulation (GPU + 16MP 1:1):**
  - Rebuilt all 8 simulations with **Filmic Highlight Roll-Off**, **Color Chrome Effect (CCE)** luminance depth, and cross-channel matrices: **`PROVIA`**, **`CL.CHROME`**, **`CL.NEG`**, **`NOST.NEG`**, **`REALA`**, **`VELVIA`**, **`ACROS`** (Red-filter B&W), and **`800T`**.
  - Added live **`GRAIN: OFF / WEAK / STRONG`** (luminance-weighted organic silver-halide grain) and **`TONE: SOFT / STD / PUNCH`** (driving both M-9MO `0x02:0x25` and the filmic tone curve) right in the Filmstrip header alongside `WB SHIFT ▸`.
- **Major Readout, Grading & Playback Speedups (Verified Live on Hardware):**
  - Proved all 11 Fujifilm 12-bit ISP registers survive `takePicture()` + `startPreview()` intact; eliminated redundant per-shot ISPD writes (**`150ms → 3ms`**) and cached `SecCameraBridge` reflection handles.
  - Stopped `31 MB/s` idle NV21 `System.arraycopy` preview copying in `16MP` mode.
  - Replaced single-threaded 18-pass `BitmapRegionDecoder` float grading with single-pass native RAM decode + **4-core parallel Exynos Cortex-A9 fixed-point LUT grading** + `64 KB` cache EXIF extraction (**`19,166ms → 10,644ms`**, ~2× faster and 100% backgrounded while preview resumes immediately; `PROVIA` direct save in `800ms`).
  - Rebuilt `PlaybackActivity` with async 2-thread decoding, 6-photo `RGB_565` `LruCache`, `.thumbs/` `640×480` instant progressive previews (**`891ms → 48ms`, 18.5× faster!**), `0ms` speculative neighbor preloading, and async high-res zoom inspection (`2304×1728`).

## v8.0 — Fujifilm 12-Bit M-9MO ISP Engine, Superfine+ JPEG & Interactive 2D WB Shift
- **Always-On Superfine+ Hardware JPEG Overclock (`0x0B:0x17=0x64`, `0x0B:0x1B=0x00`):** Verified live `+58%` bitrate boost (`2566 KB → 4054 KB`) for cleaner optical detail & zero 2012 macroblocking.
- **Hardware WDR Dynamic Range (`DR400` / `DR100`, `0x0B:0x2C`):** Verified live `+30%` 12-bit shadow recovery & dynamic range boost right in `Q → SYSTEM → DR RANGE` (enabled by default).
- **Organic Anti-Watercolor Rendering (`0x02:0x20`):** Eliminates harsh 2012 digital edge halos (`ORGANIC` / `STD` / `CRISP`, defaults to `ORGANIC`).
- **Interactive Fujifilm 2D WB Shift Pad (`WbShiftGridView.java`, `0x06:0x8D–91`):** Live draggable `-6..+6` Amber/Blue × Green/Magenta color matrix right inside the WB tray (1-tap `WB SHIFT ▸` shortcut from the Filmstrip!), driving the M-9MO's native 12-bit GBAM registers in real time.
- **8 Hybrid 12-Bit Hardware + Shader Film Recipes:** Upgraded Filmstrip to `PROVIA`, `GOLD`, `CHROME`, `PORTRA`, `ACROS`, `800T`, `CL.NEG` (Fuji Classic Negative), and `VELVIA` (Fuji Velvia 50) — each programming native 12-bit hardware `GBAM`, `TONE_CTRL (0x02:0x25)`, and `CHROMA_LVL (0x02:0x0F)` *before* JPEG encoding.

## v7.8 — Hardware ISO 5000 Unlock + Extended Night Push (`H10K` / `H20K`)
- **Unlocked True Hardware `ISO 5000` (Verified Live on M-9MO):** Direct 16-bit ISPD writes to `M9MO_AE_EV_PRG_ISO_VALUE (0x03:0x3B–3C = 0x1900)` + `M9MO_AE_EV_PRG_ISO_VALUE_MON (0x03:0x42–43)` push the sensor's real analog/ISP gain +0.65 stops beyond Samsung's stock `ISO 3200` cap (`mean 3.5 → 5.9`, `EXIF ISO = 5000`) in both Auto `Av` and Manual `M` modes.
- **Extended Night-Vision ISO (`H10K` & `H20K`):** Combines true hardware max `ISO 5000` with a matched Mali-400 GPU live night-vision viewfinder boost (`CameraGlView.uNightGain`) and OOM-safe LUT-accelerated filmic-shoulder push (`+1 EV` / `+2 EV` with chroma-noise moderation & EXIF `ISO 10000` / `20000`).

## v7.7 — Rolling-Shutter Leaf-Tail Auto-Calibration (1:1 Viewfinder Brightness)
- Diagnosed why fast daylight 16MP rolling-shutter shots (`≥1/200s`) came out ~0.7–1.0 EV darker than Live View while slow indoor shots (`1/13s`) matched 1:1: M-9MO still AE subtracts the mechanical leaf-shutter blade-closing tail (`~0.8ms`), which doesn't exist under `0x0E:0x33 = 0x00` pure electronic shutter.
- Added automatic speed-dependent leaf-tail calibration (`+0.33 EV` at `1/100–1/160s`, `+0.67 EV` at `1/200–1/400s`, `+1.0 EV` at `≥1/500s`) programmed directly into `M9MO_AE_EV_PRG_SS_DENOMINATOR (0x03:0x39–3A)` right before capture — matching saved 16MP brightness 1:1 with the viewfinder without altering preview brightness.

## v7.6 — Instant Zero-Buffering Home Shutter Button Fix
- Fixed `ShutterKeyService` not waking from the Home screen: Android 4.1.2 `toolbox getevent` block-buffers `stdout` (4 KB) when piped to Java, holding ~200 presses before delivering line 1.
- Rewrote `ShutterKeyService` to `chmod 644 /dev/input/event1` once and read 16-byte Linux `struct input_event` packets directly in Java (`FileInputStream`), achieving `<1ms` response, `0.0%` idle CPU, and zero orphan child processes — verified live from the Home screen via hardware `KEY_CAMERA` (`544`) injection.

## v7.5 — Zoomed-In Exposure Calibration Fix
- Fixed Bright-Sun Overdrive false-triggering on mid-zoom shots (e.g. `78mm` `f/3.8` when cached zoom index lagged): now reads live `cam.getCurrentZoomLevel()` and only engages Overdrive when blazing sun literally pins M-9MO at `≥1/1800s` and forces virtual iris stop-down past the lens's true wide-open f-number. Native `mode=a` + `aperture=f2.8` + `W 0E 33 00` now matches live preview 1:1 across the full `23mm–483mm` zoom range.

## v7.4 — Unclipped Bottom Dock, Clock-Proof Gallery Ordering & 4MP Video-Mode AE
- **Fixed Bottom Exposure Dock Clipping:** Increased floating dock height (`74px → 88px`) with `includeFontPadding(false)` and raised Pro EV scale margin (`114px`) so `SHUTTER / IRIS / ISO / EV / FOCAL` numbers render with crisp vertical breathing room and zero bottom cutoff.
- **Clock-Reset-Proof Gallery & Open-to-Latest Preview:** Enforced monotonic `lastModified()` timestamps on every newly saved photo/video (so even if pulling the battery resets the EK-GC100 RTC clock to `2012`, new shots always sort as `#1` newest), and passed `start_path` from `MainActivity` directly into `PlaybackActivity` so tapping the thumbnail always opens the exact photo you just took.
- **Fixed 4MP Dual Capture Overexposure:** Configured `4MP` mode with `mode=video-mode` + `recording-hint=true` + `W 0E 33 00` so `4MP` uses true electronic video AE matching stock Video Snapshot 1:1 instead of leftover still-mode metering.

## v7.3 — Bright-Sun `1/8000s` & `ISO 50` Breakthrough + Home Shutter Service
- **Unlocked True `1/4000s`, `1/8000s` & `ISO 50` in 16MP Rolling Shutter (Verified Live on Hardware):** Direct ISPD writes to `M9MO_AE_EV_PRG_SS_DENOMINATOR` (`0x03:0x39–3A`: `0x0FA0` = `1/4000s`, `0x1F40` = `1/8000s`) + `SecCameraParameters::ISO_50` extend bright-sun wide-open `f/2.8` headroom all the way to **`EV 16.9`**.
- **Automatic Bright-Sun Overdrive (`Tv = AUTO`):** Reads live M-9MO metering (`liveShutter`, `liveFNum`, `liveAutoIso`) and automatically overdrives electronic shutter up to `1/8000s` + `ISO 50` whenever blazing outdoor light hits `1/2000s` or tries to stop down the dead iris.
- **Ironclad Rolling-Shutter Guard:** Fixed a bug where persisting `XENON: NIGHT` (`xenon_mode=1`) silently skipped `W 0E 33 00` in daylight even with the flash closed. Rolling shutter now ALWAYS fires unless `NIGHT` is explicitly active *and* the physical Xenon flash is popped up (`0x0B:0x29 > 0`); `xenonMode` always resets to `OFF` on cold launch.
- **Fixed Zoom-Aperture Lock:** Always passes wide-open `f2.8` (clamped by `SecCameraHardware::findMinFnumber` to the lens's true wide-open aperture at every zoom step) instead of caching a stopped-down `liveFNum`.
- **Zero-CPU Physical Shutter Launcher (`ShutterKeyService`):** Discovered Samsung's `android.policy.odex` hardcodes an explicit broadcast to `CameraButtonIntentReceiver`; added a blocking `/dev/input/event1` (`KEY_CAMERA = 0x0220`) background watcher (`0.0%` idle CPU) so pressing the physical shutter button from Home or any app opens GC100 E-Cam immediately.
- **Instant Zero-`su` Cold-Boot Launch (v7.2):** Removed blocking `su` call inside `BOOT_COMPLETED` (SuperSU isn't ready yet at boot); `BootAndButtonReceiver` now launches `MainActivity` directly with a 1.8s re-assert and starts `ShutterKeyService`.

## v7.1 — Boot-Safe Default Camera Architecture (Critical Fix)
- **Critical EK-GC100 Cold-Boot Fix:** Discovered that Samsung's `gd1` `ActivityManagerService` waits for `com.sec.android.app.camera` during startup before setting `sys.boot_completed=1` and dismissing the Samsung boot logo — disabling the whole `com.sec.android.app.camera` package caused cold boots to hang on the Samsung screen.
- Updated `Q → SYSTEM → DEFAULT CAM` and `scripts/install.ps1` to **always keep `com.sec.android.app.camera` and `.BootCamera` enabled**, toggling only `CameraButtonIntentReceiver` + our `BOOT_COMPLETED` handoff.
- Added a self-healing startup guard in `MainActivity` that automatically re-enables `com.sec.android.app.camera` if it is ever found disabled.
- Upgraded `BootAndButtonReceiver` (`priority=2147483647`, `abortBroadcast()` on `CAMERA_BUTTON`, clean `goAsync()` handoff on `BOOT_COMPLETED`) and added 3× camera-open retry in `MainActivity` so cold-boot sensor handoff is seamless.
- Added portable [GC100-Rescue-Kit.zip](../GC100-Rescue-Kit.zip) (`rescue-kit/`) with automatic `HOME` wake + non-destructive package recovery over USB ADB.

## v7.0 — Flagship Obsidian Glass UI Polish & Video Drop
- Dimmed low-profile system navigation bar (`SYSTEM_UI_FLAG_LOW_PROFILE`) for edge-to-edge feel.
- Gallery-aligned 4:3 viewfinder framing reserving the right control rail (`122px`) so compositions are never obstructed.
- True `BitmapShader` rounded-squircle Playback Thumbnail (eliminated square-corner image bleed) + `VID` clip badge.
- 2-line Leica/Hasselblad Floating Exposure Dock (`SHUTTER / IRIS / ISO / EV / FOCAL`) with horizontal swipe-to-scrub EV.
- Viewfinder gestures: Swipe-UP for Live Film Stock Filmstrip, Double-Tap for instant Center AF reset.
- Physical press scale-down feedback across all buttons/tiles, GPU slide/fade animations on trays and `Q`, machined dial ticks on scrubbers.
- Recessed segmented mode bar & warm amber active override glow in `Q` Dashboard.
- Upgraded Canon EOS R5 open corner-bracket AF reticle, gradient Luma Histogram clamped clear of right rail in 16:9 & 4:3, de-cluttered top status pills in `INFO: Pro HUD`.
- Modernized floating-glass `PlaybackActivity` + `.mp4` video downloads in `WifiPhotoServer`.

## v6.0 — Tactile UI Overhaul, 1080p Video, Default Camera & Custom Icon
- Replaced cramped v5 controls with large thumb-friendly Floating Exposure Dock, slide-up Filmstrip & Scrubber Trays, 2-page Big-Tile `Q` Dashboard, and 3-screen Canon `INFO` cycle (`Clean` / `Pro HUD` / `Pure Viewfinder`).
- Added barebones **1080p (`1920 × 1080 @ 30fps`, H.264 + AAC)** video recording via `SecMediaRecorder` with live optical zoom & CAF, plus MP4 preview/play in `PlaybackActivity`.
- Added custom squircle titanium-lens app icon (`mdpi`–`xxhdpi`) and `aapt2 compile` resource pipeline in `build.ps1`.
- Added `BootAndButtonReceiver` + camera intent filters + 1-tap `DEFAULT CAM` root toggle so GC100 E-Cam opens on power-on boot and hardware shutter presses.
- Upgraded Xenon Flash into 3 modes (`OFF` / `NIGHT` native TTL / `E-SYNC` experimental rolling manual fire via `0x0B:0x2A` + `0x3D`).

## v5.0 — The 16MP Electronic Rolling Shutter Breakthrough
- Discovered M-9MO I2C register `M9MO_CATEGORY_ADJST (0x0E) / M9MO_ADJST_SHUTTER_MODE (0x33) = 0x00` (Rolling Shutter) in GPL `m9mo.c` and verified live via `ISPD` (`cmd 9000`).
- Unlocked **full native 16.0 MP (`4608 × 3456`) electronic rolling shutter** (~1.3s/shot, zero daylight blowout) + Aperture Priority wide-open lock (`f/2.8`).
- Unlocked true **Manual Electronic Shutter Speed (`Tv` / `M`)** from `1/2000s` down to `16"` long exposures.
- Added OOM-safe 16MP strip Film Look grading + automatic EXIF metadata preservation (`ExifInterface`).

## v4.0 — Live Telemetry, Gyro Steady-Trigger, Wi-Fi Photo Drop & M-9MO Hack Lab
- Decoded live M-9MO `AutoParametersCallback` telemetry (Shutter, F-number, Auto ISO, LV).
- Added 100Hz hardware `TYPE_GYROSCOPE` "Steady-Trigger" for handheld telephoto (`≥100mm`).
- Added 1-tap Prime Focal Stops (`23/35/50/78/173/483mm`), persistent `SharedPreferences` memory, embedded `WifiPhotoServer` (`:8080`), and `LabActivity` `ISPD` backdoor prober.

## v3.0 — Live GPU Film Looks, Tack-Sharp AF, Smooth Zoom & Canon Playback
- Built OpenGL ES 2.0 `SurfaceTexture` live viewfinder with 7 Mali-400 GPU Film Simulations.
- Fixed `SecCamera$AutoFocusCallback` `int` return bug, wired Continuous AF + coordinate Touch-AF + smooth two-speed `zoom-action` motorized optical zoom.
- Focused on handheld-only modes (`PHOTO`, `RAPID 60fps`, `2X DOUBLE`, `SLIT-SCAN 60fps`) and added Canon-style `PlaybackActivity`.

## v0.1–v2.0 — Reverse Engineering & Zero-Recorder 4MP Dual Capture
- Wireless ADB bootstrap, HAL/ODEX/framework disassembly (`FixOdexFlags.java`), hardware keymap dump.
- Proved zero-recorder 4MP (`2304 × 1728`) electronic shutter via `SecCamera.recordingTakePicture()` (`cmd 1201`) with `SecCamera.open(0, 0, Looper.getMainLooper())`.
