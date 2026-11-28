#requires -Version 5.1
# Controlled mock-only E2E: change the mock provider's gate, then wait for the
# normal tracking poller, transactional outbox, relay, passenger ingest and
# delivery worker. This script never injects a flight event directly.
param(
    [string]$Tenant = 'ams-demo',
    [string]$Provider = 'mock-alpha',
    [string]$Flight = 'KL1234',
    [string]$Date = '2026-11-16',
    [string]$Direction = 'DEPARTURE',
    [string]$ProviderFlightId = 'AMS-KL1234-20261116',
    [int]$TimeoutSeconds = 180
)

$ErrorActionPreference = 'Stop'
$repo = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$container = 'cloudnova-smoke-pg'
$flightBase = 'http://localhost:18080'
$passengerBase = 'http://localhost:18081'

function Fail([string]$Message) {
    throw "E2E FAILED: $Message"
}

function DbRows([string]$Sql) {
    $output = & docker exec $container psql -U cloudnova -d cloudnova -t -A -F "`t" -c $Sql 2>&1
    if ($LASTEXITCODE -ne 0) {
        Fail "database query failed: $($output | Out-String)"
    }
    return (($output | Out-String).Trim())
}

function Wait-Until([string]$Description, [scriptblock]$Probe) {
    $started = Get-Date
    $deadline = $started.AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $value = & $Probe
        if ($value) {
            $elapsed = [int]((Get-Date) - $started).TotalSeconds
            Write-Host ("[OK] {0} ({1}s)" -f $Description, $elapsed) -ForegroundColor Green
            return $value
        }
        Start-Sleep -Seconds 5
    }
    Fail "timed out after ${TimeoutSeconds}s waiting for $Description"
}

function Assert-Health([string]$Name, [string]$Url) {
    try {
        $health = Invoke-RestMethod -Method Get -Uri "$Url/actuator/health" -TimeoutSec 5
        if ($health.status -ne 'UP') {
            Fail "$Name health is '$($health.status)'"
        }
        Write-Host "[OK] $Name health UP" -ForegroundColor Green
    } catch {
        Fail "$Name is not reachable at $Url"
    }
}

Assert-Health 'flight-service' $flightBase
Assert-Health 'passenger-messaging-service' $passengerBase

$subscriptionRows = DbRows @"
select fs.id, fs.provider_flight_id, fs.occurrence_id
from passengers.flight_subscription fs
join passengers.channel_identity ci on ci.passenger_id = fs.passenger_id
where fs.tenant_id = '$Tenant'
  and fs.provider_id = '$Provider'
  and fs.operating_flight_no = '$Flight'
  and fs.scheduled_date = '$Date'
  and fs.direction = '$Direction'
  and fs.cancelled_at is null
  and ci.channel = 'TELEGRAM'
  and ci.verified = true
"@
$subscriptions = @($subscriptionRows -split "`r?`n" | Where-Object { $_ -ne '' })
if ($subscriptions.Count -ne 1) {
    Fail "expected exactly one active verified Telegram subscription for $Flight $Date, found $($subscriptions.Count). Re-subscribe through the bot after deploying the canonical provider-flight-id fix."
}
$subscriptionId, $storedProviderFlightId, $occurrenceId = $subscriptions[0] -split "`t"
if ($storedProviderFlightId -ne $ProviderFlightId) {
    Fail "subscription provider_flight_id '$storedProviderFlightId' is not canonical '$ProviderFlightId'. Re-confirm through the bot after deploying the fix."
}
Write-Host "[OK] exactly one active Telegram-linked subscription with canonical provider flight id" -ForegroundColor Green

$occurrenceRows = DbRows @"
select gate, provider_flight_id
from flight.flight_occurrence
where id = '$occurrenceId'
"@
$occurrence = @($occurrenceRows -split "`r?`n" | Where-Object { $_ -ne '' })
if ($occurrence.Count -ne 1) {
    Fail "flight occurrence $occurrenceId not found"
}
$currentGate, $occurrenceProviderFlightId = $occurrence[0] -split "`t"
if ($occurrenceProviderFlightId -ne $ProviderFlightId) {
    Fail "occurrence provider_flight_id '$occurrenceProviderFlightId' is not '$ProviderFlightId'"
}
$newGate = if ($currentGate -eq 'D14') { 'D12' } else { 'D14' }
Write-Host "Baseline occurrence gate: $currentGate -> test gate: $newGate" -ForegroundColor Cyan

$baselineEventId = DbRows @"
select coalesce((
    select id::text from flight.outbox_event
    where occurrence_id = '$occurrenceId'
    order by created_at desc
    limit 1
), '')
"@
if ($baselineEventId -ne '') {
    Write-Host "Baseline outbox event: $baselineEventId" -ForegroundColor DarkGray
} else {
    Write-Host "Baseline outbox event: none for this occurrence" -ForegroundColor DarkGray
}

Write-Host "Changing mock provider gate through the mock source control endpoint..." -ForegroundColor Cyan
Invoke-RestMethod -Method Post -Uri "$flightBase/mock/alpha/v1/flights/$ProviderFlightId/gate" `
    -ContentType 'application/json' -Body (@{ gate = $newGate } | ConvertTo-Json) | Out-Null

$null = Wait-Until "normal tracking poller observed gate $newGate" {
    $gate = DbRows "select gate from flight.flight_occurrence where id = '$occurrenceId'"
    if ($gate -eq $newGate) { return $true }
    return $false
}

$eventRow = Wait-Until "transactional outbox contains the gate-change event" {
    $row = DbRows @"
select id, payload->'occurrence'->>'gate', coalesce(delivered_at::text, '')
from flight.outbox_event
where occurrence_id = '$occurrenceId'
order by created_at desc
limit 1
"@
    if ($row -eq '') { return $null }
    $parts = $row -split "`t"
    if ($parts[0] -eq $baselineEventId) { return $null }
    if ($parts[1] -ne $newGate) { return $null }
    return $row
}
$eventId, $eventGate, $eventDeliveredAt = $eventRow -split "`t"
Write-Host "Outbox event: $eventId gate=$eventGate" -ForegroundColor Cyan

$deliveredAt = Wait-Until "flight outbox relay delivered the event" {
    $value = DbRows "select coalesce(delivered_at::text, '') from flight.outbox_event where id = '$eventId'"
    if ($value -ne '') { return $value }
    return $null
}
Write-Host "Relay delivered_at: $deliveredAt" -ForegroundColor Cyan

$null = Wait-Until "passenger service stored the received event" {
    $count = DbRows "select count(*) from passengers.received_event where id = '$eventId'"
    if ($count -eq '1') { return $true }
    return $false
}

$taskRow = Wait-Until "delivery task created for the linked subscription" {
    $row = DbRows @"
select id, coalesce(delivered_at::text, ''), attempts, coalesce(last_error, ''),
       regexp_replace(message, E'[\r\n]+', ' | ', 'g')
from passengers.delivery_task
where event_id = '$eventId' and subscription_id = '$subscriptionId'
limit 1
"@
    if ($row -eq '') { return $null }
    return $row
}
$taskId, $taskDeliveredAt, $attempts, $lastError, $message = $taskRow -split "`t"

$taskDeliveredAt = Wait-Until "delivery worker completed the Telegram task" {
    $value = DbRows "select coalesce(delivered_at::text, '') from passengers.delivery_task where id = '$taskId'"
    if ($value -ne '') { return $value }
    return $null
}

if ($message -notmatch [regex]::Escape("Gate: $newGate")) {
    Fail "delivered message does not contain gate $newGate. Message: $message"
}

Write-Host ""
Write-Host "MOCK E2E PASSED" -ForegroundColor Green
Write-Host "occurrence: $occurrenceId"
Write-Host "gate: $currentGate -> $newGate (normal poller)"
Write-Host "outbox event: $eventId (delivered $deliveredAt)"
Write-Host "passenger received event: $eventId"
Write-Host "delivery task: $taskId (attempts $attempts, delivered $taskDeliveredAt)"
Write-Host "message: $message"
Write-Host ""
Write-Host "No event was injected into passenger-messaging-service; the mock source gate was changed and the normal pipeline was used." -ForegroundColor Yellow
Write-Host "The mock override remains $newGate for this process; rerunning alternates the gate." -ForegroundColor DarkGray
