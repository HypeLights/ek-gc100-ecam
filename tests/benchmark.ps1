# Run against one explicitly selected GC100. Omit -Install if v11.2 is installed.
param([Parameter(Mandatory=$true)][string]$Serial, [switch]$Install, [switch]$Replay, [switch]$Recipes,[switch]$Quick,[switch]$Sustained,[switch]$Pressure,[ValidateSet(8,9)][int]$Film)
$ErrorActionPreference = 'Stop'
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$project = Split-Path -Parent $PSScriptRoot
$apk = "$project\releases\GC100-ECam-v11.2.apk"
function Invoke-Gc100Adb {
    $result = & $adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "ADB failed: $args" }
    return $result
}
if ($Film -and ($Quick -or $Sustained -or $Pressure)) { throw "Select Film by itself or with Recipes" }
if ($Film) { $Replay=$true }
if ($Pressure) { $Replay=$true }
if (($Sustained -and $Replay) -or (($Sustained -or $Pressure) -and ($Recipes -or $Quick))) {
    throw 'Select only one test mode'
}
if ($Quick -and !$Replay) { throw 'Quick requires the fixed replay' }
$model = (Invoke-Gc100Adb shell getprop ro.product.model | Out-String).Trim()
if ($model -ne 'EK-GC100') { throw "Expected EK-GC100, got $model" }
if (($Replay -or $Sustained) -and !$Install) {
    # Old builds silently ignore the replay extra and would open the camera.
    $local = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
    $installed = ((Invoke-Gc100Adb shell pm path com.ecam.gc100 | Out-String).Trim() -replace '^package:', '')
    if ($installed -notmatch '^/data/app/com\.ecam\.gc100(-[0-9]+)?\.apk$') { throw "Cannot verify installed APK" }
    $copy = [IO.Path]::GetTempFileName()
    try {
        Invoke-Gc100Adb pull $installed $copy | Out-Null
        if ((Get-FileHash -LiteralPath $copy -Algorithm SHA256).Hash -ne $local) { throw 'Build differs. Use -Install for replay.' }
    } finally { Remove-Item -LiteralPath $copy }
}
if ($Install) {
    # On this Android build an APK replacement can resume the underlying camera
    # activity while the package is being swapped. Leave the app task first.
    Invoke-Gc100Adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME | Out-Null
    Start-Sleep -Seconds 3
    $camera = Invoke-Gc100Adb shell dumpsys media.camera | Out-String
    if ($camera -notmatch 'No camera client') { throw 'Camera still in use, update skipped.' }
    Invoke-Gc100Adb shell am force-stop com.ecam.gc100
    Start-Sleep -Milliseconds 750
    $status = Invoke-Gc100Adb install -r $apk | Out-String
    if ($status -notmatch 'Success') { throw $status }
}
$pkg = Invoke-Gc100Adb shell dumpsys package com.ecam.gc100 | Out-String
if ($pkg -notmatch 'versionCode=112\b') { throw 'Install v11.2 first or pass -Install.' }
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$report = "/sdcard/v86_report.txt"
# Preserve prior measurements. Only the app's own benchmark report is rotated.
$old = Invoke-Gc100Adb shell "if [ -f $report ]; then echo exists; fi"
if ($old -match 'exists') {
    Invoke-Gc100Adb shell "mv $report /sdcard/v86_report_$stamp.txt"
}
Invoke-Gc100Adb shell am force-stop com.ecam.gc100
$launch = 'am start -n com.ecam.gc100/.LabActivity --es test v86'
if ($Film) { $launch += " --ei film $Film" }
if ($Replay) { $launch += ' --ez replay true' }
if ($Sustained) { $launch += ' --ez sustained true' }
if ($Pressure) { $launch += ' --ez pressure true' }
if ($Quick) { $launch += ' --ez quick true' }
if ($Recipes) { $launch += ' --ez recipes true' }
$start = Invoke-Gc100Adb shell $launch | Out-String
if ($start -match 'Error|Exception') { throw $start }
for ($i=0; $i -lt 150; $i++) {
    Start-Sleep -Seconds 2
    $data = Invoke-Gc100Adb shell "if [ -s $report ]; then cat $report; fi" | Out-String
    if ($data -match 'v86 complete|FATAL:') {
        $path = Join-Path $PSScriptRoot "v86_$stamp.txt"
        $data | Set-Content -Encoding UTF8 $path
        $data
        $lines = Invoke-Gc100Adb logcat -d -t 3500 -s GC100Proc:I GC100HackLab:I
        $first = $lines | Select-String 'GC100HackLab.*=== v11.2 same-frame' | Select-Object -Last 1
        if ($first) { $lines=$lines | Select-Object -Skip $first.LineNumber }
        $timing = $lines | Select-String "GC100Proc.*(save .*decode=|worker sums|Encoder |Prepared save|Retrying)" |
            ForEach-Object { $_.Line.Trim() }
        $timing | Set-Content -Encoding UTF8 "$path.log"
        $timing
        if ($Replay -and $data -notmatch 'Replay verify_16mp_auto') { throw 'Replay mode was not honored' }
        if ($Recipes -and $data -notmatch 'FATAL:|270 recipes') { throw 'Recipe matrix did not run' }
        if ($Sustained -and $data -notmatch 'FATAL:|complete \(sustained\)') { throw 'Sustained sequence did not run' }
        if ($Pressure -and $data -notmatch 'FATAL:|Pressure and recovery matched Java') { throw 'Pressure check did not run' }
        $expected=if ($Sustained) {6} elseif ($Pressure) {3} else {2}
        if (@($timing -match 'save tiles ').Count -ne $expected) { Write-Warning 'Missing tile timings or platform fallback. Check logs.' }
        if ($data -match 'FATAL:') { throw "Benchmark failed. See $path" }
        if ($data -match 'Java only') { Write-Warning 'No RenderScript control. Check tile timings separately.' }
        return
    }
}
throw 'Timed out before a complete report was written.'
