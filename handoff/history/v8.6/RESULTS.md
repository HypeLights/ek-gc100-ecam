# GC100 E-Cam 8.6 | Streaming JPEG results, 15 December 2026

Six consecutive fresh 4608×3456 Superfine+ DR400 electronic-shutter shots all finished under 2.5 seconds from save submission through publication and thumbnail completion. Every JPEG matched a separate quality-94 Java save of the same captured bytes. Cold starts under memory pressure remain slower.

These tests ran on the user's EK-GC100, API 16, with CL.NEG, weak grain, neutral tone, 1× gain and no ISO override. Tests use LabActivity and the production save code. They skip media scanning, time hash checks separately and measure preview availability at the bitmap callback, before the screen draws it. The app does not change exposure or capture settings for acceleration.

## Sustained shooting

The capture and serial save threads ran concurrently with the live preview active. The test capped outstanding saves at two and retained six compressed input JPEGs for later independent verification. Each frame was around 6.3 MB. Capture, preview restart and a 200 ms settling delay precede submission. The full sequence took 14.699 seconds from starting the test through the sixth save. Reference encoding and hashing ran after camera release.

| Shot | Queue ms | Preview ms from submission | Processing ms | Total ms from submission |
| --- | ---: | ---: | ---: | ---: |
| 1 | 6 | 438 | 2,232 | 2,238 |
| 2 | 388 | 812 | 2,088 | 2,476 |
| 3 | 206 | 566 | 2,265 | 2,471 |
| 4 | 117 | 517 | 2,175 | 2,292 |
| 5 | 216 | 636 | 2,007 | 2,223 |
| 6 | 0 | 408 | 2,001 | 2,001 |
| Median | 161.5 | 541.5 | 2,131.5 | 2,265 |

Preview processing alone took 360–432 ms. At most 388 ms was spent waiting in the save queue. The last shot had no wait. No fallback occurred. All six 16MP outputs and 640×480 sidecars passed their dimension checks. The first shot prepared the encoder and buffers during sensor readout in 1,178 ms.

## Comparisons

| Workload | First accelerated save | Warm save | Warm preview |
| --- | ---: | ---: | ---: |
| Previous build, fixed replay median | 3,881 ms | 3,040 ms | 734 ms |
| Streaming build, same replay median | 2,351 ms | 1,691 ms | 197 ms |
| Streaming build, separate fresh frame | 2,511 ms | 2,009 ms | 386 ms |

The three replay trials used the same saved frame, each in a new app process. The previous warm medians fell by 44.4% for save time and 73.2% for preview latency. New warm times were 1,653, 1,722 and 1,691 ms. First passes were 2,287, 2,570 and 2,351 ms. The two quick trials checked the fixed SHA-256 from the full reference trial. The first control-heavy fresh comparison missed 2.5 seconds by 11 ms after the idle cache had expired. The sustained test measured real overlapping capture and save work. The separate fresh-frame Java control took 9,679 ms, warm RenderScript took 6,912 ms and direct PROVIA took 726 ms. PROVIA preserved the capture and matched its serial preview pixel for pixel.

For the warm fresh frame, input setup took 35 ms, preview and sidecar setup 365 ms, streamed processing excluding measured writes 1,187 ms, writes and close 362 ms, publication overhead 2 ms and sidecar completion 58 ms. Worker decode, grade and compression run concurrently with joining and storage, so worker sums are not additive. The new bottlenecks are still decode, compression and storage variability. The timing target is not guaranteed for every image, cold start, queue length or device load.

## Controlled low-memory test

The lab held 156 MiB in E-Cam's own Dalvik heap, leaving 84 MiB of headroom before saving. The lab checks system memory while allocating and releases the reservation in a finally block. The test uses the fixed replay without lens activity. No OS settings were changed, and no system-wide exhaustion or forced process kill was attempted.

| State | Slots | Processing | Corner | Heap headroom after save |
| --- | ---: | ---: | ---: | ---: |
| Pressure, unprepared | 5 | 3,562 ms | 746 ms | 58 MiB |
| Pressure, warm | 5 | 1,767 ms | 282 ms | 58 MiB |
| Reservation released | 6 | 1,859 ms | 280 ms | 209 MiB |

All three files remained full resolution, matched each other and matched the independent Java reference. The half-resolution last-resort retry did not activate and was not forced. The first unprepared save exceeded the target. Normal memory headroom returned after release.

## Evidence and safety

- Final build reports in tests/ have the prefix v86_20261215- and a .txt.log companion. Sustained is 174450, pressure is 174623, fresh plus recipes is 174657, full replay is 174818 and quick replays are 174920 and 174940. Earlier logs include development experiments and superseded builds.
- The device verified the ARM encoder against a 468,625-byte platform calibration JPEG. Every accelerated same-frame comparison passed SHA-256. The randomized first-row test passed 216 recipe combinations. Full-frame device hashes cover CL.NEG weak grain. The host matched 12,690,432 recipe pixels and four EXIF/ISO examples. Four JPEG join tests passed including high-entropy noise.
- The APK was installed in place and its SHA-256 matched the installed package. Android minimum/target API 16, zip alignment, v1/v2/v3 signing and the v8.5 certificate were verified. The boot receiver, hardware bridge, ISP 0x0F block, rolling-shutter pulse, physical Xenon exception, original 8.5 source and keystore were preserved. Stock camera and BootCamera were enabled. No reboot was performed. The lab exited to Home with E-Cam's stopped flag clear.
- The final release SHA-256 is 86868CD138A093D023A89791BF78655D58B706B2CA9DFDC99509530AFE694EA6. See RESULTS-before-streaming.md for the previous release and README.md for test and build instructions.

