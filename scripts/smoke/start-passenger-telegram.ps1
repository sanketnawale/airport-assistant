#requires -Version 5.1
# Runs the single Telegram poller in the foreground with all smoke settings.
# Stop any existing passenger service first; this script refuses to share port 18081.
param(
    [int]$PollTimeoutSeconds = 10
)

$ErrorActionPreference = 'Stop'
if ($PollTimeoutSeconds -lt 1 -or $PollTimeoutSeconds -ge 60) {
    throw 'PollTimeoutSeconds must be between 1 and 59 because the lease is 60 seconds.'
}
$repo = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$jar = Join-Path $repo 'services\passenger-messaging-service\target\passenger-messaging-service-0.1.0-SNAPSHOT.jar'
$logDir = Join-Path $repo 'logs\smoke'
$logFile = Join-Path $logDir 'passenger-telegram.log'

if (-not (Test-Path -LiteralPath $jar)) {
    throw "Jar not found: $jar`nBuild it with: .\mvnw.cmd -B -pl services/passenger-messaging-service -am -DskipTests package"
}
if (-not (Test-Path -LiteralPath $logDir)) {
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null
}

$running = & docker inspect -f '{{.State.Running}}' cloudnova-smoke-pg 2>$null
if ($running -ne 'true') {
    throw "PostgreSQL container 'cloudnova-smoke-pg' is not running. See scripts/smoke/README.md."
}

$listener = Get-NetTCPConnection -LocalPort 18081 -State Listen -ErrorAction SilentlyContinue
if ($listener) {
    throw "Port 18081 is already in use. Stop the existing passenger service; this script is the only Telegram poller."
}

$env:DB_URL = 'jdbc:postgresql://localhost:55432/cloudnova'
$env:DB_USERNAME = 'cloudnova'
$env:DB_PASSWORD = 'smokepass'
$env:INTERNAL_TOKEN = 'smoke-token'
$env:FLIGHT_SERVICE_URL = 'http://localhost:18080'
$env:JWT_AUDIENCE = 'airport-assistant'
$env:JWT_JWK_SET_URI = 'http://localhost:19999/jwks'
Remove-Item Env:JWT_ISSUER_URI -ErrorAction SilentlyContinue

$env:TELEGRAM_ENABLED = 'true'
$env:TELEGRAM_BOT_KEY = 'cloudnova-airport-bot'
$env:TELEGRAM_TENANT_ID = 'ams-demo'
$env:TELEGRAM_PROVIDER_ID = 'mock-alpha'
$env:TELEGRAM_AIRPORT_IATA = 'AMS'
$env:TELEGRAM_AIRPORT_NAME = 'Amsterdam Airport Schiphol'
$env:TELEGRAM_AIRPORT_TIMEZONE = 'Europe/Amsterdam'
$env:TELEGRAM_SIMULATED_LABEL = 'SIMULATED TEST - MOCK FLIGHT, NOT SCHIPHOL'
$env:TELEGRAM_API_BASE_URL = 'https://api.telegram.org'
$env:TELEGRAM_POLL_TIMEOUT_SECONDS = [string]$PollTimeoutSeconds
$env:TELEGRAM_POLL_INTERVAL_MS = '1000'
$env:TELEGRAM_LEASE_SECONDS = '60'
$env:TELEGRAM_DELIVERY_MAX_ATTEMPTS = '8'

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

Write-Host "passenger-messaging-service -> http://localhost:18081" -ForegroundColor Cyan
Write-Host "Telegram polling: single foreground consumer, poll timeout ${PollTimeoutSeconds}s, request timeout $($PollTimeoutSeconds + 15)s" -ForegroundColor Cyan
Write-Host 'Bot token will be read from the environment by the JVM and is never printed.' -ForegroundColor DarkGray
Write-Host "Logs are echoed here and copied to $logFile" -ForegroundColor DarkGray
Write-Host 'Press Ctrl+C to stop.' -ForegroundColor DarkGray

$code = 0
try {
    & java -jar $jar --server.port=18081 2>&1 | Tee-Object -FilePath $logFile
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
