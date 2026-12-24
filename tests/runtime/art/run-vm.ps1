param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [Parameter(Mandatory)][string]$Apk,
    [Parameter(Mandatory)][string]$R8,
    [Parameter(Mandatory)][string]$Output,
    [string]$Baseline,
    [switch]$Paired,
    [switch]$AlsoStandalone,
    [string]$Earlier,
    [string]$Sdk = $env:ANDROID_HOME,
    [ValidateRange(1, 100)][int]$Rounds = 2,
    [ValidateSet('counter','sum','call','field','lookup','branch')][string[]]$Scenes = @('counter','sum','call','field','lookup','branch')
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (!$Baseline) { $Baseline = $Apk }
if ($AlsoStandalone -and !$Paired) { throw 'AlsoStandalone requires paired mode' }
$apkPaths = @{A=(Resolve-Path -LiteralPath $Baseline).Path; B=(Resolve-Path -LiteralPath $Apk).Path}
if ($Earlier) {
    if (!$Paired) { throw 'Earlier requires paired mode' }
    $apkPaths.E = (Resolve-Path -LiteralPath $Earlier).Path
}
$r8Path = (Resolve-Path -LiteralPath $R8).Path
$outDir = (New-Item -ItemType Directory -Path $Output).FullName
$adb = Join-Path $Sdk 'platform-tools/adb.exe'
$platform = Join-Path $Sdk 'platforms/android-37.2/android.jar'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$pin = Get-Content -Raw "$root/gradle/phone-r8.properties" | ConvertFrom-StringData
if ((Get-FileHash $r8Path).Hash -ne $pin.jar) { throw 'Unexpected R8 input' }
if ((& $adb -s $Serial shell getprop ro.build.version.sdk).Trim() -ne '34') { throw 'Expected API 34' }

$jars = @(
    "$root/compiler/android/build/libs/phone-build.jar"
    "$root/runtime/core/build/libs/runtime-core.jar"
    "$root/runtime/host/build/libs/runtime-host.jar"
    "$root/core/host-contract/build/libs/host-contract.jar"
)
$cp = ($jars + $platform) -join [IO.Path]::PathSeparator
javac --release 17 -encoding UTF-8 -cp $cp -d $outDir "$PSScriptRoot/VmComparison.java"
$classes = Get-ChildItem "$outDir/com/nekolaska/probe/*.class" | ForEach-Object FullName
java -cp $r8Path com.android.tools.r8.D8 --min-api 34 --lib $platform --output "$outDir/vm.zip" $classes

$dst = "/data/local/tmp/nelua-vm-$([guid]::NewGuid())"
$log = "$outDir/results.txt"
function Write-VmRecord([string]$Text) {
    $Text | Tee-Object -FilePath $log -Append
}
Write-VmRecord "serial=$Serial rounds=$Rounds device_dir=$dst"
foreach ($prop in 'ro.build.fingerprint','ro.product.cpu.abi') {
    Write-VmRecord "$prop=$(& $adb -s $Serial shell getprop $prop)"
}
Write-VmRecord (& $adb -s $Serial shell 'grep MemTotal /proc/meminfo')
Write-VmRecord "probe=$((Get-FileHash "$outDir/vm.zip").Hash)"
& $adb -s $Serial shell mkdir $dst
& $adb -s $Serial push "$outDir/vm.zip" "$root/samples/lua-releases/phone/lookup_status.lua" "$dst/"
$same = (Get-FileHash $apkPaths.A).Hash -eq (Get-FileHash $apkPaths.B).Hash
foreach ($label in $apkPaths.Keys) {
    Write-VmRecord "$label=$((Get-FileHash $apkPaths[$label]).Hash)"
    & $adb -s $Serial push $apkPaths[$label] "$dst/$label.apk"
}
& $adb -s $Serial shell "cd $dst && chmod 444 vm.zip A.apk B.apk"
if ($Earlier) { & $adb -s $Serial shell "chmod 444 $dst/E.apk" }
if ($Paired) {
    # E -> A measures the preceding emitter change under A. A -> B isolates
    # the next emitter under B. The common runtime never changes inside a pair.
    $pairs = if ($Earlier) { 'EA','AB' } else { 'AB' }
    foreach ($pair in $pairs) {
        $old = $pair[0]
        $new = $pair[1]
        foreach ($scene in $Scenes) {
            $file = "$dst/$pair-$scene.luac"
            $probe = "app_process /system/bin com.nekolaska.probe.VmComparison $dst $scene"
            & $adb -s $Serial shell "CLASSPATH=$dst/vm.zip:$dst/$old.apk $probe export $file"
            $source = $null
            $chunks = @{}
            foreach ($round in 1..$Rounds) {
                $reverse = if ($round % 2) { '' } else { 'reverse' }
                $lines = & $adb -s $Serial shell "CLASSPATH=$dst/vm.zip:$dst/$new.apk $probe paired $file $reverse"
                $times = @{}
                foreach ($line in $lines) {
                    if ($line -notlike "VM scene=$scene *") { continue }
                    Write-VmRecord "pair=$pair round=$round $line"
                    $fields = ConvertFrom-StringData ($line.Substring(3).Replace(' ', "`n"))
                    if (!$fields.source -or ($source -and $source -ne $fields.source)) { throw 'Mismatched source' }
                    $source = $fields.source
                    if ($fields.variant -notin 'A','B' -or !$fields.chunk -or $times.ContainsKey($fields.variant)) {
                        throw "Invalid variant: $line"
                    }
                    if ($chunks.ContainsKey($fields.variant) -and $chunks[$fields.variant] -ne $fields.chunk) {
                        throw "Bytecode changed between rounds: $line"
                    }
                    $chunks[$fields.variant] = $fields.chunk
                    $times[$fields.variant] = [long]$fields.p50_ns
                }
                if ($times.A -le 0 -or $times.B -le 0) { throw "Incomplete pair: $lines" }
                $identical = $chunks.A -eq $chunks.B
                $delta = $times.B / $times.A - 1
                $drift = $identical -and (20 * [Math]::Abs($times.B - $times.A) -gt $times.A)
                Write-VmRecord "paired=$pair round=$round scene=$scene old=$($times.A) new=$($times.B) change=$delta identical=$identical aa_drift_gt_5pct=$drift"
            }
        }
    }
    if (!$AlsoStandalone) { return }
}
$sources = @{}
$digests = @{}
$previous = @{}
foreach ($label in 'A','B') {
    $cmd = "CLASSPATH=$dst/vm.zip:$dst/$label.apk app_process /system/bin com.nekolaska.probe.VmComparison $dst rebuild"
    $builds = & $adb -s $Serial shell $cmd
    if ($builds -notcontains 'CACHE deleted=refused') { throw "Incomplete rebuild probe: $builds" }
    foreach ($line in $builds) { Write-VmRecord "apk=$label $line" }
}
foreach ($round in 1..$Rounds) {
    $order = if ($round % 2) { 'A','B' } else { 'B','A' }
    foreach ($scene in $Scenes) {
        $medians = @{}
        foreach ($label in $order) {
            $cmd = "CLASSPATH=$dst/vm.zip:$dst/$label.apk app_process /system/bin com.nekolaska.probe.VmComparison $dst $scene"
            $lines = & $adb -s $Serial shell $cmd
            $row = @($lines | Where-Object { $_ -like "VM scene=$scene *" })
            if ($row.Count -ne 1) { throw "Missing VM result: $lines" }
            Write-VmRecord "round=$round apk=$label $($row[0])"
            $fields = ConvertFrom-StringData ($row[0].Substring(3).Replace(' ', "`n"))
            if ($sources.ContainsKey($scene) -and $sources[$scene] -ne $fields.source) {
                throw "Input changed for $scene"
            }
            $sources[$scene] = $fields.source
            $key = if ($same) { $scene } else { "$label/$scene" }
            if ($digests.ContainsKey($key) -and $digests[$key] -ne $fields.code) {
                throw "Generated VM code changed for $key"
            }
            $digests[$key] = $fields.code
            $medians[$label] = [long]$fields.p50_ns
            $repeat = "$label/$scene"
            if ($previous.ContainsKey($repeat)) {
                $change = $medians[$label] / $previous[$repeat] - 1
                Write-VmRecord "repeat=$round scene=$scene apk=$label change=$change drift_gt_5pct=$([Math]::Abs($change) -gt 0.05)"
            }
            $previous[$repeat] = $medians[$label]
        }
        $delta = $medians.B / $medians.A - 1
        $drift = $same -and (20 * [Math]::Abs($medians.B - $medians.A) -gt $medians.A)
        Write-VmRecord "pair=$round scene=$scene same_apk=$same p50_change_B_over_A=$delta aa_drift_gt_5pct=$drift"
    }
}
