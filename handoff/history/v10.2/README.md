# GC100 E-Cam 10.2 | One-tap photo review

Installed and tested on the EK-GC100 on 15 December 2026. Based on the device's v10.1 build. The signed release matched the installed APK by SHA-256.

## How to use it

Tap the corner thumbnail once in Photo mode. The photo appears while the lens retracts. The gallery loads controls, detail and other files in the background. There is no separate long-press action. If you tap during capture, OPENING indicates that the viewer is waiting for the new photo. Back can cancel the queued request. Other capture modes retain their existing gallery behavior.

Tap SHOOT to return. The photo stays visible under an Opening camera message until the viewfinder draws a new frame. If you return during retraction, the normal camera release finishes before the app reopens the camera. The lens still takes time to extend. Back also returns to shooting after leaving any zoom, grid, hidden HUD or editing state.

## Hardware measurements

| Photo ready at tap | First photo draw | Viewer with controls | Camera release completed |
| --- | ---: | ---: | ---: |
| First trial | 17 ms | 205 ms | 1,229 ms |
| Quick Back test | 19 ms | 159 ms | 1,218 ms |
| After background and resume | 19 ms | 150 ms | 1,208 ms |

All measurements above start at the click handler. The app began camera release 2 ms into each tap. The draw times measure the first preview and controls in the app. Higher detail arrives later. These logs measure software callbacks and camera service release, without a separate measurement of the display or motor. The Android camera service reported no client while browsing, including after Home and resume.

Returning after release took 1,488 and 1,519 ms to a fresh rendered frame. In the quick Back test, the app queued the reopen for 626 ms while release finished. The first new frame arrived 2,113 ms after Back.

One fresh PROVIA shot saved at 4608 x 3456. JPEG delivery took 2,142 ms after capture dispatch. The corner bitmap was ready at 2,483 ms. An early tap waited 1,772 ms total, including the remaining capture time. First draw followed preview availability by 10 ms while file saving and release were both in progress. The save finished 447 ms after JPEG arrival. See tests/live-review.log.

## Scope and build

The capture method, JPEG processing, film recipes, native encoder, boot code, camera bridge and ISP protections are unchanged from 10.1. The new code schedules normal camera release on the existing serial camera executor and waits for a new GL frame on return. The Samsung camera and BootCamera were enabled when checked. The API 16 target, certificate and v1 signing were preserved. The 10.1 six-shot and memory tests were not repeated for this UI change.

Windows builds use Android Studio JBR, SDK 36, build-tools 36.0.0, Zig 0.13 and build.ps1. Set ECAM_KEYSTORE to the existing matching key and ECAM_ZIG to zig.exe for the accelerated build. The package excludes the signing key, test photos, screenshots and toolchain. The lab test script retains its v86 report identifiers for compatibility.

APK SHA-256 `c7b7276f66264fd102eb70ec12138cd4bd1df5ab28c2e9e50e2c1ea531cb4548`
