# GC100 E-Cam — User Guide (v10.0)

## Physical Camera Controls
| Hardware Control | Action |
|---|---|
| **Shutter Half-Press** (`KEYCODE_FOCUS`) | Locks autofocus at center (turns Canon EOS R5 corner brackets **emerald green**) |
| **Shutter Full-Press** (`KEYCODE_CAMERA`) | Takes photo / starts & stops 1080p video / starts & finishes Slit-Scan |
| **Zoom Rocker (Gentle Twist)** | Smooth slow motorized optical zoom (`23mm–483mm`) |
| **Zoom Rocker (Full Twist)** | Fast continuous motorized optical zoom |
| **Shutter Button from Home / Any App** | Instant `<1ms` hardware launch into GC100 E-Cam via `ShutterKeyService` (when Default Cam is enabled) |
| **Half/Full-Press in Playback** | Instantly jumps back to live viewfinder (Canon-style) |
| **Zoom Rocker in Playback** | Zooms into saved photo (`1× → 4×`) to check focus sharpness |

---

## Touchscreen Gestures & Viewfinder Controls
- **Tap anywhere on viewfinder:** Touch-AF at that exact point (white brackets → green locked).
- **Double-tap viewfinder:** Instant reset to Center AF.
- **Swipe UP on viewfinder:** Glides open the **Fujifilm 12-Bit Recipe Filmstrip** (with a 1-tap **`WB SHIFT ▸`** button right in the header).
- **Tap top-left `16MP / PROVIA` pill:** Opens/closes the Fujifilm Recipe Filmstrip (long-press opens `Q`).
- **Tap top-left Flash Bolt pill (`OFF` / `NIGHT FULL` / `E-SYNC`):** Always accessible right on the main screen! Opens the **Xenon Flash Tray** (`OFF` / `NIGHT` / `E-SYNC`, **`POWER: 1/4 – FULL`**, plus live pop-up & capacitor charge badge). Long-press to quick-cycle flash modes.
- **Top-Left Battery % Pill (`84%`):** Live vector battery gauge (green bolt while charging, gold `≤35%`, crimson `≤15%`). Tap for Eco-Idle status; **long-press** to enter instant **Eco Standby** (pauses preview/GPU/gyro while keeping the lens ready — tap screen or half-press shutter to wake in `<150ms`). Auto Eco-Idle (`25s` dim / `90s` standby) can be toggled anytime in **`Q → SYSTEM → ECO-IDLE`**.
- **Bottom Floating Exposure Dock:**
  - **Swipe LEFT / RIGHT** anywhere across the dock to scrub **EV Compensation (`-2.0` to `+2.0`)** smoothly.
  - **Tap `SHUTTER`:** Opens machined-tick **Manual Shutter Speed Scrubber** (`AUTO`, **`1/8000`**, **`1/4000`**, `1/2000` down to `16"`) PLUS **`MIN Tv`** (`OFF` / **`1/f AUTO`** / `1/60` / `1/125` / `1/250` / `1/500`) and **`MAX ISO`** (`3200` / **`5000`** / `H10K`) anti-blur controls right in the header!
  - **Tap `ISO`:** Opens **ISO Scrubber** (`AUTO`, **`50`**, `100`–`3200`, unlocked hardware **`5000`**, and live night-vision extended **`H10K` / `H20K`**) with quick **`MIN Tv`** & **`MAX ISO`** header toggles.
  - **Tap `EV`:** Opens **EV Compensation Scrubber** (`-2.0` to `+2.0`, 1/3-stop steps).
  - **Tap `FOCAL` (`23mm`):** Jumps cleanly through **Prime Focal Stops** (`23 → 35 → 50 → 78 → 173 → 483mm`).
- **Right Tactile Rail:**
  - **Top rounded thumbnail:** Opens built-in **Canon Playback Viewer** directly on the photo you just took + **Wi-Fi Photo/Video Drop**.
  - **Center dual-ring button:** Shutter / Record button (white = photo, red = video, red square = recording, cyan = rapid, amber = slit).
  - **`Q` (Amber):** Opens simplified 2-page Big-Tile **Quick Control Dashboard**.
  - **`INFO`:** Cycles Canon-style viewfinder HUD modes:
    1. **`Clean View` (Default):** Top pill + floating 2-line Exposure Dock + right rail.
    2. **`Canon Pro HUD`:** Adds subtle Rule-of-Thirds grid, live gradient Luma Histogram (`CLIP %`), top status pill (`CAF · AWB · DR400 · FLASH`), and interactive Canon EV scale.
    3. **`Pure Viewfinder`:** Zero-clutter stealth mode — expands viewfinder full-width and hides all bars (tap `HUD` bottom-right to restore).

---

## Shooting Modes (`Q` Top Segmented Bar)
1. **`16MP`** *(Default — Full Electronic Rolling Shutter)*:
   - Captures full **4608 × 3456 (16.0 MP, 4:3)** stills in ~1.3s using the M-9MO Rolling Shutter I2C override (`0x0E:0x33 = 0x00`) with aperture locked wide open (`f/2.8`–`f/5.9` across zoom).
   - Automatic **Bright-Sun Overdrive** (up to `1/8000s` + `ISO 50`) and **Leaf-Tail Brightness Calibration** match saved daylight and indoor exposures 1:1 with the live viewfinder.
   - Supports true manual shutter speeds (`1/8000s` to `16"`), hardware `ISO 5000` / `H10K` / `H20K`, all 8 12-bit Fujifilm Film Recipes + 2D WB Shift, Gyro Steady-Trigger, and Xenon Flash modes.
   - *(Can be toggled to `4MP DUAL` (`2304 × 1728`, electronic video AE) anytime under `Q → SYSTEM → PHOTO ENGINE`.)*
2. **`VIDEO`**:
   - Records **1920 × 1080 @ 30fps** (H.264 14 Mbps + stereo AAC 48 kHz) MP4 clips to `DCIM/ECam/VID_*.mp4`.
   - Smooth 21× optical zoom rocker and continuous AF remain active while recording.
3. **`RAPID`**:
   - `<40ms` zero-blackout snapshots straight off the 60fps `1280 × 720` electronic stream — great for candid street moments.
4. **`2X`** *(Handheld Double Exposure)*:
   - Shoot Frame 1 → a translucent 45% live ghost overlay stays in the viewfinder while you compose Frame 2 → shoots and blends both frames with your active Film Recipe. Press Back to cancel Frame 1.
5. **`SLIT`** *(Ultra-Detailed 60fps Slit-Scan)*:
   - Sweeps 3px horizontal (or 2px vertical) live slices across the frame at 60fps with a live amber scanline. Press shutter early to finish and save immediately. Change direction under `Q → SYSTEM → SLIT DIR`.

---

## Anti-Blur Auto-ISO Minimum Shutter (`MIN Tv` + `MAX ISO`, v8.5)
Never get blurry indoor or street photos from slow auto shutter speeds again:
- Tap **`SHUTTER`** (or **`ISO`**) on the bottom dock to toggle **`MIN Tv`** and **`MAX ISO`** right in the tray header:
  - **`1/f AUTO`** *(Default)*: Automatically scales your minimum shutter speed with optical zoom (`1/40s` at `23mm`, `1/80s` at `50mm`, `1/125s` at `78mm`, `1/250s` at `173mm`, `1/500s` at `483mm`).
  - **Fixed Floors (`1/60`, `1/125`, `1/250`, `1/500`)**: Guarantees handheld sharpness for people, walking street shots, or fast motion — raising ISO up to your **`MAX ISO`** (`3200`, unlocked hardware **`5000`**, or **`H10K`**) instead of dropping to a blurry `1/15s`.
  - **Live Dock Prediction**: Whenever light drops below your `MIN Tv` floor, the Exposure Dock turns **emerald mint** and shows the exact shutter & boosted ISO it will fire (e.g., `MIN 1/125: 1/125 | ISO 1600`).

---

## Fujifilm X-Series 12-Bit Engine & Hybrid Film Simulations (v8.5)

Every simulation programs the M-9MO ISP's **native 12-bit hardware color matrix** (`GBAM` 2D WB Shift, Hardware Tone `0x02:0x25`, Hardware Chroma `0x02:0x0F`) **before** JPEG encoding, paired with **Filmic Highlight Roll-Off**, **Color Chrome Effect (CCE)**, and a 1:1 matched Mali-400 GPU / 4-core 16MP finish:

| Simulation | Hardware 12-Bit Base | Look & Character |
|---|---|---|
| **`PROVIA`** | Neutral (`0, 0`, Tone 3, Chroma 3) | Clean Fujifilm Provia neutral (zero re-encode when Grain=OFF & Tone=STD — fastest save!) |
| **`CL.CHROME`** | Cool-muted (`B+2 G+1`, Tone 4, Chroma 2) | Fuji Classic Chrome — restrained olive greens, Color Chrome depth, slate shadows & creamy highlights |
| **`CL.NEG`** | Retro-superia (`A+2 G+3`, Tone 4, Chroma 3) | Fuji Classic Negative — punchy S-curve, cool cyan-green shadows, warm copper-red midtones & subtle matte toe |
| **`NOST.NEG`** | Amber-gold (`A+3 G+1`, Tone 3, Chroma 4) | Fuji Nostalgic Negative — glowing golden-amber highlights + **soft optical amber bloom**, terracotta reds & vintage teal skies |
| **`REALA`** | Pastel-soft (`A+2 M+2`, Tone 2, Chroma 3) | Fuji Reala Ace / Portra — airy lifted highlights & faithful natural skin tones |
| **`VELVIA`** | Vivid slide (`A+1 M+1`, Tone 4, Chroma 5) | Fuji Velvia 50 — lush emerald greens, cobalt skies & Color Chrome saturation depth |
| **`ACROS`** | High-punch (`0, 0`, Tone 5, Chroma 3) | Fuji Acros+R B&W — dramatic Red-filter dark skies, silver micro-grain + **`TINT: NEUT / WARM` (Sepia) / `COOL` (Selenium)** toning |
| **`800T`** | Tungsten (`B+3 G+2`, Tone 4, Chroma 3) | CineStill 800T — cool cyan-teal shadows, sodium highlights + **true fiery red-orange highlight halation** |

### Live Recipe Modifiers (Swipe-Up Filmstrip Header)
- **`GRAIN: OFF / WEAK / STRONG`:** Adds luminance-weighted organic monochrome silver-halide film grain (peaks in midtones, clean in deep shadows/highlights) live in the viewfinder and baked into 16MP JPEGs.
- **`TONE: SOFT / STD / PUNCH`:** Biases both the M-9MO's hardware tone register (`0x02:0x25`) and the filmic S-curve + highlight roll-off on top of any simulation.
- **`TINT: NEUT / WARM / COOL` (on `ACROS`) / `WB SHIFT ▸` (on color stocks):** Cycles archival Warm Sepia / Cool Selenium toning when shooting `ACROS`, or jumps straight to the interactive 2D WB Shift pad for color stocks.

### Interactive 2D White-Balance Shift Pad (`WB SHIFT ▸`)
- Open from **`Q → WHITE BAL`** or tap **`WB SHIFT ▸`** right inside the swipe-up Filmstrip header.
- Drag your thumb anywhere across the live **`-6..+6` Amber/Blue (`A/B`) × Green/Magenta (`G/M`)** color grid to shift the M-9MO ISP's 12-bit hardware color matrix in real time — just like a Fujifilm X-series camera.
- Your custom shift stacks additively on top of any Film Recipe and persists across restarts. Tap **`RESET`** to snap back to `0, 0`.

### 12-Bit Hardware Image Quality Controls (`Q → SYSTEM`)
- **`DR RANGE` (`DR400 WDR` / `DR100`):** Defaults to **`DR400 WDR`** (`0x0B:0x2C = 0x01`), boosting real 12-bit shadow recovery (~+30% shadow lift) and preserving bright highlights before JPEG compression.
- **`RENDER SHARP` (`ORGANIC` / `STD` / `CRISP`):** Defaults to **`ORGANIC`** (`0x02:0x20 = 0x01`), stripping harsh 2012 digital edge-sharpening halos for natural filmic micro-contrast.
- **`SUPERFINE+ JPEG 0x64` (Always Active):** Automatically overclocks the hardware JPEG encoder (`0x0B:0x17=0x64`, `0x0B:0x1B=0x00`) for **+58% higher bitrate** and cleaner fine detail with zero speed penalty.

---

## Special Hardware Features

### Hardware `ISO 5000` & Night-Vision Extended ISO (`H10K` / `H20K`)
- **`ISO 5000`** pushes the M-9MO's real sensor/ISP gain +0.65 stops past Samsung's stock `ISO 3200` ceiling.
- **`H10K`** (`+1 EV`) and **`H20K`** (`+2 EV`) pair real hardware `ISO 5000` with a matched Mali-400 GPU live night-vision viewfinder boost and a highlight-preserving filmic-shoulder push on save (tagged `ISO 10000` / `20000` in EXIF).

### 100Hz Gyro "Steady-Trigger" (`Q → GYRO STEADY`)
- **`AUTO`** *(Default)*: Activates automatically when zoomed past ~100mm (`≥4×–5×`), waiting up to `400ms` for a real-time 100Hz gyroscope micro-tremor valley (`<0.85 deg/s`) before firing the shutter, and displays the tremor drop (e.g. `2.4→0.5°/s`) in the toast.
- **`ON`**: Active at all focal lengths.
- **`OFF`**: Fires immediately with zero wait.

### Xenon Flash Modes (`Q → XENON FLASH`)
*Always pop up the physical Xenon flash unit first. Resets to `OFF` automatically on cold launch so daylight shots never blow out.*
- **`OFF`**: Standard 16MP Electronic Rolling Shutter.
- **`NIGHT`** *(Native TTL)*: Disables the rolling-shutter override only while the physical Xenon unit is popped up, letting M-9MO run native TTL Xenon flash (`flash-mode=fillin`, `flash-low-battery=false`, capacitor charge via `0x0B:0x2A`). Designed for dark rooms/night scenes where ambient blowout is minimal.
- **`E-SYNC`** *(Experimental)*: Keeps 16MP Rolling Shutter active while charging (`0x0B:0x2A`) and manually firing (`0x0B:0x3D`) the Xenon trigger during exposure.

### Flagship Canon-Style Playback, Re-Develop Studio & Live Wi-Fi Tether (v9.0–v10.0)
- **Always Opens `#1`:** Tap the top-right rounded thumbnail anytime (even right after taking a photo) to jump straight to `#1` — if a 16MP Fujifilm save is finishing its last second, it displays the instant preview and upgrades seamlessly in place.
- **Fujifilm Re-Develop Studio & Leica/Fuji EXIF Frames (`EDIT`):**
  - Tap **`EDIT`** on any photo in Playback to open the slide-up studio drawer with real-time preview: test any of the 8 Fujifilm stocks (including `800T` halation, `NOST.NEG` bloom, and `ACROS` `WARM`/`COOL` toning), adjust **`GRAIN`** / **`TONE`**, and add a **`FRAME: WHITE` or `BLACK`** museum gallery matte stamped with your photo's real EXIF focal length, aperture, shutter speed, and ISO! Tap **`SAVE COPY`** for a non-destructive export (`IMG_EDIT_*`).
- **Zoom IN (`1× → 8×`) & 1:1 16MP Pixel Peeping:**
  - **2-Finger Pinch** smoothly around your focal point up to `8×`, **Double-Tap** anywhere for instant `3.5×` focus check, drag the **right-edge vertical Zoom Scroller**, or twist the **physical Zoom Rocker** (gentle twist = slow precision zoom, full twist = fast zoom!).
  - Above `3×`, automatically loads a **true 1:1 native 16MP viewport crop** with a **Canon Mini Zoom Navigator** in the bottom-left corner.
- **Canon Multi-Photo Index Grid (`2×2` / `3×3` / `4×4` 16-Up) + Filters & Batch Tools:**
  - Twist the **Zoom-Out Rocker** at `1×`, pinch out past `1×`, tap the bottom grid icon on the Zoom Scroller, or tap **`GRID`** in the top bar to browse 4, 9, or 16 photos at once with smooth vertical fling scrolling.
  - Tap **`ALL` / `★ FAV` / `VID`** in the Grid top bar to filter instantly.
  - Tap **`SELECT`** (or **long-press** any Grid tile) to check multiple photos for 1-tap batch **`★ (N)`** starring or 2-tap confirmed batch **`DEL (N)`**.
- **Show / Hide Playback HUD (`HUD` / `CLEAN` / `PURE FULLSCREEN`):**
  - Tap **`HUD`** in the top bar (or single-tap center) to cycle **`FULL HUD`** → **`CLEAN`** → **`PURE FULLSCREEN`** (hides **all** bars — tap anywhere or press Back to restore!).
- **Quick Scrubber, Favorites, Highlight Alert & Live Wi-Fi Auto-Tether (`:8080`):**
  - Drag the **bottom Filmstrip Scrubber** to jump across your gallery in half a second; tap **`☆ / ★`** to star keepers; tap **`CLIP`** for crimson Highlight Clipping Blinkies.
  - Tap **`WI-FI`** to start the **Live Wi-Fi Auto-Tether Companion Web App** (`http://<camera-ip>:8080/`) and pop up a compact **left-side scannable QR code card** (point your phone camera to connect instantly — tap `×` to hide the card while keeping Live Tether running, or tap **`WI-FI ON`** to stop). Includes `.thumbs/` grid, **`● LIVE TETHER`** auto-refresh popping new shots straight to the top, shared `★ FAVS` filter & remote star toggle, Lightbox, and 1-tap streaming **`.zip` batch downloads**!

### Default Camera & Battery Reference
- **Default Camera (Boot-Safe):** Enabled via `Q → SYSTEM → DEFAULT CAM` (disables only the stock shutter-button receiver while keeping `com.sec.android.app.camera` enabled so cold boots never hang on the Samsung logo, and activates `ShutterKeyService` for instant Home-screen shutter launches). Toggle `BOOT LAUNCH` (`ON`/`OFF`) to control automatic launch right after boot.
- **Replacement Battery Part Number:** Samsung **`EB-F1A2GBU`** (3.7V 1650mAh, same physical battery as Galaxy S II `GT-I9100`; compatible with `EB-F1A2G`, `EB-L102GBK`, `EB524759VA`).
