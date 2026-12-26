# Run after tools/Build-Studio.ps1. Only the test APK uses this manifest.
$ErrorActionPreference='Stop'
$root=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$bin='C:\Program Files\Android\Android Studio\jbr\bin'
$sdk=if ($env:ECAM_SDK) { $env:ECAM_SDK } else { "$root\build\toolchain\sdk" }
$android="$sdk\platforms\android-36\android.jar"
$bt="$sdk\build-tools\36.0.0"
$build="$root\build\savebench"
$apk="$build\SaveBench.apk"
$keys="$HOME\E-Cam-private\keys"
$oldJava=$env:JAVA_HOME
$oldPass=$env:ECAM_STUDIO_PASS
try {
    $env:JAVA_HOME=Split-Path -Parent $bin
    New-Item -ItemType Directory -Force $build | Out-Null
    & "$bin\javac.exe" --release 8 -cp "$android;$root\build\classes" -d $build "$PSScriptRoot\SaveBench.java" "$PSScriptRoot\PanoramaBench.java" "$PSScriptRoot\PanoramaDrive.java"
    if ($LASTEXITCODE) { throw 'javac failed' }
    & "$bt\d8.bat" --min-api 16 --lib $android --output $build (Get-ChildItem "$build\com\ecam\gc100\*.class" | ForEach-Object FullName)
    if ($LASTEXITCODE) { throw 'D8 failed' }
    & "$bt\aapt2.exe" link --manifest "$PSScriptRoot\AndroidManifest.xml" -I $android -o $apk
    if ($LASTEXITCODE) { throw 'Manifest packaging failed' }
    & "$bin\jar.exe" uf $apk -C $build classes.dex
    if ($LASTEXITCODE) { throw 'APK packaging failed' }
    $protected=Get-Content "$keys\studio-pass.dpapi" | ConvertTo-SecureString
    $env:ECAM_STUDIO_PASS=[System.Net.NetworkCredential]::new('studio',$protected).Password
    & "$bt\apksigner.bat" sign --ks "$keys\studio.keystore" --ks-pass env:ECAM_STUDIO_PASS --key-pass env:ECAM_STUDIO_PASS --min-sdk-version 16 $apk
    if ($LASTEXITCODE) { throw 'Signing failed' }
    & "$bt\apksigner.bat" verify --min-sdk-version 16 $apk
    if ($LASTEXITCODE) { throw 'Signature verification failed' }
    Get-FileHash $apk
} finally {
    $env:JAVA_HOME=$oldJava
    $env:ECAM_STUDIO_PASS=$oldPass
}
