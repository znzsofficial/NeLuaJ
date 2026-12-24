param([Parameter(Mandatory)][string]$Checkout, [switch]$Official, [switch]$OfficialOnly,
      [switch]$LocalOfficialOnly)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$revision = '5ab07663c5cec6866caf2f7fb2b5e101cd008a7d'
$checkout = (Resolve-Path $Checkout).Path
if ((git -C $checkout rev-parse HEAD) -ne $revision -or
    (git -C $checkout status --porcelain --untracked-files=all -- luajvm-core/src)) {
    throw "Use a clean luajvm checkout at $revision"
}
if (!$env:NELUAJ_TEST_TEMP) { throw 'Run via tools/with-test-temp.ps1' }
$work = (New-Item -ItemType Directory "$env:NELUAJ_TEST_TEMP/probe").FullName
function Build-Classes($source, $output, $classpath) {
    $files = Get-ChildItem -LiteralPath $source -Recurse -File -Filter *.java |
        ForEach-Object { '"' + $_.FullName.Replace('\','/') + '"' }
    Set-Content "$work/sources.txt" $files -Encoding utf8NoBOM
    javac -proc:none --release 21 -encoding UTF-8 -classpath $classpath -d $output "@$work/sources.txt"
}
Push-Location "$checkout/luajvm-core"
try {
    $main = if ($LocalOfficialOnly) { "$root/runtime/core/src/main/java", "$root/runtime/core/src/jvm/java", "$root/core/host-contract/src/main/java" } else { 'src/main/java' }
    Write-Output "Core sources: $main"
    Build-Classes $main "$work/core" "$work/core"
    if ($LocalOfficialOnly) {
        Copy-Item -LiteralPath "$root/runtime/core/src/jvm/resources/META-INF" -Destination "$work/core" -Recurse
    }
    if ($Official -or $OfficialOnly -or $LocalOfficialOnly) {
        Build-Classes src/test/java "$work/test" "$work/core"
        $flags = 'maxccalls=180','maxstack=68000','buffersize=23','strcachen=23','strcachem=5','maxindexrk=1' |
            ForEach-Object { "-Dluajvm.$_" }
        $entry = (Resolve-Path src/test/resources/official_tests/run.lua).Path
        java -ea @flags -cp "$work/test;$work/core;src/test/resources" org.luajvm.test.RunLuaFile $entry 120
    }
} finally { Pop-Location }
if ($OfficialOnly -or $LocalOfficialOnly) { return }
Push-Location $root
try {
    ./gradlew.bat --offline --no-configuration-cache -I tests/runtime/probe.gradle "-PprobeDir=$work" :app:testDebugUnitTest --tests 'com.nekolaska.editor.*' --tests 'com.nekolaska.ideprobe.*' --tests 'com.nekolaska.layout.*' --tests 'org.luaj.lib.jse.JseBridgeTest'
    javac -proc:none -encoding UTF-8 "@$work/classpath.txt" -d $work tests/runtime/RuntimeProbe.java
    # Same flag as the app unit tests for the legacy Android JAR (missing JVM stack maps).
    java -noverify -ea "@$work/classpath.txt" RuntimeProbe
    # Counterfactual only. Shadow one class in a fresh process, never edit the checkout.
    $method = "$checkout/luajvm-core/src/main/java/org/luajvm/bind/JavaMethod.java"
    $text = Get-Content -Raw -Encoding utf8 $method
    $read = 'Class<?>[] key = icKey;'
    if ($text.Split($read, [StringSplitOptions]::None).Length -ne 2) { throw 'Unexpected cache implementation' }
    Set-Content "$work/JavaMethod.java" ($text.Replace($read, 'Class<?>[] key = null;')) -Encoding utf8NoBOM
    javac -proc:none -encoding UTF-8 -cp "$work/core" -d "$work" "$work/JavaMethod.java"
    java -noverify -ea "@$work/classpath.txt" RuntimeProbe without-cache
} finally { Pop-Location }
