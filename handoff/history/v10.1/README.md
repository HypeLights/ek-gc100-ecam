# GC100 E-Cam 10.1 | Quick photo review

Tested on the Samsung EK-GC100, Android 4.1.2, on 15 December 2026. Based on the v10.0 release already on this device. The installed APK was pulled back and matched the release by SHA-256.

## Using review

* In Photo mode, tap the corner thumbnail once. The preview fills the viewer with the lens extended. The controls and higher detail load in the background. Use SHOOT to return. Back also works after leaving any zoom, grid, hidden HUD or editing state.
* An early tap during capture shows OPENING and waits for that frame. Back cancels the queued request. The first draw uses the matching preview. For critical focus, wait for the full file to load and zoom in. Saving can continue after the photo appears.
* Hold the thumbnail for the standalone gallery. This releases the camera and allows lens retraction, useful for saving battery during longer reviews. Other capture modes retain standalone playback. Leaving E-Cam still releases the camera. Eco dim and sleep settings apply in quick review.
* The app retains the existing photo tools. The tests below cover launch, return and capture, with limited coverage of individual tools. Wi-Fi sharing, editing, deletion, video, boot and physical flash were not exercised in this test.

## Measured on the device

| Operation | Measured time |
| --- | --- |
| v10.0 separate gallery request to Android activity display event | 1,575 ms |
| v10.1 cached photo tap to first app draw, three trials | 17, 19, 19 ms |
| Viewer with controls drawn in those trials | 207, 148, 149 ms |
| Review dismissal handler | 9, 13, 9 ms |
| Early tap during fresh PROVIA capture to first draw | 1,831 ms |
| Preview available to first draw on that early tap | 24 ms |

The v10.0 activity log includes a pause timeout. The v10.1 log shows no activity switch for quick review. The camera service retained the same app process as its client through review. A UI Automator long press opened PlaybackActivity and the camera service reported no client. App draw timings start at click handling and end in onDraw. They exclude physical touch and display latency. Android activity timing and in-app drawing use different endpoints.

On the final fresh PROVIA shot, the JPEG arrived at 2,044 ms from capture dispatch. The corner bitmap was ready at 2,487 ms and the first large preview drew around 2,511 ms from capture. The save finished 546 ms after JPEG arrival. An earlier development shot took 794 ms after JPEG arrival with serial preview and write. Scene and file size varied. The final build overlaps direct write and preview decode. Both paths now start saving while the viewfinder restarts. The largest remaining wait before the photo is ready is camera JPEG delivery.

### Graded saves and verification

Six fresh CL.NEG electronic-shutter shots with weak grain, neutral tone and 1x gain took 13.825 seconds through the last save. Each 4608 x 3456 JPEG matched a separate Java quality-94 encode of its own captured data by SHA-256. All six 640 x 480 sidecars passed their size checks. The timed lab saves skip media scanning. The camera released before the independent reference encodes.

| Shot | Queue ms | Corner after processing starts, ms | Save including queue, ms |
| --- | ---: | ---: | ---: |
| 1 | 1 | 407 | 2019 |
| 2 | 59 | 362 | 1940 |
| 3 | 0 | 327 | 1776 |
| 4 | 1 | 355 | 2188 |
| 5 | 1 | 350 | 1859 |
| 6 | 0 | 352 | 1929 |

Median save latency was 1,934.5 ms. Save latency runs from submission to completion and excludes sensor capture and preview restart. The 2.5 s target is workload dependent.

* Fixed replay CL.NEG measured 2,625 ms on the first accelerated save and 1,704 ms warm. Both matched the Java reference. Direct PROVIA took 414 ms, preserving the original bytes and matching the serial preview pixel for pixel.
* The first memory test stopped at its system guard before saving. The retry held 156 MiB in E-Cam, leaving 84 MiB heap headroom. Latencies were 3,960 ms cold, 1,876 ms warm and 1,911 ms after release. All outputs matched the Java reference. No device-wide memory settings changed.
* See tests/baseline.log, tests/live-review.log and tests/review-events.log. The first-review log is from the intermediate serial build. Reports ending 212426, 212507, 212542 and 212709 cover replay, the guarded stop, six captures and pressure recovery respectively. The v86 prefix is retained for compatibility with the camera lab.

## Build and reproduction

APK SHA-256 `8a744152e7bd6ab6c0e95bce4c16c41e1303b370714b1672cc7942bef6db5358`

Use Windows PowerShell, Android Studio JBR, SDK 36 with build-tools 36.0.0, and Zig 0.13. Set ECAM_KEYSTORE to the existing matching signing key and ECAM_ZIG to zig.exe for the accelerated build. The build script also checks the previous sibling project for Zig. Run .\build.ps1 and confirm the APK contains lib/armeabi-v7a/libecam.so and verifies with v1 signing for API 16. The signing key is excluded. A new key cannot update the installed app.

Use .\tests\benchmark.ps1 -Serial <device> -Replay with the matching build and existing verify_16mp_auto.jpg fixture. Use -Pressure for guarded replay or -Sustained for six real shots with a clear lens. These tests restart E-Cam and rotate the lab report. Let active saves finish first. Raw captures, photos and screenshots are excluded from this bundle.

The Samsung camera package and BootCamera were verified enabled. Boot handling, ISP category 0x0F protection, rolling-shutter pulse, physical Xenon exception, film recipes and native encoder are unchanged from v10.0. The final build retains the original API 16 target and signing certificate.
