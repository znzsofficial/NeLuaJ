param([Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
      [Parameter(Mandatory)][string]$Evidence,
      [string]$Sdk = $env:ANDROID_SDK_ROOT)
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
$packages = Invoke-TestDevice shell pm list packages com.nekolaska.nelua.runtimeprobe
Set-Content "$dir/pre-install.txt" -Value ("Matching probe packages: " + (@($packages) -join ', '))
if ($packages) { throw 'Existing probe installation. Use a fresh read-only snapshot.' }
foreach ($variant in 'debug','minified') {
    $package = 'com.nekolaska.nelua.runtimeprobe'
    if ($variant -eq 'minified') { $package += '.minified' }
    $file = "runtime-probe-$variant.apk"
    Copy-Item -LiteralPath "$PSScriptRoot/build/outputs/apk/$variant/$file" -Destination $dir
    $hash = (Get-FileHash "$dir/$file").Hash
    Invoke-TestDevice install "$dir/$file"
    $installed = (Invoke-TestDevice shell pm path $package) -replace '^package:', ''
    if (!$installed -or $installed -notmatch '^/data/app/[^ ]+/base.apk$') { throw "Missing $package" }
    $actual = ((Invoke-TestDevice shell sha256sum $installed) -split '\s+')[0]
    if ($hash -ne $actual) { throw "Installed hash mismatch: $package" }
    "$file $hash" | Tee-Object -FilePath "$dir/installed.log" -Append
    Invoke-TestDevice shell am start -W -n "$package/com.nekolaska.probe.ProbeActivity" | Set-Content "$dir/$variant-start.txt"
    $processId = Invoke-TestDevice shell pidof $package
    $passed = $false
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep -Milliseconds 350
        $messages = Invoke-TestDevice logcat -d "--pid=$processId" -s 'NeLuaProbe:I' 'System.out:I' 'AndroidRuntime:E'
        $messages | Set-Content "$dir/$variant.log"
        if ($messages -match 'FAIL|FATAL EXCEPTION') { break }
        if (($messages -match 'DYNAMIC_DEX_OK') -and ($messages -match 'LIGHT_TASK_OK') -and
            ($messages -match 'JAVA_ANDROID_OK') -and ($messages -match 'VM_DEX_AND_HOST_OK') -and ($messages -match 'PRESSURE_OK') -and
            ($messages -match 'NEW_SCREEN_OK') -and ($messages -match 'OLD_SCREEN_RELEASED')) {
            $passed = $true
            break
        }
    }
    $messages | Select-String 'NeLuaProbe|VM_DEX_OK|FATAL EXCEPTION'
    if (!$passed) { throw "Probe failed, see $dir/$variant.log" }
}
