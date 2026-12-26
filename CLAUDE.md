# GC100 E-Cam engineering handoff

**Current app: E-Cam Studio 15.1** (`com.ecam.studio`, built by `tools/Build-Studio.ps1`, saves to `DCIM/ECamStudio`). It runs beside the original `com.ecam.gc100` 11.3 on the camera. On 23 December 2026 the user resumed device work, and Studio 12.4 was installed on 24 December and tested on the camera. Its Quick and Burst drives use timing-critical code in QuickBurst.java. Studio 15.0 added the touch shutter and a lasting focus point ([docs/v15.0.md](docs/v15.0.md)). Studio 15.1 joins panoramas from separate 16 MP photos led by dots, and replaced the settings. Read [docs/v15.1.md](docs/v15.1.md) before changing either, and run `python tests/check-stitch.py` after changing the joining. Read [docs/v12.2.md](docs/v12.2.md), [docs/v12.3.md](docs/v12.3.md) and [docs/v12.4.md](docs/v12.4.md) before changing the drives, and repeat the lab soak afterwards. Test at several zoom steps, because the sensor processor behaves differently from step 5 up. Check exposure as well as arrival, because a badly timed burst delivers a photo with three times too much light. Daylight is still untested. The Lab button in the installed 11.3 fires the damaged mechanical shutter once, so do not use it. The sections below describe the 11.3 migration and remain useful for architecture and safeguards.

**Continue from the root of codex/new-pc-handoff.** The app tree is the integrated v11.3 at f700090. The migration preserves the work without changing production code. Read [START-HERE.md](START-HERE.md) for restore, build and signing, and [the conversation](handoff/CONVERSATION.md) for the user's words and all three images. The user paused device work. The subsequent request was a PC migration. Do not deploy or run camera tests until the user resumes that work and confirms the device and lens are ready.

## Creative direction

The camera should feel effortless while composing, with clear expert controls when wanted. Keep the scene visible. Make changed settings and exceptions easy to spot. Minimize accidental edits, keep thumb targets stable, and give every adjustment a quick route back to Auto. The user named Fujifilm and Canon. E-Cam already had Q, INFO, an exposure scale and a film strip. Maintain the familiar interaction patterns.

The [Canon EOS R6 Mark II Quick Control manual](https://cam.start.canon/en/C012/manual/html/UG-01_Preparations_0130.html) informed direct setting access. [Canon shooting information](https://cam.start.canon/en/C012/manual/html/UG-04_Shooting-1_0470.html) and [Quick Control customization](https://cam.start.canon/en/C012/manual/html/UG-04_Shooting-1_0400.html) informed selectable displays. [Fujifilm X-T5 Screen Setting](https://app.fujifilm-dsc.com/en/manual/x-t5/menu_setup/screen_set-up/) and the [X-T5 Quick Menu](https://fujifilm-dsc.com/en/manual/x-t5/x-t5_manual_en_s_f.pdf#page=341) provided references for contrast, transparent menu backgrounds and compact setting grids.

## Which version is which

| Source | What it contains |
|---|---|
| v11.0, 6eb5633 | Preserved earlier release. See docs/v11.0.md. |
| main, f321ca9 at migration | v11.1 preview/color work, illustrated documentation and Digital Classics. |
| handoff/baseline-v11.2 | Snapshot when the UI effort started. Early AUTO, shutter priority, ISO lock and manual controls. |
| handoff/parallel-v11.2 | Later v11.2 with metering, complete shutter list, zoom settling and JPEG fixes. The original local checkout still had uncommitted files. The exported source and tests were compared with those files. |
| handoff/project-v11.3 | This conversation's alternative UI prototype. Amber overrides, film marker, battery and timer on the rail, compact exposure strip, tap for focus/WB, INFO hold or Q → Pro Guides for grid/histogram/meter/status. Built and signed with the secondary key. Never verified on hardware here. |
| claude/trusting-sagan-y349j4, f700090 | Latest combined v11.3. Earlier commits c3b8011, 7a28a92 and cf32b40 capture intermediate work. f700090 already brought the parallel v11.2 changes into Claude's UI. Use this integrated code at the migration branch root. |
| v11.2-handoff, 1ba4426 | Earlier archive merged into the migration branch. Missing ignored JPEGs, the v11.2 README, conversation and older project history were added during migration. |

**Do not apply either historical diff to the active app.** They were calculated against the earlier v11.2 baseline. The alternative UI and integrated v11.3 share a version number but differ in code, preferences, controls and signing history. Use individual ideas selectively. Earlier archive READMEs document their own eras. Preserve the original checkout when comparing them.

## Integrated v11.3 behavior

- INFO cycles Standard, Pro and Clean. In code the old constant names INFO_CLEAN, INFO_PRO and INFO_PURE still exist. Q → System → Pro display toggles grid, level, histogram, EV scale and center mark. The default includes all except the center mark. User choices persist in pro_guides. The prototype used a different bit mapping and the key guides.
- The exposure dock accepts taps. EV alone scrubs compensation. Hold shutter or ISO to return that value to Auto, hold the program to restore AUTO, hold EV to zero when allowed, and hold focal length to go wide. The focal action can move the lens. Some Q tiles and Pro shortcuts also support hold to reset. Settings changed from default are highlighted.
- At 16 MP with flash off, tap the aperture/program readout to switch between AUTO, Tv, ISO lock and M. Optical aperture remains wide open and varies with focal length. The adaptive shutter floor is a preference. The ISO ceiling takes priority. AUTO can allow a slower shutter and show ISO LIMIT. Manual locks both. H10K and H20K involve digital gain.
- The later work exposes 46 native speeds plus 1/4000 and 1/8000. Stored shutter selections migrate from tv_idx to tv_full_idx. Meter smoothing handles adjacent fluctuations, resets on significant light changes, zoom or stale readings and accounts for indoor shutter rounding. Preview brightness correction is separate from the saved exposure. Plausible sensor shutter times feed EXIF.
- Tap for focus, double tap to recenter and swipe up for film recipes. Half-press, full press, zoom rocker and review have independent behavior. Keep the existing paths for Eco-Idle, gallery, live film preview, rapid capture, double exposure, slit scan and video.

## Code map

All Java paths below live under src/main/java/com/ecam/gc100/.

| Area | Start reading here |
|---|---|
| Viewfinder and touch | MainActivity.java, especially buildUi, buildModernQDashboard, openTray, closeTray, attachTileReset, toggleGuide, applyInfoScreenLayout, updateDockTelemetry and dispatchKeyEvent |
| Guides and rendering | HudOverlayView.java, Horizon.java, LevelSensor.java and CameraGlView.java. Check syncPreviewFeed and syncLevelSensor on mode and lifecycle transitions. |
| Exposure | ExposurePlanner.java and MainActivity.selectProgram, configureAndStartPreview, capturePhoto and zoom readback |
| Hardware | SecCameraBridge.java, QuickBurst.java, IspLine.java, FrameClock.java, DrivePolicy.java, GyroSteadyTrigger.java and SecVideoRecorder.java |
| Boot and hardware keys | BootAndButtonReceiver.java, ShutterKeyService.java and LaunchGate.java |
| Panorama | AimGuide.java, TurnSensor.java, Stitch.java, Panorama.java, PanoramaJob.java, src/main/native/stitch.h. Stitch, Panorama and AimGuide have no Android calls, so the tests run them on a PC. |
| Settings and modes | SettingsPanel.java, MainActivity.buildSettings and openPanel. A new setting is a row that shows all its choices and says what the chosen one does. |
| Recipes and save path | FilmLooks.java, FilmCube.java, ImageProcessor.java, ParallelJpeg.java, StripGrader.java, JpegMetadata.java, src/main/rs/grade.rs and src/main/native/ |
| Playback and transfer | PlaybackPanel.java, PlaybackActivity.java, MediaIndex.java, WifiPhotoServer.java and QrCodeGen.java |
| Diagnostics | LabActivity.java, SpeedLab.java, SaveTrials.java and tests/. Some actions operate real hardware. |

## Non-negotiable hardware safeguards from the project

The Samsung Galaxy Camera EK-GC100 is a 2012 Exynos 4412 / Mali-400 device with Android 4.1.2, Samsung camera libraries, 1 GB RAM and 21× optical zoom. The shutter and aperture drive were reported damaged after a lens repair. Standard mechanical timing can overexpose the photo.

- Keep Samsung stock Camera and BootCamera enabled. Disabling them can prevent boot completion. Preserve zero root calls at boot, the existing launch gate and all hardware safety guards.
- Never write M-9MO ISP category 0x0F. Preserve the bridge guard and the electronic rolling-shutter pulse immediately before each 16 MP capture. The pulse must be read back from the ISP, because a write can report success without reaching it. The physical Xenon exception requires NIGHT mode and an actually raised flash. Flash starts OFF on cold launch.
- Keep API 16 support, v1 JAR signing, wide-open aperture handling, preview callback requirements of creative modes, memory fallbacks and quality-94/EXIF save behavior. The release build uses build.ps1. The old Gradle smoke harness in handoff/evidence/screens only allocated a bitmap on API 34.
- Read [historical hardware notes](handoff/history/v10.0/TECHNICAL.md) for context. Treat old deployment instructions, network addresses, performance claims and associated scripts as version-specific. Never blindly execute them.

## What is verified

A previous session reported v11.2 installed and tested indoors. Its final 52 mm equivalent test yielded 1/125 s, ISO 3200, F3.4. Preview mean brightness 131 versus saved thumbnail 126. Its recorded final state was 16 MP Auto, adaptive minimum, ISO 3200 ceiling, EV zero, flash off, lens retracted. This is historical evidence, not a current device reading. Daylight and flash still need independent validation.

On 23 December the integrated source passed all five offline Java suites and a full native build with the original signing identity. V1/V2/V3 verification passed. The non-signature APK entries matched the earlier integrated antigravity-key APK. See [build evidence](handoff/evidence/integrated-build.txt). This migration did not run the UI, access the camera, benchmark a shot or establish which APK is currently installed.

## Next session

1. Run the eight host tests from the root. Verify the signing identity and full native build as described in START-HERE.md. Check the actual branch and preserve any new user edits.
2. When device work is authorized, inspect 1184 × 720 usable landscape and 1280 × 720 physical display with a 96 px nav area. The archive's raw 720 × 1280 captures rotate 90 degrees counterclockwise for viewing. All three inline screenshots belong to v11.2. Obtain new integrated screenshots before drawing conclusions.
3. Check Standard, Pro, Clean, Q, System, timer, low battery, longest film/flash/WB strings, exposure warnings, all guides, video and the 16:9 crop. Watch for clipping, overlap, washed-out text in daylight and hidden controls.
4. Test panel dismissal without stray focus, EV-only drags, rapid close/reopen, long resets, Back, half-press and full-press, zoom settling, sleep/wake, review during save and return to shooting. Check histogram and level callbacks after mode switches, rotation and repeated capture.
5. Compare the alternative UI's rail and compact layout with the integrated UI. Keep any follow-up changes small enough to audit on hardware. Preserve shot quality, callback performance and shutter responsiveness.

## Other camera work to retain

The [desktop Digital Classics experiment](experiments/digital-classics/README.md) includes a measured Canon A80 profile. Original frames and generated viewers are in the encrypted reference archive. Separate exploratory ideas included physically inspired exposure-dependent film response, independent physical and virtual exposure, grain, halation, scanning, highlight predictions, custom profiles and historical compact-camera looks. These ideas were discussion only. JPEG processing already occurred in the camera, and unprocessed RAW access was not established. No new film engine was requested as part of the migration.

