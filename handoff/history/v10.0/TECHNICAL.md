# GC100 E-Cam — Technical Architecture & M-9MO ISP Dossier

This document records the reverse-engineering findings, kernel register mechanics, HAL quirks, live hardware benchmarks, and software architecture powering **GC100 E-Cam v10.0** on the **Samsung Galaxy Camera EK-GC100** (`gd1`, Exynos 4412, Android 4.1.2 / API 16, build `JZO54K.GC100ZSBMC1`, M-9MO ISP FW `FCGB04`).

---

## 1. Hardware Root Cause & Architecture

The EK-GC100 uses a **dual-computer camera pipeline**:
```text
GC100 E-Cam (Android/Exynos 4412)
   ──► SecCamera JNI (/system/framework/seccamera.jar)
   ──► Samsung Camera HAL1 (/system/lib/hw/camera.smdk4x12.so)
   ──► V4L2 Subdevice Driver (drivers/media/video/m9mo.c)
   ──► I2C Command Bus ──► Fujitsu/NEC M-9MO External ISP (closed binary FW)
                              ├── 16MP 1/2.3" BSI-CMOS Sensor
                              ├── 21x Zoom / Focus / OIS Motors
                              ├── Mechanical Leaf Shutter + Iris (dead/stuck wide open)
                              └── Xenon Pop-Up Strobe
   ◄── MIPI CSI-2 ──► Exynos FIMC (Preview YUV / Still JPEG / Video H.264 MFC)
```

### Why Mechanical Failure Blows Out Daylight Stills
- **Monitor / Video mode** runs the CMOS sensor in **electronic rolling shutter** (row reset → expose → row readout). Every row sees light only for the programmed exposure time.
- **Standard 16MP Still mode** resets all pixels, exposes, and relies on the **mechanical leaf shutter** snapping closed to block light during the ~100–250ms full-frame readout. When the leaf shutter blades stay stuck open, light floods the sensor throughout readout, creating a bright overexposure floor that ignores fast shutter speeds (`1/250s`–`1/2000s`).
- Simultaneously, a dead iris stays physically wide open (`f/2.8` at 23mm → `f/5.9` at 483mm). If AE tries to stop down to `f/8.0`, stills overexpose by an additional ~3 stops.

---

## 2. The 16MP Electronic Rolling Shutter & Exposure Breakthroughs

### Discovery (`0x0E:0x33 = 0x00`)
Inspecting Samsung's GPL `m9mo.c` (`m9mo_set_sensor_mode()`) revealed that the M-9MO ISP exposes a single volatile I2C register switching the sensor shutter architecture:

```c
// drivers/media/video/m9mo.h
#define M9MO_CATEGORY_ADJST      0x0E
#define M9MO_ADJST_SHUTTER_MODE  0x33

// drivers/media/video/m9mo.c
if (val == SENSOR_MOVIE)
    set_shutter_mode = 0;  /* Rolling Shutter */
else
    set_shutter_mode = 1;  /* Mechanical Shutter */
m9mo_writeb(sd, M9MO_CATEGORY_ADJST, M9MO_ADJST_SHUTTER_MODE, set_shutter_mode);
```

### Live I2C Injection via Samsung's `ISPD` Backdoor (`cmd 9000`)
Stock `camera.smdk4x12.so` includes an active factory ISP debugger (`ISecCameraHardware::ISP_DBG_input` / `ISP_DBG_proc`) invoked via `SecCamera.sendISPDCommand(9000, 0, 0)`:
- **Command file:** `/sdcard/ISPD/ISP_C.DAT`
- **Status file:** `/sdcard/ISPD/ISP_S.DAT` (`ING` → `END`)
- **Result binary:** `/sdcard/ISPD/ISP_R.DAT`
- **Verified working commands:**
  - `R <cat_hex> <sub_hex> <len_hex>` — reads `len` I2C register bytes (`V4L2_CID_ISP_DEBUG_READ`).
  - `W <cat_hex> <sub_hex> <val_hex>` — writes 1 volatile I2C register byte (`V4L2_CID_ISP_DEBUG_WRITE`).
  - `RM <addr_hex> <len_hex>` / `WM <addr_hex> <data>` — reads/writes live M-9MO ARM RAM (`0x00000000` returns reset vector `E5 9F F0 18`).

> **Hardware Safety Guard:** `SecCameraBridge.writeIspReg()` explicitly blocks Category `0x0F` (`M9MO_CATEGORY_FLASH`), preventing any accidental SPI flash write. All registers used by GC100 E-Cam are volatile RAM/register state that reset cleanly on camera close.

> **EK-GC100 Cold-Boot Guard (Critical):** **NEVER** run `pm disable com.sec.android.app.camera` on the EK-GC100 (`gd1`). Samsung's `ActivityManagerService` explicitly waits for `com.sec.android.app.camera` (`isCameraStartFromAM`) before dismissing the boot animation and setting `sys.boot_completed=1` (which also blocks SuperSU until `am start -a android.intent.action.MAIN -c android.intent.category.HOME` wakes the system). As of **v7.1**, `com.sec.android.app.camera` and `.BootCamera` are always kept enabled; default-camera behavior uses `CameraButtonIntentReceiver` + `BootAndButtonReceiver` (`priority=2147483647`, `BOOT_COMPLETED` handoff) + `ShutterKeyService` with a self-healing check in `MainActivity`.

### Unlocked Shutter Speeds (`1/4000s` & `1/8000s`), `ISO 50`, Leaf-Tail Calibration & Hardware `ISO 5000`
- **Fast Electronic Shutter Overdrive (`v7.3` Hardware-Verified):** Writing big-endian 16-bit denominator directly to `M9MO_AE_EV_PRG_SS_DENOMINATOR` (`0x03:0x39–3A`, with numerator `0x03:0x37–38 = 0x0001`) unlocks true **`1/4000s` (`0x0FA0`)** and **`1/8000s` (`0x1F40`)** 16MP rolling shutter beyond Samsung's stock `1/2000s` cap (`0x07D0`), alongside real **`ISO 50`** (`SecCameraParameters::ISO_50`). Live verification at ISO 400 (`4608×3456`): `1/1000s` top-luma `52.0` → `1/2000s` `33.5` → `1/4000s` `20.8` → `1/8000s` `11.7`; `ISO 100` `55.0` → `ISO 50` `43.8`.
- **Zoom-Aware Bright-Sun Overdrive (`v7.5`):** Queries live `cam.getCurrentZoomLevel()` before computing the lens's true wide-open f-number and only engages Overdrive when blazing sun literally pins M-9MO at `≥1/1800s` and attempts virtual iris stop-down (`liveFNum > realF + 0.6f`).
- **Speed-Dependent Leaf-Tail Calibration (`v7.7`):** Under `0x0E:0x33 = 0x00`, pure electronic shutter cuts off instantaneously without the mechanical leaf shutter's ~0.8ms closing tail, making fast daylight exposures (`≥1/200s`) ~0.7–1.0 EV darker than Live View while slow exposures (`≤1/60s`) match 1:1. GC100 E-Cam automatically compensates via `0x03:0x39–3A` (`+0.33 EV` for `1/100–1/160s`, `+0.67 EV` for `1/200–1/400s`, `+1.0 EV` for `≥1/500s`) right before `takePicture()`.
- **Hardware `ISO 5000` Unlock + `H10K` / `H20K` (`v7.8` Hardware-Verified):** Direct 16-bit big-endian writes to `M9MO_AE_EV_PRG_ISO_VALUE (0x03:0x3B–3C = 0x1900)` + `M9MO_AE_EV_PRG_ISO_VALUE_MON (0x03:0x42–43)` push real sensor/ISP gain +0.65 EV past stock `ISO 3200` (`mean 3.5 → 5.9`, `top 8.3 → 12.7`, `EXIF ISO = 5000`, works in both `Av` and `M`; hardware clamps above `5000`). `H10K` and `H20K` stack matched Mali-400 GPU viewfinder gain (`CameraGlView.uNightGain`) + LUT filmic-shoulder push (`+1 EV` / `+2 EV`) with chroma moderation on top of real hardware `ISO 5000`.
- **2-Step `mode=m` Auto-ISO Minimum Shutter (`v8.5` Hardware-Verified):** Live hardware testing proved Samsung's `ISecCameraHardware::setParameters()` ignores `shutter-speed` if `mode=m` is passed in the same call while currently in `mode=a`. Splitting into a deterministic 2-step sequence (`mode=m` → then `aperture=f2.8`, `shutter-speed`, `iso` + `0x03:0x39–3A` & `0x03:0x3B–3C` + `75ms` settle) locks exact fast shutter + boosted ISO: baseline `Av` chose `1/40s @ ISO 320 (mean=97.5)`, while 2-step Auto-ISO Min-Shutter locked `1/125s @ ISO 800 (mean=97.2)` — identical brightness with 3× faster shutter!

### v8.6–v10.0 Native ARMv7 Streaming Pipeline, Halation & Power Architecture
- **Native Streaming 16MP JPEG (`libecam.so` + `grade.rs`):** Freestanding Zig-compiled ARMv7 Cortex-A9 NEON strip accelerator (`ParallelJpeg.java`, `StripGrader.java`, `JpegMetadata.java`, `src/main/native/`) cuts full 16MP `CL.NEG + GRAIN` save time from **`19.2s → 1.7–2.2s`** with verified row-0 C-vs-Java parity and in-memory EXIF header splicing.
- **Optical Highlight Halation + `ACROS` Warm/Cool Toning (`v10.0`):** `CameraGlView` renders live highlight bloom via a **128×64 Power-of-Two offscreen FBO 2-pass Kawase Blur** (only 8,192 pixels — `<0.5ms` on Mali-400 MP4 so viewfinder stays locked at native 30/60 fps with zero full-res multi-tap OES overhead!) plus midtone-weighted `ACROS` Warm Sepia / Cool Selenium toning; `ParallelJpeg.Recipe` packs `(look & 0xFF) | ((bwTint & 0xFF) << 8)` into `config[2]` (preserving `config[2] == 2` NEON fast-path) and composites a `160×120` 2-pass separable Gaussian bloom via Skia `PorterDuff.Mode.SCREEN` seamlessly across 144-row strips right after row-0 parity verification.
- **Zero-Retract Eco-Idle Power Saver (`v10.0`):** Dims LCD at `25s` (`0.06f`) and enters Eco Standby at `90s` (`0.02f` + `cam.stopPreview()` + `gyroTrigger.stop()`). Because `CameraGlView` runs in `RENDERMODE_WHEN_DIRTY`, stopping preview drops Mali-400 rendering to `0 fps` without tearing down the bound EGL `SurfaceTexture` or retracting the 21× lens barrel — enabling `<150ms` instant wake.
- **Instant Playback & Live Wi-Fi Auto-Tether (`v9.0–v10.0`):** `ImageProcessor.prewarmThumbsAsync()` pre-builds `.thumbs/` sidecars; `PlaybackActivity` combines 10-photo `LruCache`, `BitmapRegionDecoder` 1:1 16MP crops (`>3×`), Canon `2×2`/`3×3`/`4×4` Index Grid with filters & batch select, and an in-viewer **Fuji Re-Develop Studio** with Leica/Fuji EXIF frame export. `WifiPhotoServer` (`:8080`) serves `.thumbs/`, live JSON `/api/list` (2.5s auto-tether), `/api/star` sync, and zero-compression (`ZipEntry.STORED`, `32 KB` RAM) streaming `/api/zip` batch downloads.

### Capture Sequence (v8.0)
1. Open `SecCamera` in native still mode (`cam_mode=0`, `picture-size=4608x3456`, `preview-size=960x720`, `ois=still`).
2. Program the 12-bit Fujifilm ISP block (`applyFujiIspRecipe()`): Superfine+ JPEG (`0x0B:0x17=0x64`, `0x0B:0x1B=0x00`), Hardware WDR (`0x0B:0x2C`), Sharpness (`0x02:0x20`), Tone (`0x02:0x25`), Chroma (`0x02:0x0F`), and 2D GBAM WB Shift (`0x06:0x8D–91`).
3. Lock aperture wide open (`aperture=f2.8`, automatically clamped by `SecCameraHardware::findMinFnumber` across zoom).
4. Apply any Bright-Sun Overdrive (`1/4000s`–`1/8000s`), Leaf-Tail calibration (`0x03:0x39–3A`), or Hardware `ISO 5000` override (`0x03:0x3B–3C`).
5. Right before `takePicture()`, pulse **`W 0E 33 00`** (~10ms overhead — must be pulsed before every shot because M-9MO resets `0x0E:0x33` to `0x01` after capture completes; skipped only if `XENON == NIGHT` *and* physical flash is popped up `0x0B:0x29 > 0`).
6. Capture full **`4608 × 3456` (16.0 MP)** electronic rolling-shutter JPEG (~4–5.3 MB Superfine+) in ~1.3s.

---

## 3. Fujifilm 12-Bit M-9MO ISP Engine (`v8.0` Live Hardware Benchmarks)

All 5 hardware image-pipeline unlocks were verified live on the EK-GC100 (`LabActivity --es test fuji`, `4608×3456`, locked exposure):

| Hardware Unlock | Registers Written | File Size | Mean RGB | Shadow Pixels (`<32`) | Verified Gain |
|---|---|---:|---|---:|---|
| Stock Baseline | `0B:17=0x62`, `0B:1B=0x02`, `0B:2C=0x00` | `2566 KB` | `(45.3, 11.8, 2.0)` | `69.4%` | Reference |
| **Superfine+ JPEG** | `0B:17=0x64`, `0B:1B=0x00` | **`4054 KB`** | `(45.5, 11.9, 2.0)` | `69.3%` | **`+58%` hardware JPEG bitrate** |
| **Hardware WDR `DR400`** | `0B:2C=0x01` | **`5267 KB`** | **`(59.2, 16.0, 2.6)`** | **`64.0%`** | **`+30%` 12-bit shadow recovery** |
| **Organic Sharpness/Tone** | `02:20=0x01`, `02:25=0x01` | `4304 KB` | `(51.0, 12.6, 2.1)` | `67.2%` | Strips 2012 halo oversharpening |
| **12-Bit GBAM: Warm** | `06:8D=0x01`, `A=6`, `G=1` | — | `(46.6, 10.8, 1.9)` | — | Hardware warm Amber/Green shift |
| **12-Bit GBAM: Cool** | `06:8D=0x01`, `B=6`, `G=3` | — | `(40.5, 13.3, 1.8)` | — | Hardware cool Cyan/Green shift |
| **12-Bit GBAM: Portra** | `06:8D=0x01`, `A=4`, `M=5` | — | `(47.6, 9.7, 2.4)` | — | Hardware warm Amber/Magenta shift |

---

## 4. Verified M-9MO Register & HAL Reference

### Key M-9MO I2C Registers (All Volatile RAM — Safe)
| Category | Sub | Macro | Behavior |
|---:|---:|---|---|
| `0x00` | `0x0B` | `M9MO_SYS_MODE` | `0x01` = PARMSET, `0x02` = MONITOR, `0x03` = STILLCAP |
| `0x02` | `0x0F` | `M9MO_MON_CHROMA_LVL` | Hardware saturation (`0x01` muted .. `0x03` neutral .. `0x05` vivid) |
| `0x02` | `0x20` | `M9MO_MON_EDGE_CTRL` | Hardware sharpness (`0x01` organic .. `0x03` std .. `0x05` crisp) |
| `0x02` | `0x25` | `M9MO_MON_TONE_CTRL` | Hardware tone/contrast curve (`0x01` soft .. `0x03` std .. `0x05` punchy) |
| `0x03` | `0x37–38` | `M9MO_AE_EV_PRG_SS_NUMERATOR` | 16-bit BE shutter numerator (`0x0001` for fractional speeds) |
| `0x03` | `0x39–3A` | `M9MO_AE_EV_PRG_SS_DENOMINATOR` | 16-bit BE shutter denominator (`0x0FA0` = `1/4000s`, `0x1F40` = `1/8000s`) |
| `0x03` | `0x3B–3C` | `M9MO_AE_EV_PRG_ISO_VALUE` | 16-bit BE still ISO (`0x1900` → unlocked hardware max `ISO 5000`) |
| `0x03` | `0x42–43` | `M9MO_AE_EV_PRG_ISO_VALUE_MON` | 16-bit BE monitor ISO (`0x1900` → matches live preview to `ISO 5000`) |
| `0x06` | `0x8D` | `M9MO_WB_GBAM_MODE` | `0x01` = Enable 12-bit 2D WB Shift, `0x00` = Off |
| `0x06` | `0x8E–91` | `M9MO_WB_GBAM_G / B / A / M` | 4-axis hardware WB shift (`0..7` per axis: `8E`=G, `8F`=B, `90`=A, `91`=M) |
| `0x0B` | `0x17` | `M9MO_CAPPARM_JPEG_RATIO` | `0x64` (`100%`) = Superfine+ JPEG overclock (stock `0x62`) |
| `0x0B` | `0x1B` | `M9MO_CAPPARM_JPEG_RATIO_OFS` | `0x00` = Disable hardware bitrate cap (stock `0x02`) |
| `0x0B` | `0x22` | `M9MO_CAPPARM_STROBE_EN` | `0x00` = Off, `0x01` = Fill-in/On, `0x02` = Auto, `0x03` = Slow Sync |
| `0x0B` | `0x27` | `M9MO_CAPPARM_STROBE_CHARGE` | Xenon capacitor charge status readback |
| `0x0B` | `0x28` | `M9MO_CAPPARM_STROBE_EVC` | Flash step (`0..4`) |
| `0x0B` | `0x29` | `M9MO_CAPPARM_STROBE_UP_DOWN` | Physical pop-up flash switch state (`>0` = popped up) |
| `0x0B` | `0x2A` | `FACTORY_FLASH_MAN_CHARGE` | `0x01` = Force Xenon capacitor charge |
| `0x0B` | `0x2C` | `M9MO_CAPPARM_WDR_EN` | `0x01` = Hardware 12-bit WDR (`DR400`), `0x00` = Off (`DR100`) |
| `0x0B` | `0x3D` | `FACTORY_FLASH_MAN_EN` | `0x01` = Manual Xenon flash tube trigger |
| `0x0B` | `0x3F` | `M9MO_CAPPARM_STROBE_BATT_INFO` | `0x00` = Battery OK, `0x01` = Low-battery flash lockout |
| `0x0E` | `0x33` | `M9MO_ADJST_SHUTTER_MODE` | **`0x00` = Electronic Rolling Shutter**, `0x01` = Mechanical Shutter |

### Zero-Recorder 4MP Dual Capture Fallback (`cmd 1201`)
When `PHOTO ENGINE` is set to `4MP DUAL`, GC100 E-Cam configures `cam_mode=1`, `mode=video-mode`, `recording-hint=true`, pulses `W 0E 33 00`, and invokes `SecCamera.recordingTakePicture()` (HAL `cmd 1201` → `nativeStartDualCapture`), followed by `takePicture()`. This reads out exact 2×2 sensor-binned **`2304 × 1728` (4.0 MP, 4:3)** electronic-shutter JPEGs with zero `MediaRecorder` and zero scratch video files.

### Decoded Live Telemetry (`SecCamera.setAutoParametersCb`)
Callback delivers `(int p1, int p2, SecCamera)`:
- **Shutter Speed Index (1–46):** `((p1 >> 24) & 0x3F) + 1` → 46-entry 1/3-EV table (`1 = 16"`, `13 = 1"`, `28 = 1/30`, `31 = 1/60`, `37 = 1/250`, `43 = 1/1000`, `46 = 1/2000`).
- **Aperture ×10 (BCD):** `((p1 >> 16) & 0xF) + (((p1 >> 20) & 0xF) * 10)` (e.g. `0x28` → `F2.8`).
- **Auto ISO Index:** `(p1 >> 13) & 7` → `{100, 200, 400, 800, 1600, 3200, 6400, 100}`.
- **Light Value (LV):** signed byte `(p2 >> 20) & 0xFF` divided by `10.0f`.

### Critical `SecCamera`, Input & Platform Quirks Solved
1. **JNI Callback Looper Requirement:** Opening `SecCamera` on a background thread without a `Looper` drops all JNI callbacks. Must open via `SecCamera.open(0, 0, Looper.getMainLooper())`.
2. **`AutoFocusCallback` Return Type:** `SecCamera$AutoFocusCallback.onAutoFocus` passes an **`int`** (`16` = locked, non-zero = success) rather than a `boolean`. `SecCameraBridge` handles both `Integer` and `Boolean`.
3. **Zero-Buffering Home-Screen Shutter Key (`ShutterKeyService`):** Disassembly of `/system/framework/android.policy.odex` proved `PhoneWindowManager` sends an explicit component intent to `com.sec.android.app.camera/.CameraButtonIntentReceiver`. Because Android 4.1.2 `toolbox getevent` block-buffers `stdout` (4 KB) when piped, `ShutterKeyService` runs `chmod 644 /dev/input/event1` once and reads 16-byte Linux `struct input_event` packets directly via `FileInputStream` (`EV_KEY=1`, `KEY_CAMERA=544/0x0220`, `val=1`), waking GC100 E-Cam from Home in `<1ms` at `0.0%` idle CPU without touching `/system`.
4. **Hardware Keymap (`gpio-keys.kl`):**
   - `KEYCODE_FOCUS` (scan `528`): half-press shutter
   - `KEYCODE_CAMERA` (scan `544`): full-press shutter
   - `KEYCODE_ZOOM_IN`: scan `533` (slow tele), `545` (fast tele) → `zoom-action = slow-tele-start / optical-tele-start`
   - `KEYCODE_ZOOM_OUT`: scan `534` (slow wide), `546` (fast wide) → `zoom-action = slow-wide-start / optical-wide-start`
5. **1080p Video via `SecMediaRecorder`:** Unlocks the shared `SecCamera` (`cam.unlock()`), invokes `SecMediaRecorder.mfc_open()`, attaches `setCamera(secCamera)` (omitting `setPreviewDisplay` since `SurfaceTexture` GLES preview is already active), encodes `1920 × 1080 @ 30fps` H.264 (14 Mbps) + stereo AAC (48 kHz / 128 kbps), and calls `cam.reconnect()` on stop.
6. **Clock-Reset-Proof Gallery Ordering (`v7.4`):** Pulling the EK-GC100 battery can reset the RTC clock to `2012-01-02`. `ImageProcessor.ensureMonotonicNewest()` guarantees every new file's `lastModified()` strictly exceeds the newest file in `DCIM/ECam/`, and `MainActivity.openPlayback()` passes `start_path` directly to `PlaybackActivity`.
7. **Dalvik 1GB RAM Safety:** Manifest sets `android:largeHeap="true"`. `ImageProcessor.processJpegFile()` processes 16MP JPEGs in 192px horizontal strips via `BitmapRegionDecoder`, preserves EXIF tags with `ExifInterface`, and gracefully falls back to `inSampleSize=2` on `OutOfMemoryError`.

---

## 5. Source File Map (`src/main/java/com/ecam/gc100/`)
| Class | Responsibility |
|---|---|
| `MainActivity.java` | Flagship obsidian-glass UI, gestures, animations, 16MP/4MP/Video/Rapid/2X/Slit pipelines, `Q` dashboard, hardware keys, Fujifilm 12-bit ISP controls |
| `SecCameraBridge.java` | Reflection bridge for `SecCamera`, `ISPD` register R/W, `0x0E:0x33` rolling shutter, `1/8000s` & `ISO 5000` overrides, `applyFujiIspRecipe()`, Xenon hooks, telemetry decoder, zoom, AF |
| `SecVideoRecorder.java` | Reflection wrapper for `SecMediaRecorder` (1080p/720p H.264 + AAC sharing active `SecCamera`) |
| `CameraGlView.java` | OpenGL ES 2.0 `SurfaceTexture` renderer using dedicated lazy-compiled per-look Mali-400 micro-shaders (`lookProgs[8]`) + 128×64 Power-of-Two offscreen FBO Kawase Bloom (`800T` / `NOST.NEG`) + `uNightGain` live night-vision boost at locked 30/60fps |
| `FilmLooks.java` | 8 hybrid Fujifilm recipes (`PROVIA`, `GOLD`, `CHROME`, `PORTRA`, `ACROS`, `800T`, `CL.NEG`, `VELVIA`): 12-bit ISP bases (`GBAM`, Tone, Chroma) + matched CPU shaders & 2X blend |
| `WbShiftGridView.java` | Interactive Fujifilm-style 2D Amber/Blue × Green/Magenta color shift pad (`-6..+6`) driving M-9MO `0x06:0x8D–91` in real time |
| `HudOverlayView.java` | Canon EOS R5 corner-bracket AF reticle, gradient Luma Histogram, Rule-of-Thirds grid, live Slit/Ghost/Countdown overlays |
| `ImageProcessor.java` | OOM-safe 16MP/4MP strip Film Recipe + `H10K`/`H20K` filmic-shoulder LUT processor, EXIF tag copier, monotonic timestamps & MediaScanner integration |
| `GyroSteadyTrigger.java` | 100Hz LSM330 `TYPE_GYROSCOPE` micro-tremor valley detector for sharp handheld telephoto |
| `PlaybackActivity.java` | Floating-glass Canon playback viewer for JPEGs & MP4s, `start_path` launch, zoom inspection, EXIF + histogram, Wi-Fi Drop trigger |
| `WifiPhotoServer.java` | Zero-dependency embedded HTTP server (`:8080`) serving dark responsive gallery & full-res photo/video downloads |
| `BootAndButtonReceiver.java` | Zero-`su` boot-safe `BroadcastReceiver` handling `BOOT_COMPLETED`, `CAMERA_BUTTON`, and Samsung camera launch intents |
| `ShutterKeyService.java` | Direct `FileInputStream("/dev/input/event1")` evdev daemon (`0.0%` idle CPU, `<1ms` wake) launching GC100 E-Cam from Home on hardware `KEY_CAMERA` |
| `LabActivity.java` | Interactive M-9MO ISP diagnostic & automated hardware benchmark suite (`fastsun`, `highiso`, `fuji`) |

---

## 6. Build System Notes (Zero-Gradle / API 16)
Modern AndroidX/Gradle templates drop API 16 support. `build.ps1` compiles directly with SDK tools in ~2 seconds:
1. `aapt2 compile` packages `src/main/res` (`ic_launcher.png`) into `build/res.zip`.
2. `aapt2 link` links `AndroidManifest.xml` + `res.zip` (`--min-sdk-version 16`).
3. `javac -source 1.8 -target 1.8` compiles all 14 Java classes, packed into `build/classes.jar` to avoid Windows 8191-char command limits in `d8.bat`.
4. `d8 --min-api 16` emits Dalvik DEX 035 (`classes.dex`).
5. `jar ufM` + `zipalign -p 4` + `apksigner` (`SHA256withRSA`, `--v1-signing-enabled true` required by Android 4.1.2).
