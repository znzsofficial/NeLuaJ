param([Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
      [Parameter(Mandatory)][string]$Evidence,
      [string]$Sdk = $env:ANDROID_SDK_ROOT,
      [switch]$PhoneD8,
      [ValidateRange(0,65535)][int]$FixturePort = 0)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $Sdk 'platform-tools/adb'
function Invoke-TestDevice {
    & $adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $args" }
}
if ((Invoke-TestDevice emu avd name | Select-Object -First 1).Trim() -ne 'NeLuaJ_UI') {
    throw 'Use a disposable NeLuaJ_UI emulator'
}
if ((Invoke-TestDevice shell getprop sys.boot_completed) -ne '1') { throw 'Wait for boot completion' }
$dir = (New-Item -ItemType Directory -Path $Evidence).FullName
Invoke-TestDevice shell getprop ro.build.fingerprint | Set-Content "$dir/system.txt"
Invoke-TestDevice shell cat /proc/meminfo | Set-Content "$dir/memory.txt"
$packages = Invoke-TestDevice shell pm list packages com.nekolaska.nelua.runtimeprobe
Set-Content "$dir/pre-install.txt" -Value ("Matching probe packages: " + (@($packages) -join ', '))
if ($packages) { throw 'Existing probe installation. Use a fresh read-only snapshot.' }
$variants = @('debug','minified')
if ($PhoneD8) { $variants += 'phone' }
if ($FixturePort) { Invoke-TestDevice reverse --no-rebind tcp:18976 "tcp:$FixturePort" }
try {
foreach ($variant in $variants) {
    $package = 'com.nekolaska.nelua.runtimeprobe'
    if ($variant -ne 'debug') { $package += ".$variant" }
    $file = "runtime-probe-$variant.apk"
    Copy-Item -LiteralPath "$PSScriptRoot/build/outputs/apk/$variant/$file" -Destination $dir
    $hash = (Get-FileHash "$dir/$file").Hash
    Invoke-TestDevice install "$dir/$file"
    $installed = (Invoke-TestDevice shell pm path $package) -replace '^package:', ''
    if (!$installed -or $installed -notmatch '^/data/app/[^ ]+/base.apk$') { throw "Missing $package" }
    $actual = ((Invoke-TestDevice shell sha256sum $installed) -split '\s+')[0]
    if ($hash -ne $actual) { throw "Installed hash mismatch: $package" }
    "$file $hash" | Tee-Object -FilePath "$dir/installed.log" -Append
    $activity = if ($variant -eq 'phone') { 'PhoneDexActivity' } else { 'ProbeActivity' }
    $network = if ($FixturePort) { 'true' } else { 'false' }
    Invoke-TestDevice shell am start -W -n "$package/com.nekolaska.probe.$activity" --ez network $network | Set-Content "$dir/$variant-start.txt"
    $processId = Invoke-TestDevice shell pidof $package
    $passed = $false
    $deadline = [Diagnostics.Stopwatch]::StartNew()
    while ($deadline.Elapsed.TotalSeconds -lt 60) {
        Start-Sleep -Milliseconds 350
        $messages = Invoke-TestDevice logcat -d "--pid=$processId" -s 'NeLuaProbe:I' 'System.out:I' 'AndroidRuntime:E'
        $messages | Set-Content "$dir/$variant.log"
        if ($messages -match 'FAIL|FATAL EXCEPTION') { break }
        if ($variant -eq 'phone') {
            if (($messages -match 'PHONE_D8_OK closure=39,42 preCancelled=true modules=2 vm=1') -and
                ($messages -match 'LARGE_PROJECT_OK') -and
                ($messages -match 'D8_CANCEL_OK') -and ($messages -match 'D8_SOURCE_OK counter.lua:3')) {
                $passed = $true; break
            }
            continue
        }
        if ($FixturePort -and !($messages -match 'NETWORK_PAGE_OK .*released=9 .*timeoutAndDropRecovered=true')) { continue }
        if (!($messages -match 'AWAIT_TRACE_OK')) { continue }
        if (($messages -match 'DYNAMIC_DEX_OK') -and ($messages -match 'LIGHT_TASK_OK') -and
            ($messages -match 'LIGHT_METRICS_OK .*released=768') -and
            ($messages -match 'PAGE_METRICS_OK width=8 resumed=96 cancelled=8 released=200') -and
            ($messages -match 'SCHEDULED_FLOW_OK releases=4') -and ($messages -match 'LIGHT_PAGE_OK') -and
            ($messages -match 'JAVA_ANDROID_OK') -and ($messages -match 'VM_DEX_AND_HOST_OK') -and ($messages -match 'PRESSURE_OK') -and
            ($messages -match 'NEW_SCREEN_OK') -and ($messages -match 'OLD_SCREEN_RELEASED')) {
            $passed = $true
            break
        }
    }
    $messages | Select-String 'NeLuaProbe|VM_DEX_OK|FATAL EXCEPTION'
    if (!$passed) { throw "Probe failed, see $dir/$variant.log" }
}
} finally {
    if ($FixturePort) { Invoke-TestDevice reverse --remove tcp:18976 }
}
