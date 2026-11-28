<#
.SYNOPSIS
One-shot live check for the Schiphol Public Flight API v4 connector.

.DESCRIPTION
Obtains an OAuth 2.0 client-credentials token and requests one page of
flights. It makes exactly two HTTP requests (token + one flight page), does
not retry, does not write any data to disk and never prints the client secret
or the access token.

Required environment variables:
  SCHIPHOL_CLIENT_ID
  SCHIPHOL_CLIENT_SECRET

Optional environment variables:
  SCHIPHOL_BASE_URL   default https://api.schiphol.nl/public/public-flights/v4
  SCHIPHOL_TOKEN_URL  default https://api.auth.schiphol.nl/oauth/token
  SCHIPHOL_AUDIENCE   default https://api.schiphol.nl/public

.Example
  .\scripts\smoke\check-schiphol.ps1
  .\scripts\smoke\check-schiphol.ps1 -ScheduleDate 2026-11-16 -Direction A
#>
[CmdletBinding()]
param(
    [string]$ScheduleDate = (Get-Date).ToString('yyyy-MM-dd'),
    [ValidateSet('A', 'D')]
    [string]$Direction = 'D'
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

function Get-EnvOrDefault {
    param([string]$Name, [string]$Default)
    $value = [Environment]::GetEnvironmentVariable($Name)
    if ([string]::IsNullOrWhiteSpace($value)) { return $Default }
    return $value
}

function Write-Failure {
    param([string]$Message)
    Write-Host "FAILED: $Message"
    exit 1
}

if (-not $ScheduleDate -match '^\d{4}-\d{2}-\d{2}$') {
    Write-Failure "ScheduleDate must be yyyy-MM-dd"
}

$clientId = [Environment]::GetEnvironmentVariable('SCHIPHOL_CLIENT_ID')
$clientSecret = [Environment]::GetEnvironmentVariable('SCHIPHOL_CLIENT_SECRET')
if ([string]::IsNullOrWhiteSpace($clientId)) {
    Write-Host 'Missing environment variable SCHIPHOL_CLIENT_ID.'
    exit 2
}
if ([string]::IsNullOrWhiteSpace($clientSecret)) {
    Write-Host 'Missing environment variable SCHIPHOL_CLIENT_SECRET.'
    exit 2
}

$baseUrl = (Get-EnvOrDefault 'SCHIPHOL_BASE_URL' 'https://api.schiphol.nl/public/public-flights/v4').TrimEnd('/')
$tokenUrl = Get-EnvOrDefault 'SCHIPHOL_TOKEN_URL' 'https://api.auth.schiphol.nl/oauth/token'
$audience = Get-EnvOrDefault 'SCHIPHOL_AUDIENCE' 'https://api.schiphol.nl/public'

Write-Host "Requesting a token from $tokenUrl (audience $audience)..."

$tokenBody = @{
    grant_type    = 'client_credentials'
    client_id     = $clientId
    client_secret = $clientSecret
    audience      = $audience
}

try {
    $token = Invoke-RestMethod -Method Post -Uri $tokenUrl `
        -ContentType 'application/x-www-form-urlencoded' `
        -Body $tokenBody -TimeoutSec 20
} catch {
    $status = $_.Exception.Response.StatusCode.value__
    if ($status) {
        Write-Failure "token request returned HTTP $status (check Client ID, secret and audience)"
    }
    Write-Failure 'token request failed (network or TLS error)'
}

if (-not $token.access_token) {
    Write-Failure 'token response has no access_token'
}

Write-Host "Token acquired (type=$($token.token_type), expires_in=$($token.expires_in)s)."

$headers = @{
    Authorization = "Bearer $($token.access_token)"
    Accept        = 'application/json'
}
$uri = "$baseUrl/flights?scheduleDate=$ScheduleDate&flightDirection=$Direction&page=0&sort=%2BscheduleTime"

try {
    $response = Invoke-WebRequest -Uri $uri -Headers $headers -TimeoutSec 20 -UseBasicParsing
} catch {
    $status = $_.Exception.Response.StatusCode.value__
    if ($status -eq 401) {
        Write-Failure 'flight request returned HTTP 401 (token rejected)'
    }
    if ($status -eq 403) {
        Write-Failure 'flight request returned HTTP 403 (subscription not approved?)'
    }
    if ($status -eq 429) {
        $retryAfter = $_.Exception.Response.Headers['Retry-After']
        Write-Failure "flight request returned HTTP 429 (Retry-After: $retryAfter)"
    }
    if ($status) {
        Write-Failure "flight request returned HTTP $status"
    }
    Write-Failure 'flight request failed (network or TLS error)'
}

if ($response.StatusCode -eq 204) {
    Write-Host "HTTP 204: no flights returned for $ScheduleDate ($Direction)."
    exit 0
}

$data = $response.Content | ConvertFrom-Json
$flights = @($data.flights)
Write-Host "HTTP $($response.StatusCode): flights=$($flights.Count) for $ScheduleDate ($Direction)."

if ($flights.Count -gt 0) {
    $first = $flights[0]
    $states = @($first.publicFlightState.flightStates) -join ','
    Write-Host ("First flight: id={0} name={1} main={2} status={3} schedule={4} terminal={5} gate={6}" -f `
        $first.id, $first.flightName, $first.mainFlight, $states, `
        $first.scheduleDateTime, $first.terminal, $first.gate)
}

$link = $response.Headers['Link']
if ($link) {
    Write-Host "Link header: $link"
}

Write-Host 'OK: the connector endpoints and credentials work. This script stores no API data.'
exit 0
