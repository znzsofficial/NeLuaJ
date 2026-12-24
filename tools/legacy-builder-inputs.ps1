# Stage only the comparison build's inputs. Never modify the independent Builder checkout.
param([Parameter(Mandatory)][string]$Destination)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$target = (New-Item -ItemType Directory -Path $Destination).FullName
function Stage([string]$Source, [string]$Relative = $Source) {
    $out = Join-Path $target $Relative
    [void][IO.Directory]::CreateDirectory((Split-Path -Parent $out))
    Copy-Item -LiteralPath (Join-Path $root $Source) -Destination $out -Recurse
}

# Keep the paths used in the compiler's source fingerprint. Only the Android
# source set and the default compiler JAR use the historical Builder layout.
Stage 'gradle/nelua-phone-pair.gradle.kts'
Stage 'gradle/libs.versions.toml'
foreach ($module in 'language/frontend','compiler/application','compiler/phone','compiler/jvm') {
    Stage "$module/build.gradle.kts"
    Stage "$module/src/main"
}
Stage 'language/frontend/src/lexer'
Stage 'compiler/jvm/src/dex'
Stage 'runtime/host/src/android/java' 'runtime-host/src/android/java'
Stage 'compiler/phone/build/libs/nelua-phone-builder.jar' 'phone-compiler/build/libs/nelua-phone-builder.jar'
