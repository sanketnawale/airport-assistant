#requires -Version 5.1
# Runs flight-service in the foreground against the real Schiphol API.
# Uses the isolated live database and port so mock data is never mixed in.
# Credentials stay in the environment; the secret is prompted, never printed.

$ErrorActionPreference = 'Stop'
$repo = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$jar = Join-Path $repo 'services\flight-service\target\flight-service-0.1.0-SNAPSHOT.jar'
$logDir = Join-Path $repo 'logs\live'
$logFile = Join-Path $logDir 'flight-schiphol.log'
$container = 'cloudnova-smoke-pg'
$liveDb = 'cloudnova_live'

if (-not (Test-Path -LiteralPath $jar)) {
    throw "Jar not found: $jar`nBuild it with: .\mvnw.cmd -B -DskipTests package"
}
if (Get-NetTCPConnection -LocalPort 18090 -State Listen -ErrorAction SilentlyContinue) {
    throw 'Port 18090 is already in use. Stop the existing live flight-service first.'
}
$running = & docker inspect -f '{{.State.Running}}' $container 2>$null
if ($running -ne 'true') {
    throw "PostgreSQL container '$container' is not running. See scripts/smoke/README.md."
}
if ([string]::IsNullOrWhiteSpace($env:INTERNAL_TOKEN)) {
    throw 'Set INTERNAL_TOKEN to the same value in both live terminals before starting.'
}
if ([string]::IsNullOrWhiteSpace($env:SCHIPHOL_CLIENT_ID)) {
    throw 'Set SCHIPHOL_CLIENT_ID to the developer-portal client id before starting.'
}

$existingDb = & docker exec -e PGPASSWORD=smokepass $container psql -U cloudnova -d postgres `
    -tAc "SELECT 1 FROM pg_database WHERE datname='$liveDb'"
if ($LASTEXITCODE -ne 0) {
    throw 'Could not query PostgreSQL for the live database.'
}
if (($existingDb | Out-String).Trim() -ne '1') {
    & docker exec -e PGPASSWORD=smokepass $container psql -U cloudnova -d postgres `
        -v ON_ERROR_STOP=1 -c "CREATE DATABASE $liveDb"
    if ($LASTEXITCODE -ne 0) {
        throw "Could not create database '$liveDb'."
    }
}

$hadSecret = $null -ne $env:SCHIPHOL_CLIENT_SECRET
$originalSecret = $env:SCHIPHOL_CLIENT_SECRET
if ([string]::IsNullOrWhiteSpace($env:SCHIPHOL_CLIENT_SECRET)) {
    $secureSecret = Read-Host -AsSecureString 'Schiphol client secret (input hidden)'
    $secretPtr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureSecret)
    try {
        $env:SCHIPHOL_CLIENT_SECRET = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($secretPtr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($secretPtr)
    }
}
if ([string]::IsNullOrWhiteSpace($env:SCHIPHOL_CLIENT_SECRET)) {
    throw 'SCHIPHOL_CLIENT_SECRET is required when the live Schiphol provider is enabled.'
}

New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$env:SPRING_PROFILES_ACTIVE = 'live'
$env:DB_URL = "jdbc:postgresql://localhost:55432/$liveDb"
$env:DB_USERNAME = 'cloudnova'
$env:DB_PASSWORD = 'smokepass'
$env:RELAY_ENDPOINT = 'http://localhost:18091/internal/flight-events'
$env:PROVIDER_SCHIPHOL_ENABLED = 'true'
$env:SCHIPHOL_TENANT_ID = 'ams'
Remove-Item Env:PROVIDER_MOCK_ALPHA_ENABLED -ErrorAction SilentlyContinue
Remove-Item Env:PROVIDER_MOCK_BRAVO_ENABLED -ErrorAction SilentlyContinue
Remove-Item Env:MOCK_ALPHA_URL -ErrorAction SilentlyContinue
Remove-Item Env:MOCK_BRAVO_URL -ErrorAction SilentlyContinue

Write-Host "flight-service -> http://localhost:18090 (profile: live, database: $liveDb)" -ForegroundColor Cyan
Write-Host 'Provider: schiphol only; mock providers are disabled.' -ForegroundColor Cyan
Write-Host 'Credentials are read from the environment and are never printed.' -ForegroundColor DarkGray
Write-Host "Logs are echoed here and copied to $logFile" -ForegroundColor DarkGray
Write-Host 'Press Ctrl+C to stop.' -ForegroundColor DarkGray

$code = 0
try {
    & java -jar $jar --server.port=18090 2>&1 | Tee-Object -FilePath $logFile
    $code = $LASTEXITCODE
} finally {
    if ($hadSecret) {
        $env:SCHIPHOL_CLIENT_SECRET = $originalSecret
    } else {
        Remove-Item Env:SCHIPHOL_CLIENT_SECRET -ErrorAction SilentlyContinue
    }
}

if ($code -ne 0) {
    Write-Host "flight-service exited with code $code. Read the log above." -ForegroundColor Red
    Read-Host 'Press Enter to close'
}
