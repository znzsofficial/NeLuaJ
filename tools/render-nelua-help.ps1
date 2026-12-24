# First run: ./tools/render-nelua-help.ps1 -Install (Python 3.10+).
# Subsequent renders and -Check use the same isolated packages offline.
param([switch]$Check, [string]$Root = (Split-Path -Parent $PSScriptRoot), [switch]$Install)
$ErrorActionPreference = 'Stop'
$python = if ($IsWindows) { 'python' } else { 'python3' }
$requirements = Join-Path $PSScriptRoot 'help-requirements.txt'
$hash = (Get-FileHash $requirements -Algorithm SHA256).Hash.Substring(0,16)
$packages = Join-Path $HOME ".cache/nelua/help-$hash"
if ($Install) {
    & $python -I -m pip install --disable-pip-version-check --target $packages --upgrade --only-binary=:all: --require-hashes -r $requirements
    if ($LASTEXITCODE) { throw 'Failed to install Markdown renderer' }
}
if (!(Test-Path "$packages/markdown_it/__init__.py")) {
    throw 'Install the Markdown renderer first with ./tools/render-nelua-help.ps1 -Install'
}
if ($Check) {
    & $python -I -B "$PSScriptRoot/../tests/check_nelua_api.py" $Root
    if ($LASTEXITCODE) { throw 'Invalid NeLua API resource' }
    & $python -I -B "$PSScriptRoot/../tests/test_nelua_help.py" $packages
    if ($LASTEXITCODE) { throw 'Markdown renderer tests failed' }
}
$options = @(if ($Check) { '--check' })
& $python -I -B "$PSScriptRoot/render_nelua_help.py" $packages $Root @options
if ($LASTEXITCODE) { throw 'NeLua help generation failed' }
