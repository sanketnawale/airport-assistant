#requires -Version 5.1
# Runs passenger-messaging-service in the FOREGROUND. Do not close this terminal while smoke testing.
# Start PostgreSQL first: see scripts/smoke/README.md.

$ErrorActionPreference = 'Stop'
$repo = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$jar = Join-Path $repo 'services\passenger-messaging-service\target\passenger-messaging-service-0.1.0-SNAPSHOT.jar'
$logDir = Join-Path $repo 'logs\smoke'
$logFile = Join-Path $logDir 'passenger.log'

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
$env:JWT_AUDIENCE = 'airport-assistant'
# Not fetched at startup; JWKS is loaded lazily when a JWT is first validated.
$env:JWT_JWK_SET_URI = 'http://localhost:19999/jwks'
Remove-Item Env:JWT_ISSUER_URI -ErrorAction SilentlyContinue

Write-Host "passenger-messaging-service -> http://localhost:18081" -ForegroundColor Cyan
Write-Host "Logs are echoed here and copied to $logFile" -ForegroundColor DarkGray
Write-Host "Press Ctrl+C to stop." -ForegroundColor DarkGray

& java -jar $jar --server.port=18081 2>&1 | Tee-Object -FilePath $logFile
$code = $LASTEXITCODE
if ($code -ne 0) {
    Write-Host "passenger-messaging-service exited with code $code. Read the log above." -ForegroundColor Red
    Read-Host 'Press Enter to close'
}
