# Run one foreground verification command. Use a fresh directory even for parallel sessions.
$ErrorActionPreference = 'Stop'
if (!$args.Count) { throw 'Expected a foreground executable and optional arguments.' }
$Program, $Arguments = $args
$root = $env:NELUAJ_TEST_TEMP
if (-not $root) {
    $root = if ($IsWindows -and (Test-Path -LiteralPath 'D:/NeLuaJ-Test')) {
        'D:/NeLuaJ-Test/scratch'
    } else { Join-Path $PSScriptRoot '../build/test-scratch' }
}
$dir = (New-Item -ItemType Directory -Path (Join-Path $root ('neluaj-run-' + [guid]::NewGuid().ToString('N')))).FullName
$previous = @{}
try {
    foreach ($key in 'TEMP','TMP','TMPDIR','NELUAJ_TEST_TEMP') {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $dir, 'Process')
    }
    & $Program @Arguments
    $code = $LASTEXITCODE
} finally {
    foreach ($key in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
    }
    # A single-use Gradle daemon can still have its JNA DLL mapped briefly on Windows.
    for ($attempt = 0; Test-Path -LiteralPath $dir; $attempt++) {
        try {
            Remove-Item -LiteralPath $dir -Recurse -Force
            break
        } catch [System.UnauthorizedAccessException], [System.IO.IOException] {
            if (!$IsWindows -or $attempt -ge 10) {
                Write-Warning "Test scratch cleanup failed (command exit code $code): $dir"
                throw
            }
            Start-Sleep -Milliseconds 500
        }
    }
}
exit $code
