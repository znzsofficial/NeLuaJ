param(
    [Parameter(Mandatory)][string]$Ide,
    [Parameter(Mandatory)][string]$Builder,
    [Parameter(Mandatory)][string]$Template
)

# Trusted local Debug outputs. Run before installing the embedded IDE + Builder pair.
$ErrorActionPreference = 'Stop'
$marker = 'META-INF/nelua.runtime'
$expected = (Get-Content -LiteralPath "$PSScriptRoot/../../../runtime/core/src/main/resources/$marker" -Raw) -creplace '\r?\n\z',''
if ($expected -cnotmatch '^nelua-[0-9]+\z') { throw 'Invalid runtime marker in checkout' }

function Read-PairEntry([IO.Compression.ZipArchive]$Archive, [string]$Name) {
    $matchesFound = @($Archive.Entries | Where-Object FullName -CEQ $Name)
    if ($matchesFound.Count -ne 1) { throw "Expected exactly one $Name in $path" }
    return $matchesFound[0].Open()
}

foreach ($path in $Ide, $Template, $Builder) {
    $zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $path).Path)
    try {
        $reader = [IO.StreamReader]::new((Read-PairEntry $zip $marker), [Text.Encoding]::ASCII, $false)
        try { $actual = $reader.ReadToEnd() -creplace '\r?\n\z','' } finally { $reader.Dispose() }
        if ($actual -cne $expected) { throw "Expected $expected in $path" }
        if ($path -eq $Builder) {
            $stream = Read-PairEntry $zip 'assets/nelua-template.apk'
            try { $hash = (Get-FileHash -InputStream $stream).Hash } finally { $stream.Dispose() }
            if ($hash -ne (Get-FileHash -LiteralPath $Template).Hash) { throw 'Builder embeds a different template' }
        }
    } finally { $zip.Dispose() }
    [pscustomobject]@{ Contract = $actual; SHA256 = (Get-FileHash -LiteralPath $path).Hash; File = $path }
}
