# CloudNova Airport Assistant

Phase 1 foundation of a multi-airport flight-information and passenger-notification
platform. Three independently deployable Spring Boot services share a curated
canonical flight model and a provider-independent connector boundary, with a
private Python OCR/ASR service for Telegram voice notes and ticket photos.

> **Status: foundation, not production-ready.** The provider-independent pipeline,
> persistence, security boundaries and tests are implemented. The Schiphol v4
> connector is implemented, contract-tested and live-checked with exactly two
> requests; it still ships disabled and retention must be decided before
> production use. The first Telegram passenger journey (search, confirm,
> subscribe, notify, `/myflights`, `/stop`) is implemented with long polling
> opt-in via `TELEGRAM_ENABLED=true`; automated tests use fake endpoints, one
> direct real-bot gate delivery and the normal-polling mock E2E at gate `D14`
> were manually confirmed. Real Schiphol search, confirmation, `/myflights` and
> normal polling were manually verified on 2026-11-20; a live change
> notification remains unverified until a real source change is confirmed.
> A minimal OIDC staff dashboard (authorised airports/flights only) is
> implemented. Telegram voice notes and ticket photos are implemented with a
> private Python OCR/ASR service, durable media jobs and confirmation before
> subscription; the real Telegram media journey is not manually verified yet.
> Full staff administration UI, announcements/campaigns, WhatsApp and all cloud
> resources remain out of scope for Phase 1 (see
> [docs/backlog.md](docs/backlog.md)).

## What is here

| Module | Purpose |
| --- | --- |
| `shared/flight-contracts` | Canonical flight occurrence model, `FieldValue` state semantics, event timestamps, `MappingSpec`, connector SPI (`AirportFlightProvider`). No framework dependencies. |
| `shared/platform-contracts` | Shared staff roles and the internal service-token contract. |
| `services/flight-service` | Connectors (configurable JSON + Schiphol Public Flight API v4), normalisation, durable occurrences, change detection, shared tracking jobs with leases, transactional outbox. Internal network only. |
| `services/passenger-messaging-service` | Passengers, channel identities, flight subscriptions, idempotent event ingest, delivery tasks, channel adapters. Telegram long polling is opt-in and disabled by default; voice/photo media jobs are durable and confirmation-gated. WhatsApp remains a stub. |
| `services/staff-admin-service` | Airports, staff memberships (role authority), audit trail. JWT-based staff API plus an OIDC browser dashboard showing only the member's airports and stored flights. |
| `services/media-processing-service` | Private Python FastAPI service for PaddleOCR mobile ticket OCR and faster-whisper small CPU/int8 transcription. Token-authenticated, bounded uploads, one job at a time. |
| `deploy/` | Kustomize base + `dev` / `prod` overlays (no public ingress for flight-service). |
| `docs/` | Architecture, airport integration guide, security, testing, deployment, backlog. |

## Prerequisites

- JDK 21+ (compiled with `--release 21`; suites verified on Temurin JDK 21.0.13 and JDK 25)
- Maven Wrapper is committed (`mvnw` / `mvnw.cmd`); no local Maven install needed
- PostgreSQL 16/17 for running the services
- Docker for the Testcontainers integration tests (they skip cleanly when absent)
- Optional: Python 3.13 for the private media OCR/ASR service
- Optional: `kubectl` 1.28+ for rendering/validating the manifests

## Build and test (Windows PowerShell)

```powershell
# Compile everything and run unit/context tests (no Docker needed)
.\mvnw.cmd -B clean test

# Unit suites only, by module
.\mvnw.cmd -pl shared/flight-contracts,shared/platform-contracts -am test
.\mvnw.cmd -pl services/flight-service -am test "-Dtest=JsonFlightNormaliserTest,ChangeAndMergeTest,SchipholFlightProviderTest"

# Full verification: unit + real-PostgreSQL integration suites (Docker required)
.\mvnw.cmd -B verify

# One integration class
.\mvnw.cmd -pl services/flight-service -am verify "-Dit.test=FlightServiceIT"
```

Bash/macOS/Linux: `./mvnw -B verify`.

> Verified with Docker Desktop 4.50 (engine 28.5.1) on Temurin JDK 21.0.13,
> with the latest focused rerun on JDK 25.0.1:
> **132 unit tests passed (1 opt-in live check skipped) + 58 integration tests
> green** (contracts 19, flight-service 32, passenger 79, staff 2; integration:
> flight 17, passenger 23 including media queue/flow, staff 18).
> Integration tests skip only when no Docker daemon is reachable; CI runs them
> in a dedicated job that fails if Docker is missing. See
> [docs/testing.md](docs/testing.md) and
> [docs/verification-report.md](docs/verification-report.md).

## Run locally

1. Create a PostgreSQL database `cloudnova` and three login roles
   (`flight`, `passengers`, `staff`). Flyway creates the `flight`,
   `passengers` and `staff` schemas on first start (`create-schemas: true`).
2. Set environment variables (copy [.env.example](.env.example) to `.env` and
   adapt) or pass them per service.
3. Start the services:

```powershell
# flight-service (enable the fake airport sources for a self-contained demo)
$env:SPRING_PROFILES_ACTIVE="mocksource"
$env:PROVIDER_MOCK_ALPHA_ENABLED="true"; $env:PROVIDER_MOCK_BRAVO_ENABLED="true"
$env:INTERNAL_TOKEN="dev-internal-token-change-me"
.\mvnw.cmd -pl services/flight-service -am spring-boot:run
```

```powershell
# flight-service against the real Schiphol Public Flight API v4 (disabled by default)
$env:SCHIPHOL_CLIENT_ID="<client-id>"; $env:SCHIPHOL_CLIENT_SECRET="<client-secret>"
$env:SCHIPHOL_TENANT_ID="ams"; $env:PROVIDER_SCHIPHOL_ENABLED="true"
$env:INTERNAL_TOKEN="dev-internal-token-change-me"
.\mvnw.cmd -pl services/flight-service -am spring-boot:run

# Two-request live check (token + one page); prints no secret, stores nothing
.\scripts\smoke\check-schiphol.ps1 -ScheduleDate 2026-11-16 -Direction D
```

See [docs/media-processing.md](docs/media-processing.md) for the private Python OCR/ASR service, exact PowerShell startup, Docker deployment and the manual Telegram checklist. See [docs/airport-integration-guide.md](docs/airport-integration-guide.md#31-schiphol-public-flight-api-v4-verified-2026-11-16)
for the verified endpoints, portal steps and the retention condition.

```powershell
# passenger-messaging-service (Telegram disabled by default)
$env:INTERNAL_TOKEN="dev-internal-token-change-me"
$env:FLIGHT_SERVICE_URL="http://localhost:8080"
$env:JWT_JWK_SET_URI="https://<your-oidc-provider>/.../certs"
$env:TELEGRAM_ENABLED="false"
.\mvnw.cmd -pl services/passenger-messaging-service -am spring-boot:run
```

For a real Schiphol + Telegram journey, use the isolated live profile and
foreground scripts in [scripts/live/README.md](scripts/live/README.md): separate
`cloudnova_live` database, ports 18090/18091, mocks disabled, external
credentials, source-freshness display and provider poll-interval enforcement.
The legacy same-database manual procedure is in
[scripts/telegram/README.md](scripts/telegram/README.md). The controlled
normal-pipeline mock gate E2E is
[`scripts/smoke/check-mock-e2e.ps1`](scripts/smoke/check-mock-e2e.ps1).

```powershell
# staff-admin-service (API + minimal OIDC dashboard)
$env:INTERNAL_TOKEN="dev-internal-token-change-me"
$env:JWT_JWK_SET_URI="https://<your-oidc-provider>/.../certs"
$env:FLIGHT_SERVICE_URL="http://localhost:8080"
# Confidential OIDC client; register https://<staff-host>/login/oauth2/code/staff
$env:OIDC_CLIENT_ID="staff-dashboard"
$env:OIDC_CLIENT_SECRET="<client-secret>"
$env:OIDC_ISSUER_URI="https://<your-oidc-provider>"
$env:OIDC_AUTHORIZATION_URI="https://<your-oidc-provider>/.../auth"
$env:OIDC_TOKEN_URI="https://<your-oidc-provider>/.../token"
$env:OIDC_JWK_SET_URI="https://<your-oidc-provider>/.../certs"
$env:OIDC_USER_INFO_URI="https://<your-oidc-provider>/.../userinfo"
# Local http:// only; leave true behind TLS
$env:SESSION_COOKIE_SECURE="false"
.\mvnw.cmd -pl services/staff-admin-service -am spring-boot:run
```

Without OIDC values the dashboard login is disabled and the JWT `/api/**`
surface still starts. Seed the first `AIRPORT_ADMIN` membership out of band
(see [docs/security.md](docs/security.md#bootstrapping-the-first-administrator));
the dashboard requires `VIEWER` or an implying role and shows only that
member's airports.

For Telegram voice notes and ticket photos, start the private Python media
service first (models are downloaded into ignored directories):

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\media\start-media-processing.ps1 `
  -Install -Token "dev-media-token-change-me"
powershell -ExecutionPolicy Bypass -File .\scripts\media\check-media-health.ps1
```

Then set `MEDIA_ENABLED=true`, `MEDIA_PROCESSING_URL=http://127.0.0.1:8090` and
`MEDIA_TOKEN` on the passenger service. See
[docs/media-processing.md](docs/media-processing.md) for model compatibility,
Docker deployment and the manual Telegram checklist.

Quick internal smoke test (requires the flight-service running):

```powershell
$h = @{ "X-Internal-Token" = "dev-internal-token-change-me"; "Content-Type" = "application/json" }
$b = '{"tenantId":"ams-demo","providerId":"mock-alpha","operatingFlightNumber":"KL1234","scheduledDate":"2026-11-16","direction":"DEPARTURE"}'
Invoke-RestMethod -Method Post -Uri http://localhost:8080/internal/subscriptions -Headers $h -Body $b
```

The same request twice returns the same `occurrenceId` and `trackingJobId`.

## Containers

Build from the repository root (contexts are the repo root so all modules are
resolvable):

```powershell
docker build -f services/flight-service/Dockerfile -t cloudnova/flight-service:0.1.0 .
docker build -f services/passenger-messaging-service/Dockerfile -t cloudnova/passenger-messaging-service:0.1.0 .
docker build -f services/staff-admin-service/Dockerfile -t cloudnova/staff-admin-service:0.1.0 .
docker build -f services/media-processing-service/Dockerfile -t cloudnova/media-processing:0.1.0 .
```

## Kubernetes

```powershell
kubectl apply -k deploy/overlays/dev
kubectl -n cloudnova get pods,svc
kubectl -n cloudnova port-forward svc/staff-admin-service 8082:8082
```

See [docs/deployment.md](docs/deployment.md) for secrets, sizing on a
2 vCPU / 5.2 GiB node, probes, NetworkPolicies and the production checklist.

## Design decisions worth knowing

- **Provider-independent by construction.** Connectors implement one SPI and
  return canonical occurrences. Adding an airport is configuration plus,
  where unavoidable, a dedicated connector class - never a change to the
  domain model. Walkthrough: [docs/airport-integration-guide.md](docs/airport-integration-guide.md).
- **One shared occurrence and one tracking job per operating flight**, no
  matter how many passengers subscribe. Polling state uses
  `FOR UPDATE SKIP LOCKED` candidate selection plus conditional lease updates.
- **Transactional outbox** for flight changes; the relay is at-least-once and
  consumers deduplicate by `eventId`.
- **Partial snapshots never erase good data**; invalid values keep the last
  known value. Metadata-only updates (retrieval timestamps) are not events.
- **No invented provider endpoints or credentials.** The Schiphol connector
  uses only documented v4 endpoints, OAuth client credentials from the
  environment and fails startup when configuration is incomplete.
- **No passenger data in logs**; Telegram long polling is opt-in/off by
  default, unconfigured adapters defer deliveries instead of sending, and the
  bot token and request URLs are never logged.
- **Media stays private and confirmation-gated.** OCR/ASR runs in a separate
  token-authenticated Python service; raw text/audio/image is not stored and a
  media result only produces the existing confirmation card, never a
  subscription.

## Documentation

- [Architecture](docs/architecture.md)
- [Airport integration guide](docs/airport-integration-guide.md)
- [Media processing: voice notes and ticket photos](docs/media-processing.md)
- [Security](docs/security.md)
- [Testing](docs/testing.md)
- [Deployment](docs/deployment.md)
- [Phase 1 backlog / known gaps](docs/backlog.md)
#   a i r p o r t - a s s i s t a n t  
 