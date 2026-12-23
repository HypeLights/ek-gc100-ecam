param([switch]$Studio)
$ErrorActionPreference = "Stop"

$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
if ($env:ECAM_SDK) { $sdk = $env:ECAM_SDK }
$bt = "$sdk\build-tools\36.0.0"
$androidJar = "$sdk\platforms\android-36\android.jar"
$jbrHome = "C:\Program Files\Android\Android Studio\jbr"
$jbr = "$jbrHome\bin"
$env:JAVA_HOME = $jbrHome
$env:PATH = "$jbr;$env:PATH"

$buildDir = "$proj\build"
$classesDir = "$buildDir\classes"
$dexDir = "$buildDir\dex"
$distDir = "$proj\dist"

if (Test-Path $classesDir) { Remove-Item -Recurse -Force $classesDir }
if (Test-Path $dexDir) { Remove-Item -Recurse -Force $dexDir }
New-Item -ItemType Directory -Force -Path $classesDir, $dexDir, $distDir | Out-Null

$manifest = "$proj\src\main\AndroidManifest.xml"
$name = 'GC100-ECam-v12.0'
$pass = 'pass:android'
if ($Studio) {
    $manifest = "$proj\src\studio\AndroidManifest.xml"
    $name = 'ECam-Studio-v12.1'
    $pass = 'env:ECAM_STUDIO_PASS'
    if (!$env:ECAM_KEYSTORE -or !$env:ECAM_STUDIO_PASS) { throw 'Use tools\Build-Studio.ps1 with the Studio key.' }
}

# 1. Create debug keystore once (SHA256withRSA for API 16 compatibility)
$ks = "$proj\debug.keystore"
if ($env:ECAM_KEYSTORE) {
    $ks = $env:ECAM_KEYSTORE
    if (!(Test-Path -LiteralPath $ks)) { throw "Missing ECAM_KEYSTORE" }
}
if (!(Test-Path $ks)) {
    & "$jbr\keytool.exe" -genkeypair -v -keystore $ks -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 10000 -dname "CN=GC100,O=ECam,C=US"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

# Compile API 16 RenderScript with the SDK, keeping generated files out of src.
$rsGen = "$buildDir\generated"
$raw = "$buildDir\rsres\raw"
New-Item -ItemType Directory -Force -Path $rsGen, $raw | Out-Null
& "$bt\llvm-rs-cc.exe" -I "$bt\renderscript\include" -I "$bt\renderscript\clang-include" -target-api 16 -o $raw -java-reflection-path-base $rsGen "$proj\src\main\rs\grade.rs"
if ($LASTEXITCODE -ne 0) { throw "RenderScript failed" }
$rsZip = "$buildDir\rs.zip"
& "$bt\aapt2.exe" compile --dir "$buildDir\rsres" -o $rsZip
if ($LASTEXITCODE -ne 0) { throw "RenderScript resources failed" }

# 2. Compile resources (custom launcher icon, etc.) and link manifest into base APK
$resZip = "$buildDir\res.zip"
if (Test-Path $resZip) { Remove-Item -Force $resZip }
$baseApk = "$buildDir\base.apk"
if (Test-Path "$proj\src\main\res") {
    & "$bt\aapt2.exe" compile --dir "$proj\src\main\res" -o $resZip
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }
    & "$bt\aapt2.exe" link `
        -I $androidJar `
        --manifest $manifest `
        --min-sdk-version 16 `
        --target-sdk-version 16 `
        -o $baseApk `
        $resZip $rsZip
} else {
    & "$bt\aapt2.exe" link `
        -I $androidJar `
        --manifest $manifest `
        --min-sdk-version 16 `
        --target-sdk-version 16 `
        -o $baseApk $rsZip
}
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# 3. Compile Java sources targeting Java 8 bytecode (no post-API-16 calls)
$javaFiles = Get-ChildItem -Path "$proj\src\main\java", $rsGen -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& "$jbr\javac.exe" -source 1.8 -target 1.8 -encoding UTF-8 -Xlint:-options -classpath $androidJar -d $classesDir $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

# 4. Pack classes into a single jar (avoids Windows cmd.exe 8191-char limit in d8.bat) and dex with min-api 16
$classesJar = "$buildDir\classes.jar"
if (Test-Path $classesJar) { Remove-Item -Force $classesJar }
& "$jbr\jar.exe" cfM $classesJar -C $classesDir .
if ($LASTEXITCODE -ne 0) { throw "jar cfM failed" }

& "$bt\d8.bat" --min-api 16 --lib $androidJar --output $dexDir $classesJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

# 5. Use jar for nested asset paths. This Windows aapt2 emits backslashes.
& "$jbr\jar.exe" ufM $baseApk -C $dexDir classes.dex -C "$proj\src\main" assets
if ($LASTEXITCODE -ne 0) { throw "jar ufM failed" }

# Optional personal font for local Studio builds. Package only the named file.
$gotham = "$HOME\E-Cam-private\fonts\Gotham-Medium.otf"
if ($Studio -and (Test-Path -LiteralPath $gotham -PathType Leaf)) {
    $local = "$buildDir\local-assets"
    New-Item -ItemType Directory -Force -Path "$local\assets\fonts" | Out-Null
    Copy-Item -LiteralPath $gotham -Destination "$local\assets\fonts" -Force
    & "$jbr\jar.exe" ufM $baseApk -C $local assets/fonts/Gotham-Medium.otf
    if ($LASTEXITCODE -ne 0) { throw "Studio font packaging failed" }
}

# Optional API 16 ARMv7 strip accelerator. No platform-private libraries.
$zig = "$buildDir\toolchain\ziglang\zig.exe"
if ($env:ECAM_ZIG) { $zig = $env:ECAM_ZIG }
elseif (!(Test-Path -LiteralPath $zig)) {
    $sibling = Join-Path (Split-Path -Parent $proj) 'ek-gc100-ecam\build\toolchain\ziglang\zig.exe'
    if (Test-Path -LiteralPath $sibling) { $zig = $sibling }
}
if (Test-Path -LiteralPath $zig) {
    $native = "$buildDir\native\lib\armeabi-v7a"
    New-Item -ItemType Directory -Force -Path $native | Out-Null
    # Resolve public AndroidBitmap imports without bundling any system library.
    & $zig cc -target arm-linux-android -mcpu=cortex_a9 -mfloat-abi=softfp -O2 -ffreestanding -fPIC `
        -nostdlib -shared -DIMPORT_STUB '-Wl,-soname,libjnigraphics.so' `
        "$proj\src\main\native\bitmap_api.c" -o "$buildDir\libjnigraphics.so"
    if ($LASTEXITCODE -ne 0) { throw "AndroidBitmap imports failed" }
    & $zig cc -target arm-linux-android -mcpu=cortex_a9 -O3 -ffreestanding -fPIC -nostdlib -shared `
        -mfloat-abi=softfp -mfpu=neon -fno-vectorize -fno-slp-vectorize -fno-stack-protector -s `
        '-Wl,--hash-style=sysv' '-Wl,-soname,libecam.so' '-Wl,-z,defs' `
        "-Wl,--version-script=$proj\src\main\native\exports.map" `
        "$proj\src\main\native\strips.c" "$buildDir\libjnigraphics.so" -o "$native\libecam.so"
    if ($LASTEXITCODE -ne 0) { throw "ARMv7 compilation failed" }
    & "$jbr\jar.exe" ufM $baseApk -C "$buildDir\native" lib/armeabi-v7a/libecam.so
    if ($LASTEXITCODE -ne 0) { throw "Native packaging failed" }
} else { Write-Warning "No Zig compiler. Building with platform JPEG only." }

# 6. Zipalign
$alignedApk = "$buildDir\aligned.apk"
& "$bt\zipalign.exe" -f -p 4 $baseApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# 7. Sign with v1 (required for Android 4.1.2) + v2
$releasesDir = "$proj\releases"
New-Item -ItemType Directory -Force -Path $releasesDir | Out-Null
$outApk = "$distDir\$name.apk"
$relApk = "$releasesDir\$name.apk"
& "$bt\apksigner.bat" sign `
    --ks $ks `
    --ks-pass $pass `
    --key-pass $pass `
    --min-sdk-version 16 `
    --v1-signing-enabled true `
    --v2-signing-enabled true `
    --out $outApk `
    $alignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

# 8. Verify APK signature for API 16 and update releases/
& "$bt\apksigner.bat" verify --verbose --min-sdk-version 16 $outApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }
Copy-Item -Force $outApk $relApk

$size = (Get-Item $outApk).Length
Write-Host "SUCCESS: Built $outApk & $relApk ($size bytes)"
