![E-Cam for the Samsung Galaxy Camera EK-GC100. Electronic shutter, 16 MP, 21× optical zoom, Android 4.1.2.](docs/images/ecam.png)

# GC100 E-Cam

**E-Cam lets a Samsung Galaxy Camera shoot 16 MP photos with a broken mechanical shutter.**

This project started with a jammed zoom lens. The repair restored the zoom, but the shutter and aperture blades stayed open, washing out daylight shots. E-Cam switches the camera’s image processor to electronic rolling shutter just before each exposure.

[v11.0 tests](docs/v11.0.md) · [v11.2 source](src/main/) · [Build](#build-on-windows) · [Camera safeguards](#camera-safeguards)

## Shoot and review

![Two E-Cam screens. The viewfinder shows exposure settings and the corner thumbnail. Quick Control has tiles for the film look, shutter speed, ISO, white balance and focus.](docs/images/controls.jpg)

*On-device screenshots from development builds. The Quick Control panel is from v8.5. Later versions include additional recipes.*

1. **Open the viewfinder.** On a GC100 configured for shutter launch, press the physical shutter from Home. The [launch handler](src/main/java/com/ecam/gc100/LaunchGate.java) groups repeat key events so one press opens the app once.
2. **Choose a look.** Tap the film name at the upper left to change the recipe, tone or grain. Tap **Q** to adjust shutter speed, ISO, focus and white balance.
3. **Review the shot.** Tap the corner thumbnail. E-Cam can show a preview from memory while the lens retracts and the full JPEG finishes saving. The [viewer](src/main/java/com/ecam/gc100/PlaybackPanel.java) picks up the finished file when it becomes available.

With **Eco-Idle** enabled, the viewfinder slows down when the camera is still. After about 90 seconds of inactivity, standby stops the preview and gyro. While the screen is lit, tap or half-press the shutter to resume.

## Set exposure in v11.2

In **16 MP Photo** with the flash off, tap the aperture readout beside the shutter time. The blades stay wide open on this camera. The lens changes the maximum aperture as you zoom.

| Mode | You choose | E-Cam adjusts |
| --- | --- | --- |
| Auto | Minimum shutter preference and maximum ISO | Time and ISO |
| Shutter (Tv) | Shutter speed and maximum ISO | ISO |
| ISO Lock | ISO | Shutter speed |
| Manual (M) | Shutter speed and ISO | The meter shows the predicted exposure difference |

Tap the shutter or ISO value to change it. **1/f Auto** raises the preferred minimum speed as you zoom in. If the scene is too dark at the ISO ceiling, Auto allows a longer exposure and displays **ISO LIMIT**. For a hard shutter request, use Shutter or Manual. The dial offers 46 native speeds plus two extended electronic speeds. H10K and H20K include digital gain.

The live view estimates brightness from the camera meter. It cannot reproduce every clipped highlight or predict a flash. The GC100 can round shutter times in artificial light. For fresh non-flash 16 MP shots, E-Cam checks the captured exposure time from the image processor and updates the JPEG exposure-time field when that reading is valid. The focal readout is the 35 mm equivalent. EXIF focal length is the physical focal length.

## One photograph, two recipes

![Three matching crops of a blue car in Havana. The source has a bright blue car, CHROME S darkens and mutes the blue, and NEG 400 warms the sunlit buildings.](docs/images/recipes.jpg)

Look at the blue hood and the shaded arches. **CHROME S** subdues saturated colors and deepens blues. **NEG 400** cools the shadows and warms the brighter walls. The 400 in the name describes the style and leaves ISO under your control.

The two examples use the app’s [FilmCube.java](src/main/java/com/ecam/gc100/FilmCube.java) with standard tone and grain off. The source is a public test photograph. To keep the camera JPEG unchanged during normal shooting, select **PROVIA** with standard tone, grain off and normal gain.

*Photo by [kuhnmi](https://www.flickr.com/photos/31176607@N05/41807460714), [Oldtimers on Paseo de Marti, Havana, Cuba](https://commons.wikimedia.org/wiki/File:Oldtimers_on_Paseo_de_Marti,_Havana,_Cuba_%2841807460714%29.jpg), [CC BY 2.0](https://creativecommons.org/licenses/by/2.0/). Cropped and resized for the comparison. The center and right panels also apply the indicated recipes.*

## How long does a 16 MP photo take?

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

**Target** · Samsung EK-GC100 running Android 4.1.2 (API 16) with Samsung camera libraries. The package is `com.ecam.gc100`. The [v11.0 tag](https://github.com/HypeLights/ek-gc100-ecam/tree/v11.0) preserves the tested source. The v11.2 exposure controls were checked on an EK-GC100 in indoor light.

Install Android Studio with its bundled JBR, Android SDK Platform 36 and Build Tools 36.0.0. Run the following in PowerShell from the repository root.

```powershell
# Optional when Zig is already in the build tree
$env:ECAM_ZIG = 'C:\tools\zig-0.13.0\zig.exe'
.\build.ps1
```

[build.ps1](build.ps1) writes the APK to `dist/` and `releases/`. Without Zig 0.13 the build uses platform JPEG processing. Building leaves the camera untouched.

> [!IMPORTANT]
> For an in-place update, set `ECAM_KEYSTORE` to the original matching signing key before building. Otherwise the script can create a new debug key that cannot update the installed copy. Keep signing keys outside Git.

<details>
<summary><strong>Run the offline color and shutter tests</strong></summary>

With a JDK on your PATH, run these from the repository root. The tests cover interpolation, tone ramps, grain continuity across strips, repeated shutter events, app handoff, exposure planning and JPEG time metadata.

```powershell
New-Item -ItemType Directory -Force build/test-classes
javac -d build/test-classes src/main/java/com/ecam/gc100/FilmCube.java src/main/java/com/ecam/gc100/LaunchGate.java tests/FilmCubeTest.java tests/LaunchGateTest.java
java -cp build/test-classes com.ecam.gc100.FilmCubeTest
java -cp build/test-classes com.ecam.gc100.LaunchGateTest
javac -d build/test-classes src/main/java/com/ecam/gc100/ExposurePlanner.java src/main/java/com/ecam/gc100/JpegMetadata.java tests/ExposurePlannerTest.java tests/JpegMetadataTest.java
java -cp build/test-classes com.ecam.gc100.ExposurePlannerTest
java -cp build/test-classes com.ecam.gc100.JpegMetadataTest
```

</details>

## Camera safeguards

> [!WARNING]
> Keep Samsung’s stock Camera package and its `BootCamera` component enabled. Never write to M-9MO flash category `0x0F`. Preserve the per-exposure rolling shutter guard, wide-open aperture handling, flash protections and memory fallbacks.

The [hardware benchmark](tests/benchmark.ps1) can restart E-Cam and take photos. Check the selected device and lens clearance first. Replay requires the matching installed APK and `/sdcard/ISPD/verify_16mp_auto.jpg` on the camera. The repository excludes personal captures, device logs and signing keys.
