# GC100 E-Cam 10.3 | Earlier photo review

Installed and measured on the EK-GC100, 15 December 2026. A single tap still opens the viewer and requests normal lens retraction. The app can now show the camera's postview from the actual capture while Samsung finishes the 16MP JPEG. The JPEG itself still takes about the same time. The camera worker finishes the capture before releasing the lens. SHOOT queues any reopen behind that release.

## What changed

* For 16MP captures with Xenon off and at least 64 MiB of app heap headroom, E-Cam requests Samsung's postview callback. The display path accepts the measured 960 x 720 packed YUYV frame. It converts pixels off the main thread. Standard PROVIA displays 960 x 720. Graded looks use a 480 x 360 downsample and preview recipe. Missing data, unexpected buffer lengths, low heap and an unavailable native library fall back to JPEG-based preview. Flash modes and 4MP retain the JPEG path.
* The postview is a temporary rendering. Color and detail can change when the viewer decodes the final file. The 16MP image and disk thumbnail both come from the original full JPEG. CL.NEG and other non-halation grades can skip a redundant JPEG preview decode. The halation path retains its original JPEG-derived map. Filenames now use capture time before the shutter command, with a suffix for collisions.
* Shutter timing, exposure, gyro threshold, autofocus, JPEG quality 94, hardware recipe and capture safety guards remain in place. The stock camera package and BootCamera were enabled when checked. No firmware or system settings were changed.

## App test

The camera selected a one-second exposure. A thumbnail tap during the capture showed the new photo in 1.655 seconds. The first large image drew about 651 ms before the JPEG arrived. The saved file remained in the gallery. The camera service reported no active client after retraction.

| Measured stage | Time from app shutter dispatch |
| --- | ---: |
| Steady wait ended | 410 ms |
| Capture command sent | 441 ms |
| Postview received | 2,170 ms |
| Corner bitmap ready | 2,298 ms |
| Large image first app draw | about 2,316 ms |
| Full JPEG received | 2,967 ms |
| Direct save finished | about 3,353 ms |

The full JPEG took 2,526 ms from the camera command. The Steady wait used 409 ms before the command. Its cause could not be established. The user's motion protection was preserved. App drawing and camera service release are software timings. No claim is made about exact panel or motor timing.

## Paired lab tests

Six consecutive fresh 4608 x 3456 CL.NEG shots used weak grain, neutral tone, 1x gain, Auto ISO and a 1 s metered shutter. The lab released the camera before independent verification. Each saved JPEG matched its own quality-94 Java reference by SHA-256. All sidecars passed the 640 x 480 check. Saves are measured from lab submission through publication including any queue, excluding capture, settling, media scan and hashing.

| Trial | Early preview | Command to JPEG | Graded preview lead over JPEG | Save |
| --- | --- | ---: | ---: | ---: |
| 1 | Off | 2,227 ms | — | 1,562 ms |
| 2 | On | 2,186 ms | 352 ms | 1,250 ms |
| 3 | On | 2,188 ms | 368 ms | 1,106 ms |
| 4 | Off | 3,190 ms | — | 1,292 ms |
| 5 | Off | 2,204 ms | — | 1,374 ms |
| 6 | On | 2,190 ms | 357 ms | 1,252 ms |

Median command-to-JPEG times were 2,227 ms with the old path and 2,188 ms with postview. This small, variable sample does not establish a reliable JPEG delivery improvement. Other format trials in different lighting gave 1,318–1,449 ms. Postview callbacks preceded JPEG callbacks by 551–630 ms in those trials. Comparing sampled pixels to the decoded JPEG identified full-range YUYV with about 1.68 levels mean absolute error per channel on two range tests.

The low-memory replay held 156 MiB in E-Cam with 84 MiB heap headroom left. Cold, warm and recovery saves took 3,330, 1,790 and 1,846 ms. They matched the Java reference. This exercise covers the JPEG fallback pipeline. It does not force low memory during a live shutter event.

## Build and verification

Windows PowerShell, Android Studio JBR, Android SDK 36 with build-tools 36.0.0, Zig 0.13. Set ECAM_KEYSTORE to the matching existing signing key and ECAM_ZIG to zig.exe. Run build.ps1 and verify lib/armeabi-v7a/libecam.so and v1 signing for API 16. The installed APK matched the local release by SHA-256.

`e15452b23bd819fcd5b9ca9bc79cf303eaf3bdd7ae4e046dad0e64e05cefb561`

Tests include live-review.log, paired capture report ending 215830, memory report ending 215953, and the isolated callback test sources and logs. The standalone timing test app was removed. Use tests/benchmark.ps1 -Serial <device> -Sustained for six real shots with a clear lens, or -Pressure for guarded replay using the existing fixture. Both restart E-Cam. The v86 report prefix is retained for compatibility. The package excludes the signing key, photos and screenshots.
