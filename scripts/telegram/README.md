# Telegram passenger journey - local runbook

Runs the passenger journey against a real Telegram bot and, optionally, real
Schiphol data. Both services run in the foreground; this runbook deliberately
does not start background Java processes. Use **two PowerShell terminals**
(Terminal A = flight-service, Terminal B = passenger service).

> For the isolated live setup, use
> [`../live/README.md`](../live/README.md): separate `cloudnova_live` database,
> ports 18090/18091, `live` profile with mocks disabled, and a guard against a
> second Telegram consumer. The manual commands below are the legacy
> same-database runbook; do not run them while the mock Telegram poller is
> active.

Never paste a bot token into a file, command history you intend to share, or a
log. Set it only in the terminal environment. The service never logs the token
or request URLs.

## 0. Prerequisites

- Docker Desktop running, and the smoke PostgreSQL container from
  [../smoke/README.md](../smoke/README.md):
  `cloudnova-smoke-pg` on `localhost:55432`, user `cloudnova`, password
  `smokepass`, database `cloudnova`.
- Temurin JDK 21 on `JAVA_HOME` (the supported runtime).
- Stop any existing process on ports **18080** and **18081** first. The old
  jars are locked while their services run, so a rebuild cannot overwrite them.
- Build both jars once:

```powershell
$env:JAVA_HOME = 'C:\path\to\temurin-21'
.\mvnw.cmd -B -DskipTests package
```

## 1. Terminal A - flight-service with Schiphol enabled

```powershell
$env:DB_URL = 'jdbc:postgresql://localhost:55432/cloudnova'
$env:DB_USERNAME = 'cloudnova'; $env:DB_PASSWORD = 'smokepass'
$env:INTERNAL_TOKEN = 'telegram-demo-token'
$env:RELAY_ENDPOINT = 'http://localhost:18081/internal/flight-events'
$env:PROVIDER_SCHIPHOL_ENABLED = 'true'
$env:SCHIPHOL_TENANT_ID = 'ams'
$env:SCHIPHOL_CLIENT_ID = '<client-id>'
$env:SCHIPHOL_CLIENT_SECRET = '<client-secret>'
Remove-Item Env:SPRING_PROFILES_ACTIVE -ErrorAction SilentlyContinue

java -jar services\flight-service\target\flight-service-0.1.0-SNAPSHOT.jar --server.port=18080
```

Leave this terminal open. Ctrl+C stops the service. Do not enable the
`mocksource` profile in this run: the bot must use only trusted Schiphol data.
Schema migration `flight` runs automatically.

## 2. Terminal B - passenger service with long polling

```powershell
$env:DB_URL = 'jdbc:postgresql://localhost:55432/cloudnova'
$env:DB_USERNAME = 'cloudnova'; $env:DB_PASSWORD = 'smokepass'
$env:INTERNAL_TOKEN = 'telegram-demo-token'
$env:FLIGHT_SERVICE_URL = 'http://localhost:18080'
$env:JWT_JWK_SET_URI = 'http://localhost:19999/jwks'

$env:TELEGRAM_ENABLED = 'true'
$secureToken = Read-Host -AsSecureString 'Telegram bot token (input hidden)'
$tokenPtr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureToken)
try { $env:TELEGRAM_BOT_TOKEN = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($tokenPtr) }
finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($tokenPtr) }
$env:TELEGRAM_BOT_KEY = 'cloudnova-airport-bot'
$env:TELEGRAM_TENANT_ID = 'ams'            # trusted provider tenant, never user input
$env:TELEGRAM_PROVIDER_ID = 'schiphol'
$env:TELEGRAM_AIRPORT_IATA = 'AMS'
$env:TELEGRAM_AIRPORT_NAME = 'Amsterdam Airport Schiphol'
$env:TELEGRAM_AIRPORT_TIMEZONE = 'Europe/Amsterdam'
$env:TELEGRAM_SIMULATED_LABEL = 'SIMULATED TEST NOTIFICATION'
$env:TELEGRAM_DELIVERY_MAX_ATTEMPTS = '8'

java -jar services\passenger-messaging-service\target\passenger-messaging-service-0.1.0-SNAPSHOT.jar --server.port=18081
```

Long polling starts lazily on the scheduled tick after startup. The startup
log states whether polling is enabled and whether the worker started, including
the poll and request timeouts. Check for `Telegram poll failed`; transport
failures include the Telegram method and exception class chain but never the
token, request URL or raw exception message. Only one process may consume a bot
at a time; a database lease enforces this. Do not run this script in two
terminals with the same `TELEGRAM_BOT_KEY`.

## 3. Passenger journey (real Telegram app)

Open the bot and send:

1. `/start` - choose **English** or **Nederlands**.
2. `HV5685 2026-11-16` (or a flight operating today; a missing date means today
   in airport-local time). Optional direction suffix: `HV5685 DEPARTURE` or
   `HV5685 A`.
3. **Confirm** on the flight card. The card shows route, status, terminal/gate
   or belt, scheduled/estimated times in airport-local time and the timezone.
4. `/myflights` - lists active subscriptions with a **Stop** button.
5. `/stop` - soft-cancels the selected subscription (`cancelled_at`) and deletes
   its pending delivery tasks. Shared flight polling keeps running for other
   subscribers.

No subscription is created before the explicit **Confirm** tap. The bot never
accepts a tenant, provider or timezone from passenger messages.

## 4. Controlled simulated notification

This sends one synthetic `FLIGHT_UPDATED` event to the **passenger** service,
so it exercises routing, rendering, timezone display, the simulated label and
Telegram delivery without touching stored Schiphol records or the flight
service. It is not a real airline message. For the controlled mock-only
**normal** pipeline (mock source gate change -> poller -> outbox -> relay ->
passenger -> Telegram), use `scripts/smoke/check-mock-e2e.ps1` as documented in
`scripts/smoke/README.md`; do not use this direct-ingest section for that test.

First find the provider flight id of the subscription you just created (replace
the container name if yours differs):

```powershell
docker exec cloudnova-smoke-pg psql -U cloudnova -d cloudnova -c `
  "select id, tenant_id, provider_id, provider_flight_id, scheduled_date, direction, cancelled_at from passengers.flight_subscription order by created_at desc limit 5;"
```

Then send exactly one event with a fresh `eventId`:

```powershell
$providerFlightId = '<provider_flight_id from the query above>'
$payload = @{
  operatingFlightNumber = 'HV5685'
  direction             = 'DEPARTURE'
  providerId            = 'schiphol'
  providerFlightId      = $providerFlightId
  scheduledDate         = '2026-11-16'
  changes               = @('gate')
  occurrence            = @{
    status    = 'BOARDING'
    terminal  = '1'
    gate      = 'D99'
    direction = 'DEPARTURE'
    times     = @{ OFFBLOCK = @{ scheduled = '2026-11-16T05:05:00Z'; estimated = '2026-11-16T05:10:00Z' } }
  }
} | ConvertTo-Json -Depth 8 -Compress

$body = @{
  eventId   = [guid]::NewGuid().ToString()
  eventType = 'FLIGHT_UPDATED'
  tenantId  = 'ams'
  payload   = $payload
} | ConvertTo-Json

Invoke-RestMethod -Method Post -Uri 'http://localhost:18081/internal/flight-events' `
  -Headers @{ 'X-Internal-Token' = 'telegram-demo-token'; 'Content-Type' = 'application/json' } `
  -Body $body
```

Expect HTTP 200 with `routed=true`, `deliveryTasks=1`, and exactly one Telegram
message beginning with `SIMULATED TEST NOTIFICATION`, followed by the flight,
status, gate and airport-local times. Re-sending the same `eventId` must be a
duplicate and create no second task. The flight-service database is untouched.

## 5. Optional automated checks (no live messages)

```powershell
# Telegram client, handler and delivery-worker tests against fake endpoints
.\mvnw.cmd -B -pl services/passenger-messaging-service -am `
  "-Dtest=TelegramApiClientTest,TelegramUpdateHandlerTest,DeliveryWorkerTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test

# Real-PostgreSQL Telegram state/soft-cancel/lifecycle/simulated-label checks
.\mvnw.cmd -B -pl services/passenger-messaging-service -am test-compile `
  failsafe:integration-test failsafe:verify "-Dit.passenger.port=19081" `
  "-Dit.test=TelegramPersistenceIT,SubscriptionLifecycleIT" `
  "-Dfailsafe.failIfNoSpecifiedTests=false"
```

The automated suites never call the Telegram API. Only the manual journey above
uses a real bot token.
