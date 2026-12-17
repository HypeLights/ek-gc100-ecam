# GC100 E-Cam

Camera software for the Samsung Galaxy Camera EK-GC100, Android 4.1.2 (API 16). The app uses Samsung camera controls, electronic shutter capture, 16 MP JPEG processing, film recipes and a hardware shutter launch service.

## Versions

- The v11.0 tag preserves the source for the installed camera build. [Release notes and measured timings](docs/v11.0.md) refer to that version. Local device logs and photos are excluded.
- The main branch contains the v11.1 development snapshot. The live preview derives its color tables from the save pipeline. This version has not been validated on the camera as part of this snapshot.

## Build

On Windows, install Android Studio with its bundled JBR, SDK platform 36 and build-tools 36.0.0. Use Zig 0.13 for the native ARMv7 accelerator. Set ECAM_ZIG to zig.exe if the compiler is outside the build tree. Without Zig, the build uses platform JPEG processing.

Run ./build.ps1 in PowerShell. It creates a local debug key if no signing key is supplied. In-place updates require the original matching key via ECAM_KEYSTORE. Keep the key outside version control. The APKs in dist and releases are local build products.

## Offline checks

Run these commands from the repository root with the JDK on PATH.

~~~powershell
New-Item -ItemType Directory -Force build/test-classes
javac -d build/test-classes src/main/java/com/ecam/gc100/FilmCube.java src/main/java/com/ecam/gc100/LaunchGate.java tests/FilmCubeTest.java tests/LaunchGateTest.java
java -cp build/test-classes com.ecam.gc100.FilmCubeTest
java -cp build/test-classes com.ecam.gc100.LaunchGateTest
~~~

## Camera safeguards

This unit has an inoperative mechanical shutter and aperture drive. Preserve the rolling shutter guard on every exposure, the wide-open aperture handling and the existing flash protections. Keep the stock Camera package and BootCamera receiver enabled. Never write M-9MO flash category 0x0F. The standard image path retains 16 MP output, JPEG quality 94, EXIF handling and memory fallbacks.

The hardware harness in tests/benchmark.ps1 can restart E-Cam and take photos. Check the selected device and lens clearance before running it. Replay requires the matching installed APK and the camera-side reference JPEG. Build and offline checks do not install anything.

## Desktop experiments

[Digital Classics and the A80 study](experiments/digital-classics/) contain the separate offline comparison tools, calibration data and trial capture source. The experiments do not change the shipping camera pipeline.
