# Phase 1 backlog and known gaps

Honest list of what is not done, why, and what "done" would look like.

## Flight ingestion

| ID | Item | Notes |
| --- | --- | --- |
| FLIGHT-01 | Schiphol live poll and retention | Connector implemented against verified v4 docs and contract-tested. Live check (2026-11-16) succeeded: token HTTP 200 and one `GET /flights` HTTP 200 (20 flights, `Link` next/last). Live search, confirmation, `/myflights` and normal 60-second polling were manually verified on 2026-11-20, with retrieval timestamps advancing and no auth/quota errors. A live source change has not been observed, so change notification remains unverified. Retention is not implemented, which conflicts with the API terms. Confirm Specific API Terms, add a retention policy, then observe a real change notification. |
| FLIGHT-02 | Provider integration tests against recorded real payloads | Fixtures are synthetic. Real payload capture is blocked on provider agreements. |
| FLIGHT-08 | Schiphol acceptance environment and token endpoint | Acceptance base URL is documented, but a separate acceptance token endpoint is not; keep the production token URL unless the portal states otherwise. |
| FLIGHT-03 | Paginated polling beyond the first window | `FlightQueryPage.nextCursor` is honoured, but no provider fixture exercises deep pagination. Add a test with a paging fake. |
| FLIGHT-04 | Codeshare resolution when only marketing numbers are published | Operating number is required for identity. Do not guess the operator; needs an authoritative mapping source. |
| FLIGHT-05 | Field-level state persistence for text fields | `CLEARED` vs `MISSING` currently collapse to `NULL` for terminal/gate/origin/destination. Status/timestamps keep full state. |
| FLIGHT-06 | Config hot-reload | Provider config is validated at startup; changes need a rollout. |
| FLIGHT-07 | Provider-specific request signing/session handling | Needs dedicated connectors (see airport-integration-guide). |

## Passenger messaging

| ID | Item | Notes |
| --- | --- | --- |
| MSG-01 | Live Telegram sending verification | Sending and the full journey (search, confirm, subscribe, notify, `/myflights`, `/stop`) are implemented behind `TELEGRAM_ENABLED=true`, using long polling and fake-endpoint tests. Direct real-bot and normal-poller mock deliveries were manually confirmed on 2026-11-17 and 2026-11-19; live Schiphol search, confirmation, `/myflights` and normal polling were manually verified on 2026-11-20. Still pending: a live change notification confirmed by the user, operator runbook/alerting, and a decision on webhook mode for scale. |
| MSG-02 | WhatsApp adapter | Stub; needs a provider decision (Cloud API vs BSP) and template approval. |
| MSG-03 | Public passenger-facing API/portal | Only authenticated `/api/**` exists; no booking linking, no self-service UI. |
| MSG-04 | Notification preferences and quiet hours | Only language field exists. |
| MSG-05 | Delivery metrics/alerts | Counters not yet exported; backlog gauge is not alerted on. |
| MSG-06 | Dead-letter operator tooling | Bounded retries and permanent closure now exist; still missing a dead-letter queue/queries and operator replay/discard tooling. |
| MSG-07 | Telegram real-bot and multi-replica verification | Real-bot manual deliveries were confirmed, but multi-replica polling was not exercised; lease/dedup is tested and the isolated live profile uses a 90 s lease. Test with two replicas before horizontal scaling. |
| MSG-08 | Telegram message limits and retry policy | Client caps inline responses but delivery does not yet split long messages or special-case Telegram 400 (message too long); add once real messages are exercised. |

## Staff administration

| ID | Item | Notes |
| --- | --- | --- |
| STAFF-01 | Announcements and campaigns | The `MARKETING` role exists but no endpoints/models. Explicitly out of Phase 1 scope. |
| STAFF-02 | Staff UI | A minimal read-only OIDC dashboard exists for authorised airports/flights. Airport administration, membership management and audit views remain API-only. |
| STAFF-03 | Staff user invitation/SCIM | Users are provisioned by an existing `AIRPORT_ADMIN`; no self-service. |
| STAFF-04 | Audit retention and export | Records are written; no retention policy or export job. |
| STAFF-05 | Real IdP dashboard verification | The authorization-code callback, ID-token validation, session, CSRF and dashboard are tested against a local fake OIDC provider. Exercise against the chosen production IdP (redirect URI, client auth method, claims) before rollout. |

## Media processing

| ID | Item | Notes |
| --- | --- | --- |
| MEDIA-01 | Real Telegram voice/photo manual verification | The queue, fake Telegram/AI flow, real OCR/ASR model checks and benchmark are done. Real Telegram media has not been manually exercised; complete the checklist in [media-processing.md](media-processing.md) before marking it verified. |
| MEDIA-02 | Destination/time natural-language matching | Deterministic flight/date/direction extraction only. “Barcelona at ten” is not implemented or tested. |
| MEDIA-03 | Linux 6 GB performance | Laptop measurements exist; the actual server is unavailable, so latency/RAM are unmeasured. Run the benchmark and a small soak before production. |
| MEDIA-04 | Multilingual OCR and year-less ticket dates | PaddleOCR is configured for English/Latin; dates without a full year are treated as missing rather than guessed. Add reviewed locale handling. |
| MEDIA-05 | Media throughput | One global job at a time is deliberate. Measure queue latency and consider a bounded worker pool only after the Linux capacity is known. |
| MEDIA-06 | Model source pinning | Model names are pinned, but the PaddleX/Whisper download cache is not checksum-locked. Add a controlled model artifact mirror for production. |

## Platform / operations

| ID | Item | Notes |
| --- | --- | --- |
| PLAT-01 | Workload identity instead of static `INTERNAL_TOKEN` | Documented upgrade path to OIDC client credentials. |
| PLAT-02 | mTLS between services | Not configured; NetworkPolicy + token only. |
| PLAT-03 | Rate limiting / WAF | Expected at ingress; no application-level limiter. |
| PLAT-04 | Ingress manifests and TLS | Environment-specific; intentionally omitted from base. |
| PLAT-05 | HPA and capacity model | Sizing table exists; no autoscaler or load test yet. |
| PLAT-06 | Observability | Actuator + Prometheus endpoint exposed; no dashboards, traces or alert rules. |
| PLAT-07 | Secret rotation | No procedure or automation. |
| PLAT-08 | Backup/restore drills | Depends on the managed PostgreSQL choice. |
| PLAT-09 | CI/CD deployment pipeline | CI builds/tests/scans only; no environment promotion or GitOps. |
| PLAT-10 | Dependency and image scanning in-cluster | Only CI-time dependency review/gitleaks. |

## Test gaps
- No real Telegram voice/photo manual run yet; automated media tests use fake
  Telegram and fake AI endpoints.
- Python real-model tests are opt-in; the Linux 6 GB server is unmeasured.
- Free-form destination/time matching is not implemented or tested.


- Integration suites are Docker-gated; they pass here on Docker Desktop with
  PostgreSQL 17, but skip without a daemon. CI fails if Docker is missing.
- No signed-JWT or browser-login integration test against a real external IdP;
  the local fake OIDC provider covers redirect, token exchange, ID-token
  validation and the authenticated session.
- No load, soak or chaos testing.
- Scheduler timing is not asserted end to end (workers are disabled in tests by
  long intervals).
- Automated Telegram tests use fake endpoints. Direct and normal-poller
  real-bot messages were manually confirmed, and real Schiphol search,
  confirmation, `/myflights` and polling were manually verified. A live
  Schiphol change notification has not yet been observed and confirmed.
- The Java Schiphol live check is opt-in and skipped in normal runs; only two
  requests were made.

## Deliberate non-goals for Phase 1

- Cloud infrastructure creation, DNS, certificates, live provider accounts
- WhatsApp and webhook-based channel modes
- Announcements/campaigns, full staff administration UI, public portal
- Payments, bookings, PNR storage, passport/payment data
