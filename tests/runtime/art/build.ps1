param([Parameter(Mandatory)][string]$Checkout,
      [Parameter(Mandatory)][string]$OutputJar,
      [string]$Sdk = $env:ANDROID_SDK_ROOT,
      [string]$GradleHome = $env:GRADLE_USER_HOME,
      [switch]$ActivityBundle,
      [switch]$HostBundle)
if ($ActivityBundle -and $HostBundle) { throw 'Choose one bundle kind' }
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (!$env:NELUAJ_TEST_TEMP) { throw 'Run via tools/with-test-temp.ps1' }
if (Test-Path -LiteralPath $OutputJar) { throw 'Choose a fresh output path' }
$revision = '5ab07663c5cec6866caf2f7fb2b5e101cd008a7d'
if ((git -C $Checkout rev-parse HEAD) -ne $revision -or
    (git -C $Checkout status --porcelain -- buildSrc/src luajvm-core-android/src luajvm-android/src)) {
    throw "Use the clean luajvm sources at $revision"
}
$work = (New-Item -ItemType Directory "$env:NELUAJ_TEST_TEMP/art").FullName
$core = (Resolve-Path "$PSScriptRoot/../../../runtime/core/src/main").Path
$android = "$Checkout/luajvm-android/src/main"
$rewrite = "$Checkout/buildSrc/src/main/java/org/luajvm/rewriter"
$asm = foreach ($module in 'asm','asm-commons') {
    $jar = @(Get-ChildItem "$GradleHome/caches/modules-2/files-2.1/org.ow2.asm/$module/9.9" -Recurse -Filter "$module-9.9.jar")
    if ($jar.Count -ne 1) { throw "Expected one cached $module 9.9" }
    $jar[0].FullName
}
$cp = $asm -join [IO.Path]::PathSeparator
javac -proc:none -encoding UTF-8 -cp $cp -d "$work/host" "$rewrite/Rewrite.java" "$rewrite/CoreRewriter.java" "$PSScriptRoot/PrepareCore.java"
Get-ChildItem -LiteralPath "$core/java","$core/../android/java","$PSScriptRoot/../../../core/host-contract/src/main/java" -Recurse -Filter *.java |
    Where-Object { $_.FullName -notmatch '[/\\]luajvm[/\\]tools[/\\]' } |
    ForEach-Object { '"' + $_.FullName.Replace('\','/') + '"' } |
    Set-Content "$work/core.txt" -Encoding utf8NoBOM
javac -proc:none --release 21 -encoding UTF-8 -d "$work/original" "@$work/core.txt"
$tools = @("$work/host", "$work/original", $cp) -join [IO.Path]::PathSeparator
java -cp $tools org.luajvm.rewriter.PrepareCore "$work/original" "$work/classes"
$probe = @()
if (!$HostBundle) { $probe += "$PSScriptRoot/ArtProbe.java" }
javac -proc:none -encoding UTF-8 -cp "$work/classes" -d "$work/classes" `
    "$Checkout/luajvm-core-android/src/main/java/org/luajvm/android/compat/JavaApiCompat.java" `
    "$android/java/org/luajvm/android/runtime/AndroidCoroutineThreads.java" @probe
if ($ActivityBundle -or $HostBundle) {
    # Produce a class archive for AGP. AGP, not this script, runs D8 for the test APK.
    $root = (Resolve-Path "$PSScriptRoot/../../..").Path
    $cases = "$root/compiler/vm/build/art-fixtures"
    $folders = @('runtime/async/src/main/java','runtime/host/src/main/java')
    if ($ActivityBundle) {
        if (!(Test-Path -LiteralPath "$cases/cases.jar")) { throw 'Run :compiler:generateArtFixtures first' }
        $folders += 'runtime/host/src/probe/java'
    }
    $sources = foreach ($folder in $folders) {
        Get-ChildItem "$root/$folder" -Recurse -File -Filter *.java | ForEach-Object FullName
    }
    $classPath = "$work/classes"
    if ($ActivityBundle) {
        $classPath += [IO.Path]::PathSeparator + "$cases/cases.jar"
        $sources += @("$cases/GeneratedCases.java", "$PSScriptRoot/DualPathChecks.java")
    }
    javac -proc:none --release 21 -encoding UTF-8 -cp $classPath -d "$work/classes" @sources
    if ($ActivityBundle) {
        Push-Location "$work/classes"
        try { jar xf "$cases/cases.jar" } finally { Pop-Location }
    }
    jar cf $OutputJar -C "$work/classes" . -C "$core/resources" META-INF `
        -C "$android/resources" META-INF/services/org.luajvm.spi.CoroutineThreads -C $Checkout LICENSE
    Get-FileHash $OutputJar
    return
}
jar cf "$work/input.jar" -C "$work/classes" .
New-Item -ItemType Directory "$work/dex" | Out-Null
java -cp "$Sdk/build-tools/37.0.0/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 `
    --lib "$Sdk/platforms/android-37.2/android.jar" --output "$work/dex" "$work/input.jar"
jar cf $OutputJar -C "$work/dex" . -C "$core/resources" META-INF `
    -C "$android/resources" META-INF/services/org.luajvm.spi.CoroutineThreads -C $Checkout LICENSE
Get-FileHash $OutputJar
