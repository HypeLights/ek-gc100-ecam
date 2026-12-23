# GC100 E-Cam (v10.0)

**Full 16-Megapixel Electronic Rolling Shutter Camera OS for the Samsung Galaxy Camera (`EK-GC100`)**

GC100 E-Cam is a zero-dependency, native Android 4.1.2 (API 16) camera replacement built specifically to rescue a **Samsung Galaxy Camera EK-GC100** whose mechanical leaf shutter and aperture iris are dead/stuck wide open — and turn it into a faster, more capable, modern tactile camera than the 2012 stock firmware.

## The Hardware Breakthrough

Every conventional camera app on the EK-GC100 blows out daylight stills when the mechanical leaf shutter fails to close before full-sensor readout. By reverse-engineering Samsung's `SecCamera` HAL (`camera.smdk4x12.so`) and the Fujitsu/NEC M-9MO ISP Linux driver (`m9mo.c`), we discovered an undocumented live I2C bypass:

- Pulsing a single volatile register byte — **`M9MO_CATEGORY_ADJST (0x0E), M9MO_ADJST_SHUTTER_MODE (0x33) = 0x00` (Electronic Rolling Shutter)** — via Samsung's hidden `ISPD` (`cmd 9000`) interface right before `takePicture()` completely bypasses the broken mechanical curtain.
- Combined with wide-open Aperture Priority lock (`mode=a`, `aperture=f2.8`), this unlocks **full native 16.0 MP (`4608 × 3456`) electronic rolling-shutter photography** and **true manual shutter speeds from `1/2000s` down to `16"` long exposures** in ~1.3 seconds per shot — **4× the resolution** of Video Snapshot / Dual Capture (`2304 × 1728`).

### Verified Live Hardware Proof (`4608 × 3456`, ISO 400, f/2.8)
| Capture Mode | Shutter Speed | Mean Luma (0–255) | Result |
|---|---:|---:|---|
| Broken Mechanical (`0x0E:0x33 = 0x01`) | `1/250s` | **84.8** | Overexposed ~3.5+ stops (readout light leak) |
| **GC100 E-Cam (`0x0E:0x33 = 0x00`)** | `1/1000s` | **2.0** | Zero light leak |
| **GC100 E-Cam (`0x0E:0x33 = 0x00`)** | `1/250s` | **9.7** | Exact +2 stop progression |
| **GC100 E-Cam (`0x0E:0x33 = 0x00`)** | `1/60s` | **43.8** | Exact +2 stop progression |
| **GC100 E-Cam (`0x0E:0x33 = 0x00`)** | `1/15s` | **103.0** | Exact +2 stop progression |

---

## Highlights & Features

- **Full 16MP (`4608 × 3456`) Electronic Rolling Shutter** (`~1.3s/shot`) with **hardware-verified `1/4000s` & `1/8000s` electronic shutter speeds** (`0x03:0x39–3A`), **true `ISO 50`**, and **Automatic Bright-Sun Overdrive** (detects blazing outdoor sun / dead-iris stop-down and overdrives electronic shutter up to `1/8000s` + `ISO 50` automatically so bright daylight matches the live viewport 1:1), plus optional **4MP (`2304 × 1728`) Dual Capture**.
- **True Manual Electronic Shutter Speed (`Tv` / `M`) & Hardware `ISO 5000` (`v7.8`)**: Manual shutter from **`1/8000s`** down to **`16"`** night/astro long exposures, **true unlocked hardware `ISO 5000`** (`0x03:0x3B–3C = 0x1900`, +0.65 stops beyond stock `ISO 3200`) plus **`H10K` / `H20K`** live night-vision extended push, and Auto `Av` wide-open metering with automatic leaf-tail brightness calibration.
- **Barebones 1080p Video (`1920 × 1080 @ 30fps`, H.264 + AAC)** via `SecMediaRecorder` with live smooth 21× optical zoom and continuous AF.
- **Anti-Blur Auto-ISO Minimum Shutter (`MIN Tv`) & `MAX ISO` Ceiling (`v8.5`, Hardware-Verified)**: Choose **`OFF`**, smart focal-length **`1/f AUTO`** (`1/40s` at 23mm → `1/500s` at 483mm), or fixed **`1/60` / `1/125` / `1/250` / `1/500`** floor, paired with **`MAX ISO: 3200 / 5000 / H10K`**. Automatically prioritizes higher ISO over blurry slow shutter speeds using the verified 2-step `mode=m` M-9MO hardware lock, with a live mint-green prediction right in the Exposure Dock.
- **True Fujifilm X-Series 12-Bit M-9MO ISP Engine (`v8.0–v8.5` — All 5 Registers Verified Live)**:
  - **Superfine+ JPEG Overclock (`0x0B:0x17=0x64`, `0x0B:0x1B=0x00`)**: Always-on `+58%` higher hardware JPEG bitrate with zero extra shot latency.
  - **Hardware WDR Dynamic Range (`DR400` / `0x0B:0x2C`)**: True 12-bit shadow recovery & sky preservation before JPEG compression.
  - **Organic Anti-Watercolor Sharpness (`0x02:0x20=0x01`)**: Strips 2012 Samsung digital oversharpening halos (`ORGANIC / STD / CRISP`).
  - **Interactive 12-Bit 2D White-Balance Shift Pad (`0x06:0x8D–91`)**: Real-time draggable Amber/Blue × Green/Magenta color matrix right inside the WB tray, stacked cleanly on top of each film recipe.
  - **8 Authentic Fujifilm Film Simulations + Optical Halation + ACROS Warm/Cool Toning (`v8.5–v10.0`)**: `PROVIA` · `CL.CHROME` · `CL.NEG` · `NOST.NEG` *(golden-amber highlight bloom)* · `REALA` · `VELVIA` · `ACROS` *(Red-filter B&W + archival **`WARM` Sepia / `COOL` Selenium** toning)* · `800T` *(true fiery red-orange CineStill highlight halation)*, plus live **`GRAIN: OFF / WEAK / STRONG`** and **`TONE: SOFT / STD / PUNCH`** — rendered live on the Mali-400 GPU and baked 1:1 into 16MP saves while preserving the `1.7–2.2s` native `libecam.so` streaming pipeline!
- **Live Vector Battery % Pill + Auto Eco-Idle Power Saver (`v10.0`)**:
  - Custom anti-aliased vector battery gauge + `%` pill right on the top bar (green charging bolt, gold `≤35%`, crimson `≤15%`; hold to sleep on demand).
  - Automatic 2-stage power saver (`Q → SYSTEM → ECO-IDLE: ON`): dims the 4.8" LCD at `25s` idle and enters **Eco Standby** at `90s` (pauses sensor preview, GPU rendering & gyro without retracting the 21× lens barrel; wakes in `<150ms` on any tap or physical shutter/zoom press).
- **In-Viewer Fujifilm Re-Develop Studio + Leica/Fuji EXIF Gallery Frame (`v10.0`)**:
  - Tap **`EDIT`** on any photo in Playback to re-grade live with any of the 8 Fujifilm stocks, `GRAIN`, `TONE`, `ACROS TINT`, and optional **`FRAME: WHITE / BLACK`** museum borders stamped with real EXIF focal/aperture/shutter/ISO metadata — then export a non-destructive **`SAVE COPY`**.
- **Canon Grid Filters, Batch Tools & Live Wi-Fi Auto-Tether Web App (`v10.0`)**:
  - Inside Canon `2×2` / `3×3` / `4×4` Grid: filter **`ALL` / `★ FAV` / `VID`**, long-press or tap **`SELECT`** for multi-select checkmarks, and batch **`★ (N)`** or batch **`DEL (N)`**.
  - Upgraded **Wi-Fi Photo Drop (`:8080`)**: instant `.thumbs/` mobile gallery, **`LIVE TETHER`** 2.5s auto-refresh that pops newly snapped photos straight to the top of your phone browser, remote `★` star sync, Lightbox preview, and zero-compression streaming **`Download ★ Favs (.zip)` / `Download Selected (.zip)`** (`32 KB` RAM!).
- **Native ARMv7 Streaming 16MP JPEG Engine (`v8.6` `libecam.so`) + Instant Playback (`v9.0`)**:
  - Skips redundant per-shot ISPD writes (`150ms → 3ms`), removes `31 MB/s` idle preview NV21 copying, and compiles a freestanding ARMv7 Cortex-A9 streaming strip JPEG accelerator (`libecam.so` + RenderScript + in-memory EXIF splicing) that cuts full 16MP `CL.NEG + GRAIN` grading from **`19.2s → 1.7–2.2s`** (10× speedup!).
  - Background `.thumbs/` pre-warmer caches all past photos/videos for `<15ms` opens and `<3ms` grid tiles; 10-photo `RGB_565` `LruCache` + 48-tile grid cache + speculative `±2` preloading deliver `0ms` instant swipes.
- **1-Tap Main-Screen Flash Control (`v9.0`)**:
  - Custom vector lightning-bolt Flash Pill right beside the top-left Mode/Film pill (always accessible in Clean & Pro HUD): tap opens the live **Xenon Flash Tray** (`OFF` / `NIGHT` / `E-SYNC`, **`POWER: 1/4 → FULL`**, plus live hardware pop-up & capacitor charge status); long-press quick-cycles modes.
- **Flagship Canon-Style Playback & Multi-Photo Index Viewer (`v9.0`)**:
  - Guaranteed `#1` opening right after shooting (live mid-save preview handoff — never opens Image `#2`).
  - Smooth 2-finger **Pinch-to-Zoom (`1× → 8×`)**, **Double-Tap `3.5×`** focus check, **3-tier sharpness** (including `BitmapRegionDecoder` true **1:1 native 16MP crop** above `3×`), smooth **60fps physical Zoom Rocker**, and draggable tactile right-edge **Zoom Scroller**.
  - **Canon Multi-Photo Index Grid Zoom-Out (`1×` ↔ `2×2` ↔ `3×3` ↔ `4×4` 16-up)** with smooth fling scroll, amber selection frame, `VID` & `★` Favorite badges.
  - **3-Stage HUD Show/Hide (`FULL HUD` → `CLEAN` → `PURE FULLSCREEN`)**, bottom **Quick Filmstrip Scrubber**, **Highlight Clipping Blinkies (`CLIP`)**, **Canon Mini Zoom Navigator**, and 1-tap **Wi-Fi Photo & Video Drop (`:8080`)**.
- **Handheld Creative Modes**:
  - `RAPID` (`<40ms` zero-lag `1280 × 720 @ 60fps` snapshots)
  - `2X` (Handheld Double Exposure with live 45% ghost overlay)
  - `SLIT` (Ultra-detailed smooth 60fps Horizontal/Vertical Slit-Scan)
- **Flagship Tactile Obsidian Glass UI**:
  - Dimmed low-profile system nav bar + unobstructed gallery-aligned 4:3 framing.
  - Floating 2-line Leica/Hasselblad Exposure Dock (`SHUTTER | IRIS | ISO | EV | FOCAL`) with horizontal swipe-to-scrub EV.
  - Swipe-up Live Film Stock Filmstrip & machined-tick Scrubber Dials.
  - Simplified 2-page Big-Tile Canon `Q` Dashboard with recessed segmented mode bar & amber active override glow.
  - 3-Screen Canon `INFO` cycle (`Clean View` → `Canon Pro HUD` with live gradient histogram + EV scale → `Pure Stealth Viewfinder`).
- **Real Hardware Controls & Telemetry**:
  - Live decoded M-9MO exposure telemetry (`1/40 · F2.8 · ISO 200 · 23mm`).
  - Smooth two-speed motorized 21× optical zoom rocker + 1-tap Prime Focal Stops (`23 / 35 / 50 / 78 / 173 / 483mm`).
  - Tack-sharp Continuous AF (`CAF`), real coordinate Touch-AF, and two-stage physical shutter button (half-press AF lock, full-press shoot).
  - **100Hz Hardware Gyroscope "Steady-Trigger"** that waits ≤400ms for a micro-tremor valley on telephoto shots (`≥100mm`).
  - **3-Mode Xenon Flash** (`OFF` / `NIGHT` native TTL / `E-SYNC` experimental rolling-shutter manual trigger).
- **Built-in Canon Playback + Wi-Fi Photo & Video Drop**:
  - Swipeable viewer for `DCIM/ECam/` photos and MP4 clips, zoom-rocker detail inspection, EXIF + Luma Histogram, and 1-tap embedded HTTP server (`http://<camera-ip>:8080/`) to download full-res JPEGs and videos from any phone or laptop browser.
- **Boot-Safe Native Default Camera Integration**:
  - Cleanly hands off from stock boot into GC100 E-Cam on power-on (`BOOT_COMPLETED`) and intercepts physical shutter button presses (`CAMERA_BUTTON`) **without** ever disabling the `com.sec.android.app.camera` package (preserving 100% safe EK-GC100 cold boots), with a 1-tap restore switch inside `Q → SYSTEM → DEFAULT CAM`.

---

## Project Layout

```text
ek-gc100-ecam/
├── README.md                      # You are here
├── build.ps1                      # One-command zero-Gradle APK build (API 16, v1+v2+v3 signed)
├── debug.keystore                 # API-16 compatible SHA256withRSA debug keystore
├── docs/
│   ├── USER_GUIDE.md              # Everyday shooting guide, controls, gestures, troubleshooting
│   ├── TECHNICAL.md               # Deep M-9MO ISP register map, HAL reverse-engineering & architecture
│   ├── CHANGELOG.md               # Complete v0.1 -> v10.0 version history
│   └── screenshots/               # Verified v7.0–v10.0 live UI screenshots, 16MP proof JPEGs & icon art
├── releases/
│   └── GC100-ECam-v10.0.apk       # Ready-to-install signed release APK (~242 KB, includes libecam.so)
├── scripts/
│   ├── install.ps1                # Smart ADB installer (USB or Wi-Fi auto-scan + optional Default Cam)
│   ├── restore-stock-camera.ps1   # Re-enables stock SamsungCamera cleanly over ADB
│   └── tools/
│       ├── SuperResStack.java     # Optional desktop multi-frame burst align-and-stack script
│       └── ServeApk.java          # Lightweight local HTTP server for cable-free APK sideloading
├── src/main/
│   ├── AndroidManifest.xml
│   ├── java/com/ecam/gc100/       # 14 zero-dependency Java source files
│   └── res/drawable-*/            # Custom squircle lens launcher icons (mdpi/hdpi/xhdpi/xxhdpi)
└── analysis/                      # Raw device reverse-engineering dumps, HAL binaries & GPL m9mo reference
```

---

## Quick Start (Build & Install)

### Prerequisites (Windows)
- Android Studio JBR (JDK) at `C:\Program Files\Android\Android Studio\jbr` (or set `$env:JAVA_HOME`)
- Android SDK Build-Tools (`36.0.0`) & Platform Tools (`adb.exe`) at `%LOCALAPPDATA%\Android\Sdk`
- Rooted Samsung Galaxy Camera `EK-GC100` on Android 4.1.2 (`JZO54K.GC100*`), connected via USB or Wi-Fi ADB (`:5555`)

### Build from Source
```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```
Outputs signed, zipaligned API 16 APK to `dist\GC100-ECam-v10.0.apk` and `releases\GC100-ECam-v10.0.apk`.

### Install to Camera (Auto-Detects USB or Scans Wi-Fi `:5555`)
```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\install.ps1
# Or specify camera IP & set as default camera automatically:
powershell -ExecutionPolicy Bypass -File .\scripts\install.ps1 -DeviceIp CAMERA_IP -SetDefaultCamera
```

### Restore Stock Samsung Camera Anytime
```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\restore-stock-camera.ps1 -DeviceIp CAMERA_IP
```
*(Or toggle **`Q → SYSTEM → DEFAULT CAM`** directly on the camera touchscreen.)*

---

## Further Reading
- **[User Guide](docs/USER_GUIDE.md)** — Modes, gestures, Film Stocks, Xenon modes, Playback, Wi-Fi Photo Drop, battery info.
- **[Technical Architecture & M-9MO Dossier](docs/TECHNICAL.md)** — I2C register findings, `ISPD` backdoor, decoded telemetry bitfields, `SecCamera`/`SecMediaRecorder` internals.
- **[Changelog](docs/CHANGELOG.md)** — Evolution from diagnostic probe to v10.0.
