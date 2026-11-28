# Smoke test (local, foreground terminals)

Four terminals, one foreground JVM each. Nothing is backgrounded, so startup
errors stay on screen. Do **not** close a service terminal while the check
runs.

Smoke ports are 18080/18081/18082 because port 8080 is already held by
`wslrelay` on this machine. Production defaults remain 8080/8081/8082.

## 0. One-time preparation (any terminal)

Build the jars and start a disposable PostgreSQL:

```powershell
.\mvnw.cmd -B -DskipTests package

docker run -d --name cloudnova-smoke-pg `
  -e POSTGRES_DB=cloudnova `
  -e POSTGRES_USER=cloudnova `
  -e POSTGRES_PASSWORD=smokepass `
  -p 55432:5432 postgres:17-alpine
```

Docker starts slowly on this machine; wait for `pg_isready` before continuing:

```powershell
docker exec cloudnova-smoke-pg pg_isready -U cloudnova -d cloudnova
```

## 1. Start the services (three separate terminals)

From the repository root, in three different PowerShell windows:

| Terminal | Command | Endpoint |
| --- | --- | --- |
| 1 | `powershell -ExecutionPolicy Bypass -File .\scripts\smoke\start-flight.ps1` | http://localhost:18080 |
| 2 | `powershell -ExecutionPolicy Bypass -File .\scripts\smoke\start-passenger.ps1` | http://localhost:18081 |
| 3 | `powershell -ExecutionPolicy Bypass -File .\scripts\smoke\start-staff.ps1` | http://localhost:18082 |

Each script:

- resolves the jar via an absolute path derived from its own location,
- sets the smoke environment (DB, `INTERNAL_TOKEN=smoke-token`, mocksource
  profile and mock providers for flight, placeholder JWKS for the two JWT
  services),
- runs `java -jar` in the foreground,
- echoes logs to the console and copies them to `logs\smoke\<service>.log`,
- leaves the window open with the exit code if the JVM exits non-zero.

Wait for `Started ...Application` and `Tomcat started on port 1808x` in each
window. Expect roughly 10-35 seconds per service.

## 2. Check (fourth terminal)

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\check-smoke.ps1
```

The check is bounded (90 s per service, override with `-TimeoutSeconds 30`)
and stops at the first failure, printing the last 40 lines of that service's
log. Each run uses an isolated tenant tag (`ams-smoke-<MMddHHmmss>-<rand>`), so
runs do not interfere. It verifies:

1. PostgreSQL container is running,
2. `/actuator/health` is `UP` for all three services,
3. subscribing to `KL1234` returns one occurrence and creates **exactly one
   tracking job for that occurrence** (and no rows for sibling flights in the
   provider window),
4. a synthetic passenger + verified channel + subscription is seeded, then a
   contract-shaped event is sent: `routed=true`, `deliveryTasks=1`, and the
   database holds exactly one task for the tenant,
5. replaying the same event id returns `duplicate=true` and creates no
   additional task,
6. an event without routing fields is quarantined: `routed=false`,
   `quarantined=true`, `deliveryTasks=0`, a quarantine reason naming the
   missing fields, and zero tasks in the database.

Success ends with `SMOKE TEST PASSED`. The check never deletes rows.

## 3. Controlled mock gate E2E (optional, real Telegram)

This exercises the **normal** path: mock provider gate change -> tracking
poller -> flight outbox -> relay -> passenger ingest -> delivery worker ->
Telegram. It does not inject a flight event into the passenger service.

Prerequisites:

- Both jars include the canonical `providerFlightId` snapshot and the dev-only
  mock gate endpoint; restart the foreground services after rebuilding.
- The passenger service is running with Telegram enabled and the bot has an
  active, verified subscription for `mock-alpha` / `KL1234` /
  `2026-11-16` / `DEPARTURE`. Re-confirm through the bot after the restart so a
  legacy `providerFlightId == occurrenceId` row is repaired.
- The subscription's stored `provider_flight_id` must be
  `AMS-KL1234-20261116`.

Run in a separate terminal:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\check-mock-e2e.ps1
```

The script changes gate `D12` to `D14` (or back) through
`POST /mock/alpha/v1/flights/AMS-KL1234-20261116/gate`. It waits up to 180
seconds for the poller, outbox delivery, passenger received event and delivered
task, then asserts the message contains the new gate. It prints stage evidence
without tokens or chat/passenger ids. It deliberately leaves the override in
place; rerunning alternates the gate and sends another labelled message. The
override is in memory and disappears when flight-service restarts.

Expected final line: `MOCK E2E PASSED`. The normal pipeline was run on
2026-11-19 (`D12` -> `D14`), the labelled message was manually confirmed, and
the evidence is recorded in `docs/verification-report.md`. The script now reads
the gate from the nested `payload->'occurrence'->>'gate'` path; do not rerun it
solely to reproduce a message that was already delivered.

## 4. Telegram polling diagnostics (single foreground consumer)

`start-passenger.ps1` deliberately leaves `TELEGRAM_ENABLED` unset. With the
application default that means **polling is disabled** and no
`TelegramPollingWorker` scheduler runs. Use the dedicated script below when you
need one Telegram consumer with the mock settings:

```powershell
# Stop the existing passenger service first; this script refuses port 18081.
.\mvnw.cmd -B -pl services/passenger-messaging-service -am -DskipTests package
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\start-passenger-telegram.ps1
```

The script sets all non-secret smoke values, uses
`TELEGRAM_POLL_TIMEOUT_SECONDS=10` (request timeout remains `25s`), and reads
`TELEGRAM_BOT_TOKEN` privately with `Read-Host -AsSecureString` when it is not
already present. It never prints or writes the token. Startup now logs:

```text
Telegram polling enabled: botKey=..., pollTimeoutSeconds=10, requestTimeoutSeconds=25, ...
Telegram polling worker started: pollTimeoutSeconds=10, requestTimeoutSeconds=25, ...
```

If polling is disabled, the log says so explicitly. If the bot lease is held by
another process, the worker logs that it is idle instead of polling. Transport
failures log only the Telegram method and exception class chain, never the
token, request URL or raw exception message.

## 5. Schiphol live check (optional, two requests)

Not part of the local smoke run. Requires an approved PublicFlight subscription
and environment credentials; the service does not need to be running:

```powershell
$env:SCHIPHOL_CLIENT_ID = "<client-id>"
$env:SCHIPHOL_CLIENT_SECRET = "<client-secret>"
.\scripts\smoke\check-schiphol.ps1 -ScheduleDate 2026-11-16 -Direction D
```

The script calls the token endpoint once and `GET /flights` once (page 0,
20 items), with no retries and no disk writes. It prints the API version and
the first flight summary, never the token or secret, and exits non-zero on
`401` (credentials), `403` (subscription not approved), `429` (quota) or an
unexpected status. Override the optional `SCHIPHOL_BASE_URL`,
`SCHIPHOL_TOKEN_URL` and `SCHIPHOL_AUDIENCE` environment variables only with
values from the portal. It stores nothing, but using the data in the service
still requires the retention decision described in the airport integration
guide.

## 6. Cleanup (manual, when finished)

Press `Ctrl+C` in each service terminal, then:

```powershell
docker rm -f cloudnova-smoke-pg
```

## Configuration used

| Variable | Value |
| --- | --- |
| `DB_URL` | `jdbc:postgresql://localhost:55432/cloudnova` |
| `DB_USERNAME` / `DB_PASSWORD` | `cloudnova` / `smokepass` |
| `INTERNAL_TOKEN` | `smoke-token` |
| `SPRING_PROFILES_ACTIVE` (flight only) | `mocksource` |
| `PROVIDER_MOCK_ALPHA_ENABLED` / `PROVIDER_MOCK_BRAVO_ENABLED` | `true` |
| `MOCK_ALPHA_URL` / `MOCK_BRAVO_URL` | `http://localhost:18080/mock/{alpha,bravo}/v1` |
| `RELAY_ENDPOINT` | `http://localhost:18081/internal/flight-events` |
| `JWT_JWK_SET_URI` (passenger, staff) | `http://localhost:19999/jwks` (lazy, unused without a JWT) |
| `JWT_AUDIENCE` | `airport-assistant` |
| `TELEGRAM_ENABLED` | unset in `start-passenger.ps1`; `true` only in `start-passenger-telegram.ps1` |
| `TELEGRAM_POLL_TIMEOUT_SECONDS` | `10` in the diagnostic script (request timeout `25s`) |
| `TELEGRAM_API_BASE_URL` | `https://api.telegram.org` |
| `TELEGRAM_BOT_TOKEN` | environment only; prompted privately if absent, never logged |

Fixture used by the check: `mock-alpha`, flight `KL1234`, date `2026-11-16`,
direction `DEPARTURE` (gate D12 in the mock feed).

The check must use the tenant the provider is configured for (`ams-demo` for
`mock-alpha`); the service rejects any other tenant with 403. Isolation comes
from a fresh run tag, unique passenger/event ids, and assertions scoped with
`created_at >= <run start>`. Reusing the same canonical occurrence across runs
is expected and is itself asserted (exactly one tracking job for it).

These are local smoke values only. They are not production settings. The smoke
script leaves `TELEGRAM_ENABLED` unset, so Telegram is unconfigured and no real
message is sent, and the JWKS host is a placeholder. For a real-bot journey use
`scripts/telegram/README.md`.
