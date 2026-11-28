# Real Schiphol + Telegram - isolated live runbook

This runbook starts the real Schiphol Public Flight API v4 connector and the
Telegram passenger journey in **foreground terminals**. It uses a separate live
database and ports, disables every mock provider, and never activates the
`mocksource` profile. No credentials are stored in the repository.

## Isolation contract

| Item | Mock stack | Live stack |
| --- | --- | --- |
| Spring profile | `mocksource` | `live` |
| Flight port | `18080` | `18090` |
| Passenger port | `18081` | `18091` |
| Database | `cloudnova` | `cloudnova_live` |
| Provider / tenant | `mock-alpha` / `ams-demo` | `schiphol` / `ams` |
| Mock gate endpoint | available | not available |
| Telegram label | simulated label enabled | empty |

The live passenger script refuses to start while the mock Telegram poller is
listening on `18081`. Only one process may consume a bot token at a time.

## Manual verification status (2026-11-20)

- Real Schiphol search, **Confirm** and `/myflights` were manually verified in
  Telegram by the user.
- The single active subscription uses tenant `ams` / provider `schiphol`, its
  canonical occurrence matches the selected flight on tenant, provider,
  provider flight id, flight number, date and direction, and exactly one
  tracking job exists.
- Two normal 60-second polls advanced `retrieved_at` and `next_poll_at`;
  freshness stayed `CURRENT`, with no retrieval failure, retry, auth, quota or
  relay error. The relay path was idle because the source did not change.
- No live change notification has been observed: there were no outbox events,
  ingest events or delivery tasks. A live change notification remains
  unverified until a real source change occurs and the user confirms receipt.
- Telegram voice notes and ticket photos are **not** part of this verified live
  run. The media pipeline is implemented and tested with fake endpoints and
  real local models, but it remains manually unverified via Telegram. See the
  checklist in [docs/media-processing.md](../../docs/media-processing.md).

## 0. Start Docker, stop mock services, build

Start Docker Desktop and make sure the local PostgreSQL container is running:

```powershell
docker start cloudnova-smoke-pg
docker ps --filter "name=cloudnova-smoke-pg"
```

If the container does not exist yet, create it with the command in
[`../smoke/README.md`](../smoke/README.md). If the mock flight/passenger
terminals are still running, stop them with
`Ctrl+C`; the running jars are locked, so the build cannot replace them. Then:

```powershell
.\mvnw.cmd -B -DskipTests package
```

The live flight script creates the `cloudnova_live` database automatically on
first use.

## 1. Terminal A - live flight-service

```powershell
$env:INTERNAL_TOKEN = '<shared-random-live-token>'
$env:SCHIPHOL_CLIENT_ID = '<client-id-from-developer-portal>'
powershell -ExecutionPolicy Bypass -File .\scripts\live\start-flight-schiphol.ps1
```

The script prompts for `SCHIPHOL_CLIENT_SECRET` with hidden input when it is not
already set. Expect:

```text
Provider 'schiphol' registered (tenant 'ams', ...)
flight-service -> http://localhost:18090 (profile: live, database: cloudnova_live)
```

The live profile sets poll interval `60s`, minimum poll interval `60s`, and
batch size `2`. Schiphol's public tier is `100 requests/minute`; the connector
honours HTTP `429` / `Retry-After` and backs off instead of retrying immediately.

## 2. Terminal B - live Telegram poller

```powershell
$env:INTERNAL_TOKEN = '<same-shared-random-live-token>'
powershell -ExecutionPolicy Bypass -File .\scripts\live\start-passenger-schiphol.ps1
```

The script prompts for the Telegram bot token with hidden input. Do not paste it
into this chat, a file, or a log. Expect startup logs:

```text
Telegram polling enabled: ... tenantId=ams, providerId=schiphol, ... simulatedLabel=false ...
Telegram polling worker started: ...
```

## 3. Non-notifying live search check

This calls the service search path once and persists nothing. It is not a
subscription and sends no Telegram message.

```powershell
$env:INTERNAL_TOKEN = '<same-shared-random-live-token>'
$body = @{
  tenantId               = 'ams'
  providerId             = 'schiphol'
  operatingFlightNumber  = 'KL1234'
  scheduledDate          = '2026-11-20'
  direction              = 'DEPARTURE'
} | ConvertTo-Json

Invoke-RestMethod -Method Post -Uri 'http://localhost:18090/internal/flights/search' `
  -Headers @{ 'X-Internal-Token' = $env:INTERNAL_TOKEN; 'Content-Type' = 'application/json' } `
  -Body $body | ConvertTo-Json -Depth 6
```

Use a real operating flight/date. The response includes `freshness`,
`sourceUpdatedAt`, `retrievedAt`, terminal/gate and times. Search is read-only
and persists nothing. After confirmation, a provider failure keeps the last
stored occurrence and marks it `RETRIEVAL_FAILED`; the bot card shows the source
freshness.

## 4. Real Telegram journey

In the bot:

1. `/start`, choose **English** or **Nederlands**.
2. Send a real operating flight and date, for example `KL1234 2026-11-20`.
3. Check the card: route, status, **Source freshness**, terminal/gate and local
   times. Search is read-only.
4. Tap **Confirm** only for the flight you want. This creates the subscription
   and shared tracking job.
5. `/myflights` lists active subscriptions; `/stop` soft-cancels one.

Only a confirmed subscription creates a canonical occurrence. Notifications
are sent only when the normal live poller observes a meaningful change.

## 5. API limits, freshness and credentials

- Search and subscription use the Schiphol client-credentials connector; the
  live profile keeps the `schiphol` tenant and disables mock providers.
- Polling is at least `60s` per occurrence, batch size `2`, and quota failures
  use `Retry-After` plus jittered backoff. Do not run ad-hoc bulk loops against
  the API.
- The bot card and internal search response show `freshness`; stale/last-known
  data is never silently presented as current.
- `SCHIPHOL_CLIENT_SECRET` and `TELEGRAM_BOT_TOKEN` are read from the
  environment, prompted with hidden input when absent, and removed/restored
  after the foreground process exits. They are never written to a log.

## Retention warning

Do not treat this as production approval. The Schiphol General API Terms
require deleting API data when access ends or retention is no longer necessary,
and the service does not yet implement a retention policy. See
`docs/airport-integration-guide.md` and `docs/backlog.md`.
