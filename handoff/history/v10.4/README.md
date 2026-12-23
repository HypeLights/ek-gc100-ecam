# GC100 E-Cam 10.4

Tested on Samsung EK-GC100 on 15 December 2026. Package com.ecam.gc100, code 104, API 16, v1 signing. The installed APK was pulled back and matched the release.

APK SHA-256 `db19fd6045eff8a5a598b300b0480b91df9b39f505c7877dff0001414c98678c`

## One-tap review

Tap the corner once during a capture. A preloaded full-screen viewfinder with a capture indicator opens first. That frame may be frozen and is provisional. The actual photo replaces it when the camera supplies its postview. Eligible 16 MP shots now use a 960 x 720 preview even with film grading. If the postview cannot be used, the viewer waits for the JPEG. Back or SHOOT can return to shooting while saving continues.

The viewer can start reading the JPEG after its final rename while thumbnail and media work finish. It upgrades the displayed image in place and retains full-resolution zoom. The camera releases normally in the background. Returning during release still waits for safe reopening. Editing and deletion remain guarded during saving.

With Steady ON below 4x, the app waits at most 80 ms for motion to settle instead of 400 ms. It wakes on fresh samples and ignores stale readings. This trades settling time for speed on shaky handheld shots. The 400 ms budget stays at 4x and above. AUTO remains telephoto-only. OFF stays off. This is a timing change, not a sensor diagnosis.

The native JPEG encoder packs Huffman output into 32-bit groups and prepares work ahead of time. The 4608 x 3456 output, quality 94 for graded files, EXIF handling and film recipes are retained. The rolling shutter pulse and the popped-up NIGHT Xenon exception are unchanged. No boot, root, firmware or system camera changes are required.

## Timing on this camera

Times vary with light, exposure, content, memory and temperature. Review times below start at the tap. Save tests start after camera JPEG delivery and exclude gallery indexing.

* Final build, tests/live-review.log. Two early taps opened the provisional display in 23 and 18 ms. On the first shot the real photo appeared at 1245 ms, JPEG detail at 2862 ms and release finished at 3746 ms. On the second shot Back left the save intact. Reopening the saved shot drew the photo at 17 ms and detail at 730 ms.
* Both live shots used direct JPEG saving. Shutter to camera JPEG took 2627 and 2513 ms, including 80 and 8 ms of Steady waiting. The app then took 383 and 357 ms respectively to finish saving. A faster app encoder cannot remove exposure or the camera's own JPEG delay.
* Fixed 16 MP CL.NEG replay, tests/baseline.txt and report ending 221755. Cold/warm saves were 2692/1643 ms on 10.3 and 2628/1571 ms on the installed 10.4. The warm corner took 224 and 267 ms respectively. Another 10.4 run took 1682 ms warm. The small differences are within observed run-to-run variation.
* Development 10.4, report ending 221219. Six fresh CL.NEG shots took 1088 to 1444 ms each after submission including queue time. The sequence took 22.373 s with captures. Three early previews beat the camera JPEG by 385 to 458 ms. All six file hashes matched the Java reference.
* Development 10.4, report ending 221450. The full replay verified PROVIA passthrough and byte-identical graded output against Java. The CL.NEG reference SHA-256 was 9e0f787e8a687c2c0d716e82e4bb61de7af9d1758c2cef061f614c4480c08dd3.
* Development 10.4, report ending 221529. With 156 MiB held inside the app, saves took 3011 and 1728 ms, then 1729 ms after recovery. All matched Java. This exercises app memory pressure and does not simulate every system low-memory event.
* The sustained and pressure checks preceded the final viewer preload. The final package was retested with quick replay and live review. Sub-2.5-second saves are not guaranteed on cold or memory-constrained runs.
* tests/check-entropy.py verified the bit writer against an independent single-bit implementation over 3200 streams, 32 offsets and 1024 capacity guards.

## Reproducing the tests

Use Windows PowerShell, Android Studio JBR, SDK 36 with build-tools 36.0.0, platform-tools and Zig 0.13. Set ECAM_ZIG to zig.exe and ECAM_KEYSTORE to the existing matching signing keystore before running ./build.ps1. A new key cannot update the installed app. Without Zig the build omits the native optimizations. Run the independent writer test with Python 3 from this folder.

The replay fixture /sdcard/ISPD/verify_16mp_auto.jpg remains on the camera. Photos, keystores and tools are excluded from this archive. Use the matching installed APK and specify the selected device serial. The benchmark opens the lab. Replay and pressure use the saved fixture. Sustained actively takes six shots and requires a clear lens. The v86 report prefix is retained for compatibility.

```powershell
python tests/check-entropy.py
./tests/benchmark.ps1 -Serial $serial -Replay -Quick
./tests/benchmark.ps1 -Serial $serial -Replay
./tests/benchmark.ps1 -Serial $serial -Pressure
./tests/benchmark.ps1 -Serial $serial -Sustained
```
