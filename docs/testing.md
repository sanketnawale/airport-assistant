# Testing

## What runs where

`mvn test` runs unit/context tests only. `mvn verify` adds the real-PostgreSQL
integration suites (`*IT`) via Maven Failsafe. Integration tests are also
annotated with `@EnabledIfDockerAvailable` (Testcontainers 2.x no longer
supports `disabledWithoutDocker = true` on `@Testcontainers`), so a developer
machine without Docker skips them instead of failing. CI runs them in a
dedicated job that first asserts Docker works (see below).

| Suite | Kind | Last verified in this environment |
| --- | --- | --- |
| `flight-contracts` (`TimeUtilTest`, `FieldValueTest`, `MappingSpecValidationTest`) | unit | **19/19 passed** |
| `flight-service` (`JsonFlightNormaliserTest`, `ChangeAndMergeTest`, `SchipholFlightProviderTest`, `FlightSearchServiceTest`, `OccurrenceRegistrarTest`) | unit | **32/32 passed; 1 opt-in live check skipped** |
| `passenger-messaging-service` (delivery, Telegram journey/configuration, plus media extraction, intake limits/rate/dedupe, processing client, worker retry/failure, result/version handling, media routing/download) | unit, fake endpoints/servers | **79/79 passed** |
| `FlightServiceIT` (leases, outbox, quota, idempotency, auth, concurrency, tenant binding, canonical identity, canonical snapshot id, mock gate control, nested outbox gate payload, internal flight list) | integration, PostgreSQL 17 | **17/17 passed** |
| `StaffFlightClientTest` (internal token, tenant query, limit clamp, unavailable source) | unit, local HTTP server | **2/2 passed** |
| `PassengerMessagingIT` (ingest dedupe, routing, quarantine, unique constraint, deferral, auth) | integration, PostgreSQL 17 | **5/5 passed** |
| `TelegramPersistenceIT` (idempotent `/start`, lease, offset, update dedupe, soft cancel, simulated label) | integration, PostgreSQL 17 | **4/4 passed** |
| `SubscriptionLifecycleIT` (stop/re-subscribe, duplicate confirm, concurrent reactivation, tenant/passenger isolation, legacy provider-id repair) | integration, PostgreSQL 17 | **6/6 passed** |
| `MediaJobQueueIT` (global lease, claim, requeue, cancel, duplicate unique constraint) | integration, PostgreSQL 17 | **4/4 passed** |
| `MediaTelegramFlowIT` (fake Telegram + AI + flight-service; partial voice extraction, date/flight follow-up merges, card, confirmation required, cancellation) | integration, PostgreSQL 17 | **4/4 passed** |
| `StaffAdminIT` (audit, membership authority, idempotent roles) | integration, PostgreSQL 17 | **3/3 passed** |
| `StaffApiSecurityIT` (JWT/JWKS, audience, expiry, membership, service token, no OIDC fallback) | integration, PostgreSQL 17 | **8/8 passed** |
| `StaffDashboardIT` (OIDC redirect/callback/token/ID-token, session, CSRF, authorised flights only) | integration, PostgreSQL 17 + local fake OIDC/flight-service | **7/7 passed** |

Totals: **132 unit tests passed (1 opt-in live check skipped) + 58 integration
tests passed** (Docker Desktop, engine 28.5.1, `postgres:17-alpine`). The
Python media service has separate tests: **8 passed, 2 skipped** by default;
the two opt-in real-model tests passed separately on the available Windows
laptop.
`SchipholLiveCheckTest` is disabled unless `SCHIPHOL_LIVE_CHECK=true` so normal
runs never touch the live API; the opt-in check passed on 2026-11-17 with a
sanitized two-request run. Reports land in `target/surefire-reports` and
`target/failsafe-reports`.

## Commands (Windows PowerShell)

```powershell
# Unit/context tests only (no Docker needed)
.\mvnw.cmd -B clean test

# Everything, including real-PostgreSQL integration tests (Docker required)
.\mvnw.cmd -B verify

# One integration class (Failsafe property; requires Docker)
.\mvnw.cmd -pl services/flight-service -am verify "-Dit.test=FlightServiceIT"
.\mvnw.cmd -pl services/staff-admin-service -am verify "-Dit.test=StaffDashboardIT"
.\mvnw.cmd -pl services/staff-admin-service -am verify "-Dit.test=StaffAdminIT,StaffApiSecurityIT,StaffDashboardIT"

# One unit class
.\mvnw.cmd -pl services/flight-service -am test "-Dtest=SchipholFlightProviderTest"
# Python media service automated tests (no real Telegram/AI models)
Push-Location services/media-processing-service
.\.venv\Scripts\python.exe -m pytest -q
Pop-Location

# Real PaddleOCR mobile + faster-whisper small tests (opt-in, downloads models)
Push-Location services/media-processing-service
$env:MEDIA_MODEL_TESTS = "1"
.\.venv\Scripts\python.exe -m pytest -q tests/test_models_optional.py -s
Pop-Location

# Telegram unit tests (fake local HTTP endpoint, no live messages)
.\mvnw.cmd -pl services/passenger-messaging-service -am `
  "-Dtest=TelegramApiClientTest,TelegramUpdateHandlerTest,DeliveryWorkerTest,TelegramConfigurationValidatorTest,TelegramPollingWorkerTest,TelegramPropertiesBindingTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test

# Rebuild the passenger jar, then run the single foreground Telegram poller.
# Stop any existing passenger service first; the script refuses port 18081.
.\mvnw.cmd -B -pl services/passenger-messaging-service -am -DskipTests package
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\start-passenger-telegram.ps1

# Telegram persistence/soft-cancel plus subscription lifecycle tests (Docker required)
.\mvnw.cmd -pl services/passenger-messaging-service -am test-compile `
  failsafe:integration-test failsafe:verify "-Dit.passenger.port=19081" `
  "-Dit.test=TelegramPersistenceIT,SubscriptionLifecycleIT" `
  "-Dfailsafe.failIfNoSpecifiedTests=false"

# Controlled mock-only normal-pipeline E2E (confirmed 2026-11-19; requires an
# active Telegram-linked subscription and the mock gate endpoint)
powershell -ExecutionPolicy Bypass -File .\scripts\smoke\check-mock-e2e.ps1

# Isolated live Schiphol + Telegram (separate DB/ports, real credentials)
# See scripts/live/README.md for the two foreground-terminal commands.
powershell -ExecutionPolicy Bypass -File .\scripts\live\start-flight-schiphol.ps1
powershell -ExecutionPolicy Bypass -File .\scripts\live\start-passenger-schiphol.ps1

# Opt-in live connector check: exactly two HTTP calls, sanitized output
$env:SCHIPHOL_LIVE_CHECK = 'true'
$env:SCHIPHOL_CHECK_FLIGHT = 'HV5685'
$env:SCHIPHOL_CHECK_DATE = '2026-11-16'
.\mvnw.cmd -pl services/flight-service -am "-Dtest=SchipholLiveCheckTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Integration tests start `postgres:17-alpine` via `@ServiceConnection` and run
the Flyway migrations against it. Test methods share one database, so each
class deletes its own rows in `@BeforeEach`.

The HTTP-based suites bind configurable ports so they do not collide with a
locally running smoke instance: `-Dit.flight.port=19080` and
`-Dit.passenger.port=19081` (defaults 18080/18081). If a local service holds
the shaded jar, `verify` cannot run `repackage`; run the suites without
packaging instead:

```powershell
.\mvnw.cmd -B -pl services/flight-service -am test-compile failsafe:integration-test failsafe:verify `
  "-Dit.test=FlightServiceIT" "-Dit.flight.port=19080" "-Dfailsafe.failIfNoSpecifiedTests=false"
```

Smoke scripts live in `scripts/smoke/` and are documented in
`scripts/smoke/README.md`; they are not part of `mvn verify`.

## What the unit tests prove

- Two provider formats (`mock-alpha`: local timestamps + `SCH`; `mock-bravo`:
  epoch millis + nested carrier/destination + Dutch statuses) normalise to the
  same canonical occurrence.
- Unknown status strings produce `UNKNOWN` without overwriting known data.
- Broken dates produce `INVALID` field values, not exceptions.
- DST transitions: a local time inside the spring-forward gap and the
  fall-back overlap resolve deterministically in `Europe/Amsterdam`.
- Merge semantics: FULL vs PARTIAL, `INVALID` never erases, status `UNKNOWN`
  never overwrites.
- Change detection: metadata-only updates produce no changes; meaningful
  field changes do.
- SSRF guard rejects untrusted hosts.
- `MappingSpec` validation rejects incomplete/invalid configuration.
- The Schiphol v4 connector, against a fake `HttpTransport` (no network):
  - client-credentials token caching with a 60-second expiry skew;
  - `401` triggers one token refresh and one retry, invalid credentials do not
    retry;
  - `429` becomes `ProviderQuotaException` with `Retry-After` and no immediate
    retry; `5xx`/timeout is retried once; 503-after-retry surfaces;
  - `Link` pagination keeps filters and page numbers on the next request;
  - full departure/arrival status vocabulary, `mainFlight`/codeshare and
    route/baggage/terminal/gate/timestamp mapping, malformed timestamps remain
    missing, `GCH` stays `UNKNOWN`;
  - by-id lookup validates numeric ids and maps 404 to empty.

- `FlightSearchServiceTest` proves the read-only bot lookup filters exact
  flight/date/direction, searches both directions only when asked, caps at two
  provider pages, rejects an unknown provider, a tenant/provider mismatch and a
  malformed date, and never persists a search.
- Telegram client tests run against a local `com.sun.net.httpserver` fake:
  `sendMessage` payload/inline buttons, long-poll update parsing, 429 with
  `retry_after`, 403 blocked user, and a connection failure whose safe message
  never contains the token. Transport logs preserve the method and exception
  class chain while excluding tokens, URLs and raw messages.
- Telegram startup validation rejects enabled-without-token, invalid API base
  URLs, non-positive poll timeout/interval, and a lease that does not outlast
  the long poll. Worker tests prove polling is skipped when disabled, tokenless
  or lease-held, and uses the configured timeout when enabled.
  `TELEGRAM_POLL_TIMEOUT_SECONDS=10` binds through the application YAML, and
  the request timeout remains longer (`25s`).
- Telegram journey tests use a fake gateway and mocked flight/subscription
  services: `/start` language buttons, search card with confirm, confirm creating
  exactly one canonical subscription, `/myflights` stop buttons and `/stop`
  cancelling only the caller's subscription.
- `DeliveryWorkerTest` proves a blocked Telegram user is marked unverified and
  the task closed, and a 429 with `Retry-After` defers without delivery and
  without losing the task.

Schiphol coverage is normally synthetic; `scripts/smoke/check-schiphol.ps1` and
the opt-in `SchipholLiveCheckTest` are the only places that talk to the live
API (exactly two requests each, sanitized output, no storage).

## What the integration tests cover

### flight-service (`FlightServiceIT`, 17)

1. Ten repeated subscribe calls return the same occurrence id and the same
   tracking job id; exactly one job row exists.
2. Subscribing to one flight out of a multi-flight provider window persists
   only that operating flight **and exactly one tracking job** for it - the
   other flights in the same window are never upserted (regression test for
   the historical "3 occurrences / 3 jobs for 1 subscription" defect).
3. An occurrence row that already exists for the canonical identity is reused
   by subscribe: same occurrence id, one job, no duplicate insert and no
   `23505` surfacing as HTTP 500 (regression test for the smoke failure).
4. A subscribe request for a tenant the provider is not configured for is
   rejected with 403 and writes no occurrence or tracking job.
5. Eight simultaneous subscribes for the same identity all succeed, return the
   same ids, and leave exactly one occurrence and one job. The loser of the
   insert race is handled by re-reading after its short transaction rolled
   back - never by catching the constraint violation inside the failed
   transaction.
6. Two workers cannot acquire the same lease; an expired lease is recoverable;
   a stale owner can neither release nor renew it.
7. A stale worker that lost its lease cannot overwrite newer data; the actual
   lease owner can.
8. A meaningful change writes exactly one outbox event in the same transaction;
   re-applying identical data writes none; a forced rollback reverts the
   occurrence and the outbox together.
9. A provider `429` (with `Retry-After`) keeps last-known data, marks
   `RETRIEVAL_FAILED`, records `lastError=quota`, increments attempts and
   schedules the retry no earlier than the advertised delay - even though the
   backoff signal throws.
10. `/internal/subscriptions` without the service token is rejected (403); the
    token is bound from configuration.
11. Two providers of the same tenant with the same flight number/date stay
    distinct occurrences.
12. The subscribe snapshot includes the canonical `providerFlightId` (not just
    the occurrence UUID), so normal outbox events can route.
13. The dev-only mock gate control changes both the single-flight and list
    responses, and reset restores the fixture value.
14. A gate-change outbox event stores the gate under
    `payload.occurrence.gate` (not top-level `gate`), matching the consumer
    contract used by the smoke E2E query.

The quota test uses an in-process `com.sun.net.httpserver.HttpServer` fake
source, so no external network is involved.

### passenger-messaging-service (`PassengerMessagingIT`, 5)

1. A contract-shaped event (top-level `providerId`, `providerFlightId`,
   `scheduledDate`, `direction`, `operatingFlightNumber`) routes to a
   subscribed verified channel: `routed=true`, `quarantined=false`,
   `deliveryTasks=1`, and the DB holds exactly one task. Replaying the same
   event id returns `duplicate=true` and adds no second task.
2. An event missing routing fields (`providerId`, `providerFlightId`,
   `scheduledDate`) is **accepted but quarantined**: `routed=false`,
   `quarantined=true`, `deliveryTasks=0`, a `quarantine_reason` naming the
   missing fields, and zero delivery tasks. A replay changes nothing.
3. Ingest without the internal token is rejected (403, not a misleading 401).
4. A duplicate subscription row is rejected by the unique constraint.
5. An unconfigured Telegram adapter defers the task (attempts=1, no delivered
   timestamp) - nothing is sent.

### passenger-messaging-service (`TelegramPersistenceIT`, 4)

1. Repeated `/start` for the same chat reuses the passenger and conversation
   instead of creating a second Telegram identity.
2. The poll lease is exclusive: a second owner gets no lease while the first is
   unexpired; the owner can renew; the offset and processed-update marker
   survive, and a later update id is not marked processed.
3. `/stop` soft-cancels (`cancelled_at` set), deletes pending delivery tasks and
   causes later events for that subscription to create zero tasks.
4. A simulated event creates exactly one task whose message starts with
   `TELEGRAM_SIMULATED_LABEL`, includes flight/direction, gate and the
   airport timezone - with no flight-service or Schiphol record mutated.

### passenger-messaging-service (`SubscriptionLifecycleIT`, 6)

1. Subscribe, stop and subscribe again reactivate the same subscription row;
   the pending task removed by stop is not revived, and the audit history is
   exactly `CREATED`, `CANCELLED`, `REACTIVATED`.
2. Confirming an already active subscription is idempotent: same row, no second
   task and no extra audit event.
3. Two simultaneous reactivations leave exactly one active row and one
   `REACTIVATED` audit event; the shared occurrence/tracking reference is
   preserved and resumed.
4. Reactivation matches passenger, tenant, provider and flight identity exactly:
   another passenger's and another tenant's cancelled subscriptions stay
   cancelled and receive no audit event.
5. A legacy cancelled row whose `providerFlightId` equals `occurrenceId` is
   repaired to the canonical provider id and reactivated in place, with one
   `REACTIVATED` event and no duplicate row.
6. A legacy active row is repaired in place without an audit event and without
   creating a duplicate.

### staff-admin-service (`StaffFlightClientTest` + `StaffAdminIT` + `StaffApiSecurityIT` + `StaffDashboardIT`, 20)

1. Creating an airport writes an `AIRPORT_CREATED` audit record with the actor.
2. Role checks use the membership table: expected role passes; wrong role,
   non-member and cross-airport access fail.
3. Re-assigning a role updates the existing membership (one row) instead of
   creating a duplicate.
4. HTTP-layer security with a locally served JWKS and signed RS256 tokens:
   - a valid JWT with an `AIRPORT_ADMIN` role claim but **no membership** is
     rejected with 403 (claims alone never grant access);
   - a member can create an airport (201) and read the audit trail (200);
   - `VIEWER` cannot assign roles; a cross-tenant admin is rejected;
   - wrong audience and expired tokens are rejected with 401;
   - the `X-Internal-Token` service credential cannot reach `/api/**` (401);
   - without OIDC configuration, `/login` says SSO is not configured and
     `/dashboard` is `403` (no fallback login).
5. Dashboard flow against a local fake OIDC provider and fake flight service:
   - `/dashboard` redirects to the login page, which starts
     `/oauth2/authorization/staff` with the expected client id, scopes and
     provider URL;
   - a real authorization-code callback exchanges the code, validates the
     signed ID token (issuer, audience, nonce), stores the session and reaches
     `/dashboard`;
   - only the member's airport is queried and rendered; another airport row
     without membership is not requested or exposed;
   - a valid login with no membership and a `MARKETING` membership both get
     `403` with no flight data;
   - logout requires CSRF and redirects to `/login?logout`;
   - the flight client sends `X-Internal-Token`, clamps the limit to 50 and
     reports an unavailable source without throwing.

### media-processing-service (Python)

Automated tests use `TestClient` with a fake processing backend and synthetic
JPEG/WAV bytes:

1. `/health/live` and `/health/ready` distinguish liveness from model readiness.
2. `X-Media-Token` is required.
3. Photo OCR and voice transcription return the stub text.
4. Unreadable photos and silent audio report `unreadable`/`no_speech`.
5. Malformed images/audio and oversized uploads are rejected.
6. Processing timeout returns 504 and keeps the single-job lock until the work
   thread finishes.

The opt-in real-model tests load faster-whisper small CPU/int8 and PaddleOCR
PP-OCRv5 mobile models, OCR a synthetic boarding pass and transcribe a short
synthetic WAV. Both passed on the available Windows laptop. The Linux 6 GB
server was unavailable and is unmeasured.

### passenger-messaging-service media additions

1. `MediaTextExtractorTest`: correct flight/date/direction, compact/ISO/numeric
   dates, OCR `FLIGHTKL1234`, missing/ambiguous flight/date, other airport, no
   text.
2. `MediaIntakeServiceTest`: disabled, size/duration/format/pixel limits,
   per-passenger/global queue limits, rate limit, duplicate update.
3. `MediaResultServiceTest`: existing card only, no subscription call, missing
   details ask for text, no search on ambiguity/other airport, late/version and
   cancelled jobs superseded, search outage retryable.
4. `MediaJobWorkerTest`: success completion, retryable outage requeue, exhausted
   failure message, no-speech/unreadable failures, global lease exclusion.
5. `MediaProcessingClientTest`: token/header, OK/no-speech/unreadable, 422
   permanent, 503 retryable.
6. `TelegramMediaHandlerTest` and `TelegramUpdateHandlerTest`: acknowledgment,
   validation rejection, media routing, cancellation.
7. `TelegramMediaDownloadTest`: trusted download and oversized-file cleanup.
8. `MediaJobQueueIT`: global lease, one-at-a-time claim, requeue, cancel versus
   late completion, unique `(update_id, kind)`.
9. `MediaTelegramFlowIT`: fake Telegram getFile/file/sendMessage, fake AI and
   fake flight-service; voice job reaches the existing card with `cf:` button,
   creates no subscription, and cancellation drops the job.
## CI

`.github/workflows/ci.yml` has three test jobs:

- **Build and test** - `./mvnw -B clean test` (unit only), uploads
  surefire reports.
- **Integration tests (real PostgreSQL)** - runs `docker info` and pulls
  `postgres:17-alpine` first (fails explicitly when Docker is absent), then
  `./mvnw -B verify`, then asserts Failsafe XML reports exist so a silent
  all-skipped run cannot pass. Reports are uploaded as artifacts.
- **Media service Python tests** - installs `requirements-test.txt` and runs the
  fake-backend API/validation tests without downloading OCR/ASR models.

A secret scan (gitleaks) and dependency review run alongside.

## Testing gaps (honest list)

- No real Telegram voice/photo manual run yet; automated media tests use fake
  Telegram and fake AI endpoints.
- Python real-model tests are opt-in and passed on the Windows laptop only.
  Linux 6 GB latency/RAM is unmeasured.
- Free-form destination/time matching is not implemented or tested.


- No performance/load tests.
- No test against a real external OIDC provider (the JWKS/signing path is
  exercised with a local RSA key and JWKS server instead).
- No chaos tests for provider latency or partial network partition.
- The scheduled workers are disabled by long intervals in tests to make runs
  deterministic; their timing behaviour is not asserted end to end.
- No automated test sends a real Telegram message. One direct simulated
  delivery was manually confirmed on 2026-11-17, and the normal poller-to-
  Telegram mock E2E delivered and was manually confirmed at gate `D14` on
  2026-11-19. Real Schiphol search, confirmation, `/myflights` and normal
  polling were manually verified on 2026-11-20; a live change notification is
  still unverified. See `docs/verification-report.md`,
  `scripts/telegram/README.md` and `scripts/smoke/README.md`.
- No browser/UI tests.

