# GC100 E-Cam 11.0

EK-GC100, Android 4.1.2, API 16. Tested 16 December 2026. Package com.ecam.gc100, version code 110. The release APK uses the existing signing key with v1 signing. SHA-256

`d114f0fc0a3e2125048b7c6b38e7b34e97e0d1ebb1177a5503dba5012946b174`

## Shooting

Tap the film name at the top left. The two new recipes sit beside PROVIA. To return to the previous clean output select PROVIA, grain OFF and tone STD with normal gain. Existing film IDs and recipes are unchanged. The new looks are also available in the gallery's re-development tool.

* **CHROME S** gives greenery an olive cast and deepens blues. Try it in daylight with standard tone and grain off.
* **NEG 400** gives the shadows a cool green-blue tint and adds amber to brighter midtones. Try standard tone and weak grain. The name describes the style. It does not set ISO.
* **SOFT** opens shadows and softens contrast. **PUNCH** deepens the toe and increases contrast. Grain OFF eliminates the added grain from either new look.

These are original recipes for the GC100's rendered JPEG. There is no reference-camera calibration or claim of identical Fujifilm output. Color changes include a warm-color mask to restrain changes around skin hues, blue and foliage adjustments, shadow and highlight separation, a soft shoulder and saturation compression. They cannot recover already clipped channels. No artificial lens blur was applied.

The save path uses fixed-point tetrahedral interpolation on a 17 x 17 x 17 cube, with a dedicated cube per tone. The NEON grain pass uses deterministic spatially filtered noise weighted toward midtones and maintains continuous texture across JPEG strips. The live view samples the same cubes with two bilinear texture reads, giving a close trilinear approximation. Exposure differences between the preview feed and still JPEG remain possible. Normal resolution, quality 94, EXIF, flash and electronic-shutter protections are retained.

## Battery behavior

With Eco-Idle enabled, the photo viewfinder reduces redraws when stationary after about 5 to 9 seconds. It returns to normal pacing with movement or interaction. Dim mode after about 25 seconds targets a lower stationary rate. At about 90 seconds, standby stops preview and gyro and releases the display hold, allowing the existing Android screen timeout to operate. Long-press the battery pill to enter standby manually. While the screen is lit, a tap or shutter half-press wakes standby. After the system turns off the display, use the normal camera wake controls. Active saves, autofocus, recording and capture are guarded. The display can turn off during an unattended gallery session.

The gyro requests 100 Hz. Pacing applies to photo preview only. No CPU frequencies, voltages, radio settings, firmware, root settings or stock camera components were changed. The GPU workload and display hold were measured. Battery runtime was not measured because USB charging was active. Sampled charging current is not an estimate of system draw.

## Tests

* tests/colors.txt records 393,216 independent interpolation checks, six grayscale ramps and full-versus-split grain checks. Input patches in order were 161616, 808080, fffaf4, b97f67, 568a45 and 548bcf.
* The final fixed-frame tests are the reports ending 220524 and 220608. Cold/warm graded saves on the same 16MP source took 2089/1654 ms for NEG 400 and 2209/1533 ms for CHROME S. Both matched the Java encoder byte for byte. These times start with a camera JPEG in hand. Native first-row parity passed for all 270 combinations of look, grain, tone and gain. PROVIA passthrough matched the input.
* tests/live.txt records the fresh NEG 400 development shot. The 960-pixel postview arrived at 1264 ms, camera JPEG at 2047 ms, and save completed 1345 ms later. The file decoded at 4608 x 3456 with EXIF. The earlier development reports ending 215953 and 220045 have a misleading Java-only footer when RenderScript is skipped. The native worker logs confirm the accelerated path. The final report label is corrected.
* tests/power-before.txt contains a one-minute standby sample with the older display hold still active. Each timestamp is followed by CPU online set, CPU0 frequency, battery current reading and battery voltage. tests/eco-initial.txt and tests/eco-final.txt document tuning and standby. The final stationary rate reached 17.4 to 18.1 fps and settled at about 5.5 fps after dimming. The sensor can itself be slower in low light.
* No new night burst, motion merge, face tracking or RAW mode is enabled. These require separate capture and image validation.

## Build and validation

Use Windows PowerShell with Android Studio JBR, SDK 36 and build-tools 36.0.0. Set ECAM_ZIG to Zig 0.13 and ECAM_KEYSTORE to the matching existing keystore before running ./build.ps1. Omitting Zig disables the native acceleration. No keys or photos are included.

Run from this directory with the JDK on PATH. The hardware replays require /sdcard/ISPD/verify_16mp_auto.jpg on the selected camera. Finish any captures before running. The harness restarts E-Cam. Keep the lens clear.

```powershell
javac -d build/test-classes src/main/java/com/ecam/gc100/FilmCube.java src/main/java/com/ecam/gc100/LaunchGate.java tests/FilmCubeTest.java tests/LaunchGateTest.java
java -cp build/test-classes com.ecam.gc100.FilmCubeTest
java -cp build/test-classes com.ecam.gc100.LaunchGateTest
./tests/benchmark.ps1 -Serial $serial -Film 9 -Recipes
./tests/benchmark.ps1 -Serial $serial -Film 8
./tests/benchmark.ps1 -Serial $serial -Replay -Quick
```

During one in-place update Android started the outgoing activity while replacing the package. It failed in LoadedApk.initializeJavaContextClassLoader before app initialization. The benchmark installer now returns Home, checks camera release and stops the old E-Cam process before installation. Stock Camera and BootCamera stay enabled.

The revised installer completed on the same device without a repeat of that exception. The final CL.NEG replay matched the existing reference hash, taking 3562 ms cold and 1676 ms warm immediately after reinstall. A cold replay can exceed 2.5 seconds. The installed copy was pulled back and matched the release SHA-256. After a live view check the camera returned to Home with the shutter service running and no camera client. The last recipe selected was NEG 400, weak grain, standard tone.
