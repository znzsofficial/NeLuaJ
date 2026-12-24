# NeLuaJ+ 纯 Lua 模块测试驱动：编译 Run/SyntaxCheck 并运行套件。
#
# 用法（在项目根目录执行）：
#   .\tests\run_tests.ps1                  跑全部行为测试套件
#   .\tests\run_tests.ps1 TestTodo          只跑指定套件
#   .\tests\run_tests.ps1 -Check <file.lua> 对文件（可多个）做语法检查
#   .\tests\run_tests.ps1 -Luajpp <jar>     显式指定 luajpp.jar 路径
#
# 依赖：
#   - JDK（java/javac 在 PATH 上）
#   - 行为测试默认使用仓库内的 JSE JAR；-Check 默认由 Gradle 生成与 App 语法一致的编译器。
param(
  [string]$Suite,
  [string[]]$Check,
  [string]$Luajpp
)

$ErrorActionPreference = "Stop"
# Native exit codes are checked explicitly, including on PowerShell versions
# where a non-zero exit does not become a terminating error.
$PSNativeCommandUseErrorActionPreference = $false
$testsDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $testsDir
# Some Lua suites use TEMP; Unix hosts normally only expose TMPDIR (or neither).
if (-not $env:TEMP) { $env:TEMP = [System.IO.Path]::GetTempPath() }

if (-not $Luajpp) {
  $Luajpp = Join-Path $testsDir "libs/luajpp.jar"
  if ($Check) {
    # Let Gradle check the compiler inputs so a changed patch cannot reuse stale grammar.
    $wrapperName = if ($env:OS -eq "Windows_NT") { "gradlew.bat" } else { "gradlew" }
    $wrapper = Join-Path $root $wrapperName
    if (-not (Test-Path -LiteralPath $wrapper -PathType Leaf)) {
      throw "未找到 Gradle wrapper。请从完整工程生成桌面编译器，或用 -Luajpp 显式指定。"
    }
    Push-Location $root
    try {
      & $wrapper ':app:patchLuajppCompilerJar' --quiet --console=plain "-PluajppCompilerJar=$Luajpp" '-PluajppCompilerOverlay=false'
      if ($LASTEXITCODE -ne 0) { throw "LuaJ++ 桌面编译器构建失败，未执行语法检查。" }
    } finally {
      Pop-Location
    }
    $Luajpp = Join-Path $root "legacy/app/build/runtime-patch/luajpp-compiler-patched.jar"
  }
}
if (-not (Test-Path -LiteralPath $Luajpp -PathType Leaf)) {
  throw "未找到 LuaJ++ JAR：$Luajpp。请用 -Luajpp 显式指定可用的 JAR。"
}
Write-Host "luajpp.jar: $Luajpp" -ForegroundColor DarkGray

# ── 编译基础设施 ──
# Always rebuild both small drivers, so changing the JDK/JAR cannot reuse stale
# classes. A failed compile must never fall through to an old .class file.
$out = Join-Path $testsDir "out"
New-Item -ItemType Directory -Path $out -Force | Out-Null
$sources = @((Join-Path $testsDir "Run.java"), (Join-Path $testsDir "SyntaxCheck.java"))
& javac -encoding UTF-8 -cp $Luajpp -d $out @sources
if ($LASTEXITCODE -ne 0) {
  throw "javac failed (exit $LASTEXITCODE); tests were not run."
}
$cp = $Luajpp, $out -join [System.IO.Path]::PathSeparator

# ── 语法检查模式 ──
if ($Check) {
  & java '-Dfile.encoding=UTF-8' -noverify -cp $cp SyntaxCheck @Check
  if ($LASTEXITCODE -ne 0) {
    throw "Lua syntax check failed (exit $LASTEXITCODE)."
  }
  return
}

# ── 行为测试模式 ──
# Discover every behavioral suite, including TestLayoutTools and future suites.
$suites = @(Get-ChildItem -Path $testsDir -Filter "Test*.lua" -File | Sort-Object Name | ForEach-Object { $_.BaseName })
if ($Suite) { $suites = @($Suite) }
if ($suites.Count -eq 0) { throw "No Lua behavioral suites found in $testsDir" }

$failed = @()
foreach ($s in $suites) {
  Write-Host "== $s ==" -ForegroundColor Cyan
  # Windows PowerShell can treat redirected native stderr as an ErrorRecord.
  # Keep capturing it without obscuring the process exit status.
  $prevEAP = $ErrorActionPreference
  $previousSuitePath = $env:NELUAJ_TEST_SUITE
  try {
    $ErrorActionPreference = "Continue"
    $env:NELUAJ_TEST_SUITE = Join-Path $testsDir "$s.lua"
    # Lua loadfile reads the suite using the JVM charset, including on Windows JDK 17.
    $lines = @(& java '-Dfile.encoding=UTF-8' -noverify -cp $cp Run (Join-Path $testsDir "build_maintenance_bootstrap.lua") 2>&1)
    $testExitCode = $LASTEXITCODE
  } finally {
    $ErrorActionPreference = $prevEAP
    $env:NELUAJ_TEST_SUITE = $previousSuitePath
  }
  $lines | ForEach-Object { Write-Host "  $_" }
  if ($testExitCode -ne 0 -or -not (($lines | Out-String) -match "(?m)^ALL-PASS\b")) {
    $failed += $s
  }
}

if ($failed.Count -gt 0) {
  Write-Host "FAILED SUITES: $($failed -join ', ')" -ForegroundColor Red
  exit 1
}
Write-Host "ALL SUITES PASS ($($suites.Count))" -ForegroundColor Green
