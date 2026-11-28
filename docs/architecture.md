# Architecture

## Context

CloudNova Airport Assistant tracks flights at multiple airports and notifies
passengers when something meaningful changes. Phase 1 builds the foundation:
a provider-independent ingestion pipeline, durable storage, a secure staff
boundary, and a channel-agnostic notification path with an opt-in Telegram
adapter (real sends disabled by default; WhatsApp remains a stub).

```
                     ┌──────────────────────────────┐
  airport feeds ────▶│        flight-service        │
  (JSON over HTTPS)  │  connectors → normaliser →   │
                     │  occurrences + outbox        │
                     └───────┬──────────────┬───────┘
                             │ PostgreSQL   │ internal HTTPS
                             │ (schema      │ (X-Internal-Token)
                             │  flight)     │
                             ▼              ▼
                     ┌───────────────┐  ┌──────────────────────────┐
                     │  PostgreSQL   │  │ passenger-messaging-     │
                     │  (one dev DB, │  │ service                  │
                     │  per-service  │  │ ingest → delivery tasks  │
                     │  schemas)     │  │ adapters (Telegram opt-in) │
                     └───────┬───────┘  └────────────┬─────────────┘
                             │                       │
                             │              ┌────────▼─────────┐
                             │              │ Telegram/WhatsApp│
                             │              │ adapter boundary │
                             │              └──────────────────┘
                             ▼
                     ┌────────────────────────┐
  staff JWT ────────▶│  staff-admin-service   │
  (OIDC JWKS)        │  airports, membership, │
                     │  audit trail           │
                     └────────────────────────┘
```

No public ingress exists for `flight-service`; only
`passenger-messaging-service`, `staff-admin-service` (read-only dashboard list)
and the monitoring namespace may reach it (NetworkPolicy + internal token).

## Modules

### `shared/flight-contracts`

Pure Java (no Spring) so connectors can be unit-tested and reused:

- `CanonicalFlightOccurrence` - the only flight shape crossing service
  boundaries. Includes operating airline, marketing codeshares, direction,
  airport/origin/destination IATA+ICAO, airport timezone, `EventTimestamps`,
  terminal/gate/check-in/baggage, canonical + raw status, source update time,
  retrieval time and freshness.
- `FieldValue<T>` - `PRESENT`, `MISSING`, `CLEARED`, `INVALID`. This is what
  makes "the source stopped publishing a gate" distinguishable from "the gate
  is the empty string" and from "the source sent garbage".
- `EventTimestamps` - per `FlightEventKind` (CHECKIN_OPEN, BOARDING_START,
  OFFBLOCK, TAKEOFF, LANDING, GATE_ARRIVAL, BAGGAGE_READY), each with
  scheduled/estimated/actual `FieldValue<Instant>`.
- `MappingSpec` - validated, declarative connector description (aliases
  including dotted paths and `a.b+c.d` concatenation, status table, direction
  tokens, partial-update flag, trusted hosts, credential env-var indirection).
  There is no expression language and no arbitrary code evaluation.
- `AirportFlightProvider` SPI + `FlightQuery`/`FlightQueryPage`, capabilities,
  and a provider exception hierarchy (`ProviderUnavailableException`,
  `ProviderQuotaException` with Retry-After, `ProviderAuthException`).

### `services/flight-service`

- `ProviderRegistry` builds enabled providers at startup and fails fast on
  invalid configuration. Two implementations ship today:
  `ConfigurableJsonFlightProvider` (declarative, covers ordinary REST JSON)
  and `SchipholFlightProvider` (Public Flight API v4: OAuth2 client-credentials
  token cache with a 60-second skew, refresh-once on `401`, one bounded retry on
  `5xx`/timeout, `Retry-After`-aware quota errors, `Link`-header pagination,
  and adapter-local `SchipholFlightMapper` for status/route/codeshare/timestamp
  mapping).
- `RestrictedHttpTransport` only contacts configured trusted hosts, never
  follows redirects, and applies a request timeout - the connector-side half
  of the SSRF guard.
- `JsonFlightNormaliser` maps raw records through the `MappingSpec`, parses
  epoch-millis/epoch-seconds/offset/local timestamps in the airport timezone
  (DST-safe, see `TimeUtil`), and reports issues instead of throwing.
- `OccurrenceService` merges snapshots:
  - `FULL`: an absent field clears the stored value; `INVALID` never clears.
  - `PARTIAL`: only `PRESENT`/`CLEARED` change stored data; `MISSING`/`INVALID`
    keep it.
  - Unknown statuses never overwrite a known status.
  - `ChangeDetector` ignores metadata-only changes (retrieval timestamps,
    source update time, freshness). Only meaningful fields create an outbox
    event.
- `SubscriptionCoordinator` guarantees a single occurrence and a single
  tracking job per operating flight occurrence; repeated subscribe calls are
  idempotent and return the same ids plus the initial snapshot. It queries the
  provider window but persists **only** items whose tenant, provider, operating
  flight number, scheduled date and direction match the request; a window with
  no match is a 404 and never creates rows for unrelated flights.
- A connector is bound to one tenant (`AirportFlightProvider.tenantId()`). A
  subscribe request for any other tenant is rejected with 403 before the
  provider is queried, so canonical rows can never be written under a tenant
  the connector does not serve.
- Occurrence/job creation runs in short `REQUIRES_NEW` transactions
  (`OccurrenceRegistrar`). Provider HTTP calls happen outside transactions; a
  lost insert race is handled by catching the constraint violation after that
  short transaction has rolled back and re-reading the winner's row. The
  transaction that produced the violation is never reused.
- `TrackingScheduler`:
  1. select due jobs with `FOR UPDATE SKIP LOCKED` (short transaction),
  2. acquire leases with a conditional `UPDATE` that only wins when the lease
     is free/expired (so two replicas cannot own the same job),
  3. poll the provider OUTSIDE any transaction,
  4. renew the lease and apply the snapshot in one transaction - a worker that
     lost its lease discards its (now stale) result instead of overwriting
     newer data,
  5. reschedule with interval or jittered backoff, quota-aware (`Retry-After`),
  6. release the lease in `finally`; crashed workers leave an expiring lease
     that another replica recovers.
- `OutboxRelay` claims pending rows with `SKIP LOCKED`, POSTs to the passenger
  service with `Idempotency-Key: eventId` and the internal token, and marks
  delivered/failed with exponential retry. If `app.relay.endpoint` is empty,
  events stay durable and pending (no data loss).

Schema `flight`: `flight_occurrence`, `tracking_job`, `outbox_event`.
JSON columns (`times_json`, `codeshares_json`, `last_changes`) are written by
`CanonicalCodec`, which preserves `FieldValue` state per timestamp.

Known limitation: for plain text fields (terminal, gate, origin, destination)
`CLEARED` and `MISSING` both persist as `NULL`, because the columns are plain
text. Status and timestamps keep full state distinction. Documented here rather
than hidden.

### `services/passenger-messaging-service`

- `PassengerService`, `ChannelIdentity` (TELEGRAM/WHATSAPP, verified flag),
  `FlightSubscription` (unique per passenger + tenant + provider + date +
  direction), `ReceivedEvent` (eventId primary key = dedupe, plus
  `quarantined`/`quarantine_reason`), `DeliveryTask`.
- `NotificationIngestService`: in one transaction, store the received event
  (dedupe on `eventId`), find matching subscriptions, create one delivery task
  per verified channel identity. Duplicate events create no second delivery.
  An event that lacks routing keys (`providerId`, `providerFlightId`,
  `scheduledDate`) or has an invalid date is still stored for auditability but
  marked `quarantined` with a human-readable reason and creates **zero**
  delivery tasks; the API reports `routed=false, quarantined=true,
  deliveryTasks=0` so a broken contract is never counted as success.
- `DeliveryWorker`: claims pending tasks with `SKIP LOCKED`, calls adapters
  outside a transaction, defers with capped backoff and a bounded attempt
  count. A blocked Telegram user is marked unverified and the task closed; a
  Telegram `429` is deferred using `Retry-After`; cancelled subscriptions and
  permanently failing tasks are closed. At-least-once.
- Telegram journey: `TelegramUpdateHandler` owns the conversation state machine
  (`/start`, language, search, confirm, `/myflights`, `/stop`, `/help`);
  `TelegramSessionService` creates the passenger and verified TELEGRAM identity
  under the trusted tenant; `TelegramApiClient` does token-safe long polling;
  `TelegramPollingWorker` runs only when `TELEGRAM_ENABLED=true` and holds a
  database lease per bot; `TelegramStateStore` persists offset, lease and
  processed `update_id`s. Tenant/provider/airport/timezone come only from
  trusted configuration, never passenger input. `FlightSearchService` in
  flight-service is a read-only provider query and persists nothing; the
  canonical occurrence is created only on confirm.
- Media journey: `TelegramMediaHandler` validates voice/photo metadata,
  acknowledges, and creates a durable `MediaJob`; `MediaJobWorker` downloads
  through Telegram's trusted file endpoint, calls the private Python service,
  runs deterministic extraction in `MediaResultService` and displays the
  existing flight card. Only the existing Confirm callback can subscribe.
  Conversation versions, cancellation and `/stop` prevent late results from
  overwriting newer state. Raw OCR/ASR text, audio and images are not stored.
- Adapters: `ChannelAdapter` boundary. `TelegramChannelAdapter` reports
  unconfigured without `TELEGRAM_BOT_TOKEN`; with the token and
  `TELEGRAM_ENABLED=true` it sends real messages. Long polling is used instead
  of a public webhook in this phase. `WhatsAppChannelAdapter` is a Phase 2
  stub.

### `services/staff-admin-service`

- `Airport`, `StaffUser`, `StaffMembership` (subject+' tenant+' role),
  `AuditRecord`.
- Roles: `VIEWER`, `OPERATIONS`, `MARKETING`, `AIRPORT_ADMIN`. The **membership
  table is the authority**; a caller-supplied `tenantId` is never trusted by
  itself. Cross-airport access is rejected.
- Browser dashboard: OIDC authorization-code login, server-side session/token
  storage, CSRF-protected logout and a read-only list of flights for the
  member's airports. It requires `VIEWER` (or an implying role), reads flight
  data only through `flight-service` `GET /internal/flights` with the internal
  token, and never accepts a tenant from the browser.
- Every mutation writes an audit record in the same transaction.
- No registration endpoint exists: staff users are provisioned by an
  administrator with an existing `AIRPORT_ADMIN` membership. Missing OIDC
  configuration disables dashboard login; it does not disable the JWT API or
  create a fallback auth path.

### `services/media-processing-service`

- Private Python/FastAPI service with exactly one OCR/ASR job at a time.
- PaddleOCR PP-OCRv5 mobile detection/recognition for ticket images;
  faster-whisper multilingual small, CPU/int8 for voice notes.
- Token-authenticated `POST /v1/process`; bounded upload, image, audio and
  processing limits; actual content validation; private temporary files.
- `/health/live` is always available; `/health/ready` requires both models.
- No database, Telegram or subscription access. The Java service owns all
  orchestration, extraction, search and confirmation.

## Data ownership

One PostgreSQL database is used in development with one schema per service
(`flight`, `passengers`, `staff`). Services must never read each other's
schemas; in production, separate database roles (and optionally separate
instances) are expected. The integration path between services is HTTP with the
internal token, not shared tables.

## Failure model

| Failure | Behaviour |
| --- | --- |
| Provider returns 5xx / unreachable | Job backed off with jitter; occurrence marked `RETRIEVAL_FAILED`; last known data kept |
| Provider returns 429 | Backoff respects `Retry-After`; never a tight retry loop |
| Two replicas poll the same job | Lease conditional update lets only one own it; SKIP LOCKED prevents blocking |
| Worker crash mid-poll | Lease expires; another replica recovers the job |
| Passenger service down | Outbox events remain pending and are retried with backoff |
| Duplicate outbox delivery | `received_event` PK + idempotency key make ingest idempotent |
| Duplicate Telegram update | `telegram_update.update_id` is the dedupe key; the offset still advances |
| Telegram 429 / blocked user | Delivery is deferred with `Retry-After`; blocked users are unverified and the task is closed |
| Two Telegram pollers | A database lease lets only one own the bot; update-id dedup tolerates lease handover |
| Invalid provider field | Stored value retained; issue reported; no exception storm |

## Phase 1 boundaries

- Telegram sending is implemented but **opt-in and off by default**
  (`TELEGRAM_ENABLED=false`); automated tests use fake endpoints, while direct
  and normal-poller real-bot messages were manually confirmed. Real Schiphol
  search, confirmation, `/myflights` and normal polling were manually verified
  in the isolated live profile on 2026-11-20; a live change notification remains
  unverified. Telegram voice/photo media is implemented with a private OCR/ASR
  service and durable queue, but the real Telegram media journey is not yet
  manually verified. There are no webhook endpoints, no WhatsApp sending, no
  public passenger portal, no announcements/campaigns, no cloud infrastructure
  and no CI/CD deployment. The staff surface is a minimal read-only dashboard;
  staff administration and campaigns remain API/backlog work. The Schiphol v4 connector exists,
  is contract-tested and has now polled real data in the isolated live run, but
  its data-retention decision is open (see
  [airport-integration-guide.md](airport-integration-guide.md#31-schiphol-public-flight-api-v4-verified-2026-11-16)).
  These are tracked in [backlog.md](backlog.md).
