# GC100 E-Cam 10.5

Samsung EK-GC100, installed and tested 16 December 2026. The package com.ecam.gc100 has version code 105, API 16 and v1 signing. SHA-256 of the signed APK and the copy retrieved from the camera

`21217ca2a972e138b95f8d4f3d421b949f987bbec2ebc2bccf90d49cedc7a23c`

## Operation

With DEFAULT CAM active, press the shutter from Home. The focus detent can launch E-Cam immediately. Full press works as a fallback. That squeeze is reserved for opening the viewfinder. A subsequent press takes a photo. The same path exits a previously open E-Cam review or settings tray. During Android's delay after Home, a short Opening E-Cam message acknowledges the request. Additional requests merge while waiting for the app window. There is a 6.5 second expiry in case Android never opens it.

When Samsung's rear camera announces startup and its activity is resumed, E-Cam requests the foreground. Samsung pauses normally. The camera worker waits for the Samsung ready and camera-in-use signals to clear before touching the sensor. If ownership has not cleared after 4.5 seconds it fails closed. Back after this handoff goes to Home to prevent a launch loop. Other Samsung modes that send the same rear-camera signal may also hand off. Only the stock photo launcher was tested. Restore the stock button with DEFAULT CAM to opt out of this routing. Auto-open at boot is a separate preference.

## Verified results

All ECamLaunch times start at the app's launch request. First live frame includes camera startup. A queued activity is distinct from a ready preview.

* tests/settled.log. A targeted Samsung retry broadcast after seven seconds on Home delivered the intent in 25 ms. The warm activity resumed in 36 ms and the first live frame arrived at 2394 ms.
* tests/burst.log. Immediately after Home, three targeted retry broadcasts produced one camera open. Feedback was requested in 145 ms and was visible in a screen capture. The live frame arrived at 6019 ms. The next two launches used the physical focus detent. Feedback was requested in 127 and 126 ms. Android held the intents for 3999 and 3384 ms. First live frames arrived at 6353 and 5769 ms. Repeated pressing cannot shorten the system delay.
* tests/stock-final.log and tests/back.log. Samsung Camera resumed at 21:49:08.090. The E-Cam handoff began 600 ms later. E-Cam resumed 566 ms after the request, opened the sensor at 1792 ms and drew a live frame at 4105 ms. Back returned to Home with the camera released. No force stop of Samsung or ownership error occurred.
* tests/home.log, home2.log and stock.log are earlier development runs. The first physical launch took 3629 ms. The second run showed repeated Home presses restarting the opening camera, which led to the pending-request fix. The initial Samsung handoff also passed.
* tests/LaunchGateTest.java passed detent, release, repeat, subsequent capture, queued launch and all 16 handoff state checks. No reboot or simulated low-memory test was performed for this launch update.

## Safety and build

Stock Camera and BootCamera remain enabled. The Samsung button receiver was already disabled and was left that way. No firmware or system settings were changed during deployment. Boot and package-replaced handlers do not run su. The shutter listener reads only the dedicated gpio-keys node and checks its name. On this camera it was already readable. After a reboot, if direct access is unavailable, leaving a focused E-Cam window can request the existing root privilege to read gpio-keys without changing device permissions. That fallback was not exercised. Open E-Cam manually once and return Home if needed after reboot.

The packaged native image library was byte-identical to 10.4. Capture settings, rolling shutter pulse, physical NIGHT Xenon exception, film grading and JPEG quality remain unchanged. No images, signing keys or SDK tools are included.

Build on Windows with Android Studio JBR, Android SDK 36 and build-tools 36.0.0. Set ECAM_KEYSTORE to the existing matching keystore and ECAM_ZIG to Zig 0.13 before running ./build.ps1. The launch tests require only a JDK. From the project directory run

```powershell
javac -d build/test-classes src/main/java/com/ecam/gc100/LaunchGate.java tests/LaunchGateTest.java
java -cp build/test-classes com.ecam.gc100.LaunchGateTest
```

For hands-on validation, leave the lens clear. Check Home after a few seconds, immediately after returning Home, and after launching Samsung Camera. Check ECamLaunch in logcat. The older benchmark script is for image processing and can operate the camera. It is not required for launch testing.
