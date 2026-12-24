![E-Cam for the Samsung Galaxy Camera EK-GC100. Electronic shutter, 16 MP, 21× optical zoom, Android 4.1.2.](docs/images/ecam.png)

# GC100 E-Cam

**New PC migration · 23 December 2026** — [Start here](START-HERE.md) · [Claude handoff](CLAUDE.md) · [Chat and screenshots](handoff/CONVERSATION.md) · [Version archive](handoff/history/README.md)

**E-Cam Studio 12.4** installs as `com.ecam.studio` alongside the original `com.ecam.gc100` app. Studio has its own preferences, signing key and `DCIM/ECamStudio` album. The migration notes above document the older 11.3 release.

**E-Cam lets a Samsung Galaxy Camera shoot 16 MP photos with a broken mechanical shutter.**

This project started with a jammed zoom lens. The repair restored the zoom, but the shutter and aperture blades stayed open, washing out daylight shots. E-Cam switches the camera’s image processor to electronic rolling shutter just before each exposure.

[v12.4 zoom fixes](docs/v12.4.md) · [v12.3 speed tests](docs/v12.3.md) · [v12.2 burst notes](docs/v12.2.md) · [v11.0 tests](docs/v11.0.md) · [v12.4 source](src/main/) · [Build](#build-on-windows) · [Camera safeguards](#camera-safeguards)

## Shoot and review

![Two E-Cam screens. The viewfinder shows exposure settings and the corner thumbnail. Quick Control has tiles for the film look, shutter speed, ISO, white balance and focus.](docs/images/controls.jpg)

*On-device screenshots from development builds. The Quick Control panel is from v8.5. Later versions include additional recipes.*

1. **Open Studio from its launcher icon.** Physical buttons work while shooting. Studio leaves boot and global shutter launch to the original apps.
2. **Tap a readout** on the left to adjust it. Hold to reset it. Slide up or down on EV for compensation in photo mode. In wide modes the controls move to the bottom and EV slides sideways.
3. **Tap the film name** or swipe up to compare thirteen looks on a sample from the current scene. Petal 100, Dusk 250 and Silver 500 are original portrait, cinema and bleach-bypass interpretations. The numbers leave ISO unchanged. Tap a look for a full-frame preview. Tap the selected look again to close the strip. The strip always shows six whole previews and stops on a whole one. The thin line below shows how far along you are. Amber marks anything changed from its default. The WB button opens white balance, and Done there returns to your place in the strip. Small previews approximate color and omit full-resolution grain and bloom.
4. **Tap the sliders** for shooting settings. Hold A, B or C to store the current look, tone, grain, tint, white balance, shifts, sharpness and dynamic range. Tap a saved recipe to restore those settings.
5. **Tap the bottom-right frame icon** to cycle Standard, Pro and Clean. Hold it for setup. Pro supports a grid, level, histogram, EV scale and center mark. Studio adds framing masks and optional orange and blue stripes for very bright and dark preview areas. These guides leave saved pixels untouched.
6. **Tap the gallery icon** to review Studio photos or develop a copy.
7. **Choose Drive** in shooting settings. **Quick** is the default. It stores a 16 MP photo in under a second and brings the live view back sooner. **Quality** has the least noise and takes about two seconds. Quick switches to it in very dark scenes. **Burst** shoots while you hold the shutter. Quick and Burst ask for root through SuperSU. Until you allow it, every shot uses Quality.

With **Eco-Idle** enabled, the viewfinder slows down when the camera is still. After about 90 seconds of inactivity, standby stops the preview and gyro. While the screen is lit, tap or half-press the shutter to resume.

## One photograph, two recipes

![Three matching crops of a blue car in Havana. The source has a bright blue car, CHROME S darkens and mutes the blue, and NEG 400 warms the sunlit buildings.](docs/images/recipes.jpg)

Look at the blue hood and the shaded arches. **CHROME S** subdues saturated colors and deepens blues. **NEG 400** cools the shadows and warms the brighter walls. The 400 in the name describes the style and leaves ISO under your control.

The two examples use the app’s [FilmCube.java](src/main/java/com/ecam/gc100/FilmCube.java) with standard tone and grain off. The source is a public test photograph. To keep the camera JPEG unchanged during normal shooting, select **PROVIA** with standard tone, grain off and normal gain.

*Photo by [kuhnmi](https://www.flickr.com/photos/31176607@N05/41807460714), [Oldtimers on Paseo de Marti, Havana, Cuba](https://commons.wikimedia.org/wiki/File:Oldtimers_on_Paseo_de_Marti,_Havana,_Cuba_%2841807460714%29.jpg), [CC BY 2.0](https://creativecommons.org/licenses/by/2.0/). Cropped and resized for the comparison. The center and right panels also apply the indicated recipes.*

## How long does a 16 MP photo take?

In **v12.3**, a Quick shot is stored 0.8 to 0.9 seconds after firing and the live view returns in 1.1 to 1.4 seconds. Quality takes about 2.1 seconds. These are indoor results, and daylight is untested. The [v12.3 notes](docs/v12.3.md) explain how. The chart below shows v11.0.

![One live v11.0 NEG 400 shot. The corner preview appeared 1.264 seconds after the shutter, the camera JPEG arrived at 2.047 seconds, and saving finished at 3.392 seconds.](docs/images/timing.png)

In this **v11.0** capture, the corner preview appeared **783 ms before the camera delivered its JPEG**. Grading and saving then took another 1.345 seconds. The finished file measured 4608 × 3456 pixels and retained EXIF.

The replay test measures just the work after JPEG delivery. Both recipes used the same saved input.

| Recipe | Cold save | Warm save |
| --- | ---: | ---: |
| CHROME S | 2.209 s | 1.533 s |
| NEG 400 | 2.089 s | 1.654 s |

Both outputs matched the Java encoder byte for byte. These are individual runs. The [v11.0 test notes](docs/v11.0.md#tests) also record a slower, 3.562-second cold replay after reinstalling.

## Inside E-Cam

| Component | What it does |
| --- | --- |
| [Samsung camera bridge](src/main/java/com/ecam/gc100/SecCameraBridge.java) | Selects rolling shutter before each exposure. The processor resets that setting between shots. |
| [Viewfinder](src/main/java/com/ecam/gc100/CameraGlView.java) and [film recipes](src/main/java/com/ecam/gc100/FilmLooks.java) | In v11.1, the live preview builds its color tables from the save code. The preview feed and camera JPEG can still differ in exposure and detail. |
| [Parallel JPEG processing](src/main/java/com/ecam/gc100/ParallelJpeg.java) and [ARMv7 code](src/main/native/) | Four workers process 144-row strips to limit memory use. The normal graded path keeps 16 MP resolution, JPEG quality 94 and EXIF. |
| [Desktop experiments](experiments/digital-classics/) | Digital Classics compares eight creative looks. The separate [PowerShot A80 study](experiments/digital-classics/calibration/notes.md) measures JPEG tables, chart colors and edge response. It estimates the rendered output from a JPEG. Neither experiment runs in the Android capture path. |

## Build on Windows

**Target** · Samsung EK-GC100 running Android 4.1.2 (API 16) with Samsung camera libraries.

Use Android Studio JBR, SDK Platform 36, Build Tools 36.0.0 and Zig 0.13.0. Set ECAM_SDK and ECAM_ZIG if needed. The Studio wrapper recognizes this checkout’s local toolchain in build/toolchain.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\Build-Studio.ps1
```

This runs the offline tests and builds `dist/ECam-Studio-v12.4.apk`. The Studio key and Windows-protected password file live under `$HOME\E-Cam-private\keys`. Use `-CreateKey` only when starting a new signing identity. Keep both files outside Git. Windows ties the password file to this account on this computer. Back up the keystore and its password securely before migrating computers.

Studio uses Atkinson Hyperlegible for controls. Personal Studio builds also use Gotham Medium for headings and film names when `$HOME\E-Cam-private\fonts\Gotham-Medium.otf` is present. Without that file they use Atkinson Hyperlegible Bold. Keep Gotham outside the repository and omit it from builds for distribution.

For the original package, follow the original-key checks in [START-HERE.md](START-HERE.md) using `tools/Check-ECam.ps1 -Build`. The output filename now ends in v12.0.apk.

<details>
<summary><strong>Run the offline color and shutter tests</strong></summary>

With a JDK on your PATH, run these from the repository root. The tests cover interpolation, tone ramps, grain continuity across strips, repeated shutter events, app handoff, exposure planning, EXIF shutter time, drive selection, the sensor frame clock and the electronic level's orientation.

```powershell
New-Item -ItemType Directory -Force build/test-classes
javac -d build/test-classes src/main/java/com/ecam/gc100/FilmCube.java src/main/java/com/ecam/gc100/LaunchGate.java src/main/java/com/ecam/gc100/Horizon.java src/main/java/com/ecam/gc100/ExposurePlanner.java src/main/java/com/ecam/gc100/JpegMetadata.java src/main/java/com/ecam/gc100/DrivePolicy.java src/main/java/com/ecam/gc100/FrameClock.java src/main/java/com/ecam/gc100/RestBias.java tests/FilmCubeTest.java tests/LaunchGateTest.java tests/HorizonTest.java tests/ExposurePlannerTest.java tests/JpegMetadataTest.java tests/DrivePolicyTest.java tests/FrameClockTest.java tests/RestBiasTest.java
java -cp build/test-classes com.ecam.gc100.FilmCubeTest
java -cp build/test-classes com.ecam.gc100.LaunchGateTest
java -cp build/test-classes com.ecam.gc100.HorizonTest
java -cp build/test-classes com.ecam.gc100.ExposurePlannerTest
java -cp build/test-classes com.ecam.gc100.JpegMetadataTest
java -cp build/test-classes com.ecam.gc100.DrivePolicyTest
java -cp build/test-classes com.ecam.gc100.FrameClockTest
java -cp build/test-classes com.ecam.gc100.RestBiasTest
```

</details>

## Camera safeguards

> [!WARNING]
> Keep Samsung’s stock Camera package and its `BootCamera` component enabled. Never write to M-9MO flash category `0x0F`. Preserve the per-exposure rolling shutter guard, wide-open aperture handling, flash protections and memory fallbacks.

The [hardware benchmark](tests/benchmark.ps1) can restart E-Cam and take photos. Check the selected device and lens clearance first. Replay requires the matching installed APK and `/sdcard/ISPD/verify_16mp_auto.jpg` on the camera. The repository excludes personal captures, device logs and signing keys.
