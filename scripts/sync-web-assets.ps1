# Sync shared Car Browser Web UI assets from Android assets into HarmonyOS rawfile
$root = Split-Path -Parent $PSScriptRoot
$src = Join-Path $root "android-app\app\src\main\assets\web"
$dst = Join-Path $root "harmony-app\entry\src\main\resources\rawfile\web"

if (-not (Test-Path $src)) {
    Write-Error "Source web directory not found: $src"
    exit 1
}
New-Item -ItemType Directory -Force -Path $dst | Out-Null
Copy-Item -Recurse -Force (Join-Path $src "*") $dst
Write-Output "Synced shared Car Web UI -> $dst"
