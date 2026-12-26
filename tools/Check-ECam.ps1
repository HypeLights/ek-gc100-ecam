# Run from a clean Git checkout. No ADB or camera access.
[CmdletBinding()]
param([switch]$Build, [switch]$AllowSecondaryKey)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$javaHome = 'C:\Program Files\Android\Android Studio\jbr'
if (!(Test-Path "$javaHome\bin\javac.exe")) { $javaHome = $env:JAVA_HOME }
if (!$javaHome -or !(Test-Path "$javaHome\bin\javac.exe")) { throw 'Install the Android Studio JBR or set JAVA_HOME to a JDK.' }
$env:JAVA_HOME = $javaHome
$env:Path = "$javaHome\bin;$env:Path"
function Invoke-CheckedProcess {
    param([string]$Program, [string[]]$Arguments)
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}
Push-Location -LiteralPath $root
try {
    $out = Join-Path $root 'build\host-check'
    New-Item -ItemType Directory -Path $out -Force | Out-Null
    $suites = 'FilmCube','LaunchGate','Horizon','ExposurePlanner','JpegMetadata','DrivePolicy','FrameClock','RestBias','FinderTools','AimGuide'
    $sources = foreach ($name in $suites) {
        "src/main/java/com/ecam/gc100/$name.java"
        "tests/$($name)Test.java"
    }
    $sources += 'src/main/java/com/ecam/gc100/Stitch.java' # AimGuide turns the same way as the joining.
    Invoke-CheckedProcess 'javac.exe' (@('-encoding','UTF-8','-d',$out) + $sources)
    foreach ($name in $suites) {
        Invoke-CheckedProcess 'java.exe' @('-cp',$out,"com.ecam.gc100.$($name)Test")
    }
    Write-Host "$($suites.Count) host suites passed."
    if (!$Build) { return }
    $sdk = "$env:LOCALAPPDATA\Android\Sdk"
    if ($env:ECAM_SDK) { $sdk = $env:ECAM_SDK }
    $bt = "$sdk\build-tools\36.0.0"
    foreach ($file in @("$sdk\platforms\android-36\android.jar","$bt\llvm-rs-cc.exe","$bt\apksigner.bat","$bt\d8.bat","$bt\aapt2.exe","$bt\zipalign.exe",'C:\Program Files\Android\Android Studio\jbr\bin\javac.exe')) {
        if (!(Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing $file" }
    }
    foreach ($variable in 'ECAM_KEYSTORE','ECAM_ZIG') {
        $value = [Environment]::GetEnvironmentVariable($variable)
        if (!$value -or !(Test-Path -LiteralPath $value -PathType Leaf)) { throw "Set $variable to a file. See START-HERE.md." }
    }
    $version = & $env:ECAM_ZIG version
    if ($LASTEXITCODE -ne 0 -or $version -ne '0.13.0') { throw "Expected Zig 0.13.0, found $version" }
    $expected = '8a5c7ea51c6f95500443164b2232b8420c428cdf28500125b43de8c25c6e7ab3'
    if ($AllowSecondaryKey) { $expected = 'f7e949d8be895b7a001cd097d6356ec4ff4947418b809994c0105e1c2557eb47' }
    $cert = & keytool.exe '-J-Duser.language=en' -list -v -alias androiddebugkey -keystore $env:ECAM_KEYSTORE -storepass android
    if ($LASTEXITCODE -ne 0 -or (($cert -join '') -replace ':','') -notmatch $expected) { throw 'Wrong signing certificate. See START-HERE.md.' }
    & "$root\build.ps1"
    $apk = Join-Path $root 'dist\GC100-ECam-v12.0.apk'
    $details = & "$bt\apksigner.bat" verify --verbose --min-sdk-version 16 --print-certs $apk
    if ($LASTEXITCODE -ne 0 -or !($details -match 'v1 scheme.*true') -or !($details -match $expected)) { throw 'Signature check failed.' }
    $entries = & jar.exe tf $apk
    foreach ($item in 'lib/armeabi-v7a/libecam.so','res/raw/grade.bc','classes.dex') {
        if ($entries -notcontains $item) { throw "APK missing $item" }
    }
    Write-Host "Verified API 16 v1 signature, certificate and ARMv7/RenderScript payload. Signer $expected"
    Get-FileHash -LiteralPath $apk -Algorithm SHA256 | Format-List
} finally { Pop-Location }

