#requires -Version 5.1
# Bounded smoke check. Run from a FOURTH PowerShell terminal after starting the
# three services in their own foreground terminals.
# Health failure prints the service's log tail and exits immediately (code 1).
#
# A provider instance is bound to one tenant, so the smoke test must use the
# tenant configured for mock-alpha (ams-demo) instead of inventing one. Run
# isolation comes from fresh passenger/event identifiers and from scoping
# "new rows" assertions to $runStartUtc. Rows from earlier runs are reused or
# left untouched (never deleted to make a check pass).

param(
    [int]$TimeoutSeconds = 90
)

$ErrorActionPreference = 'Stop'
$repo = (Get-Item $PSScriptRoot).Parent.Parent.FullName
$logDir = Join-Path $repo 'logs\smoke'
$token = 'smoke-token'

$runTag = (Get-Date -Format 'MMddHHmmss') + '-' + (Get-Random -Minimum 1000 -Maximum 9999)
# Must match app.providers.mock-alpha.tenant-id; the service rejects a mismatch.
$tenant = 'ams-demo'
$runStartUtc = (Get-Date).ToUniversalTime().ToString('yyyy-MM-dd HH:mm:ss')
$providerFlightId = 'AMS-KL1234-20261116'
$scheduledDate = '2026-11-16'

$services = @(
    [pscustomobject]@{ Name = 'flight-service';              Port = 18080; Log = (Join-Path $logDir 'flight.log') },
    [pscustomobject]@{ Name = 'passenger-messaging-service'; Port = 18081; Log = (Join-Path $logDir 'passenger.log') },
    [pscustomobject]@{ Name = 'staff-admin-service';         Port = 18082; Log = (Join-Path $logDir 'staff.log') }
)
$flightLog = $services[0].Log
$passengerLog = $services[1].Log

function Show-LogTail {
    param([string]$Path)
    if (Test-Path -LiteralPath $Path) {
        Write-Host "--- last 40 lines of $Path ---" -ForegroundColor Yellow
        Get-Content -LiteralPath $Path -Tail 40
    }
    else {
        Write-Host "No log file at $Path - read the service's own terminal." -ForegroundColor Yellow
    }
}

function Fail {
    param([string]$Message, [string]$LogPath)
    Write-Host "[FAIL] $Message" -ForegroundColor Red
    if ($LogPath) { Show-LogTail -Path $LogPath }
    exit 1
}

function Assert-Equal {
    param($Actual, $Expected, [string]$Message, [string]$LogPath)
    if ("$Actual" -ne "$Expected") {
        Fail -Message "$Message (expected '$Expected', got '$Actual')" -LogPath $LogPath
    }
}

function Invoke-Psql {
    param([string]$Sql)
    $output = & docker exec cloudnova-smoke-pg psql -U cloudnova -d cloudnova -v ON_ERROR_STOP=1 -tAc $Sql 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "psql failed: $($output -join ' ')"
    }
    return (($output | Select-Object -First 1) -as [string]).Trim()
}

Write-Host "Smoke run $runTag (provider tenant $tenant, started $runStartUtc UTC)" -ForegroundColor Cyan

Write-Host 'Checking PostgreSQL container...' -ForegroundColor Cyan
$running = & docker inspect -f '{{.State.Running}}' cloudnova-smoke-pg 2>$null
if ($running -ne 'true') {
    Write-Host "[FAIL] Container 'cloudnova-smoke-pg' is not running." -ForegroundColor Red
    Write-Host 'Start it with the docker run command in scripts/smoke/README.md.'
    exit 1
}
Write-Host '[OK] PostgreSQL is running' -ForegroundColor Green

foreach ($svc in $services) {
    Write-Host "Waiting up to ${TimeoutSeconds}s for $($svc.Name) health..." -ForegroundColor Cyan
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $up = $false
    while ((Get-Date) -lt $deadline) {
        try {
            $health = Invoke-RestMethod -Uri "http://localhost:$($svc.Port)/actuator/health" -TimeoutSec 3
            if ($health.status -eq 'UP') { $up = $true; break }
        }
        catch { }
        Start-Sleep -Seconds 2
    }
    if (-not $up) {
        Fail -Message "$($svc.Name) did not become healthy on port $($svc.Port) within ${TimeoutSeconds}s" -LogPath $svc.Log
    }
    Write-Host "[OK] $($svc.Name) health UP on port $($svc.Port)" -ForegroundColor Green
}

Write-Host 'Checking mock provider endpoint...' -ForegroundColor Cyan
try {
    $mock = Invoke-RestMethod -Uri 'http://localhost:18080/mock/alpha/v1/flights' -TimeoutSec 5
}
catch {
    Fail -Message "GET /mock/alpha/v1/flights failed: $($_.Exception.Message)" -LogPath $flightLog
}
Write-Host '[OK] mock-alpha feed readable' -ForegroundColor Green

$subscribeBody = @{
    tenantId              = $tenant
    providerId            = 'mock-alpha'
    operatingFlightNumber = 'KL1234'
    scheduledDate         = $scheduledDate
    direction             = 'DEPARTURE'
} | ConvertTo-Json
$headers = @{ 'X-Internal-Token' = $token }

Write-Host 'Subscribing twice (idempotency and scoped rows)...' -ForegroundColor Cyan
try {
    $first = Invoke-RestMethod -Method Post -Uri 'http://localhost:18080/internal/subscriptions' `
        -Headers $headers -ContentType 'application/json' -Body $subscribeBody -TimeoutSec 10
    $second = Invoke-RestMethod -Method Post -Uri 'http://localhost:18080/internal/subscriptions' `
        -Headers $headers -ContentType 'application/json' -Body $subscribeBody -TimeoutSec 10
}
catch {
    Fail -Message "POST /internal/subscriptions failed: $($_.Exception.Message)" -LogPath $flightLog
}
Assert-Equal $second.occurrenceId $first.occurrenceId 'Subscribe is not idempotent (occurrence changed)' $flightLog
Assert-Equal $second.trackingJobId $first.trackingJobId 'Subscribe is not idempotent (job changed)' $flightLog
$occurrenceId = $first.occurrenceId
Write-Host "[OK] same occurrence/job: $occurrenceId" -ForegroundColor Green

# Repeated subscriptions must reuse the one canonical occurrence for this
# identity and keep exactly one shared tracking job. The feed contains KL1234,
# KL1235 and U24098; nothing else may be created during this run.
$identityCount = Invoke-Psql "select count(*) from flight.flight_occurrence where tenant_id='$tenant' and provider_id='mock-alpha' and provider_flight_id='$providerFlightId' and scheduled_date='$scheduledDate' and direction='DEPARTURE';"
$jobForOccurrence = Invoke-Psql "select count(*) from flight.tracking_job where occurrence_id='$occurrenceId';"
$siblingCreated = Invoke-Psql "select count(*) from flight.flight_occurrence where tenant_id='$tenant' and operating_flight_no <> 'KL1234' and created_at >= '$runStartUtc'::timestamptz;"
$extraJobsCreated = Invoke-Psql "select count(*) from flight.tracking_job j join flight.flight_occurrence o on o.id = j.occurrence_id where o.tenant_id='$tenant' and o.operating_flight_no <> 'KL1234' and j.created_at >= '$runStartUtc'::timestamptz;"
Assert-Equal $identityCount 1 'Expected exactly one occurrence for the canonical identity' $flightLog
Assert-Equal $jobForOccurrence 1 'Expected exactly one tracking job for the tested occurrence' $flightLog
Assert-Equal $siblingCreated 0 'Subscribing to KL1234 stored other flights from the feed' $flightLog
Assert-Equal $extraJobsCreated 0 'Subscribing to KL1234 created jobs for other flights' $flightLog
Write-Host '[OK] exactly one occurrence reused and exactly one tracking job for the tested flight' -ForegroundColor Green

Write-Host 'Seeding a synthetic subscribed passenger...' -ForegroundColor Cyan
$passengerId = [guid]::NewGuid().ToString()
$channelId = [guid]::NewGuid().ToString()
$subscriptionId = [guid]::NewGuid().ToString()
$channelRef = "$runTag-telegram"
$seedSql = @"
insert into passengers.passenger (id, tenant_id, display_name) values ('$passengerId', '$tenant', 'Smoke Passenger');
insert into passengers.channel_identity (id, passenger_id, channel, external_ref, verified) values ('$channelId', '$passengerId', 'TELEGRAM', '$channelRef', true);
insert into passengers.flight_subscription (id, passenger_id, tenant_id, provider_id, provider_flight_id, operating_flight_no, scheduled_date, direction, occurrence_id) values ('$subscriptionId', '$passengerId', '$tenant', 'mock-alpha', '$providerFlightId', 'KL1234', '$scheduledDate', 'DEPARTURE', '$occurrenceId');
"@
try {
    $seedOut = & docker exec cloudnova-smoke-pg psql -U cloudnova -d cloudnova -v ON_ERROR_STOP=1 -c $seedSql 2>&1
    if ($LASTEXITCODE -ne 0) { throw "seed failed: $($seedOut -join ' ')" }
}
catch {
    Fail -Message "Could not seed passenger/subscription: $($_.Exception.Message)" $passengerLog
}
Write-Host "[OK] passenger $passengerId subscribed to $providerFlightId" -ForegroundColor Green

# Real event contract: routing fields (providerId, providerFlightId,
# scheduledDate) plus display fields. Missing routing fields is a separate,
# explicit negative case below.
$eventId = [guid]::NewGuid().ToString()
$eventPayload = [ordered]@{
    eventId               = $eventId
    eventType             = 'FLIGHT_UPDATED'
    tenantId              = $tenant
    providerId            = 'mock-alpha'
    providerFlightId      = $providerFlightId
    scheduledDate         = $scheduledDate
    direction             = 'DEPARTURE'
    operatingFlightNumber = 'KL1234'
    changes               = @('gate')
    occurrence            = [ordered]@{ status = 'DELAYED'; gate = 'D12' }
} | ConvertTo-Json -Compress -Depth 5

$eventBody = @{
    eventId   = $eventId
    eventType = 'FLIGHT_UPDATED'
    tenantId  = $tenant
    payload   = $eventPayload
} | ConvertTo-Json

Write-Host 'Ingesting a routing event and its duplicate...' -ForegroundColor Cyan
try {
    $valid1 = Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/internal/flight-events' `
        -Headers $headers -ContentType 'application/json' -Body $eventBody -TimeoutSec 10
    $valid2 = Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/internal/flight-events' `
        -Headers $headers -ContentType 'application/json' -Body $eventBody -TimeoutSec 10
}
catch {
    Fail -Message "POST /internal/flight-events failed: $($_.Exception.Message)" $passengerLog
}
Assert-Equal $valid1.accepted 'True' 'Routing event was not accepted' $passengerLog
Assert-Equal $valid1.duplicate 'False' 'First routing event was reported as duplicate' $passengerLog
Assert-Equal $valid1.routed 'True' 'Routing event was not routed' $passengerLog
Assert-Equal $valid1.quarantined 'False' 'Routing event was quarantined' $passengerLog
Assert-Equal $valid2.duplicate 'True' 'Duplicate event was not reported as duplicate' $passengerLog

# Ingest fans out to every matching verified subscription, including
# subscriptions left by earlier runs under the same provider tenant. The
# run-scoped claim is: exactly one task for THIS run's synthetic subscription,
# and the API's task count equals the number of matching verified
# subscriptions. Nothing is deleted.
$expectedTasks = Invoke-Psql "select count(*) from passengers.flight_subscription s join passengers.channel_identity c on c.passenger_id = s.passenger_id and c.verified where s.tenant_id='$tenant' and s.provider_id='mock-alpha' and s.provider_flight_id='$providerFlightId' and s.scheduled_date='$scheduledDate' and s.direction='DEPARTURE';"
Assert-Equal $valid1.deliveryTasks $expectedTasks 'API delivery task count does not match matching verified subscriptions' $passengerLog
$taskCount = Invoke-Psql "select count(*) from passengers.delivery_task where event_id='$eventId' and subscription_id='$subscriptionId';"
Assert-Equal $taskCount 1 'Expected exactly one delivery task for this run subscription' $passengerLog
$taskChannel = Invoke-Psql "select channel from passengers.delivery_task where event_id='$eventId' and subscription_id='$subscriptionId';"
Assert-Equal $taskChannel 'TELEGRAM' 'Delivery task channel is wrong' $passengerLog
$eventTasks = Invoke-Psql "select count(*) from passengers.delivery_task where event_id='$eventId';"
Assert-Equal $eventTasks $expectedTasks 'Duplicate event changed the total task count for this event' $passengerLog
Write-Host "[OK] routed event created one task for this subscription (fan-out $expectedTasks verified subscriber(s)); duplicate created none" -ForegroundColor Green

Write-Host 'Ingesting an unroutable event (negative case)...' -ForegroundColor Cyan
$badEventId = [guid]::NewGuid().ToString()
$badPayload = '{"operatingFlightNumber":"KL1234","occurrence":{"status":"DELAYED"}}'
$badBody = @{
    eventId   = $badEventId
    eventType = 'FLIGHT_UPDATED'
    tenantId  = $tenant
    payload   = $badPayload
} | ConvertTo-Json
try {
    $bad = Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/internal/flight-events' `
        -Headers $headers -ContentType 'application/json' -Body $badBody -TimeoutSec 10
}
catch {
    Fail -Message "Unroutable event POST failed unexpectedly: $($_.Exception.Message)" $passengerLog
}
Assert-Equal $bad.accepted 'True' 'Unroutable event should still be stored (quarantine, not drop)' $passengerLog
Assert-Equal $bad.quarantined 'True' 'Unroutable event was not quarantined' $passengerLog
Assert-Equal $bad.routed 'False' 'Unroutable event was counted as routed' $passengerLog
Assert-Equal $bad.deliveryTasks 0 'Unroutable event created delivery tasks' $passengerLog
$badTaskCount = Invoke-Psql "select count(*) from passengers.delivery_task where event_id='$badEventId';"
Assert-Equal $badTaskCount 0 'Quarantined event has delivery tasks in the database' $passengerLog
$badQuarantined = Invoke-Psql "select quarantined from passengers.received_event where id='$badEventId';"
Assert-Equal $badQuarantined 't' 'received_event row is not marked quarantined' $passengerLog
$badReason = Invoke-Psql "select quarantine_reason from passengers.received_event where id='$badEventId';"
if ($badReason -notlike '*missing routing fields*') {
    Fail -Message "Quarantine reason missing routing fields (got '$badReason')" $passengerLog
}
Write-Host '[OK] unroutable event quarantined with reason and no deliveries' -ForegroundColor Green

Write-Host 'Checking event-to-subscription relationship...' -ForegroundColor Cyan
$eventTenant = Invoke-Psql "select tenant_id from passengers.received_event where id='$eventId';"
$taskSubscription = Invoke-Psql "select subscription_id from passengers.delivery_task where event_id='$eventId' and subscription_id='$subscriptionId';"
Assert-Equal $eventTenant $tenant 'Event stored under the wrong tenant' $passengerLog
Assert-Equal $taskSubscription $subscriptionId 'Delivery task points at the wrong subscription' $passengerLog

Write-Host ''
Write-Host "SMOKE TEST PASSED (run $runTag, provider tenant $tenant)" -ForegroundColor Green
Write-Host "Rows are retained under tenant '$tenant'; reruns reuse the occurrence and add unique passenger/event rows." -ForegroundColor DarkGray
