# E-Cam on a new PC

**23 December 2026 · HypeLights/ek-gc100-ecam · Windows · Samsung EK-GC100**

Use **codex/new-pc-handoff**. The repository root contains the integrated v11.3 app, version code 113, package `com.ecam.gc100`. The default branch was still at v11.1 on the migration date. The [project brief](CLAUDE.md) explains what was built and where to resume. The [chat transcript](handoff/CONVERSATION.md) includes the original request and screenshots.

## 1. Get the working copy

Sign in to GitHub as an account with access to the private repository. In Windows PowerShell, with Git for Windows installed, run the following in a directory where you keep projects.

```powershell
git clone --branch codex/new-pc-handoff https://github.com/HypeLights/ek-gc100-ecam.git E-Cam
Set-Location E-Cam
git status --short --branch
git log -3 --oneline
```

For offline recovery, the transfer folder also contains an E-Cam.bundle with Git history. Use the following commands **instead of** the online clone, from the folder containing the bundle.

```powershell
git clone --branch codex/new-pc-handoff .\E-Cam.bundle E-Cam
Set-Location E-Cam
git remote set-url origin https://github.com/HypeLights/ek-gc100-ecam.git
```

Open this folder in Claude Code, Codex or your editor. Start at the root. The directories inside `handoff/` are historical copies. Avoid opening them as the active project. To continue on a separate branch, run `git switch -c codex/continue-camera-ui` after cloning.

## 2. Verify the code offline

The migration PC used Windows, Android Studio JBR (javac 21.0.10), Android SDK Platform 36, Build Tools 36.0.0 with llvm-rs-cc, and Zig 0.13.0. Production uses Java 8 source compatibility. The five host suites only need the JDK. Install Android Studio in its standard location or set JAVA_HOME to a JDK for the host checks.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\Check-ECam.ps1
```

Expect five passes covering film interpolation and grain, shutter launch handling, level orientation, 51,840 auto exposures plus priority/manual behavior and EXIF handling. No USB connection or camera is needed. The [recorded build output](handoff/evidence/integrated-build.txt) comes from the migration checkout.

## 3. Restore private files

Before retiring the old computer, copy both AES-256 ZIPs from `Claude-Handoff\Private-transfer` in the Samsung Camera App workspace. Save the random recovery code in a password manager or on a separate trusted medium. The code on the old PC is in `%LOCALAPPDATA%\E-Cam-Transfer-2026-12-23\Recovery-code.txt`. It is outside the workspace and will not come down with a Git clone. Do not assume a cloud provider has finished syncing.

| Archive | Contents | SHA-256 |
|---|---|---|
| E-Cam-signing.zip | Both original project signing stores and file hashes | `5869e598356d76f3a9aa0f10880b03db29cb8471ef0767dd2fcef347be96ba68` |
| E-Cam-private-reference.zip | 815 supporting files and a hash list | `547067f6debf7cbec799ffa6555d912ef4dae164411bb1bea7d8e5fd9e901f94` |

Use `Get-FileHash .\E-Cam-*.zip` in the transfer folder to check the copies. Use 7-Zip to open both archives and enter the recovery code when prompted. Extract the signing archive into `%USERPROFILE%\E-Cam-private` so the keys end up under `E-Cam-private\keys`. The reference ZIP can be extracted there separately. Keep that folder outside the Git checkout. Its old scripts, benchmarks and rescue tools are for reference. Review them before running anything.

The reference ZIP includes signed builds in APK/, the v11.2 audit files, earlier test outputs, historical v10 material including the recovery kit, camera reference images, Digital Classics input frames, profiles, generated comparisons and the A80 study. It includes some old copies of source code. Keep the root checkout authoritative. The recovery code protects archive contents. Filenames remain visible.

## 4. Build a compatible APK

In Android Studio's SDK Manager install SDK Platform 36, Build Tools 36.0.0 and Platform Tools. The build expects the SDK in `%LOCALAPPDATA%\Android\Sdk` and Android Studio JBR under `C:\Program Files\Android\Android Studio\jbr`. Install the Windows x86_64 distribution of **Zig 0.13.0** and adjust its path below. The script requires Zig for a full native build. The original build.ps1 can silently fall back to a slower platform path with a warning if Zig is missing. It can also generate a different key if the environment is unset. Use the checked wrapper first.

```powershell
$env:ECAM_KEYSTORE = "$HOME\E-Cam-private\keys\gc100-original.keystore"
$env:ECAM_ZIG = "C:\tools\zig-0.13.0\zig.exe"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\tools\Check-ECam.ps1 -Build
```

The wrapper checks the host tests, SDK paths, Zig version, signing certificate, Android 4.1 v1 signature, ARMv7 library, grade.bc and classes.dex. It leaves the camera alone. The outputs are `dist\GC100-ECam-v11.3.apk` and `releases\GC100-ECam-v11.3.apk`. The wrapper targets this exact version. Review the output filename after any future version bump.

| Key in private archive | Certificate SHA-256 | Meaning |
|---|---|---|
| gc100-original.keystore | `8a5c7ea51c6f95500443164b2232b8420c428cdf28500125b43de8c25c6e7ab3` | Matches the saved v11.2 APK, the v10 APK and the integrated v11.3 antigravity-key APK. Default for migration. |
| gc100-secondary.keystore | `f7e949d8be895b7a001cd097d6356ec4ff4947418b809994c0105e1c2557eb47` | Matches the local v11.1 APK and the earlier UI-only build. Use the wrapper’s -AllowSecondaryKey switch only if this is the intended identity. |

Both keys use the existing build script's debug signing configuration. Verify the installed app's actual signer before installing an update. If the signer differs, stop and find the matching build. Uninstalling can discard preferences. The previous APK filename alone is ambiguous. The two v11.3 source variants have the same package and version code.

The fresh integrated build was 275,305 bytes. Its unsigned entry contents matched the previous integrated camera-signed APK for every entry outside META-INF. See [per-file hashes](handoff/evidence/integrated-payload.sha256). Whole APK hashes can change across rebuilds. The 271,209-byte APK described by [the earlier smoke check](handoff/evidence/apk-summary.txt) is the separate UI prototype.

## 5. Resume deliberately

The original user asked to pause device work. The backup did not install, capture, flash, change settings or query the camera. v11.2 was confirmed on the hardware on 21 December. The present installed version is unknown. No v11.3 hardware validation was established during the migration. A fresh PC also needs its own device authorization. Don't reuse an old IP or assume the lens is clear.

The old tests/benchmark.ps1 explicitly selects a v11.2 APK. It can stop the app and take photographs. Review the version, signing key and device identity before any later device testing. Never run it as part of basic setup.

## Archive map

- [Current project overview](README.md) and [technical handoff for Claude](CLAUDE.md)
- [Original conversation and three screenshots](handoff/CONVERSATION.md), including raw portrait captures
- [Earlier changes](handoff/CHANGES.md), [UI diff](handoff/changes/ui-v11.3.diff), [metering diff](handoff/changes/parallel-v11.2.diff)
- [Early v11.2 baseline](handoff/baseline-v11.2), [later v11.2 with exposure notes](handoff/parallel-v11.2/README.md), [alternative UI draft](handoff/project-v11.3)
- [Nine earlier source snapshots and historical technical notes](handoff/history/README.md), [v11.0 timings](docs/v11.0.md) and [desktop experiments](experiments/digital-classics/README.md)

The repository intentionally omits signing stores, local credentials, personal camera rolls, raw device logs and vendor firmware dumps. The encrypted transfer supplements it. Installed SDKs, package caches, unrelated projects and the camera's SD card are outside this backup. Verify the restore before erasing the original PC.

