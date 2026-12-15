param([Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
      [Parameter(Mandatory)][string]$Evidence, [string]$Sdk = $env:ANDROID_SDK_ROOT, [switch]$WithFixture)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $Sdk 'platform-tools/adb'
function Invoke-CardsDevice {
    & $adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "adb failed: $args" }
}
if ((Invoke-CardsDevice emu avd name | Select-Object -First 1).Trim() -ne 'NeLuaJ_UI' -or
    (Invoke-CardsDevice shell getprop sys.boot_completed) -ne '1') { throw 'Use a booted disposable NeLuaJ_UI' }
$dir = (New-Item -ItemType Directory -Path $Evidence).FullName
$prefix = 'com.nekolaska.nelua.cards'
Invoke-CardsDevice shell getprop ro.build.fingerprint | Set-Content "$dir/system.txt"
$existing = Invoke-CardsDevice shell pm list packages $prefix
Set-Content "$dir/pre-install.txt" -Value ("$prefix matching packages: " + (@($existing) -join ', '))
if ($existing) { throw 'Use a fresh read-only snapshot' }

function Get-CardsScreen($step, $expected, $field = 'position') {
    for ($i = 0; $i -lt 4; $i++) {
        $dump = (Invoke-CardsDevice exec-out uiautomator dump /dev/tty) -join ''
        $dump | Set-Content "$dir/$variant-$step.xml"
        if ($dump -notmatch '<hierarchy') { Start-Sleep -Milliseconds 450; continue }
        [xml]$tree = $dump -replace '</hierarchy>.*$', '</hierarchy>'
        $node = $tree.SelectSingleNode("//*[@resource-id='$package`:id/$field']")
        if ($node -and $node.text -match $expected) {
            $face = $tree.SelectSingleNode("//*[@resource-id='$package`:id/face']")
            if ($field -ne 'catalogProgress' -and !$face.text) { throw 'Empty card face' }
            Write-Host "$variant $step $($node.text) $($face.text)"
            return $tree
        }
    }
    throw "Unexpected $step screen"
}
function Invoke-CardTap($tree, $id, $text = '') {
    $node = $tree.SelectNodes("//*[@resource-id='$package`:id/$id']") | Where-Object { !$text -or $_.text -eq $text } | Select-Object -First 1
    if ($node.enabled -ne 'true' -or $node.bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
        throw "Missing or disabled button $id"
    }
    Invoke-CardsDevice shell input tap ([int](([int]$Matches[1]+[int]$Matches[3])/2)) ([int](([int]$Matches[2]+[int]$Matches[4])/2))
}
function Test-LastPage($screen) {
    Invoke-CardTap $screen catalog
    $opened = Get-CardsScreen beforeScroll '已掌握 0 / 8' catalogProgress
    $bounds = $opened.hierarchy.node.bounds
    if ($bounds -notmatch '^\[0,0\]\[(\d+),(\d+)\]$') { throw "Unexpected bounds $bounds" }
    $x = [int]($Matches[1] / 2)
    $h = [int]$Matches[2]
    Invoke-CardsDevice shell input swipe $x ([int]($h * 0.8)) $x ([int]($h * 0.25)) 350
    $bottom = Get-CardsScreen bottom '已掌握 0 / 8' catalogProgress
    Invoke-CardTap $bottom catalogTitle '协程'
    $last = Get-CardsScreen last '问题 +8 / 8'
    Invoke-CardTap $last master
    $marked = Get-CardsScreen lastMarked '已掌握' master
    Invoke-CardsDevice shell am force-stop $package
    Invoke-CardsDevice shell am start -W -n $component | Set-Content "$dir/$variant-cold.txt"
    $restored = Get-CardsScreen cold '已掌握' master
    Invoke-CardTap $restored catalog
    $after = Get-CardsScreen lastProgress '已掌握 1 / 8 +· +当前第 8 张' catalogProgress
    Invoke-CardTap $after catalogBack
}
function Test-CardsHttp($screen) {
    $mode = "$dir/mode.txt"
    Set-Content $mode 'failure' -Encoding utf8NoBOM
    $python = Start-Process -FilePath (Get-Command python -CommandType Application | Select-Object -First 1).Source -WindowStyle Hidden -PassThru `
        -ArgumentList @('-B', ('"' + $PSScriptRoot + '/fixture.py"'), ('"' + $dir + '"')) -RedirectStandardError "$dir/origin.log"
    $mapped = $false
    try {
        for ($i = 0; $i -lt 60 -and !(Test-Path "$dir/port.txt"); $i++) { Start-Sleep -Milliseconds 100 }
        $port = [int](Get-Content "$dir/port.txt")
        if ($port -le 0) { throw 'Missing fixture port' }
        Invoke-CardsDevice reverse --no-rebind tcp:18731 "tcp:$port"
        $mapped = $true
        Invoke-CardTap $screen online
        $failed = Get-CardsScreen failed '返回 404' status
        Invoke-CardTap $failed flip
        $answer = Get-CardsScreen recovered '答案 +1 / 8'
        Set-Content $mode 'hold' -Encoding utf8NoBOM
        Invoke-CardTap $answer online
        for ($i = 0; $i -lt 30 -and !(Test-Path "$dir/pending.txt"); $i++) { Start-Sleep -Milliseconds 80 }
        if (!(Test-Path "$dir/pending.txt")) { throw 'Request did not start' }
        Invoke-CardTap $answer online
        $cancelled = Get-CardsScreen cancelled '请求已取消' status
        Set-Content $mode 'bad' -Encoding utf8NoBOM
        Invoke-CardTap $cancelled online
        $bad = Get-CardsScreen malformed '目录格式' status
        Set-Content $mode 'retry' -Encoding utf8NoBOM
        Invoke-CardTap $bad online
        $loaded = Get-CardsScreen retry '问题 +1 / 1'
        Invoke-CardTap $loaded flip
        $version = Get-CardsScreen version 'Lua 5[.]10[.]1' face
        Invoke-CardTap $version next
        $local = Get-CardsScreen local '问题 +1 / 8'
        Set-Content $mode 'hold' -Encoding utf8NoBOM
        Invoke-CardTap $local online
        $pending = Get-CardsScreen pending '取消请求' online
        Invoke-CardTap $pending finish
        Start-Sleep -Milliseconds 900
    } finally {
        try {
            if ($mapped) { Invoke-CardsDevice reverse --remove tcp:18731 }
        } finally {
            if (!$python.HasExited) { Stop-Process -InputObject $python }
        }
    }
}

$variants = @('debug','minified')
if ($WithFixture) { $variants += 'fixture' }
foreach ($variant in $variants) {
    $package = $prefix
    if ($variant -ne 'debug') { $package += ".$variant" }
    $file = "lua-cards-$variant.apk"
    Copy-Item -LiteralPath "$PSScriptRoot/build/outputs/apk/$variant/$file" -Destination $dir
    $hash = (Get-FileHash "$dir/$file").Hash
    Invoke-CardsDevice install "$dir/$file"
    $installed = (Invoke-CardsDevice shell pm path $package) -replace '^package:', ''
    if ($installed -notmatch '^/data/app/[^ ]+/base.apk$' -or
        ((Invoke-CardsDevice shell sha256sum $installed) -split '\s+')[0] -ne $hash) { throw 'APK mismatch' }
    "$file $hash" | Tee-Object -FilePath "$dir/installed.log" -Append
    $component = "$package/com.nekolaska.cards.CardsActivity"
    Invoke-CardsDevice shell am start -W -n $component | Set-Content "$dir/$variant-start.txt"
    $processId = Invoke-CardsDevice shell pidof $package
    try {
        $first = Get-CardsScreen first '问题 +1 / 8'
        Invoke-CardTap $first flip
        $answer = Get-CardsScreen answer '答案 +1 / 8'
        Invoke-CardTap $answer master
        $marked = Get-CardsScreen learned '已掌握' master
        Invoke-CardTap $marked catalog
        $catalog = Get-CardsScreen catalog '已掌握 1 / 8 +· +当前第 1 张' catalogProgress
        if ($PSVersionTable.PSVersion -ge [version]'7.4') {
            & $adb -s $Serial exec-out screencap -p > "$dir/$variant-catalog.png"
        }
        Invoke-CardTap $catalog catalogBack
        $returned = Get-CardsScreen returned '答案 +1 / 8'
        Invoke-CardTap $returned catalog
        $catalog = Get-CardsScreen select '已掌握 1 / 8 +· +当前第 1 张' catalogProgress
        Invoke-CardTap $catalog catalogTitle '闭包'
        $second = Get-CardsScreen next '问题 +2 / 8'
        Invoke-CardTap $second finish
        Start-Sleep -Milliseconds 850
        Invoke-CardsDevice shell am start -W -n $component | Set-Content "$dir/$variant-restart.txt"
        $resume = Get-CardsScreen resume '问题 +2 / 8'
        Invoke-CardTap $resume prev
        $restored = Get-CardsScreen prev '已掌握' master
        Invoke-CardTap $restored master
        $cleared = Get-CardsScreen cleared '标为掌握' master
        Invoke-CardTap $cleared catalog
        $catalog = Get-CardsScreen progress '已掌握 0 / 8 +· +当前第 1 张' catalogProgress
        Invoke-CardTap $catalog catalogBack
        $localScreen = Get-CardsScreen back '问题 +1 / 8'
        if ($PSVersionTable.PSVersion -ge [version]'7.4') {
            & $adb -s $Serial exec-out screencap -p > "$dir/$variant.png"
        }
        if ($variant -eq 'fixture') { Test-CardsHttp $localScreen }
        if ($variant -eq 'minified') { Test-LastPage $localScreen }
    } finally {
        $log = Invoke-CardsDevice logcat -d "--pid=$processId" -s 'NeLuaScreen:I' 'AndroidRuntime:E'
        $log | Set-Content "$dir/$variant.log"
    }
    $minimum = if ($variant -eq 'fixture') { 5 } else { 4 }
    if (@($log -match 'Page released').Count -lt $minimum) { throw 'Missing page release' }
    if ($log -match 'FATAL EXCEPTION|Page failed' -or !($log -match 'Page released')) { throw 'Check lifecycle log' }
}
