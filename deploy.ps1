param(
    [string]$TargetDir = "E:\Games\DataLogger",
    [switch]$CopyDefaultGifs
)

$ErrorActionPreference = "Stop"
$RepoRoot = $PSScriptRoot
$RustDir = Join-Path $RepoRoot "dht22-logger"
$Manifest = Join-Path $RustDir "Cargo.toml"
$ExeSource = Join-Path $RustDir "target\release\DHT22.exe"

Write-Host "Building dht22-logger (release)..." -ForegroundColor Cyan
cargo build --release --manifest-path $Manifest
if ($LASTEXITCODE -ne 0) {
    throw "cargo build --release failed with exit code $LASTEXITCODE"
}

if (-not (Test-Path $TargetDir)) {
    New-Item -ItemType Directory -Force -Path $TargetDir | Out-Null
}

$RunningProc = Get-Process -Name "DHT22" -ErrorAction SilentlyContinue | Where-Object {
    $_.Path -and ($_.Path -eq (Join-Path $TargetDir "DHT22.exe"))
}
if ($RunningProc) {
    Write-Warning "DHT22.exe is currently running from $TargetDir. Close it from the system tray before replacing DHT22.exe."
    exit 1
}

Write-Host "Syncing runtime files to $TargetDir..." -ForegroundColor Cyan
Copy-Item -Path $ExeSource -Destination (Join-Path $TargetDir "DHT22.exe") -Force

$TargetTemplates = Join-Path $TargetDir "templates"
New-Item -ItemType Directory -Force -Path $TargetTemplates | Out-Null
Copy-Item -Path (Join-Path $RustDir "templates\index.html") -Destination (Join-Path $TargetTemplates "index.html") -Force
Copy-Item -Path (Join-Path $RustDir "icons8.ico") -Destination (Join-Path $TargetDir "icons8.ico") -Force

if ($CopyDefaultGifs) {
    $TargetGifs = Join-Path $TargetDir "gifs"
    New-Item -ItemType Directory -Force -Path $TargetGifs | Out-Null
    Copy-Item -Path (Join-Path $RepoRoot "gifs\*.gif") -Destination $TargetGifs -Force
    Write-Host "Copied default GIFs to $TargetGifs" -ForegroundColor Green
}

Write-Host "Deploy complete. Runtime data (sensor_log.db, display_config.json, existing gifs) preserved." -ForegroundColor Green
