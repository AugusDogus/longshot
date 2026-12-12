param(
    [Parameter(Mandatory)][string]$Results,
    [Parameter(Mandatory)][string]$Checker,
    [string]$AndroidSdk = "$env:LOCALAPPDATA/Android/Sdk"
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../..").Path
$classes = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
$build = "$root/app/build/distance-replay"
$classpath = "$build;$classes;$AndroidSdk/platforms/android-35/android.jar"
$java = if ($env:JAVA_HOME) { "$env:JAVA_HOME/bin/java.exe" } else { 'java' }
$javac = if ($env:JAVA_HOME) { "$env:JAVA_HOME/bin/javac.exe" } else { 'javac' }
if (!(Test-Path "$classes/dev/longshot/pixel/FrameOverlap.class")) {
    throw 'Build the debug app before running the replay.'
}

# Reuse the independent harness checker and trace parser in a temporary compilation unit.
# Also run the same full-pixel scoring over the band where Frames places the splice.
New-Item -ItemType Directory -Path $build -Force | Out-Null
$source = Get-Content -LiteralPath $Checker -Raw
[IO.File]::WriteAllText("$build/Checker.java", "package dev.longshot.pixel;`n$source")
& $javac -cp $classpath -d $build "$build/Checker.java" "$PSScriptRoot/DistanceReplay.java"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $java -Xmx768m -cp $classpath dev.longshot.pixel.DistanceReplay $Results
exit $LASTEXITCODE
