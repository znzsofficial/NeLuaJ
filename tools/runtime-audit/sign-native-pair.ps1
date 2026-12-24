# Local interactive signing only. The password goes to SDK stdin, never argv or a file.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$BuildTools,
    [Parameter(Mandatory)][string]$KeyStore,
    [Parameter(Mandatory)][string]$CertificateSha256,
    [Parameter(Mandatory)][string]$Ide,
    [Parameter(Mandatory,ParameterSetName='Pair')][string]$Builder,
    [Parameter(Mandatory,ParameterSetName='Unified')][string]$D8Directory,
    [Parameter(Mandatory,ParameterSetName='Unified')][string]$TemplateOutputs,
    [Parameter(Mandatory)][string]$Template,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [string]$OldIde, [Parameter(ParameterSetName='Pair')][string]$OldBuilder,
    [string]$KeyAlias
)
$ErrorActionPreference = 'Stop'
if ([Console]::IsInputRedirected) { throw 'Run interactively in a local terminal.' }
if ($CertificateSha256 -notmatch '^[0-9a-fA-F]{64}$') { throw 'Expected a pinned SHA-256 certificate fingerprint.' }
$unified = $PSCmdlet.ParameterSetName -eq 'Unified'
if (!$unified -and [bool]$OldIde -ne [bool]$OldBuilder) { throw 'Provide both previous releases together.' }
if (Test-Path -LiteralPath $OutputDirectory) { throw 'Choose a new output directory.' }
$signer = (Resolve-Path -LiteralPath (Join-Path $BuildTools 'lib/apksigner.jar')).Path
$store = (Resolve-Path -LiteralPath $KeyStore).Path
$aliasArgs = @()
$previous = @()
if ($KeyAlias) { $aliasArgs = @('--ks-key-alias', $KeyAlias) }
if ($OldIde) { $previous += @('--old-ide', $OldIde) }
if ($OldBuilder) { $previous += @('--old-builder', $OldBuilder) }
function Test-NativeArtifacts([string]$Editor, [string]$Companion) {
    $audit = if ($unified) {
        @('--candidate', $D8Directory, '--template-outputs', $TemplateOutputs)
    } else { @('--native-builder', $Companion) }
    & python -B "$PSScriptRoot/check_native.py" --ide $Editor --template $Template @audit
    if ($LASTEXITCODE) { throw 'Native APK audit failed.' }
}
$env:ANDROID_HOME = (Get-Item -LiteralPath $BuildTools).Parent.Parent.FullName
$unsigned = @($Ide)
if (!$unified) { $unsigned += @($Builder, $Template) }
& python -B "$PSScriptRoot/../../.github/actions/native-pair/verify_release.py" @unsigned
if ($LASTEXITCODE) { throw 'Unexpected unsigned APK identity or flags.' }
if ($unified) {
    foreach ($profile in 'release','androidx','material') {
        $runtime = Join-Path $TemplateOutputs "$profile/runtime-template-$profile-unsigned.apk"
        & python -B "$PSScriptRoot/../../.github/actions/native-pair/verify_release.py" --template $runtime
        if ($LASTEXITCODE) { throw "Unexpected $profile runtime identity or flags." }
    }
}
Test-NativeArtifacts $Ide $Builder
$staging = New-Item -ItemType Directory -Path "$OutputDirectory.pending"
$editorApk = Join-Path $staging.FullName 'NeLua-IDE.apk'
$builderApk = Join-Path $staging.FullName 'NeLua-Builder.apk'
function Write-SignedCandidate([string]$Source, [string]$Target, [securestring]$Secret) {
    Write-Host ("Signing " + [IO.Path]::GetFileName($Target))
    $start = [Diagnostics.ProcessStartInfo]::new('java')
    $start.UseShellExecute = $false
    $start.RedirectStandardInput = $true
    $start.StandardInputEncoding = [Text.UTF8Encoding]::new($false)
    foreach ($item in (@('-jar',$signer,'sign','--ks',$store,'--ks-type','PKCS12','--ks-pass','stdin') +
            $aliasArgs + @('--v4-signing-enabled','false','--out',$Target,$Source))) {
        $start.ArgumentList.Add($item)
    }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $plain = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($Secret)
        try {
            for ($i = 0; $i -lt $Secret.Length; $i++) {
                $process.StandardInput.Write([char]([Runtime.InteropServices.Marshal]::ReadInt16($plain, 2 * $i) -band 65535))
            }
            $process.StandardInput.WriteLine()
        } finally {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($plain)
            $process.StandardInput.Close()
        }
        $process.WaitForExit()
        if ($process.ExitCode) { throw 'SDK signing failed. No verified release was published.' }
    } finally { $process.Dispose() }
}
$secret = Read-Host "NeLua | PKCS12 password for $store" -AsSecureString
try {
    Write-SignedCandidate $Ide $editorApk $secret
    if (!$unified) { Write-SignedCandidate $Builder $builderApk $secret }
} finally { $secret.Dispose() }
Test-NativeArtifacts $editorApk $builderApk
$mode = @('--unified')
if (!$unified) { $mode = @('--builder', $builderApk) }
& python -B "$PSScriptRoot/check_release_pair.py" --build-tools $BuildTools --ide $editorApk @mode --cert-sha256 $CertificateSha256 @previous
if ($LASTEXITCODE) { throw 'Signature or upgrade verification failed.' }
[IO.Directory]::Move($staging.FullName, [IO.Path]::GetFullPath($OutputDirectory, $PWD.Path))
Write-Host "Verified local candidate in $OutputDirectory"
if ($unified) { Write-Host 'Public redistribution requires separate D8 and dependency review.' }
