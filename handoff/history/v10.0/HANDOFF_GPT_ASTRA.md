# GC100 E-Cam — Master Engineering Handoff (for GPT Astra)

> **Status:** Production-ready **v10.0** (`versionCode=100`, signed API 16 APK `242 KB` with native ARMv7 `libecam.so` + RenderScript `grade.bc`), live-installed and verified on the user's rooted **Samsung Galaxy Camera `EK-GC100`**.
> **Project Root:** `%USERPROFILE%\.gemini\antigravity\scratch\ek-gc100-ecam`
> **Live Device (Wi-Fi ADB):** `CAMERA_IP:5555` *(IP may change across Wi-Fi networks; `scripts/install.ps1` auto-scans the local `/24` subnet for `:5555`)*

---

## 1. Mission Brief & User North Star

### The Problem We Solved
The user's **Samsung Galaxy Camera EK-GC100** (`gd1`, 2012, Exynos 4412, Android 4.1.2) had a jammed 21× zoom reassembled; afterward, its **mechanical leaf shutter and aperture iris flex lost drive** (permanently stuck wide open at `f/2.8–f/5.9`, blades never close). Because standard 16MP still mode expects the mechanical leaf shutter to snap closed during full-sensor readout, every stock/third-party camera app catastrophically overexposes daylight stills by 3.5+ stops.

**Our Hardware Breakthrough:** By reverse-engineering Samsung's HAL (`camera.smdk4x12.so`) and GPL `m9mo.c` driver, we bypassed the broken mechanical shutter entirely by pulsing volatile M-9MO ISP register **`0x0E:0x33 = 0x00` (Electronic Rolling Shutter)** via Samsung's live factory `ISPD` backdoor (`SecCamera.sendISPDCommand(9000, 0, 0)`) right before every `takePicture()`, paired with wide-open aperture lock (`aperture=f2.8`). That rescued **full native 16.0 MP (`4608 × 3456`) electronic rolling-shutter photography**, and then we kept breaking open the M-9MO ISP to unlock **`1/8000s`**, **`ISO 50`**, **hardware `ISO 5000`**, **`Superfine+` JPEG (+58% bitrate)**, **hardware 12-bit WDR `DR400` (+30% shadow lift)**, **Organic anti-watercolor sharpness**, **12-bit 2D `GBAM` WB shift**, and **hardware Auto-ISO Minimum Shutter (`MIN Tv`)**.

### User Taste & Engineering Philosophy (Follow Strictly)
1. **Canon EOS / Leica / Fujifilm X-Series Feel:** Modern, tactile obsidian-glass UI that stays cleanly out of the way unless summoned, big thumb-friendly hit targets, Canon 3-screen `INFO` toggle (`Clean` → `Pro HUD` → `Pure Viewfinder`), instant tactile controls, zero cramped clutter.
2. **Handheld-First Shooting:** The user shoots **handheld** (explicitly does NOT want tripod/slow burst-stacking modes). Prioritize anti-blur speed, tack-sharp AF, smooth 21× motorized zoom, high-ISO usability, authentic Fujifilm film simulations, fast readouts/gallery loading, and fun handheld creative modes (`RAPID`, `2X` ghost double exposure, `60fps SLIT`, `1080p VIDEO`).
3. **Measure Live on Hardware — Never Guess:** Every ISP hack, exposure calibration, and performance claim MUST be verified live on the camera via `LabActivity` tests (`adb shell am start -n com.ecam.gc100/.LabActivity --es test <name>`) and every UI change MUST be visually audited by pulling `adb shell screencap` PNGs and inspecting them for clipping/overlap.
4. **Keep the Camera Safe & Bootable:** Never leave the device in a fragile state. Read Section 2 before touching any root/system commands or ISP registers.

---

## 2. CRITICAL SAFETY RULES (NON-NEGOTIABLE)

1. **NEVER `pm disable com.sec.android.app.camera` or `.BootCamera`!**
   - **Why:** On the `EK-GC100` (`gd1`), Samsung's `ActivityManagerService` (`isCameraStartFromAM`) explicitly waits for `com.sec.android.app.camera` before setting `sys.boot_completed=1` and stopping the boot animation. Disabling the package causes an infinite hang on the `SAMSUNG` boot logo (and blocks Chainfire SuperSU from approving `su`).
   - **Boot-Safe Default Camera Architecture:** Keep `com.sec.android.app.camera` and `.BootCamera` **ENABLED** always. Only disable `com.sec.android.app.camera/.CameraButtonIntentReceiver`, use `BootAndButtonReceiver` (`BOOT_COMPLETED` with **zero `su` calls** — SuperSU isn't ready yet at boot!), and run `ShutterKeyService` (direct `/dev/input/event1` reader) for Home-screen shutter presses. `MainActivity.isStockCameraDisabled()` also runs a self-healing check at startup.
   - **Emergency Rescue:** If a boot hang ever happens again, `rescue-kit/rescue.ps1` (and `GC100-Rescue-Kit.zip`) fixes it with zero data loss by running `adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME` (which wakes `sys.boot_completed=1` + SuperSU), followed by `su -c "pm enable com.sec.android.app.camera"`.

2. **NEVER Write M-9MO Category `0x0F` (`M9MO_CATEGORY_FLASH`)!**
   - Category `0x0F` writes to the M-9MO's SPI flash and can permanently brick the camera module. `SecCameraBridge.writeIspReg()` explicitly blocks `category == 0x0F`. Keep that guard intact always. All registers we touch are volatile RAM and reset cleanly on camera close.

3. **Ironclad Rolling Shutter Guard (Never Blow Out Daylight):**
   - `xenonMode` MUST always reset to `0` (`OFF`) on cold launch (`MainActivity.loadPrefs()`).
   - `W 0E 33 00` MUST ALWAYS be pulsed right before 16MP `takePicture()` **unless** `xenonMode == 1 (NIGHT)` **AND** `cam.getXenonPopUpState() > 0` (physical flash is actually popped up).

4. **Strict Zero-Gradle / Android 4.1.2 (API 16) Compatibility:**
   - Do **NOT** introduce Gradle, AndroidX, Jetpack, Kotlin runtime bloat, or post-API-16 Android APIs (e.g., no `View.setElevation()`, no `MediaStore` Q APIs, no `Paint.setTypeface(tf, style)` — use `Typeface.create(...)`).
   - Build strictly with `build.ps1` (`javac -source 1.8 -target 1.8` → `d8 --min-api 16` → `zipalign -p 4` → `apksigner --v1-signing-enabled true`). v1 JAR signing is mandatory for Android 4.1.2.
   - Keep `android:largeHeap="true"` and watch Dalvik 1 GB RAM carefully on `4608×3456` bitmaps (always catch `OutOfMemoryError` with graceful `inSampleSize=2` fallback).

---

## 3. Target Device, Host Environment & OS Quirks

### Device Specs
- **Model:** Samsung Galaxy Camera `EK-GC100` (`gd1`), Build `JZO54K.GC100ZSBMC1`
- **CPU / GPU / RAM:** Exynos 4412 (Quad-Core ARMv7 Cortex-A9), Mali-400 MP4 GPU, 1 GB RAM
- **OS / Root:** Android 4.1.2 (API 16, Dalvik), rooted via Chainfire SuperSU
- **ISP:** Fujitsu/NEC M-9MO External ISP, Firmware `FCGB04` (connected to 16MP 1/2.3" BSI-CMOS + 21× optical zoom `23–483mm` `f/2.8–f/5.9` + OIS + Xenon pop-up flash)
- **Battery Part Number:** Samsung `EB-F1A2GBU` (3.7V 1650mAh, Galaxy S II battery)
- **Screen / Framebuffer:** Physical `720×1280` portrait framebuffer rotated 90° CCW into `1280×720` landscape (`1184×720` usable with `96px` soft nav bar on the right).
  - **Coordinate mapping from raw `screencap` PNG (`720×1280`) to `adb shell input tap <x> <y>`:**
    - `land_x = png_y` (`0..1184`)
    - `land_y = 720 - png_x` (`0..720`)
  - Key landscape tap spots: Top-left pill `(130, 42)`, Right-rail Thumbnail `(1122, 58)`, Shutter `(1122, 360)`, `Q` button `(1122, 610)`, `INFO` `(1122, 678)`, `Q` Row 1 Col 4 `WHITE BAL` `(890, 360)`, `Q` Row 2 Col 4 `SYSTEM MORE` `(890, 482)`.

### Host & Android 4.1.2 `toolbox` Quirks
- **Host Shell:** Windows PowerShell 5.1 (no `&&` or `||`; use `;` and check `$LASTEXITCODE`).
- **SDK & JDK Paths:**
  - Android SDK: `%LOCALAPPDATA%\Android\Sdk` (`build-tools\36.0.0`, `platforms\android-36\android.jar`, `platform-tools\adb.exe`)
  - JDK (JBR): `C:\Program Files\Android\Android Studio\jbr`
- **Android 4.1.2 Shell (`toolbox`) Limits:**
  - No `cp` (use `cat a > b`), no `grep`, no `ls -t`, `rm` may reject `-f`.
  - `input swipe` takes **4 arguments only** (`x1 y1 x2 y2`) — passing a 5th duration arg fails!
  - `toolbox getevent` block-buffers `stdout` (4 KB) when piped to Java; that is why `ShutterKeyService.java` runs `chmod 644 /dev/input/event1` once and reads raw 16-byte Linux `struct input_event` packets directly via `FileInputStream` (`EV_KEY=1`, `KEY_CAMERA=544/0x0220`, `val=1`).
- **Hardware Keymap (`gpio-keys.kl`):**
  - Half-press shutter: `KEYCODE_FOCUS` (scan `528`)
  - Full-press shutter: `KEYCODE_CAMERA` (scan `544`)
  - Slow/Fast Tele zoom: `KEYCODE_ZOOM_IN` (scan `533` slow / `545` fast → `zoom-action = slow-tele-start / optical-tele-start`)
  - Slow/Fast Wide zoom: `KEYCODE_ZOOM_OUT` (scan `534` slow / `546` fast → `zoom-action = slow-wide-start / optical-wide-start`)

---

## 4. Complete Verified M-9MO ISP Register Map & HAL Mechanics

### Live-Verified Volatile I2C Registers (`SecCamera.sendISPDCommand(9000, 0, 0)`)
`ISPD` reads `/sdcard/ISPD/ISP_C.DAT`, writes status to `ISP_S.DAT`, and returns read bytes in `ISP_R.DAT`.
> **Verified Quirk (`v8.5` benchmark `2b`):** `ISP_DBG_input` only executes the **first line** of `ISP_C.DAT`! Always send 1 command per `sendISPDCommand(9000, 0, 0)` (~3–6 ms each).

| Cat | Sub | Macro / Meaning | Verified Values & Behavior | Persists Across Capture? |
|---:|---:|---|---|---|
| `0x00` | `0x0B` | `M9MO_SYS_MODE` | `0x01`=PARMSET, `0x02`=MONITOR, `0x03`=STILLCAP | N/A |
| `0x0E` | `0x33` | `M9MO_ADJST_SHUTTER_MODE` | **`0x00` = Electronic Rolling Shutter**, `0x01` = Mechanical | **NO** — resets to `0x01`; MUST pulse `W 0E 33 00` before every shot (~3ms) |
| `0x03` | `0x37–38` | `M9MO_AE_EV_PRG_SS_NUMERATOR` | 16-bit BE numerator (`0x0001` for fractional speeds) | Per shot in `mode=m` |
| `0x03` | `0x39–3A` | `M9MO_AE_EV_PRG_SS_DENOMINATOR` | 16-bit BE denom (`0x0FA0`=`1/4000s`, `0x1F40`=`1/8000s` verified live!) | Per shot in `mode=m` |
| `0x03` | `0x3B–3C` | `M9MO_AE_EV_PRG_ISO_VALUE` | 16-bit BE still ISO (`0x1900`=6400 → **real hardware max `ISO 5000`**, +0.65 EV over stock 3200!) | Resets on mode change |
| `0x03` | `0x42–43` | `M9MO_AE_EV_PRG_ISO_VALUE_MON` | 16-bit BE monitor ISO (`0x1900` → matches preview to `ISO 5000`) | Resets on mode change |
| `0x0B` | `0x17` | `M9MO_CAPPARM_JPEG_RATIO` | **`0x64` (`100%`)** Superfine+ JPEG overclock (stock `0x62`) | **YES** (verified `3b`) |
| `0x0B` | `0x1B` | `M9MO_CAPPARM_JPEG_RATIO_OFS` | **`0x00`** disables bitrate cap (stock `0x02`) → **+58% JPEG bitrate** | **YES** (verified `3b`) |
| `0x0B` | `0x2C` | `M9MO_CAPPARM_WDR_EN` | **`0x01` = Hardware 12-bit WDR (`DR400`, +30% shadow lift)**, `0x00` = `DR100` | **YES** (verified `3b`) |
| `0x02` | `0x20` | `M9MO_MON_EDGE_CTRL` | Hardware sharpness (`0x01`=Organic, `0x03`=Std, `0x05`=Crisp) | **YES** (verified `3b`) |
| `0x02` | `0x25` | `M9MO_MON_TONE_CTRL` | Hardware contrast/tone (`0x01` soft .. `0x05` punchy) | **YES** (verified `3b`) |
| `0x02` | `0x0F` | `M9MO_MON_CHROMA_LVL` | Hardware saturation (`0x01` muted .. `0x05` vivid) | **YES** (verified `3b`) |
| `0x06` | `0x8D` | `M9MO_WB_GBAM_MODE` | `0x01` = Enable 12-bit 2D WB Shift, `0x00` = Off | **YES** (verified `3b`) |
| `0x06` | `0x8E–91` | `M9MO_WB_GBAM_G / B / A / M` | 4-axis 12-bit WB shift (`0..7` per axis: `8E`=G, `8F`=B, `90`=A, `91`=M) | **YES** (verified `3b`) |
| `0x0B` | `0x22` | `M9MO_CAPPARM_STROBE_EN` | `0x00`=Off, `0x01`=Fill-in, `0x02`=Auto, `0x03`=Slow Sync | Session |
| `0x0B` | `0x27` | `M9MO_CAPPARM_STROBE_CHARGE` | Read-only Xenon capacitor charge status | Read-only |
| `0x0B` | `0x29` | `M9MO_CAPPARM_STROBE_UP_DOWN` | Read-only physical Xenon pop-up switch (`>0` = popped up) | Read-only |
| `0x0B` | `0x2A` | `FACTORY_FLASH_MAN_CHARGE` | `0x01` = Force Xenon capacitor charge | Session |
| `0x0B` | `0x3D` | `FACTORY_FLASH_MAN_EN` | `0x01` = Manual Xenon flash trigger pulse | Momentary |
| `0x0B` | `0x3F` | `M9MO_CAPPARM_STROBE_BATT_INFO` | `0x00` = Clear low-battery Xenon lockout | Session |

### Critical Samsung HAL & Exposure Mechanics Discovered Live
1. **2-Step `mode=m` Lock Rule (`v8.5` Discovery):** `ISecCameraHardware::setParameters()` **ignores** `shutter-speed` if `mode=m` is passed in the same call while currently in `mode=a`. Always use `SecCameraBridge.lockExactManualExposure()` which does:
   - Step 1: `setParam("mode", "m"); setParameters();`
   - Step 2: `setParam("aperture", "f2.8"); setParam("shutter-speed", halIdx); setParam("iso", halIso); setParameters();`
   - Step 3: `setElectronicShutterDenominator(exactDenom)` + `setElectronicIsoValue(6400)` (if `ISO 5000`) + `Thread.sleep(75)`.
   - *Live Proof:* Baseline `Av` chose `1/40s @ ISO 320 (mean=97.5)`; 2-step `mode=m` locked `1/125s @ ISO 800 (mean=97.2)` — identical brightness, 3× faster shutter!
2. **Zoom Wide-Open Aperture Clamping:** Always pass `aperture=f2.8` (never cache a stopped-down `liveFNum`); `SecCameraHardware::findMinFnumber` automatically clamps `"f2.8"` to the real physical wide-open aperture across all 16 zoom steps (`f/2.8` at 23mm → `f/5.9` at 483mm). Always query live `cam.getCurrentZoomLevel()` before computing `realF`.
3. **Rolling-Shutter Leaf-Tail Calibration (`v7.7`):** At fast speeds (`≥1/100s`), M-9MO still AE subtracts the mechanical leaf shutter's ~0.8ms closing tail, making pure rolling-shutter daylight stills ~0.3–1.0 EV darker than Live View while slow indoor shots match 1:1. `MainActivity.capturePhoto()` compensates automatically via `0x03:0x39–3A`.
4. **SecCamera JNI & Parameter Quirks:**
   - Open on Main Looper: `SecCamera.open(0, 0, Looper.getMainLooper())` (background Looper drops callbacks).
   - `AutoFocusCallback.onAutoFocus` passes an **`int`** (`16` = locked, non-zero = ok), NOT `boolean`.
   - `SecCamera.native_sendcommand` is `private` (requires `getDeclaredMethod` + `setAccessible(true)`).
   - Changing `jpeg-thumbnail-width/height` while preview is running throws `InvocationTargetException` — leave at `0x0` and use our `.thumbs/` sidecar instead.
   - `4MP DUAL` mode (`2304×1728`, `cmd 1201`) MUST set `cam_mode=1`, `mode=video-mode`, `recording-hint=true`, and `W 0E 33 00` so it uses electronic video AE.
   - `iso=sports` in `Av` mode was tested live (`5b`) and is a no-op on M-9MO (`1/40s @ ISO 250`, identical to `iso=auto`).
5. **Clock-Reset-Proof Gallery:** Pulling the EK-GC100 battery resets the RTC to `2012-01-02`. `MainActivity.ensureMonotonicNewest()` bumps `lastModified()` strictly past the newest file in `DCIM/ECam/`, and `openPlayback()` passes `start_path` directly to `PlaybackActivity`.

---

## 5. Codebase Inventory (`src/main/java/com/ecam/gc100/`)

| File | Lines | Role & Key Details |
|---|---:|---|
| `MainActivity.java` | 3,362 | Main UI, obsidian-glass Exposure Dock, swipe-up Filmstrip (`GRAIN`/`TONE`/`WB SHIFT`), `SHUTTER Tv` & `ISO` trays (`MIN Tv` / `MAX ISO`), 2-page `Q` Dashboard, 3-screen `INFO`, `16MP`/`4MP`/`VIDEO`/`RAPID`/`2X`/`SLIT` capture pipelines, hardware keys, prefs |
| `LabActivity.java` | 994 | Headless/interactive hardware testbench (`--es test fastsun\|highiso\|fuji\|speed\|mintv\|v85`) — extend this for any new M-9MO register experiments |
| `PlaybackActivity.java` | 707 | Async instant-load Canon playback viewer: 2-thread decode pool, 6-photo `RGB_565` `LruCache`, `<48ms` `.thumbs/` progressive launch, `0ms` neighbor preloading, async `2304×1728` zoom upgrade, EXIF + bulk-row histogram, Wi-Fi Drop toggle |
| `SecCameraBridge.java` | 573 | Cached-reflection `SecCamera` bridge, `ISPD` R/W (blocking cat `0x0F`), `enableRollingShutterForNextShot()`, `lockExactManualExposure()`, `setElectronicShutterDenominator()`, `setElectronicIsoValue()`, `applyFujiIspRecipe()` (with persistence signature cache), Xenon hooks, decoded `AutoParametersCallback` telemetry |
| `ImageProcessor.java` | 481 | `processJpegBytesFast()` (single-pass `inMutable` RAM decode + 4-core parallel Exynos Cortex-A9 LUT grading + `64 KB` cache EXIF copy + `.thumbs/` `640×480` generator), `decodeInstantGradedThumb()`, `saveJpeg/Bitmap`, legacy HDR/Avg helpers |
| `FilmLooks.java` | 352 | 8 hybrid 12-bit Fujifilm recipes (`PROVIA`, `CL.CHROME`, `CL.NEG`, `NOST.NEG`, `REALA`, `VELVIA`, `ACROS`, `800T`), precomputed `TONE_LUTS[8][3][256]` (S-curve + highlight roll-off + matte toe), `GRAIN_WEIGHT[256]`, zero-float thread-safe `applyRecipeBand()` |
| `CameraGlView.java` | 347 | OpenGL ES 2.0 `SurfaceTexture` Mali-400 live viewfinder matching all 8 FilmLooks 1:1 + `uGrainAmp`, `uToneDelta`, `uNightGain`, gallery-aligned 4:3 framing left of the `122px` right rail |
| `HudOverlayView.java` | 337 | Canon EOS R5 open corner-bracket AF reticle, gradient Luma Histogram, Rule-of-Thirds grid, live 2X ghost & 60fps Slit overlays, shutter flash, countdown |
| `WifiPhotoServer.java` | 213 | Zero-dependency HTTP server (`:8080`) serving dark responsive gallery & full-res JPEG/MP4 downloads |
| `WbShiftGridView.java` | 162 | Interactive Fujifilm 2D `-6..+6` Amber/Blue × Green/Magenta color shift pad driving M-9MO `0x06:0x8D–91` live |
| `GyroSteadyTrigger.java` | 136 | 100Hz LSM330 gyroscope micro-tremor valley detector (waits ≤400ms for `<0.85 deg/s` on telephoto) |
| `ShutterKeyService.java` | 129 | Direct `FileInputStream("/dev/input/event1")` evdev daemon (`0.0%` CPU, `<1ms` wake) launching `MainActivity` from Home on `KEY_CAMERA` (`544`) |
| `SecVideoRecorder.java` | 119 | Reflection wrapper for `SecMediaRecorder` (`1920×1080 @ 30fps` H.264 14 Mbps + stereo AAC 48 kHz sharing active `SecCamera`) |
| `BootAndButtonReceiver.java` | 75 | Zero-`su` boot-safe `BroadcastReceiver` (`BOOT_COMPLETED` handoff + `CAMERA_BUTTON` + `ShutterKeyService` kick) |

**Other Project Assets:**
- `build.ps1`, `debug.keystore`, `releases/GC100-ECam-v8.5.apk`
- `scripts/install.ps1`, `scripts/restore-stock-camera.ps1`, `scripts/tools/`
- `rescue-kit/` & `GC100-Rescue-Kit.zip` (portable USB boot-hang recovery tool)
- `docs/USER_GUIDE.md`, `docs/TECHNICAL.md`, `docs/CHANGELOG.md`, `docs/screenshots/`
- `analysis/` (pulled HAL binary `camera.smdk4x12.so`, `hal_strings.txt`, `seccamera_disasm.txt`, `sec_api_dump.txt`, `SamsungCamera_disasm.txt`, `android.policy.odex`, live verification JPEGs & PNGs)

---

## 6. Live-Benchmarked Performance Baseline (v8.5 on Exynos 4412)

All timings measured directly on the user's `EK-GC100` (`4608×3456`, ~5.5 MB Superfine+ DR400 JPEG):
- **Camera Cold Open + Preview Start:** `~1,500 ms`
- **Per-Shot ISPD Overhead:** **`3–6 ms`** *(down from `~150 ms` after proving Fuji regs survive capture)*
- **16MP Sensor Readout (`takePicture` + `startPreview`):** **`~1.5 – 2.1 s`** *(hardware silicon speed limit of M-9MO 16MP JPEG)*
- **16MP `PROVIA` Direct Save + `.thumbs/`:** **`800 ms`** *(zero decode/re-encode; ~500 ms of that is generating `.thumbs/`)*
- **16MP `CL.NEG + GRAIN WEAK` 4-Core Grading:** **`10,644 ms`** *(down from `19,166 ms` in v8.0; runs 100% in background while live preview is already ready for the next shot)*
- **Playback Launch (Stage-1 `.thumbs/` 640×480):** **`48 ms`** *(down from `891 ms` UI-blocking — 18.5× faster!)*
- **Playback Left/Right Swipes:** **`0 ms` instant** *(via 6-photo `RGB_565` `LruCache` + background neighbor preloading)*
- **Idle Preview CPU Copy in `16MP` Mode:** **`0 MB/s`** *(down from `31 MB/s` NV21 `arraycopy`)*

---

## 7. High-Impact Next Frontiers for GPT Astra

Ranked by highest user impact:

### Frontier 1: Crush 16MP Film-Recipe Save Time from `10.6s` → **`<2.5s`** (Huge Win!)
Right now, the `10.6s` background time in `ImageProcessor.processJpegBytesFast()` breaks down roughly as:
- `~2.0s` libjpeg decode of 5.5 MB 16MP JPEG
- `~3.0s` Dalvik bytecode 4-core LUT loop + `getPixels`/`setPixels` C++ conversions
- `~3.5s` single-threaded libjpeg re-encode (`bmp.compress`)
- `~1.8s` `ExifInterface.saveAttributes()` copying the ENTIRE 5.2 MB JPEG on slow eMMC flash!

**Three concrete ways to slash this immediately:**
1. **Zero-Rewrite In-Memory EXIF APP1 Splice (`-1.8s` in pure Java!):** Instead of calling `ExifInterface.saveAttributes()` on the 5.2 MB output file on `/sdcard`, locate the original `FF E1 <len>` APP1 EXIF segment in raw `byte[] jpeg`, compress `bmp` into a `ByteArrayOutputStream` (or stream header), splice the APP1 segment right after `FF D8`, and write the final file to `/sdcard` **ONCE**!
2. **Reuse `quickThumb` for `.thumbs/` (`-500ms` on every shot!):** In `MainActivity.capturePhoto()`, decode `inSampleSize = 8` (`576×432`) ONCE, use it for both the corner thumbnail AND `.thumbs/`, dropping `PROVIA` save from `800ms → ~280ms`!
3. **Mali-400 Offscreen EGL PBuffer / GLES 2.0 Tiled Grading OR Tiny ARMv7 NEON JNI `.so` (`-3.0s`!):**
   - Mali-400 supports `GL_MAX_TEXTURE_SIZE = 4096`, so splitting `4608×3456` into two `2304×3456` tiles runs the **exact same GLSL shader** on the GPU in ~80ms (zero Dalvik pixel math, guaranteed 100% GPU/photo parity!).
   - Alternatively, a tiny NDK `armeabi-v7a` C/NEON `.so` calling `AndroidBitmap_lockPixels()` eliminates Dalvik overhead & `getPixels`/`setPixels` completely.

### Frontier 2: Next-Level Fujifilm X100VI / X-T5 Features
1. **3 Custom Recipe Preset Slots (`C1 / C2 / C3`):** Save/recall complete Fujifilm recipes (`{Simulation, Grain, Tone, 2D WB Shift, WB Mode/K, DR400, Sharpness}`), pre-loaded with iconic community recipes (e.g. *Reggie's Portra*, *Cuban Negative*, *Acros Street*) and long-press to overwrite.
2. **True Highlight Halation / Bloom (`800T` & `NOST.NEG`):** Fast downsampled highlight-threshold (`>0.85`) warm red-amber blur pass added back onto highlights for real CineStill 800T halation.
3. **3D `.cube` LUT Loader:** Allow dropping standard `17×17×17` or `33×33×33` `.cube` LUTs into `/sdcard/DCIM/ECam/luts/` and running them live in Mali-400 GLSL (packed as a `2D` LUT texture atlas since GLES 2.0 has no `sampler3D`) + 16MP saves.
4. **Monochrome Toning (`WC / MG` Warm/Cool B&W tint)** when `ACROS` is active.

### Frontier 3: Fix Xenon Flash Sync (`NIGHT` TTL & `E-SYNC`)
The user previously noted Xenon flash wasn't firing reliably yet. Inspect `0x0B:0x22`, `0x27`, `0x29`, `0x2A`, `0x3D`, `0x3F` via a dedicated `LabActivity --es test xenon` run (with the user popping up the physical flash tube) to verify capacitor charge readback (`0x27`), pop-up detection (`0x29`), and exact manual trigger timing (`0x3D`) relative to rolling-shutter exposure start.

### Frontier 4: Native 16MP RAW / DNG Exploration
Check `analysis/hal_strings.txt` and `GalaxyCameraRevived` (`docs/TECHNICAL.md`) for M-9MO's `raw-save` / YUV-RAW capture registers to see if 16MP Bayer RAW/DNG works alongside `0x0E:0x33 = 0x00` rolling shutter.

### Frontier 5: Code Cleanup (`MainActivity.java`)
`MainActivity.java` is 3,362 lines. Consider extracting `ExposurePlanner.java` (Auto-ISO `MIN Tv`, Bright-Sun Overdrive, Leaf-Tail calibration) and `UiFactory.java` (glass drawables, tiles, scrubber cards) to keep iterations crisp.

---

## 8. Build, Deploy, Test & Visual-Audit Playbook

### Build Signed v1+v2+v3 APK (PowerShell 5.1)
```powershell
$root = "%USERPROFILE%\.gemini\antigravity\scratch\ek-gc100-ecam"
powershell -ExecutionPolicy Bypass -File "$root\build.ps1"
```

### Deploy & Launch Over Wi-Fi ADB
```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$dev = "CAMERA_IP:5555"
& $adb connect $dev
& $adb -s $dev install -r "$root\releases\GC100-ECam-v8.5.apk"
& $adb -s $dev shell "am force-stop com.ecam.gc100"
& $adb -s $dev shell "am start -n com.ecam.gc100/.MainActivity"
```

### Run Live Hardware Benchmarks (`LabActivity`)
Available `--es test` targets: `fastsun`, `highiso`, `fuji`, `speed`, `mintv`, `v85` (writes report to `/sdcard/<name>_report.txt`):
```powershell
& $adb -s $dev shell "rm /sdcard/v85_report.txt"
& $adb -s $dev shell "am force-stop com.ecam.gc100"
& $adb -s $dev shell "am start -n com.ecam.gc100/.LabActivity --es test v85"
# Wait until /sdcard/v85_report.txt appears, then:
& $adb -s $dev shell "cat /sdcard/v85_report.txt"
```

### Capture & Visually Inspect UI Screenshots
```powershell
& $adb -s $dev shell "screencap -p /sdcard/check.png"
& $adb -s $dev pull /sdcard/check.png "$root\analysis\check.png"
& $adb -s $dev shell "rm /sdcard/check.png"
# Remember: raw PNG is 720x1280 portrait-rotated; landscape tap = (png_y, 720 - png_x)
```

### Check Device Crash Logs
```powershell
& $adb -s $dev logcat -d -t 80 | Select-String -Pattern "GC100|AndroidRuntime|FATAL|Exception"
```
