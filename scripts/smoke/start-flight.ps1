#requires -Version 5.1
# Runs flight-service in the FOREGROUND. Do not close this terminal while smoke testing.
# Start PostgreSQL first: see scripts/smoke/README.md.

$ErrorActionPreference = 'Stop'
$repo = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$jar = Join-Path $repo 'services\flight-service\target\flight-service-0.1.0-SNAPSHOT.jar'
$logDir = Join-Path $repo 'logs\smoke'
$logFile = Join-Path $logDir 'flight.log'

if (-not (Test-Path -LiteralPath $jar)) {
    throw "Jar not found: $jar`nBuild it with: .\mvnw.cmd -B -DskipTests package"
}
$running = & docker inspect -f '{{.State.Running}}' cloudnova-smoke-pg 2>$null
if ($running -ne 'true') {
    throw "PostgreSQL container 'cloudnova-smoke-pg' is not running. See scripts/smoke/README.md."
}
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$env:DB_URL = 'jdbc:postgresql://localhost:55432/cloudnova'
$env:DB_USERNAME = 'cloudnova'
$env:DB_PASSWORD = 'smokepass'
$env:INTERNAL_TOKEN = 'smoke-token'
$env:SPRING_PROFILES_ACTIVE = 'mocksource'
$env:PROVIDER_MOCK_ALPHA_ENABLED = 'true'
$env:PROVIDER_MOCK_BRAVO_ENABLED = 'true'
$env:MOCK_ALPHA_URL = 'http://localhost:18080/mock/alpha/v1'
$env:MOCK_BRAVO_URL = 'http://localhost:18080/mock/bravo/v1'
$env:RELAY_ENDPOINT = 'http://localhost:18081/internal/flight-events'

Write-Host "flight-service -> http://localhost:18080 (profile: mocksource)" -ForegroundColor Cyan
Write-Host "Logs are echoed here and copied to $logFile" -ForegroundColor DarkGray
Write-Host "Press Ctrl+C to stop." -ForegroundColor DarkGray

& java -jar $jar --server.port=18080 2>&1 | Tee-Object -FilePath $logFile
$code = $LASTEXITCODE
if ($code -ne 0) {
    Write-Host "flight-service exited with code $code. Read the log above." -ForegroundColor Red
    Read-Host 'Press Enter to close'
}
