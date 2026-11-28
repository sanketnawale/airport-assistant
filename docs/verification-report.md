# Verification Report

Date: 2026-11-21 (hardening pass 2026-11-15; Schiphol connector added and
live-checked 2026-11-16; Telegram passenger journey and stop/re-subscribe
lifecycle added 2026-11-17; manual Telegram gate delivery verified 2026-11-17;
cancellation probe and controlled mock-pipeline E2E control added 2026-11-18;
Telegram startup diagnostics and poll-timeout binding tests added 2026-11-19;
normal-pipeline mock gate E2E confirmed at D14 and isolated live Schiphol
configuration prepared 2026-11-19; live Schiphol search, confirmation,
`/myflights` and normal polling manually verified 2026-11-20; staff OIDC
dashboard slice implemented and tested against a local fake provider
2026-11-21; Telegram voice/photo media with private Python OCR/ASR, durable
queue, fake-endpoint flow tests and local real-model checks implemented
2026-11-21)
Scope: persistence correctness, event routing/quarantine, default security
auto-configuration, the Java 21 baseline, the Schiphol Public Flight API v4
connector, and the Telegram passenger journey including idempotent duplicate
confirmation, atomic reactivation after stop, cancellation routing, startup
configuration validation, safe transport diagnostics, a controlled mock-source
gate change for the normal polling/outbox/relay path (fake endpoints in
automated tests, opt-in long polling for the live bot), and an isolated live
Schiphol/Telegram profile with external credentials, source-freshness display
and provider poll-interval enforcement, plus the staff OIDC authorization-code
dashboard (server-side session, CSRF, membership-scoped airport/flight reads).
Live change notification remains unverified until a real source change is
observed and confirmed. No real external IdP was provisioned for the staff
test; a local fake OIDC provider exercised the callback, token exchange and
ID-token validation. The media slice uses a private Python service with real
PaddleOCR mobile and faster-whisper small models for local model checks, while
ordinary Java tests use fake Telegram/AI endpoints. Real Telegram media remains
manually unverified.

## Environment

| Item | Value |
| --- | --- |
| OS | Windows 11, PowerShell 5.1 |
| Build | Maven Wrapper, Spring Boot 4.1.2 |
| JDK under test | Temurin **21.0.13** (downloaded for this run) and local JDK 25 |
| Compiler target | `--release 21` (`maven.compiler.release=21`) |
| Containers | Docker Desktop 4.50, engine 28.5.1 |
| Database | `postgres:17-alpine` via Testcontainers |
| Media runtime | Python 3.13.7, faster-whisper 1.2.1, PaddleOCR 3.7.0, PyAV 16.0.1 |
| WSL | Ubuntu 24.04.3 LTS, WSL 2.6.3.0, kernel 6.6.87.2; 12 CPUs, 7.6 GiB assigned, 888 GiB free; no NVIDIA GPU tooling |
| Ollama | WSL snap service on `127.0.0.1:11434`; idle 34 MB; no model loaded; installed models include bge-m3, qwen2.5 1.5b/3b, nomic-embed-text, llama3.2 3b |

## Results

| Suite | Module | Result |
| --- | --- | --- |
| `TimeUtilTest`, `FieldValueTest`, `MappingSpecValidationTest` | flight-contracts | 19 passed |
| `JsonFlightNormaliserTest`, `ChangeAndMergeTest`, `SchipholFlightProviderTest`, `FlightSearchServiceTest`, `OccurrenceRegistrarTest` | flight-service | 32 passed; `SchipholLiveCheckTest` skipped by default |
| Delivery, Telegram journey/configuration, media extraction/intake/result/worker/client/routing/download tests | passenger-messaging | 79 passed (fake endpoints/servers) |
| `StaffFlightClientTest` | staff-admin | 2 passed (local HTTP server only) |
| `FlightServiceIT` | flight-service | 17 passed (including mock gate control, nested outbox gate payload, canonical snapshot id and internal flight list) |
| `PassengerMessagingIT` | passenger-messaging | 5 passed |
| `TelegramPersistenceIT` | passenger-messaging | 4 passed |
| `SubscriptionLifecycleIT` | passenger-messaging | 6 passed (including legacy provider-flight-id repair) |
| `MediaJobQueueIT` | passenger-messaging | 4 passed (lease, claim, requeue, cancel, unique update) |
| `MediaTelegramFlowIT` | passenger-messaging | 4 passed (fake Telegram/AI/flight; partial extraction/follow-up merges, card, no auto-subscribe, cancellation) |
| `StaffAdminIT` | staff-admin | 3 passed |
| `StaffApiSecurityIT` | staff-admin | 8 passed |
| `StaffDashboardIT` | staff-admin | 7 passed (fake OIDC + fake flight service) |
| **Total** | | **132 unit passed (1 live check skipped) + 58 integration, 0 failed; Python 8 passed + 2 optional real-model passed** |

The baseline suites ran on Temurin JDK 21.0.13 (the supported runtime). The
latest focused additions (`OccurrenceRegistrarTest`, the freshness/validator
tests, `FlightServiceIT` nested-gate test, and the full unit suite) were rerun
on JDK 25.0.1; compiler target remains 21. The opt-in `SchipholLiveCheckTest` was run
separately with `SCHIPHOL_LIVE_CHECK=true`, `SCHIPHOL_CHECK_FLIGHT=HV5685` and
`SCHIPHOL_CHECK_DATE=2026-11-16`: it made exactly two HTTP calls (OAuth token
plus one departure page) and passed, printing only sanitized fields
(`HV5685`, `DEPARTED`, terminal 1, gate C22, `Europe/Amsterdam`). No token,
credential or raw response was printed or stored.

### Media model benchmark (available hardware)

Windows 11, Intel Core i5-13420H, 16 GB RAM, Python 3.13.7, warm model cache:
load 20.03 s; RSS after load 644.2 MB; synthetic ticket OCR 4.566 s; RSS after
OCR 686.5 MB; synthetic short speech transcription 9.634 s; RSS after audio
731.3 MB. Models occupy about 464 MB plus 21 MB Paddle cache. The Linux 6 GB
server was unavailable, so its latency and RAM are **unmeasured**. Raw result:
`logs/media-benchmark-laptop.json`.
Commands:

```powershell
$env:JAVA_HOME = '<temurin-21>'
.\mvnw.cmd -B test
.\mvnw.cmd -B -pl services/flight-service -am test-compile failsafe:integration-test failsafe:verify `
  "-Dit.test=FlightServiceIT" "-Dit.flight.port=19080" "-Dfailsafe.failIfNoSpecifiedTests=false"
.\mvnw.cmd -B -pl services/passenger-messaging-service -am test-compile failsafe:integration-test failsafe:verify `
  "-Dit.test=PassengerMessagingIT,TelegramPersistenceIT,SubscriptionLifecycleIT" "-Dit.passenger.port=19081" "-Dfailsafe.failIfNoSpecifiedTests=false"
.\mvnw.cmd -B -pl services/staff-admin-service -am test-compile failsafe:integration-test failsafe:verify `
  "-Dit.test=StaffAdminIT,StaffApiSecurityIT,StaffDashboardIT" "-Dfailsafe.failIfNoSpecifiedTests=false"
# Python media service tests (from services/media-processing-service after
# creating .venv and installing requirements-dev.txt)
.\.venv\Scripts\python.exe -m pytest -q
$env:MEDIA_MODEL_TESTS = "1"
.\.venv\Scripts\python.exe -m pytest -q tests/test_models_optional.py -s

# Controlled mock-only normal-pipeline E2E (confirmed 2026-11-19; do not
# rerun solely to duplicate a message that was already delivered)
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\check-mock-e2e.ps1

# Opt-in live check (not part of the normal suite)
$env:SCHIPHOL_LIVE_CHECK='true'; $env:SCHIPHOL_CHECK_FLIGHT='HV5685'
$env:SCHIPHOL_CHECK_DATE='2026-11-16'
.\mvnw.cmd -B -pl services/flight-service -am "-Dtest=SchipholLiveCheckTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

The suites were run without `clean` and with non-conflicting test ports; a
`clean` would have failed while the foreground services held the shaded jars on
ports 18080/18081/18082.

## Defects found and fixed

### Media follow-up defect: date reply asked for the flight number again

Observed path: voice note containing a flight number -> bot asked for a date ->
date reply -> bot asked for the flight number again.

Safe live trace (no raw chat ids/text): five `media_job` rows were `COMPLETED`
`VOICE` jobs with no error; the latest job had `conversation_version=10`. The
conversation was at version 10, state `AWAIT_FLIGHT`, with `has_flight`,
`has_date` and `has_dir` all false. This is consistent with the job completing
without persisting its partial extraction. The defect was in **conversation
state**, not transcription: the bot had already extracted enough to request a
date, but the partial result did not save the flight number, and the date-only
message had no merge path.

Fix: partial media results now persist flight/date/direction in
`telegram_conversation` with state `AWAIT_MEDIA_DETAILS`; date-only and
flight-only replies merge with pending details; `YYYYMMDD` and `YYYY-MM-DD` are
accepted; Cancel, `/stop`, `/start`, new media and complete new searches clear
stale details; conversation-version checks still reject stale jobs. A successful
search shows the existing card and never subscribes.

Regression tests added for `KL1607` + `20261122`, date-only + `KL1607`,
unrecognised input clarification, and cancel/new-search stale-data clearing.
Full suite: 132 unit passed (1 opt-in live check skipped) + 58 integration
passed, 0 failed.


### 0. Subscribe returned 500 / SQLState 23505 after the smoke tenant change

Reported by the smoke run: `POST /internal/subscriptions` returned HTTP 500
with `duplicate key violates uq_flight_occurrence` for
`tenant_id=ams-demo, provider_id=mock-alpha,
provider_flight_id=AMS-KL1234-20261116, scheduled_date=2026-11-16,
direction=DEPARTURE`, while the script sent `tenant=ams-smoke-...`.

Exact cause:

- `JsonFlightNormaliser` stamps every canonical occurrence with the provider's
  configured tenant (`spec.tenantId()`, `ams-demo`), not the requested tenant.
- `SubscriptionCoordinator.subscribe` looked up the existing occurrence using
  the *requested* tenant (`ams-smoke-...`), so it missed the `ams-demo` row.
- `CanonicalCodec.copyInto` then wrote `canonical.tenantId()` (`ams-demo`)
  into the new entity, and `occurrences.save` inserted a second row with the
  already-used unique identity - PostgreSQL raised 23505 and the request
  became a 500.
- The same mismatch existed in the provider window query: the tenant in the
  `FlightQuery` was passed but the connector/normaliser never used it to
  select rows; only the configured tenant appears in canonical records.

Fix:

- The provider SPI now exposes `tenantId()`; `subscribe` rejects a request
  whose tenant differs from the connector's configured tenant with HTTP 403
  before querying or writing (`SubscriptionCoordinator`).
- The canonical identity (tenant + provider + provider flight id + date +
  direction) is used consistently for the pre-check, insert and post-race
  re-read. The window filter also checks canonical tenant and provider.
- Repeated subscriptions reuse the existing occurrence (and create its job
  only if absent).
- Creation moved to `OccurrenceRegistrar` with `REQUIRES_NEW` short
  transactions; a lost insert race is caught by the caller after that
  transaction rolled back, then the winner's row is re-read. The failed
  transaction is never reused. The `uq_flight_occurrence` constraint stays.
- The smoke test now uses the provider's tenant (`ams-demo`) and isolates runs
  with a run tag, fresh passenger/event ids and `created_at >= run start`
  assertions instead of inventing a tenant.

### 1. Subscribe persisted every flight in the provider window

Observed in the local PostgreSQL database after a smoke run: three occurrences
and three tracking jobs created in one transaction at
`2026-11-15 17:49:43.588555+00` for a single subscription to `KL1234`
(`AMS-KL1234-20261116`, `DEPARTURE`), alongside `AMS-KL1235-20261116`
(`ARRIVAL`) and a third flight `U24098`.

Cause: `SubscriptionCoordinator` upserted every occurrence returned by the
provider date/direction window and only used the requested flight to pick
which snapshot to return. The rows were not duplicates; they were unrelated
flights persisted by mistake.

Fix: the window result is filtered by operating flight number, scheduled date
and direction, then only matches are upserted. A window with no match returns
404 instead of silently persisting other flights. Covered by
`FlightServiceIT#subscribeStoresOnlyTheRequestedFlightAndOneTrackingJob`
(one occurrence, one tracking job, siblings absent).

A second defect was found while fixing this: the canonical
`OccurrenceIdentity.scheduledDate()` is a `String`, so an intermediate filter
compared it to a `LocalDate` and always failed. The integration test caught it
(all subscribes returned 404); it is fixed with `date.toString()` and the
suite is green.

### 2. Unroutable events were stored without deliveries but counted as success

The old smoke fixture sent an event body whose fields did not match the real
outbox contract (no top-level `providerId`, `providerFlightId`,
`scheduledDate`). Ingest stored it, created no delivery task, and returned a
success-shaped response, so the broken contract was invisible.

Fix: `V2__received_event_quarantine.sql` adds `quarantined` (default false)
and `quarantine_reason` with a partial index. Missing routing fields or an
invalid date now store the event with a reason and create zero tasks;
`IngestResult`/the controller report `routed`, `quarantined` and
`deliveryTasks`. The smoke script sends the real contract to a synthetic
passenger, asserts one task, replays for idempotency, and sends a deliberately
unroutable event that must come back quarantined with zero tasks.

### 3. Boot's generated default user in flight-service

`flight-service` logged `Using generated security password: ...` because Boot
auto-configured an in-memory user that nothing used. The service now excludes
`UserDetailsServiceAutoConfiguration`; the warning is gone and there is no
implicit credential. Probes stay `permitAll`; every other route remains
deny-by-default behind the internal token or JWT (unchanged).

### 4. Test portability and stale documentation

HTTP suites now use `it.flight.port` / `it.passenger.port` placeholders, so
they run next to a local smoke instance. Stale "NOT executed in this
environment" test javadocs were removed, and the tracking-job/subscribe
semantics were added to `docs/architecture.md`.

### 5. Internal snapshot omitted `providerFlightId`

The flight-service subscribe snapshot used by the bot did not include the
canonical `providerFlightId`. Passenger subscribe therefore stored the
`occurrenceId` UUID as a fallback. That made direct/manual routing work, but
normal poller events (which carry `AMS-KL1234-20261116`) could not match the
subscription.

Fix: `InternalViews.view` now emits `providerFlightId`. A subscribe also
repairs an existing legacy row whose `providerFlightId` equals its
`occurrenceId` and whose `occurrenceId` matches the current snapshot: the row
is updated in place, and a cancelled row is reactivated with one
`REACTIVATED` audit entry instead of creating a duplicate. Covered by
`FlightServiceIT#subscribeSnapshotCarriesCanonicalProviderFlightId` and two
`SubscriptionLifecycleIT` legacy-repair tests.

### 6. Controlled normal-pipeline mock E2E control

`MockSourceController` remains dev-only (`mocksource` profile), but now has
`POST /mock/{source}/v1/flights/{id}/gate` and a reset `DELETE`. The change is
in memory and affects only the fake source; the next normal tracking poll sees
it. This allows the E2E script to change a gate without injecting a
passenger-service event or touching Schiphol data. Covered by
`FlightServiceIT#mockGateControlChangesOnlyTheServedFixture`.

## Java baseline

| Artefact | Value |
| --- | --- |
| `pom.xml` | `<java.version>21</java.version>`, `<maven.compiler.release>21</maven.compiler.release>` |
| CI | `actions/setup-java` `java-version: 21` |
| Dockerfiles | build stage `eclipse-temurin:21-jdk`, runtime `eclipse-temurin:21-jre` |
| Executed tests | Temurin 21.0.13 and JDK 25 |

## Schiphol Public Flight API v4 connector

Documentation was verified against the official developer portal on
2026-11-16 before writing code: production/acceptance base URLs, OAuth2
client-credentials token endpoint and audience, list/by-id endpoints,
`scheduleDate`/`scheduleTime`/`flightName`/`flightDirection`/`page`/`sort`
parameters, 20-item pages with `Link` pagination, 100 requests/minute with
`429` + `Retry-After`, the full arrival/departure status vocabulary, and the
current General API Terms. No endpoint, credential or status mapping was
invented; `GCH` is deliberately mapped to `UNKNOWN` because there is no
canonical equivalent.

Implemented in `services/flight-service`:

- OAuth2 token cache (60-second expiry skew), refresh-once on `401` then a
  single retry, bounded retry on `5xx`/timeout, `Retry-After`-aware quota
  errors, numeric-id validation, tenant binding, Link-header pagination.
- `SchipholFlightMapper`: `mainFlight` operating number, marketing codeshares,
  route-based origin/destination, baggage belts, terminal/gate, timestamps and
  status precedence; absent or malformed values stay missing.
- Environment-only credentials (`SCHIPHOL_CLIENT_ID`,
  `SCHIPHOL_CLIENT_SECRET`); startup fails if a credential is missing or the
  API/auth hosts are not in `trusted-hosts`.

Verification performed:

- 13 synthetic HTTP contract tests in `SchipholFlightProviderTest` (fake
  transport, no network); all green. They cover token caching/refresh,
  auth/quota/timeout behaviour, pagination filter retention, status mapping
  across every documented code, field/timestamp mapping and by-id lookup.
- `scripts/smoke/check-schiphol.ps1` parse-checked; it makes exactly two HTTP
  calls and prints no secret or token.

Live check performed on 2026-11-16 with environment credentials via
`check-schiphol.ps1` (schedule date 2026-11-16, direction D): two requests
total, no retries, no token/secret output, no data stored.

- Token endpoint: HTTP 200, `Bearer`, `expires_in=1800`.
- `GET /flights`: HTTP 200, 20 items on page 0, first item `HV5685`
  (`mainFlight` `HV5685`), status `DEP`, scheduled `2026-11-16T06:05+01:00`,
  terminal 1, gate C22.
- `Link` header advertised page 1 (`rel="next"`) and page 117
  (`rel="last"`), matching the documented `+scheduleTime` ordering and
  pagination model.

An earlier attempt the same day returned HTTP 401 at the token endpoint with a
different credential value; the successful retry used the corrected pair.

On 2026-11-17 the Java adapter itself was checked with
`SchipholLiveCheckTest` (`SCHIPHOL_LIVE_CHECK=true`, flight `HV5685`, date
`2026-11-16`). It made exactly two requests and passed: normalized status
`DEPARTED` (`sourceStatus=DEP`), provider flight id
`146224520862032427`, terminal 1, gate C22, scheduled off-block
`2026-11-16T05:05Z` (06:05 airport-local), timezone `Europe/Amsterdam`.
Output is sanitized; no credential, token or raw body is printed or stored.

Open compliance risk: the current General API Terms require deleting API data
when access ends or retention is no longer necessary. This service keeps
canonical occurrences indefinitely and no specific 24-hour rule could be
confirmed without the portal's Specific API Terms. Do not enable Schiphol in
production until retention is decided and implemented.

## Telegram passenger journey

Implemented (opt-in, `TELEGRAM_ENABLED=true`):

- Long polling only, with a database lease so one consumer owns a bot; the
  offset and each `update_id` are persisted, so restarts resume and Telegram
  redelivery cannot execute an update twice.
- `/start` with English/Dutch buttons, flight-number/date search (optional
  `DEPARTURE`/`ARRIVAL`), airport-local card with timezone footer, explicit
  **Confirm**, canonical subscription creation, `/myflights`, `/stop` and
  `/help`.
- Tenant, provider, airport and timezone come only from trusted bot
  configuration (`TELEGRAM_TENANT_ID`/`TELEGRAM_PROVIDER_ID`/...), never from
  passenger input. `/stop` is a soft cancel and deletes only that
  subscription's pending tasks; shared flight polling is untouched.
- The bot token is read only from `TELEGRAM_BOT_TOKEN`. It is never logged and
  never placed in an exception message; request URLs are never logged.
- Delivery handles blocked users (identity unverified, task closed), Telegram
  429 with `Retry-After` (deferred, not lost), bounded retries, permanent
  failures and cancelled subscriptions. Synthetic test deliveries can be
  prefixed with `TELEGRAM_SIMULATED_LABEL`; no Schiphol/canonical row is
  modified by simulation.

Automated verification:

- 7 client tests against a local fake HTTP server (send payload, update
  parsing, 429 retry hint, blocked 403, connection failure without token leak,
  safe transport logging, request timeout margin).
- 5 journey tests against a fake gateway (language, search/confirm,
  subscription creation, `/myflights`, `/stop` ownership).
- 2 delivery-worker tests (blocked handling, rate-limit deferral).
- 8 configuration-validator tests, 6 polling-worker tests and 1 property-binding
  test (trusted tenant/provider checks, single-consumer lease, safe diagnostics,
  timeout binding).
- 10 real-PostgreSQL integration tests (exclusive lease + offset/dedupe, soft
  cancel deleting pending tasks and stopping routing, labelled simulated
  message with airport timezone, stop/re-subscribe and concurrency).
- All 29 unit + 10 integration Telegram/lifecycle tests pass.

Manual verification performed on 2026-11-17:

- An active Telegram-linked `mock-alpha` / `KL1234` subscription received a
  controlled simulated gate-change event. The response was `accepted=true`,
  `routed=true`, `deliveryTasks=1`; a duplicate created none.
- The delivery task was marked delivered at `19:48:09Z`. The message began
  `SIMULATED TEST - MOCK FLIGHT, NOT SCHIPHOL`, showed `Gate: D12`, and the
  user confirmed receipt in Telegram. The mock data was clearly labelled and
  no Schiphol record was modified.
- Lifecycle audit showed `REACTIVATED` at `19:46:50Z` and `CANCELLED` at
  `19:48:41Z` for that subscription. This direct-ingest event was used for the
  manual Telegram delivery check, not as the normal-pipeline E2E.

Cancellation probe performed on 2026-11-18:

- A fresh distinct event for the cancelled subscription's legacy
  `providerFlightId` was accepted and routed, but returned `deliveryTasks=0`;
  the database held no `delivery_task` row for that event. The cancelled
  subscription produced no Telegram delivery.

Controlled normal-pipeline E2E control added on 2026-11-18:

- `scripts/smoke/check-mock-e2e.ps1` changes the mock gate through the dev-only
  mock endpoint, then waits for the normal tracking poller, outbox, relay,
  passenger ingest and delivery worker. It asserts the delivered message
  contains the new gate and does not inject into the passenger service.
- It requires rebuilt/restarted jars with the canonical `providerFlightId` fix
  and one active Telegram-linked subscription.

### Controlled normal-pipeline mock E2E confirmed (D14) - 2026-11-19

The foreground services had been rebuilt and restarted with the diagnostics
changes, and exactly one active, verified Telegram-linked subscription existed
for `mock-alpha` / `ams-demo` / `KL1234` / `2026-11-16` / `DEPARTURE` with the
canonical `provider_flight_id=AMS-KL1234-20261116`.

Command:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\check-mock-e2e.ps1
```

Evidence from the normal path (no event injected into the passenger service):

| Stage | Evidence |
| --- | --- |
| Source change | Mock gate changed `D12` -> `D14` through `POST /mock/alpha/v1/flights/AMS-KL1234-20261116/gate` |
| Normal poller | Flight occurrence `5850f24a-bf2e-4f42-84ad-7e250273b590` observed gate `D14` after about 42 seconds |
| Outbox | Event `a522d5a2-acea-4da5-9e06-159ea07c8547`, created `19:44:47.311866Z`, relayed/delivered `19:44:49.395864Z` |
| Passenger ingest | `passengers.received_event` contained that event exactly once |
| Target delivery | Task `c1477b75-0dd8-4f56-9aca-af1fa242648e`, attempts `0`, delivered `19:44:58.284397Z` |
| Message | Began `SIMULATED TEST - MOCK FLIGHT, NOT SCHIPHOL` and contained `Gate: D14` |
| Other subscriptions | Three unverified active rows produced tasks with `no verified channel identity`; they were not delivered |
| Manual receipt | User confirmed receipt of the labelled Telegram message with gate `D14` |

The first script invocation printed a false timeout while waiting for the
outbox event because its SQL read `payload->>'gate'`. The event payload stores
the gate at `payload->'occurrence'->>'gate'`; the top-level `gate` key is
intentionally absent. The script was corrected, and the actual delivered
pipeline evidence above was verified directly from the database. The script was
not rerun because the message had already been delivered, so no duplicate
notification was sent. `FlightServiceIT.outboxPayloadNestsGateUnderOccurrence`
now guards the nested contract.

### Live Schiphol search/confirmation/polling manually verified - 2026-11-20

The user manually verified a real Schiphol flight search, **Confirm** and
`/myflights` in Telegram. The checks below were read-only database/log
observations of the isolated live profile; no live flight record was modified,
no event was injected, and no artificial alert was sent.

**Scope and isolation**

- One active subscription exists for tenant `ams` / provider `schiphol`, and one
  verified Telegram channel exists. Chat IDs, passenger IDs, tokens and message
  contents were not selected or printed.
- Selected flight identity: `OS318` / `2026-11-20` / `DEPARTURE`.
- Subscription and canonical occurrence matched on tenant, provider,
  `provider_flight_id`, operating flight number, scheduled date and direction.
- Exactly one tracking job exists for that occurrence.

**Polling evidence (normal 60-second poller)**

| Observation | Value |
| --- | --- |
| Poll interval | `60s` |
| First observed retrieval | `2026-11-20 18:20:40.971153Z` |
| Second observed retrieval | `2026-11-20 18:21:41.483285Z` |
| Third observed retrieval | `2026-11-20 18:22:41.999776Z` |
| `next_poll_at` | Advanced from `18:21:40.984879Z` to `18:22:41.496931Z` to `18:23:42.008563Z` |
| Freshness | `CURRENT` on all observations |
| `source_updated_at` | `2026-11-20 18:20:01.211Z`, unchanged; the source data did not change |
| Retrieval failure | none; `retrieval_failed_at` null |
| Retry/error state | `attempt_count=0`, `last_error` null |

- No direct Schiphol HTTP calls were made by this check; only the configured
  normal poller was observed, within the `60s` / batch-2 limit.
- Both services reported health `UP`.
- Application logs had zero `ERROR` and zero `WARN` lines. No HTTP `401`, `403`
  or `429`, no quota/`Retry-After`, and no relay error was recorded.
- The flight outbox contained `0` events and the passenger ingest contained `0`
  events. The relay path was therefore **idle and not exercised**, not failing.
- The Telegram poll state had an active lease, so the single live poller was
  running.

**Notification evidence**

- `passengers.delivery_task` contained `0` tasks: no live change alert was
  created, delivered or pending.
- The verified `/myflights` response is a direct bot reply, not a change
  notification.
- **A live change notification remains unverified.** It requires a real source
  change to occur and the user to confirm receipt; none was simulated or
  injected here.

## Smoke test (actual output)

Run after the tenant/identity fix, with the three services on 18080-18082 and
`cloudnova-smoke-pg` running. Command:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\check-smoke.ps1
```

Output (run `1116192032-5374`):

```text
Smoke run 1116192032-5374 (provider tenant ams-demo, started 2026-11-16 18:20:32 UTC)
Checking PostgreSQL container...
[OK] PostgreSQL is running
Waiting up to 90s for flight-service health...
[OK] flight-service health UP on port 18080
Waiting up to 90s for passenger-messaging-service health...
[OK] passenger-messaging-service health UP on port 18081
Waiting up to 90s for staff-admin-service health...
[OK] staff-admin-service health UP on port 18082
Checking mock provider endpoint...
[OK] mock-alpha feed readable
Subscribing twice (idempotency and scoped rows)...
[OK] same occurrence/job: 5850f24a-bf2e-4f42-84ad-7e250273b590
[OK] exactly one occurrence reused and exactly one tracking job for the tested flight
Seeding a synthetic subscribed passenger...
[OK] passenger 1a7bb50f-9831-4c18-a250-d22a7fc220fe subscribed to AMS-KL1234-20261116
Ingesting a routing event and its duplicate...
[OK] routed event created one task for this subscription (fan-out 3 verified subscriber(s)); duplicate created none
Ingesting an unroutable event (negative case)...
[OK] unroutable event quarantined with reason and no deliveries
Checking event-to-subscription relationship...

SMOKE TEST PASSED (run 1116192032-5374, provider tenant ams-demo)
Rows are retained under tenant 'ams-demo'; reruns reuse the occurrence and add unique passenger/event rows.
```

Asserted: one canonical occurrence for the tested identity, exactly one tracking
job for it, one delivery task for this run's synthetic subscription, no extra
task on duplicate ingest, and quarantine with a reason plus zero deliveries for
the unroutable event.

An earlier attempt failed on `deliveryTasks` (expected 1, got 2) because ingest
correctly fans out to all verified subscribers, including the previous run's
synthetic passenger under the same provider tenant. The assertion was corrected
to scope to this run's subscription and to assert the API count equals the
number of matching verified subscriptions; no rows were deleted.

The services used for this run were built before the tenant-binding change
(their jars predate it), so the tenant-mismatch behaviour is covered by
`FlightServiceIT`, not by this smoke output.

## Residual risks

- Historical rows from the earlier smoke run remain in the local database
  (three occurrences, the bad unquarantined event). They are evidence, not
  duplicates, and were intentionally not deleted.
- Delivery is at-least-once. Telegram sending is implemented and was manually
  verified for a direct simulated event on 2026-11-17 and for the normal
  poller-to-Telegram path at gate `D14` on 2026-11-19. No automated test sends a
  real Telegram message. A live Schiphol change notification is still
  unverified; it needs a real source change and user confirmation.
- The mock Telegram lease is 60 seconds while a poll can take up to about 40
  seconds plus handling; a slow batch could let a second instance acquire the
  lease. Update-id dedup keeps this safe, but tune `TELEGRAM_LEASE_SECONDS`
  before running multiple replicas. The isolated live profile uses 90 seconds.
- The internal token is still a static shared secret; no real OIDC provider is
  exercised.
- The Schiphol connector was manually verified live for search, confirmation,
  `/myflights` and normal polling on 2026-11-20. Flight-data retention is not
  implemented, which conflicts with the API terms while real data is stored.
- A live source change was not observed, so live change notification remains
  unverified. The Schiphol acceptance environment was not exercised; the
  Specific API Terms and retention decision are still pending.
- No load/performance tests and no chaos tests for provider latency.

