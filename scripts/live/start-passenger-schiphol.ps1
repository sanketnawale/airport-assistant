#requires -Version 5.1
# Runs the single foreground Telegram poller against the real Schiphol-backed
# flight-service. Uses the isolated live database and refuses to start while
# the mock Telegram poller is still listening on port 18081.

$ErrorActionPreference = 'Stop'
$repo = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$jar = Join-Path $repo 'services\passenger-messaging-service\target\passenger-messaging-service-0.1.0-SNAPSHOT.jar'
$logDir = Join-Path $repo 'logs\live'
$logFile = Join-Path $logDir 'passenger-schiphol.log'
$container = 'cloudnova-smoke-pg'
$liveDb = 'cloudnova_live'

if (-not (Test-Path -LiteralPath $jar)) {
    throw "Jar not found: $jar`nBuild it with: .\mvnw.cmd -B -DskipTests package"
}
if (Get-NetTCPConnection -LocalPort 18091 -State Listen -ErrorAction SilentlyContinue) {
    throw 'Port 18091 is already in use. Stop the existing live passenger service first.'
}
if (Get-NetTCPConnection -LocalPort 18081 -State Listen -ErrorAction SilentlyContinue) {
    throw 'Port 18081 is in use. Stop the mock Telegram poller before starting the live poller.'
}
$running = & docker inspect -f '{{.State.Running}}' $container 2>$null
if ($running -ne 'true') {
    throw "PostgreSQL container '$container' is not running. See scripts/smoke/README.md."
}
if ([string]::IsNullOrWhiteSpace($env:INTERNAL_TOKEN)) {
    throw 'Set INTERNAL_TOKEN to the same value in both live terminals before starting.'
}
$existingDb = & docker exec -e PGPASSWORD=smokepass $container psql -U cloudnova -d postgres `
    -tAc "SELECT 1 FROM pg_database WHERE datname='$liveDb'"
if ($LASTEXITCODE -ne 0) {
    throw 'Could not query PostgreSQL for the live database.'
}
if (($existingDb | Out-String).Trim() -ne '1') {
    throw "Database '$liveDb' does not exist. Start the live flight-service once first."
}

$hadToken = $null -ne $env:TELEGRAM_BOT_TOKEN
$originalToken = $env:TELEGRAM_BOT_TOKEN
if ([string]::IsNullOrWhiteSpace($env:TELEGRAM_BOT_TOKEN)) {
    $secureToken = Read-Host -AsSecureString 'Telegram bot token (input hidden)'
    $tokenPtr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureToken)
    try {
        $env:TELEGRAM_BOT_TOKEN = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($tokenPtr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($tokenPtr)
    }
}
if ([string]::IsNullOrWhiteSpace($env:TELEGRAM_BOT_TOKEN)) {
    throw 'TELEGRAM_BOT_TOKEN is required when Telegram polling is enabled.'
}

New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$env:SPRING_PROFILES_ACTIVE = 'live'
$env:DB_URL = "jdbc:postgresql://localhost:55432/$liveDb"
$env:DB_USERNAME = 'cloudnova'
$env:DB_PASSWORD = 'smokepass'
$env:FLIGHT_SERVICE_URL = 'http://localhost:18090'
$env:JWT_AUDIENCE = 'airport-assistant'
$env:JWT_JWK_SET_URI = 'http://localhost:19999/jwks'
Remove-Item Env:JWT_ISSUER_URI -ErrorAction SilentlyContinue

$env:TELEGRAM_ENABLED = 'true'
$env:TELEGRAM_BOT_KEY = 'cloudnova-airport-bot-live'
$env:TELEGRAM_TENANT_ID = 'ams'
$env:TELEGRAM_PROVIDER_ID = 'schiphol'
$env:TELEGRAM_AIRPORT_IATA = 'AMS'
$env:TELEGRAM_AIRPORT_NAME = 'Amsterdam Airport Schiphol'
$env:TELEGRAM_AIRPORT_TIMEZONE = 'Europe/Amsterdam'
$env:TELEGRAM_SIMULATED_LABEL = ''
$env:TELEGRAM_API_BASE_URL = 'https://api.telegram.org'
$env:TELEGRAM_POLL_TIMEOUT_SECONDS = '25'
$env:TELEGRAM_POLL_INTERVAL_MS = '1000'
$env:TELEGRAM_LEASE_SECONDS = '90'
$env:TELEGRAM_DELIVERY_MAX_ATTEMPTS = '8'

Write-Host 'passenger-messaging-service -> http://localhost:18091 (profile: live)' -ForegroundColor Cyan
Write-Host 'Telegram source: schiphol / tenant ams; simulated label disabled.' -ForegroundColor Cyan
Write-Host 'Single Telegram consumer; the bot token is never printed.' -ForegroundColor DarkGray
Write-Host "Logs are echoed here and copied to $logFile" -ForegroundColor DarkGray
Write-Host 'Press Ctrl+C to stop.' -ForegroundColor DarkGray

$code = 0
try {
    & java -jar $jar --server.port=18091 2>&1 | Tee-Object -FilePath $logFile
    $code = $LASTEXITCODE
} finally {
    if ($hadToken) {
        $env:TELEGRAM_BOT_TOKEN = $originalToken
    } else {
        Remove-Item Env:TELEGRAM_BOT_TOKEN -ErrorAction SilentlyContinue
    }
}

if ($code -ne 0) {
    Write-Host "passenger-messaging-service exited with code $code. Read the log above." -ForegroundColor Red
    Read-Host 'Press Enter to close'
}
