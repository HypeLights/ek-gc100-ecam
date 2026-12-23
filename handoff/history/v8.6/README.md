# GC100 E-Cam 8.6 | Parallel JPEG test build

The signed APK is in releases/GC100-ECam-v8.6.apk. See RESULTS.md for measured speed, tradeoffs, release hash and remaining work. This copy uses the same package, version code 86 and signing certificate as the previous 8.6 build. The original 8.5 project and key are separate.

## On-camera validation

Finish pending saves before running the script. It stops E-Cam and starts LabActivity. Specify the exact EK-GC100 serial from ADB. Use -Install to replace the app in place. The script checks the model before installation. No root commands or stock-camera setting changes are needed.

~~~powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices -l
# Use an existing rolling-shutter test frame. Leave -Install out for subsequent runs.
.\tests\benchmark.ps1 -Serial SERIAL -Install -Replay -Recipes
# For one fresh electronic-shutter frame, first ensure the lens is clear.
.\tests\benchmark.ps1 -Serial SERIAL
~~~

For the stress tests the script verifies the installed APK matches the local release, or installs it if requested. The sustained test takes six real photos. Keep the lens clear and the camera stationary throughout. The memory test uses a saved frame with no camera access. Do not start another run until verification finishes.

~~~powershell
.\tests\benchmark.ps1 -Serial SERIAL -Sustained
.\tests\benchmark.ps1 -Serial SERIAL -Pressure
python tests/summarize.py --stress tests/v86_20261215-174450.txt tests/v86_20261215-174623.txt
~~~

Replay reads only /sdcard/ISPD/verify_16mp_auto.jpg and does not open the camera. Use this build for replay. Earlier versions ignore the replay extra. Without -Install the script compares the installed APK to the local release before replay. -Recipes additionally checks the native kernel against Java on a randomized 4608-pixel row for 216 combinations of simulation, grain, tone and gain.

Reports are saved to tests/v86_TIMESTAMP.txt with a .txt.log timing file. The device report is /sdcard/v86_report.txt. The app removes temporary comparison images and sidecars. It checks full dimensions, sidecar dimensions, direct-save bytes, preview equality for PROVIA and SHA-256 equality to Java for every graded file. Pass 0 is PROVIA, 1 is Java, 2 and 3 use the previous RenderScript pipeline, and 4 and 5 request the new pipeline. Confirm both final log lines say "save tiles". Auto can fall back. The benchmark excludes media scanning, hashing, and sensor capture from the save total. Compare total, which includes any separately decoded corner preview. The cornerAt field is a callback timestamp, not display latency.

~~~powershell
python tests/summarize.py tests/v86_20261215-174657.txt
~~~

## Build and host tests

Use Windows PowerShell, Android Studio JBR, SDK 36 with build tools 36.0.0 including llvm-rs-cc, and the original keystore. Always set ECAM_KEYSTORE. The original build script can generate an incompatible new key when the variable is omitted. No Gradle is used. The ARMv7 accelerator uses Zig 0.13.0 as a standalone C cross-compiler. Either point ECAM_ZIG to zig.exe or install it into the ignored project build folder below. Without Zig, build.ps1 warns and builds a platform-codec-only APK.

~~~powershell
$original = "$HOME\.gemini\antigravity\scratch\ek-gc100-ecam"
$env:ECAM_KEYSTORE = "$original\debug.keystore"
$env:PATH = "C:\Program Files\Android\Android Studio\jbr\bin;$env:PATH"
python -m pip install --target build/toolchain ziglang==0.13.0
.\build.ps1
# Tests need Python 3.9+, Pillow, JDK and Node. The strip test uses the local Zig installation.
python tests/host_test.py "$original\analysis"
python tests/strips_test.py "$original\analysis\verify_16mp_auto.jpg" "$original\analysis\verify_16mp_1_250.jpg"
~~~

The host tests check recipe math, EXIF parsing, ISO overrides and JPEG splicing. The second test compiles the C joiner to WebAssembly and compares complete JPEGs using Pillow, including a noise stress test. The on-device tests exercise the actual Android codec, native ARM binary and Dalvik runtime.

## Save path

- The decoder checks for GC100 4608�3456 baseline 4:2:2, a restart interval of four and a complete marker sequence. Four workers decode at restart boundaries. Graded shots get a 288�216 preview derived from four 1/8-scale sections. PROVIA uses its original 576�432 RGB565 preview dimensions.
- The full-resolution pipeline streams 24 strips of 144 rows through a ring of private mutable bitmaps. Each worker decodes, grades and encodes in the same bitmap. Six slots overlap work with ordered writing. The app drops idle slots after 15 seconds and releases cached slots on memory trim. The pool shrinks to five or two slots on a constrained heap. Insufficient memory, a mismatched input layout or a failed strip can use the platform path.
- After a graded 16MP shutter request with flash off, the serial save executor can prepare buffers and verify the encoder during sensor readout. The test strip combines high-frequency noise, flat values and ramps. For a cold save without preparation the first real strip supplies the check. The accelerated encoder must match Android Bitmap.compress at quality 94 byte for byte, including predictor state. A mismatch retains Android compression. No lower-quality shortcut is used.
- The ARMv7 NEON encoder uses the device JPEG header, integer 8-bit RGB conversion, 4:2:0 downsampling, scaled fast cosine transform, exact integer quantization and baseline Huffman coding. The joiner fixes the first three component predictors at each boundary, carries incomplete bytes and restores byte stuffing. Graded strips also supply the 640�480 sidecar.
- The dedicated vector CL.NEG kernel preserves signed Q8 rounding and the original grain sequence. Night push and the remaining simulations use the shared grade.rs kernel. Every photo checks the first full row against Java. The EXIF splice and ISO patch, same-directory publication, Java and RenderScript paths, half-size OOM retry and original-JPEG last resort remain available.
- No changes were made to the boot receiver, hardware bridge, exposure code, Xenon controls or rolling-shutter pulse. No Gradle, system modification or root access is needed for testing.
- The JNI header comes from AOSP libnativehelper/include_jni/jni.h under Apache 2.0. Link-time AndroidBitmap declarations target public NDK functions in libjnigraphics.so. Only libecam.so ships in the APK. This optional native path is built specifically for the EK-GC100 ARMv7 Cortex-A9 with NEON.

## Reading the logs

For streamed saves, decode is header validation and setup, preview includes the sampled decode and corner grade, and stream covers overlapping full-size decode, grade, encode, sidecar scaling and join excluding the measured underlying file writes and close. Worker sums overlap and cannot be added to wall time. Check for native=true and save tiles. The benchmark separately verifies full-file SHA-256 against Java. The optional -Replay -Quick smoke test checks two outputs against a pinned digest from the original fixed replay image, so it only applies to that exact input.
