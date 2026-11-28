param(
    [string]$Token = "dev-media-token-change-me",
    [switch]$Install,
    [switch]$SkipModels
)

$ErrorActionPreference = "Stop"
$root = Resolve-Path (Join-Path $PSScriptRoot "..\..")
$service = Join-Path $root "services\media-processing-service"
$venv = Join-Path $service ".venv"
$python = Join-Path $venv "Scripts\python.exe"

if (Get-NetTCPConnection -LocalPort 8090 -State Listen -ErrorAction SilentlyContinue) {
    throw "Port 8090 is already in use. Use the existing media service or choose another port."
}

if ($Install -or -not (Test-Path -LiteralPath $python)) {
    if (-not (Test-Path -LiteralPath $python)) {
        python -m venv $venv
    }
    & $python -m pip install --upgrade pip
    & $python -m pip install -r (Join-Path $service "requirements-dev.txt")
}

$env:MEDIA_TOKEN = $Token
$env:MEDIA_HOST = "127.0.0.1"
$env:MEDIA_PORT = "8090"
$env:MEDIA_MODEL_DIR = Join-Path $service "models"
$env:MEDIA_CACHE_DIR = Join-Path $service "cache"
if ($SkipModels) {
    $env:MEDIA_LOAD_MODELS = "false"
} else {
    $env:MEDIA_LOAD_MODELS = "true"
}
$env:PYTHONPATH = $service

Write-Host "Starting media processing on http://127.0.0.1:8090"
Write-Host "Set MEDIA_TOKEN to the same value and MEDIA_PROCESSING_URL=http://127.0.0.1:8090 in the passenger service."
Write-Host "Readiness: http://127.0.0.1:8090/health/ready"
Push-Location $service
try {
    & $python -m uvicorn app.asgi:app --host 127.0.0.1 --port 8090 --workers 1
} finally {
    Pop-Location
}
