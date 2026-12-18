# MBB-Web build script
param(
    [string]$Bot = "D:\CodeX\Projects\MoBoxBot\out\MoBoxBot.jar"
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$srcJava = Join-Path $root "src\main\java"
$srcResources = Join-Path $root "src\main\resources"
$outDir = Join-Path $root "out"
$buildDir = Join-Path $outDir "build"
$classesDir = Join-Path $buildDir "classes"
$jarPath = Join-Path $outDir "MBB-Web.jar"

Write-Host "==== MBB-Web build ===="

if (-not (Test-Path -LiteralPath $Bot)) {
    Write-Host "MoBoxBot.jar not found: $Bot"
    exit 1
}

if (Test-Path -LiteralPath $buildDir) { Remove-Item -LiteralPath $buildDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $classesDir | Out-Null
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

$javaFiles = @(Get-ChildItem -LiteralPath $srcJava -Recurse -File -Filter *.java |
    Select-Object -ExpandProperty FullName)
if ($javaFiles.Count -eq 0) {
    Write-Host "Java sources not found: $srcJava"
    exit 1
}
Write-Host ("Compiling source files: " + $javaFiles.Count)
& javac -encoding UTF-8 -cp $Bot -d $classesDir $javaFiles
if ($LASTEXITCODE -ne 0) {
    Write-Host "Compilation failed."
    exit 1
}

Copy-Item -Path (Join-Path $srcResources "*") -Destination $classesDir -Recurse -Force

if (Test-Path -LiteralPath $jarPath) { Remove-Item -LiteralPath $jarPath -Force }
Push-Location $classesDir
& jar cf $jarPath .
Pop-Location
if ($LASTEXITCODE -ne 0) {
    Write-Host "Packaging failed."
    exit 1
}

$size = [math]::Round((Get-Item -LiteralPath $jarPath).Length / 1KB,1)
Write-Host ("Build complete: " + $jarPath + " (" + $size + " KB)")
