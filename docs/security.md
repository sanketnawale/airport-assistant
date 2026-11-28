# Security

Security is implemented as boundaries with deny-by-default behaviour. No
production identity provider is provisioned in this repository; the staff
browser login and both resource-server paths are configured per environment.

## Authentication and authorization

### Passenger and staff APIs (`/api/**`)

- OAuth2 resource server: JWTs are validated for signature (JWKS of the
  external OIDC provider), audience (`app.jwt-audience`) and expiry/not-before.
  Issuer validation is added when `JWT_ISSUER_URI`/`app.jwt-issuer` is set.
  Timestamp validation is always on, including when only a JWKS URI is
  configured. With a JWKS URI the accepted signing algorithm is pinned to RS256.
- Authorities come from the JWT `roles` claim (`ROLE_*`) and only gate the
  `/api/**` boundary. They never substitute for membership: a token claiming
  `AIRPORT_ADMIN` without a membership row is rejected by the service layer.
- Tenant membership is enforced **in the service layer**, using the `airports`
  claim (passenger service `TenantAccess`) or the membership table
  (staff service `AirportAdminService.requireRole`). A caller cannot reach
  another airport's data by changing a path or body value.
- Staff roles: `VIEWER`, `OPERATIONS`, `MARKETING`, `AIRPORT_ADMIN`.
  Memberships are the authority; there is no "super admin sees everything"
  bypass in Phase 1. Implication: `AIRPORT_ADMIN` may do anything inside its
  airport, `OPERATIONS` may perform `VIEWER` reads, `MARKETING` is confined to
  its own surface.
- There is no public registration endpoint. Staff users are created by an
  administrator who already holds `AIRPORT_ADMIN` for that tenant.

### Bootstrapping the first administrator

There is deliberately no self-service bootstrap. Seed the first membership
out of band (psql, a one-time Job, or your normal provisioning pipeline) before
the staff API is usable for a tenant:

```sql
-- subject = the IdP "sub" claim of the first administrator
INSERT INTO staff.staff_user (id, subject) VALUES (gen_random_uuid(), '<subject>');
INSERT INTO staff.staff_membership (id, user_id, tenant_id, role)
SELECT gen_random_uuid(), id, '<tenant-id>', 'AIRPORT_ADMIN'
FROM staff.staff_user WHERE subject = '<subject>';
```

After that, `POST /api/staff/memberships` (requires `AIRPORT_ADMIN` for the
tenant) manages further memberships. A future phase should ship this as an
audited admin-init command rather than manual SQL.

### Staff browser dashboard (`/`, `/dashboard`)

- A dedicated browser security chain uses the OIDC authorization-code flow
  (`/oauth2/authorization/staff` → `/login/oauth2/code/staff`). The client is a
  confidential client (`client_secret_basic`) with scopes
  `openid profile email`; register the exact redirect URI
  (`https://<staff-host>/login/oauth2/code/staff`) at the IdP.
- Configuration is explicit rather than discovery-at-startup:
  `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET`, `OIDC_ISSUER_URI`,
  `OIDC_AUTHORIZATION_URI`, `OIDC_TOKEN_URI`, `OIDC_JWK_SET_URI` and optionally
  `OIDC_USER_INFO_URI`. The ID token issuer and audience are validated. If the
  required values are incomplete, the dashboard login is disabled (the API
  still works); there is no fallback login and no public registration.
- Tokens stay server-side in the HTTP session. The browser receives only
  `STAFFSESSION` (`HttpOnly`, `SameSite=Lax`, `Secure` by default). CSRF is
  enabled for the browser chain, logout is `POST`, the session is invalidated,
  and a strict CSP plus frame/referrer protections are applied. Set
  `SESSION_COOKIE_SECURE=false` only for local HTTP development.
- The dashboard resolves memberships from the database and requires
  `VIEWER` (or `OPERATIONS`/`AIRPORT_ADMIN` by implication) on every read.
  `MARKETING` does not grant flight-dashboard access. A valid IdP login with no
  membership gets `403` and no airport data; the selected tenants come only from
  memberships, never from a request parameter.
- Flight rows are read from `GET /internal/flights` with the internal service
  token, limited to the authorised tenant and at most 50 rows (25 default).
  The response contains no passenger data. Flight-service network policy allows
  this call from staff-admin-service.
- For local/hosted login, the IdP client secret is read from the environment or
  a Kubernetes Secret, never a ConfigMap. Seed the first `AIRPORT_ADMIN`
  membership out of band as described above before using the dashboard.

### Media processing service (`/v1/process`)

- Private service only: bind to localhost/private interface, never expose a
  public route, and require `X-Media-Token` (constant-time comparison) for
  `POST /v1/process`. `MEDIA_TOKEN` is required at startup.
- The passenger service downloads from trusted Telegram `getFile`/file
  endpoints, caps the byte count and sends media only to the configured private
  `MEDIA_PROCESSING_URL` with bounded connect/read timeouts.
- Actual image/audio bytes are validated with Pillow/PyAV; decode duration,
  image dimensions/pixels, upload bytes and processing time are bounded.
  Filenames and declared MIME types are not trusted.
- One global job at a time (database worker lease plus a Python process lock).
  Per-passenger rate and pending limits, a bounded global queue and bounded
  retries prevent resource exhaustion.
- OCR/ASR text, audio, images and passenger names are not stored in PostgreSQL
  or logs. Media exists only in private temporary files and is deleted in
  `finally`; startup/periodic maintenance removes abandoned files. Terminal job
  rows contain only Telegram file ids and an outcome code and are retained
  briefly.
- Conversation versioning and cancellation prevent a late OCR/ASR result from
  overwriting a newer conversation or creating a subscription without the
  passenger's Confirm action.
- A media outage/readiness failure affects only media jobs; text search,
  confirmations, polling and flight alerts continue independently.

### Internal APIs (`/internal/**`)

- `X-Internal-Token` shared secret, compared in constant time
  (`InternalAuth.matches`); missing/incorrect/blank configured tokens are
  anonymous and rejected with 403 (never a Bearer challenge, which would
  mislead callers into thinking OAuth2 applies).
- `flight-service` has no public ingress: the NetworkPolicy allows only
  `passenger-messaging-service`, `staff-admin-service` (read-only dashboard
  list) and the monitoring namespace.
- Tenant selection is not trusted from the request alone: each provider
  declares the tenant it is configured for, and a subscribe for a different
  tenant is rejected with 403. This prevents a caller from writing shared
  occurrences under an arbitrary tenant.
- Operational failure bookkeeping (freshness `RETRIEVAL_FAILED`, attempt
  counts, backoff) is committed independently of the poll transaction, so a
  retrieval failure is never rolled back by the backoff signal.
- Documented upgrade path: replace the static token with OIDC
  client-credentials (service identity) once the identity provider is
  available. The header name and filter boundary stay the same.
- No fallback user is created: `flight-service` excludes
  `UserDetailsServiceAutoConfiguration` at the application level, so Boot
  does not log or accept an in-memory generated password. The threat model is
  deny-by-default (only probes are `permitAll`, everything else requires the
  internal token); adding a default user would be an unintended auth path.

### Default authentication and generated passwords

Spring Boot creates a single in-memory user (and prints `Using generated
security password: ...`) only when `spring-boot-starter-security` is present
and no `UserDetailsService`/`AuthenticationProvider`/`AuthenticationManager`
bean exists. This project has no form-login surface, so that user served no
purpose and its random password appeared in service logs. It is now excluded
explicitly in `FlightServiceApplication` (the only service that logged it);
verified by starting the service and confirming the warning is gone. If a
future service adds a `UserDetailsService`,
the generated-user warning will not reappear, but the explicit exclusion must
be revisited rather than copied blindly.

### Actuator

- `/actuator/health` and `/actuator/health/**` are open for probes.
- All other actuator endpoints and API docs require `ROLE_INTERNAL`.
- `/error` is permitted only so the container can render error dispatches
  without turning a 403 into a 401; `show-details: never` and
  `server.error.include-message: never` keep responses opaque.

## Secrets

- No secret is stored in this repository. `.env` is gitignored; only
  `.env.example` with names/placeholders is committed.
- Kubernetes secrets are created out-of-band; the `dev` overlay contains
  clearly-labelled development-only values.
- Provider credentials use **environment-variable indirection**
  (`credential-env-vars` maps config keys to env var names). Connectors resolve
  them at use time; missing values produce a startup warning, never a log of
  the value.
- Schiphol uses OAuth2 client credentials (`SCHIPHOL_CLIENT_ID`,
  `SCHIPHOL_CLIENT_SECRET`). The secret is read from the environment, sent only
  in the token request form body, never logged, never included in exception
  messages, and never written to disk. Access tokens are cached in memory only,
  refreshed 60 seconds before expiry, and discarded on restart. The provider
  refuses to start unless both the API and auth hosts are in
  `trusted-hosts`.

## Network and SSRF

- Connectors must use the injected `HttpTransport`.
  `RestrictedHttpTransport`:
  - allows only configured trusted hosts,
  - allows only `http`/`https`,
  - never follows redirects,
  - applies connect and request timeouts.
- Kubernetes NetworkPolicy restricts flight-service egress to 443 on public
  addresses (private ranges excluded), PostgreSQL, and the passenger service.
  This is defence in depth, not the primary guard.
- Passenger and staff services need HTTPS egress to the OIDC provider's JWKS;
  staff also calls the authorization/token/userinfo endpoints. The base
  policies allow 443 to public addresses for those two pods and deny everything
  else by default. The dev PostgreSQL gets an explicit
  ingress allowance from the three service pods (default-deny otherwise).

## Data protection

- No passenger personal data in logs. Message rendering includes the flight
  number and change summary only; channel references are not logged in clear
  text.
- Telegram storage is limited to the chat reference, language, conversation
  state/pending flight selection and the passenger's active subscriptions. Raw
  chat message text and raw API responses are not stored; an update records only
  `update_id`, chat reference, timestamp and a short outcome.
- Message bodies are the minimum needed (flight number + status/changes).
- Payment data, passport data and booking references are out of scope and must
  not be added to this model.
- The staff audit trail records actor subject, action, tenant and a JSON
  detail; it never stores sensitive value payloads.

## Channel safety

- Telegram and WhatsApp adapters are behind `ChannelAdapter`.
- Telegram uses **long polling only**, opt-in with `TELEGRAM_ENABLED=true`;
  without a token the adapter reports unconfigured and the delivery worker
  defers rather than sends. There is no inbound webhook or public callback
  endpoint to authenticate.
- The bot token is read only from `TELEGRAM_BOT_TOKEN`. It is placed only in
  the request URI; the client never logs a URL, token, raw update or raw
  response, and replaces low-level exceptions with typed safe errors. A
  database lease per bot key prevents two consumers from normally polling the
  same bot.
- Incoming updates are deduplicated by persisted `update_id`; the offset
  advances even when one update fails, so an event cannot loop forever.
- Conversation input is not trusted: tenant, provider, airport and timezone
  come only from startup configuration. `/stop` cancels only a subscription
  owned by the chat's passenger. Confirm is an explicit button tap.
- Adapters must tolerate duplicate sends (at-least-once delivery). Re-enabling
  a webhook later would require the original boundary checks: exact configured
  path, constant-time secret verification, payload limits and disabled unless
  both secrets exist.

## Threat notes

| Risk | Mitigation |
| --- | --- |
| Spoofed internal events | Static internal token (constant-time) + no public ingress; upgrade to service identity |
| Cross-airport data access | `TenantAccess`/membership checks from token claims/DB, not request parameters |
| SSRF through provider config | Trusted-host allowlist, no redirects, egress policy |
| Secret leakage via logs/errors | Env-var indirection, no secret values logged, generic error responses |
| Token replay after compromise | Short-lived JWTs from the external IdP; expiry/nbf always validated; audience pinned |
| Role-claim spoofing | HTTP roles only gate the boundary; membership table is the per-tenant authority |
| Stale worker overwriting newer data | Lease is renewed atomically with the snapshot apply; a lost lease skips the write |
| Duplicate deliveries | Idempotency key + received-event primary key |
| Provider outage erasing data | Merge keeps last-known values, marks `RETRIEVAL_FAILED` |

## Known gaps (see backlog)

- Static internal token instead of workload identity / OAuth2 client credentials
- First administrator must be seeded manually (see bootstrap SQL above)
- No rate limiting on `/api/**` at the application layer (expect ingress/WAF)
- No mTLS between services
- No secret rotation procedure implemented (Schiphol client secrets currently
  rotate by restart with a new environment value)
- Flight data retention is not enforced: canonical occurrences are kept
  indefinitely, which conflicts with the Schiphol terms' deletion requirement
  until a retention policy is implemented
- No security headers on a browser UI (there is no UI yet)
