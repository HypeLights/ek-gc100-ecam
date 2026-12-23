# Studio can coexist with com.ecam.gc100. Run with -CreateKey only for first setup.
[CmdletBinding()]
param([switch]$CreateKey)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$keys=Join-Path $HOME 'E-Cam-private\keys'
$ks=Join-Path $keys 'studio.keystore'
$secret=Join-Path $keys 'studio-pass.dpapi'
$bin='C:\Program Files\Android\Android Studio\jbr\bin'
$previous=$env:ECAM_KEYSTORE
$oldSdk=$env:ECAM_SDK
$oldZig=$env:ECAM_ZIG
try {
    if (!$env:ECAM_SDK -and (Test-Path "$root\build\toolchain\sdk")) {
        $env:ECAM_SDK="$root\build\toolchain\sdk"
    }
    if (!$env:ECAM_ZIG) {
        $env:ECAM_ZIG="$root\build\toolchain\zig-extracted\zig-windows-x86_64-0.13.0\zig.exe"
    }
    if (!(Test-Path $env:ECAM_ZIG) -or (& $env:ECAM_ZIG version) -ne '0.13.0') { throw 'Set ECAM_ZIG to Zig 0.13.0.' }
    if ($CreateKey) {
        if ((Test-Path $ks) -or (Test-Path $secret)) { throw 'Refusing to overwrite an existing Studio identity.' }
        New-Item -ItemType Directory -Force $keys | Out-Null
        $random=New-Object byte[] 32
        [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($random)
        $env:ECAM_STUDIO_PASS=[Convert]::ToBase64String($random)
        ConvertTo-SecureString $env:ECAM_STUDIO_PASS -AsPlainText -Force | ConvertFrom-SecureString | Set-Content $secret
        & "$bin\keytool.exe" -genkeypair -keystore $ks -alias studio -keyalg RSA -keysize 3072 -sigalg SHA256withRSA -validity 10000 -dname 'CN=E-Cam Studio' -storepass:env ECAM_STUDIO_PASS -keypass:env ECAM_STUDIO_PASS
        if ($LASTEXITCODE -ne 0) { throw 'Studio key generation failed' }
    } else {
        $protected=Get-Content $secret | ConvertTo-SecureString
        $env:ECAM_STUDIO_PASS=[System.Net.NetworkCredential]::new('studio',$protected).Password
    }
    $env:ECAM_KEYSTORE=$ks
    & "$root\tools\Check-ECam.ps1"
    & "$root\build.ps1" -Studio
    $apk="$root\dist\ECam-Studio-v12.2.apk"
    $entries=& "$bin\jar.exe" tf $apk
    $required=@('lib/armeabi-v7a/libecam.so','res/raw/grade.bc','classes.dex',
        'assets/fonts/AtkinsonHyperlegible-Regular.ttf','assets/fonts/AtkinsonHyperlegible-Bold.ttf','assets/fonts/OFL.txt')
    if (Test-Path -LiteralPath "$HOME\E-Cam-private\fonts\Gotham-Medium.otf" -PathType Leaf) {
        $required+='assets/fonts/Gotham-Medium.otf'
    }
    foreach ($entry in $required) {
        if ($entries -notcontains $entry) { throw "Missing $entry" }
    }
    Get-FileHash $apk
} finally {
    $env:ECAM_STUDIO_PASS=$null
    $env:ECAM_KEYSTORE=$previous
    $env:ECAM_SDK=$oldSdk
    $env:ECAM_ZIG=$oldZig
}
