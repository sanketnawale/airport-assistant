# Airport integration guide

This guide explains how a new airport (or a new source for an existing airport)
is added. The goal is that adding an airport does not touch the canonical model
or the notification service.

## 1. Decide which kind of connector you need

1. **Declarative JSON connector** (`configurable-json`) - the source is plain
   JSON over HTTPS and every field can be addressed by a JSON path (dot
   notation) or by concatenating paths (`a.b+c.d`). Statuses map through a
   table. This covers most REST feeds.
2. **Dedicated connector** - the source is XML, gRPC, streaming, deeply
   irregular JSON, or needs request signing/session handling. Implement the
   `AirportFlightProvider` SPI; do not bend the declarative connector until it
   becomes unmaintainable.
3. **Schiphol** - dedicated connector for the Public Flight API v4, verified
   against the official documentation on 2026-11-16 (section 3.1). It is
   disabled by default and fails startup if enabled without credentials.

## 2. Add Airport B (declarative) - step by step

Example: airport B is `RTM` (Rotterdam The Hague), sourced from a feed with
nested carrier/destination objects, epoch-millisecond timestamps and Dutch
status values. `mock-bravo` in the fixtures shows exactly this shape.

### 2.1 Add the provider configuration

In `services/flight-service/src/main/resources/application.yml` (or, better,
in an environment-specific ConfigMap), add:

```yaml
app:
  providers:
    airport-b:
      enabled: ${PROVIDER_AIRPORT_B_ENABLED:false}
      type: configurable-json
      tenant-id: rtm            # tenant is the airport operating this instance
      base-url: ${AIRPORT_B_URL:https://api.airport-b.example/v1}
      timezone: Europe/Amsterdam
      aliases:
        airportIata: RTM
        airportIcao: EHRD
        providerFlightId: ref
        operatingFlightNumber: carrier.iata+num
        operatingAirlineIata: carrier.iata
        operatingAirlineIcao: carrier.icao
        direction: movement
        sourceStatus: st
        sourceUpdatedAt: srcmod
        terminal: trm
        gate: pos
        checkInArea: ckn
        baggageBelt: belt
        destinationIata: to.iata
        destinationIcao: to.icao
        originIata: from.iata
        originIcao: from.icao
        "[event.OFFBLOCK.scheduled]": sched_ms
        "[event.OFFBLOCK.estimated]": est_ms
        "[event.LANDING.scheduled]": sched_ms
        "[event.LANDING.estimated]": est_ms
      statuses:
        GEPLAND: SCHEDULED
        INGESCHEEPD: BOARDING
        VERTROKEN: DEPARTED
        ONDERWEG: EN_ROUTE
        GEHAD: LANDED
        AANGEKOMEN: ARRIVED
        GEANNULEERD: CANCELLED
      departure-token: DEP
      arrival-token: ARR
      partial-updates: false
      trusted-hosts:
        - api.airport-b.example
      credential-env-vars:
        apiKey: AIRPORT_B_API_KEY   # name of the env var, never the secret
```

Key points:

- `aliases.airportIata` is mandatory and must be the airport this feed
  describes (validated at startup).
- `tenant-id` is the tenant that owns the flights from this source.
- `trusted-hosts` is enforced by the transport (SSRF guard). Redirects are
  never followed.
- Secrets are referenced by **environment variable name**; the value is never
  stored in configuration.
- Timestamps may be ISO-8601 with offset, ISO local date-time interpreted in
  the airport timezone, epoch seconds or epoch millis. DST transitions are
  handled (`shared/flight-contracts/.../TimeUtil`).
- Unknown status strings normalise to `UNKNOWN` and never overwrite a known
  stored status.

### 2.2 Verify with the fixtures first

Keep a synthetic fixture under `services/flight-service/src/main/resources/fixtures/mock-b/`
and serve it with the dev-only `mocksource` profile, then run:

```powershell
.\mvnw.cmd -pl services/flight-service -am test "-Dtest=JsonFlightNormaliserTest"
```

Add an equivalence test if the same logical flight is available in two formats -
this is how `mock-alpha` (local timestamps, `SCH`) and `mock-bravo` (epoch
millis, `GEPLAND`) are proven to normalise to the same canonical occurrence.

### 2.3 Register and smoke test

With the provider enabled:

```powershell
$h = @{ "X-Internal-Token" = $env:INTERNAL_TOKEN; "Content-Type" = "application/json" }
$b = '{"tenantId":"rtm","providerId":"airport-b","operatingFlightNumber":"KL1234","scheduledDate":"2026-11-16","direction":"DEPARTURE"}'
Invoke-RestMethod -Method Post -Uri http://localhost:8080/internal/subscriptions -Headers $h -Body $b
```

Check the returned snapshot: canonical status, times in UTC with the airport
timezone preserved, terminal/gate. Then subscribe again - same ids.

### 2.4 Add the tenant to staff/passenger authorization

The airport must exist in the staff service (`/api/airports` with an
`AIRPORT_ADMIN` membership) and staff memberships must be granted. Passenger
JWTs carry the `airports` claim; `TenantAccess` enforces it. There is no
implicit "see all airports" role.

For the staff browser dashboard, register one confidential OIDC client for the
staff host, with redirect URI `https://<staff-host>/login/oauth2/code/staff` and
scopes `openid profile email`, then set the `OIDC_*` values from
[deployment.md](deployment.md#configuration). The dashboard uses the same
tenant ids as the flight service and shows flights read through the internal
token; it never accepts a tenant from the browser.

### 2.5 Operational checklist

- [ ] Provider URL and credentials verified against official documentation
- [ ] `trusted-hosts` contains exactly the API host(s)
- [ ] Rate limits known; `app.tracking.minimum-poll-interval-seconds` honours them
- [ ] Status table covers every documented status (unknowns stay `UNKNOWN`)
- [ ] Fixture with realistic partial/invalid data passes normalisation
- [ ] Timezone is the airport's IANA zone, not the server's
- [ ] NetworkPolicy egress to 443 is enough (no private addresses needed)
- [ ] Backlog updated with the provider's known data gaps

## 3. Dedicated connector path

Implement `AirportFlightProvider`:

- `id()` must equal the registry key.
- `capabilities()` tells the coordinator whether `findByProviderFlightId` or
  `queryOccurrences` is usable; set `minimumPollIntervalSeconds` honestly.
- `initialise()` validates and loads credentials from the environment only.
- All HTTP must go through the injected `HttpTransport` (never open sockets
  directly) so the SSRF guard and timeouts apply.
- Throw `ProviderQuotaException` (with the source's Retry-After) on 429,
  `ProviderUnavailableException` on 5xx/network, `ProviderAuthException` on
  401/403, and never leak response bodies containing credentials.
- Return `NormalisationResult` with `SnapshotType.FULL` or `PARTIAL`. For
  partial sources, absent fields must be `FieldValue.missing()`, not
  `present(null)`.

Register it in `ProviderRegistry` under a new `type` value and cover it with
unit tests using an in-process fake transport.

### 3.1 Schiphol Public Flight API v4 (verified 2026-11-16)

Verified against the official developer portal pages (Public Flight API,
Authentication, Flight status, API terms and the 2026 portal migration note).
Endpoint, parameter, status and authentication facts below come from those
pages; nothing here is inferred.

**Base URLs and endpoints**

| Purpose | URL |
| --- | --- |
| Production | `https://api.schiphol.nl/public/public-flights/v4` |
| Acceptance | `https://api-acc.schiphol.nl/public/public-flights/v4` |
| Token | `https://api.auth.schiphol.nl/oauth/token` |

- `GET /flights` lists flights; `GET /flights/{id}` returns one flight by its
  numeric Schiphol id; `GET /flights/ids`, `/airlines`, `/destinations` and
  `/aircrafttypes` are not used by this connector yet.
- List parameters used: `scheduleDate` (`yyyy-MM-dd`), `flightDirection`
  (`A`/`D`), `page`, `sort=+scheduleTime`, optional `flightName` (the
  commercial flight number as published, e.g. `KL1234`).
- Send `Accept: application/json`. API version is 4.2.0 (OpenAPI 3.0.1).

**Authentication**

- OAuth 2.0 client credentials (`grant_type=client_credentials`) with
  `client_id` + `client_secret` in a form body and
  `audience=https://api.schiphol.nl/public`; no scope parameter is documented.
- Tokens are valid roughly 30 minutes. The connector refreshes 60 seconds
  before expiry, and on a `401` it refreshes once and retries the request
  once. A second `401`/`403` surfaces as `ProviderAuthException`.
- `403` after a successful token means the application is not subscribed to
  the PublicFlight API (or the subscription is not approved).

**Pagination and quota**

- Pages are 0-based, at most 20 items per page, maximum page 499. Follow the
  `Link` header `rel="next"`; do not synthesise page numbers.
- Public tier is 100 requests/minute. `429` carries `Retry-After` (seconds or
  HTTP date) and is surfaced as `ProviderQuotaException`; the coordinator
  backs off and never retries a 429 immediately.

**Status mapping** (`sourceStatus` keeps the raw code)

| Direction | Schiphol code | Canonical status |
| --- | --- | --- |
| both | `SCH` | `SCHEDULED` |
| both | `CNX` | `CANCELLED` |
| both | `TOM` | `DELAYED` |
| arrival | `AIR`, `EXP`, `FIR` | `EN_ROUTE` |
| arrival | `LND`, `FIB` | `LANDED` |
| arrival | `ARR` | `ARRIVED` |
| arrival | `DIV` | `DIVERTED` |
| departure | `DEL` | `DELAYED` |
| departure | `WIL` | `SCHEDULED` |
| departure | `GTO`, `BRD`, `GCL` | `BOARDING` |
| departure | `GTD` | `GATE_CLOSED` |
| departure | `DEP` | `DEPARTED` |
| departure | `GCH` | `UNKNOWN` (no canonical equivalent; do not guess) |

**Field mapping**

- Airport is always `AMS`/`EHAM`/`Europe/Amsterdam`. Tenant is configured
  (`SCHIPHOL_TENANT_ID`, default `ams`).
- Operating flight: `mainFlight`, then `flightName`, then
  `prefixIATA + flightNumber`. Other entries in `codeshares` are stored as
  marketing codeshares.
- Route: first destination of `route.destinations` is the origin (arrival) or
  destination (departure).
- Times: departure `OFFBLOCK` scheduled/estimated/actual and `BOARDING_START`
  estimated; arrival `LANDING` and `BAGGAGE_READY` (estimated). Absent,
  null or unparseable values stay `FieldValue.missing()`.
- `terminal`, `gate`, `baggageClaimBelts` (joined with `,`),
  `lastUpdatedAt` (UTC) and the numeric `id` as `providerFlightId` are mapped;
  snapshots are `FULL` with `FreshnessState.UNKNOWN`.

**Portal configuration (exact fields)**

- A developer portal account and an approved **PublicFlight** API subscription
  are required. The 2026 migration decommissioned the legacy App ID/App Key
  scheme (1 October 2026); recreate legacy apps and re-request the subscription.
- Create an application, keep the **Client ID**, and copy the **Client
  Secret** when it is displayed once; it cannot be retrieved later.
- No redirect/callback URL is needed (machine-to-machine). Grant type is
  client credentials.
- This service reads `SCHIPHOL_CLIENT_ID` and `SCHIPHOL_CLIENT_SECRET` from the
  environment (configurable via `credential-env-vars`); secrets are never
  logged and never appear in exception text.

**Enabling locally**

Use the isolated live profile, not the mock stack. Start Docker Desktop and
the local `cloudnova-smoke-pg` container first. The profile uses the separate
`cloudnova_live` database and ports 18090/18091, disables `mock-alpha` and
`mock-bravo`, and leaves `mocksource` inactive:

```powershell
# Terminal A (prompts for the client secret with hidden input)
$env:INTERNAL_TOKEN = '<shared-random-live-token>'
$env:SCHIPHOL_CLIENT_ID = '<client-id>'
powershell -ExecutionPolicy Bypass -File .\scripts\live\start-flight-schiphol.ps1

# Terminal B (prompts for the Telegram bot token with hidden input)
$env:INTERNAL_TOKEN = '<same-shared-random-live-token>'
powershell -ExecutionPolicy Bypass -File .\scripts\live\start-passenger-schiphol.ps1
```

The live passenger script refuses to start while the mock Telegram poller is
using port 18081. The live profile enforces a `60s` poll interval and batch
size `2`; the connector backs off on HTTP `429` / `Retry-After`. The bot card
shows source freshness. See `scripts/live/README.md` for the non-notifying
search check and the full journey.

Manual live status (2026-11-20): real search, confirmation, `/myflights` and
normal polling were verified. Retrieval timestamps advanced at the 60-second
interval with no auth/quota error. A real source change was not observed, so a
live change notification remains unverified.

Configuration also pins the API and auth hosts in `trusted-hosts`; if either
is missing the provider fails startup rather than sending credentials to an
unexpected host.

**Live check**

```powershell
.\scripts\smoke\check-schiphol.ps1 -ScheduleDate 2026-11-16 -Direction D
```

The script makes exactly two HTTP calls (one token, one flight page), prints
no token or secret, exits non-zero on auth/subscription/quota failures, and
stores nothing. The Java adapter has an equivalent opt-in check:

```powershell
$env:SCHIPHOL_LIVE_CHECK = 'true'
$env:SCHIPHOL_CHECK_FLIGHT = 'HV5685'
$env:SCHIPHOL_CHECK_DATE = '2026-11-16'
.\mvnw.cmd -pl services/flight-service -am "-Dtest=SchipholLiveCheckTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

It exercises the connector's own OAuth/normalisation path, makes exactly two
requests and prints only sanitized fields. On 2026-11-17 it returned
`DEPARTED`/`DEP`, terminal 1, gate C22, `Europe/Amsterdam` for `HV5685`.
Neither check stores data. The bot's read-only search uses
`POST /internal/flights/search`, which also persists nothing; only an explicit
passenger confirmation creates a canonical occurrence.

**Retention and terms (open risk)**

The General API Terms (24 December 2025) allow use only for the agreed
Intended Use, require API data to be deleted when access ends or when keeping
it is no longer necessary, and prohibit bulk scraping. Older/third-party
guidance mentions a 24-hour storage limit and no statistical use, but the
current General Terms fetched on 2026-11-16 do not state 24 hours. The
Specific API Terms and account plan accepted in the portal may add limits and
must be read before production use. This service currently retains canonical
occurrences indefinitely, so enabling Schiphol in production needs an explicit
retention decision and implementation; the live-check script stores nothing.

**Known gaps**

- The acceptance token endpoint is not separately documented; the script
  defaults the production token URL and allows an override.
- `flightName` matches the published commercial number, while subscriptions
  use the operating number; codeshare-only marketing numbers may not match.
- `GCH` has no canonical status, and no ICAO-specific route/check-in fields are
  modelled (they would need a contract change).
- No automatic pagination limit beyond the documented page 499 ceiling; the
  coordinator bounds windows instead.

## 4. Codeshares and operating flight numbers

The canonical identity is the **operating** flight number plus scheduled date,
tenant and airport. When the feed exposes marketing codeshares, they are stored
for display, but subscriptions are matched on the operating flight. If a feed
publishes only marketing numbers, codeshare resolution is a documented gap
(backlog `FLIGHT-04`) - do not guess the operator.

Schiphol exposes the operating number in `mainFlight` (falling back to
`flightName`, then `prefixIATA + flightNumber`) and the marketing numbers in
`codeshares`. `SubscriptionCoordinator` passes the requested operating number
as an optional `FlightQuery.operatingFlightNumber` hint so an adapter can
narrow server-side without changing the canonical model.

## 5. What not to do

- Do not invent endpoints, credentials, status codes or field names.
- Do not add provider-specific fields to `CanonicalFlightOccurrence`; use
  `sourceStatus` and the codeshare list, or extend the model in `flight-contracts`
  with a documented contract change.
- Do not let a provider failure erase last-known data.
- Do not poll faster than the source allows; the coordinator is quota-aware.
