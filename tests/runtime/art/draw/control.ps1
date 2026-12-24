# Run after building the IDE, in a new directory outside the working tree.
param([Parameter(Mandatory)][string]$Output, [Parameter(Mandatory)][string]$AndroidJar)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../../..").Path
$hostJar = (Resolve-Path "$root/runtime/android/build/libs/nelua-host.jar").Path
$platform = (Resolve-Path $AndroidJar).Path
if (Test-Path -LiteralPath $Output) { throw 'Expected a fresh output directory' }
$folder = (New-Item -ItemType Directory -Path $Output).FullName
$project = "$folder/DrawControl"
$classes = "$folder/classes"
New-Item -ItemType Directory -Path $classes, "$project/libs" | Out-Null
# Compile against the same host drawing ABI. Only the hand-written project class enters the JAR.
& "$env:JAVA_HOME/bin/javac" --release 8 -proc:none -classpath "$platform;$hostJar" -d $classes `
    "$root/runtime/host/src/android/java/com/nekolaska/ui/ViewFrame.java" "$PSScriptRoot/control/demo/MeterView.java"
if ($LASTEXITCODE) { throw 'Cannot compile View control' }
& "$env:JAVA_HOME/bin/jar" --create --file "$project/libs/meter.jar" -C $classes demo/MeterView.class
if ($LASTEXITCODE) { throw 'Cannot package View control' }
$source = "$root/tests/runtime/pipeline/ProbeDraw"
Copy-Item "$source/nelua.json" $project
$entry = [IO.File]::ReadAllText("$source/main.lua")
if (!$entry.StartsWith('--@preview-view ')) { throw 'Missing preview declaration' }
[IO.File]::WriteAllText("$project/main.lua", ('-- Java control' + $entry.Substring($entry.IndexOf("`n"))))
