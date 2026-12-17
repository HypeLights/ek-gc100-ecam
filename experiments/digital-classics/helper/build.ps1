$ErrorActionPreference="Stop"
if (-not $env:ECAM_KEYSTORE -or !(Test-Path -LiteralPath $env:ECAM_KEYSTORE)) { throw "Set ECAM_KEYSTORE to a local debug keystore" }
New-Item -ItemType Directory -Force build/classes,build/dex | Out-Null
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"; $sdk="$env:LOCALAPPDATA\Android\Sdk"; $bt="$sdk\build-tools\36.0.0"; $jar="$sdk\platforms\android-36\android.jar"; 
function Check-Step {if($LASTEXITCODE){throw "Tool failed $LASTEXITCODE"}}
& "$bt\aapt2.exe" link -o build/trial.apk -I $jar --manifest helper/AndroidManifest.xml
Check-Step
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -classpath $jar -d build/classes helper/Trial.java helper/SecCameraBridge.java
Check-Step
& "$env:JAVA_HOME\bin\jar.exe" cfM build/classes.jar -C build/classes .
Check-Step
& "$bt\d8.bat" --min-api 16 --lib $jar --output build/dex build/classes.jar
Check-Step
& "$env:JAVA_HOME\bin\jar.exe" ufM build/trial.apk -C build/dex classes.dex
Check-Step
& "$bt\zipalign.exe" -f 4 build/trial.apk build/aligned.apk
Check-Step
& "$bt\apksigner.bat" sign --ks $env:ECAM_KEYSTORE --ks-pass pass:android --key-pass pass:android --min-sdk-version 16 --v1-signing-enabled true --out build/signed.apk build/aligned.apk
Check-Step
& "$bt\apksigner.bat" verify --min-sdk-version 16 --verbose build/signed.apk
Check-Step
