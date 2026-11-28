# Deployment

Phase 1 provides container images and Kustomize manifests. It does **not**
create cloud resources, clusters, DNS records, TLS certificates or a live
identity provider. Those are explicit prerequisites for any real deployment.

## Images

Built with multi-stage Dockerfiles (context = repository root):

```powershell
docker build -f services/flight-service/Dockerfile -t cloudnova/flight-service:0.1.0 .
docker build -f services/passenger-messaging-service/Dockerfile -t cloudnova/passenger-messaging-service:0.1.0 .
docker build -f services/staff-admin-service/Dockerfile -t cloudnova/staff-admin-service:0.1.0 .
```

Images run as UID 10001, non-root, read-only root filesystem (writable `/tmp`
is mounted), with `MaxRAMPercentage=75` and exit-on-OOM. Base images are pinned
to `eclipse-temurin:21-jdk` / `eclipse-temurin:21-jre`.

## Kubernetes layout

```
deploy/base/                     namespace, configmaps, 3 deployments+services,
                                 networkpolicies, service accounts
deploy/overlays/dev/             dev-only secrets, in-cluster PostgreSQL,
                                 flight-service mocksource profile
deploy/overlays/prod/            replicas=2, sizing for a 2 vCPU/5.2 GiB node,
                                 PodDisruptionBudgets, managed-DB config patch
```

**Edit `deploy/overlays/prod/prod-config-patch.yaml` first**: it points the
services at a placeholder managed PostgreSQL host
(`postgres.prod.internal`) and per-service DB users. Also add the database
CIDR to the egress NetworkPolicies (a `podSelector` does not match an external
database).

Render before applying:

```powershell
kubectl kustomize deploy/overlays/dev  | Out-File -Encoding utf8 dev-rendered.yaml
kubectl kustomize deploy/overlays/prod | Out-File -Encoding utf8 prod-rendered.yaml
kubectl apply -k deploy/overlays/dev
```

## Sizing on a 2 vCPU / 5.2 GiB node

Production overlay requests (sum below node allocatable; limits allow bursts):

| Service | Replicas | CPU request | Memory request | CPU limit | Memory limit |
| --- | --- | --- | --- | --- | --- |
| flight-service | 2 | 350m | 768Mi | 1500m | 1536Mi |
| passenger-messaging-service | 2 | 250m | 448Mi | 1000m | 1024Mi |
| staff-admin-service | 2 | 150m | 320Mi | 750m | 640Mi |
| **Total** | 6 | **1.5 CPU** | **~3.0 GiB** | 6.5 CPU | ~6.1 GiB |

The JVM uses `-XX:MaxRAMPercentage=75` of the container limit. Keep the sum of
memory **requests** well below allocatable; limits may exceed it because not
every pod bursts simultaneously. PostgreSQL is expected to be managed or run
elsewhere in production; the dev overlay runs a 1 GiB-PVC StatefulSet.

Dev overlay totals (also fits the same node): requests 425m CPU / ~1.2 GiB
(three services + PostgreSQL), limits 2.75 CPU / ~3.0 GiB.

**Single-node note:** the prod PDBs (`minAvailable: 1`, two replicas per
service) are correct for a multi-node cluster. On a single node a drain can
stall because both replicas live on the node being drained; schedule real
multi-node capacity before relying on PDBs.

## Configuration

| Variable | Service | Notes |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | both | Use `live` for real Schiphol/Telegram: mocks disabled, tenant/provider defaults for `ams`/`schiphol`, no simulated label. The dev overlay uses `mocksource` for flight-service only |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | all | One DB, per-service schema (`flight`/`passengers`/`staff`); per-service roles expected in production |
| `INTERNAL_TOKEN` | all | Shared high-entropy value; never logged |
| `JWT_JWK_SET_URI` or `JWT_ISSUER_URI` | passenger, staff | External OIDC provider |
| `JWT_AUDIENCE` | passenger, staff | Default `airport-assistant` |
| `OIDC_CLIENT_ID`, `OIDC_ISSUER_URI`, `OIDC_AUTHORIZATION_URI`, `OIDC_TOKEN_URI`, `OIDC_JWK_SET_URI`, `OIDC_USER_INFO_URI` | staff | Browser SSO client (`client_secret_basic`). Register redirect URI `https://<staff-host>/login/oauth2/code/staff`; scopes `openid profile email`. Endpoints come from the issuer's discovery document; the app validates the ID-token issuer/audience but does not fetch discovery at startup |
| `OIDC_CLIENT_SECRET` | staff | Confidential-client secret from a Kubernetes Secret, never a ConfigMap. Incomplete OIDC values disable dashboard login; they never create a bypass |
| `SESSION_COOKIE_SECURE`, `DASHBOARD_FLIGHT_LIMIT` | staff | `true` behind HTTPS; dashboard read limit defaults to 25, capped at 50 |
| `FLIGHT_SERVICE_URL` | passenger, staff | ClusterIP URL; staff uses it for the read-only dashboard flight list |
| `MEDIA_ENABLED`, `MEDIA_PROCESSING_URL` | passenger | Opt-in media processing; URL must be a private/VPN address |
| `MEDIA_TOKEN` | passenger + Python | Shared bearer token from a Kubernetes Secret/environment, never a ConfigMap |
| `MEDIA_MAX_QUEUE`, `MEDIA_MAX_PENDING_PER_PASSENGER`, `MEDIA_MAX_PER_PASSENGER_PER_10_MINUTES`, `MEDIA_MAX_DOWNLOAD_BYTES`, `MEDIA_MAX_AUDIO_SECONDS`, `MEDIA_MAX_IMAGE_DIMENSION`, `MEDIA_MAX_IMAGE_PIXELS` | passenger | Bounded queue/rate/size limits |
| `MEDIA_MAX_ATTEMPTS`, `MEDIA_RETRY_BACKOFF_SECONDS`, `MEDIA_TEMP_DIR`, `MEDIA_TEMP_RETENTION_MINUTES`, `MEDIA_JOB_RETENTION_HOURS` | passenger | Retry/cleanup/retention |
| `RELAY_ENDPOINT` | flight | `http://passenger-messaging-service:8081/internal/flight-events` |
| `PROVIDER_*_ENABLED`, provider URLs | flight | Mocks only in the dev overlay; Schiphol stays disabled |
| `SCHIPHOL_CLIENT_ID`, `SCHIPHOL_CLIENT_SECRET`, `SCHIPHOL_TENANT_ID` | flight | Required only when `PROVIDER_SCHIPHOL_ENABLED=true`; secret from a Kubernetes Secret, never a ConfigMap. Startup fails if either credential is missing |
| `TELEGRAM_ENABLED` | passenger | Default `false`. Set `true` only for an approved bot deployment; sending uses long polling, no inbound webhook |
| `TELEGRAM_BOT_TOKEN` | passenger | Bot token from a Kubernetes Secret, never a ConfigMap. Unset keeps the adapter unconfigured; nothing is sent |
| `TELEGRAM_BOT_KEY`, `TELEGRAM_TENANT_ID`, `TELEGRAM_PROVIDER_ID`, `TELEGRAM_AIRPORT_IATA`, `TELEGRAM_AIRPORT_NAME`, `TELEGRAM_AIRPORT_TIMEZONE` | passenger | Trusted bot configuration. Never take these from passenger input; use the same tenant/provider the flight-service actually configures. One `TELEGRAM_BOT_KEY` per bot because a DB lease enforces one consumer |
| `TELEGRAM_SIMULATED_LABEL` | passenger | Optional prefix for synthetic test deliveries; leave empty/false in production |
| `TELEGRAM_DELIVERY_MAX_ATTEMPTS`, `TELEGRAM_LEASE_SECONDS` | passenger | Tune for replica count; a lease must outlast a poll batch plus handling |

Secrets are never committed. Create them out of band:

```powershell
kubectl -n cloudnova create secret generic cloudnova-secrets `
  --from-literal=FLIGHT_DB_PASSWORD='...' `
  --from-literal=PASSENGER_DB_PASSWORD='...' `
  --from-literal=STAFF_DB_PASSWORD='...' `
  --from-literal=INTERNAL_TOKEN='...' `
  --from-literal=JWT_JWK_SET_URI='https://idp.example/realms/cloudnova/protocol/openid-connect/certs' `
  --from-literal=OIDC_CLIENT_SECRET='...' `
  --from-literal=MEDIA_TOKEN='...'
```

For the staff dashboard, add the IdP client id and explicit endpoints to the
`staff-config` ConfigMap (or an overlay patch), and keep only the client secret
in `cloudnova-secrets`:

```yaml
OIDC_CLIENT_ID: staff-dashboard
OIDC_ISSUER_URI: https://idp.example/realms/cloudnova
OIDC_AUTHORIZATION_URI: https://idp.example/realms/cloudnova/protocol/openid-connect/auth
OIDC_TOKEN_URI: https://idp.example/realms/cloudnova/protocol/openid-connect/token
OIDC_JWK_SET_URI: https://idp.example/realms/cloudnova/protocol/openid-connect/certs
OIDC_USER_INFO_URI: https://idp.example/realms/cloudnova/protocol/openid-connect/userinfo
```

The redirect URI must be registered exactly. If any required value is missing,
the dashboard shows that SSO is not configured; `/api/**` remains available for
existing bearer-token clients.
The Python OCR/ASR service is not part of the Kubernetes base. Run it on the
separate private 6 GB server with `deploy/media/docker-compose.yml`, bind it to
a private interface only, and put the same `MEDIA_TOKEN` in
`cloudnova-secrets`. Passenger media stays disabled until
`MEDIA_ENABLED=true` and `MEDIA_PROCESSING_URL` points at that private address.
See [media-processing.md](media-processing.md).

If Schiphol is enabled, add `--from-literal=SCHIPHOL_CLIENT_SECRET='...'` and
reference `SCHIPHOL_CLIENT_ID`/`SCHIPHOL_CLIENT_SECRET` from that Secret in the
flight-service env; the client id is not secret but keep both together.

If Telegram is enabled, add `--from-literal=TELEGRAM_BOT_TOKEN='...'` and
reference it from the passenger deployment env. The token is never logged and
must not appear in a ConfigMap, values file, command output or issue.

## Probes and lifecycle

- Startup: `/actuator/health/liveness` every 5 s, 30 failures allowed (JVM +
  Flyway startup).
- Readiness: `/actuator/health/readiness` (includes DB health).
- Liveness: `/actuator/health/liveness`.
- `shutdown: graceful` is enabled; the default grace period is 30 s.
- PodDisruptionBudgets keep one replica available during drains.

## Network

- Default-deny ingress and egress for the whole namespace; DNS is allowed
  explicitly for every pod.
- No ingress for `flight-service`; it is ClusterIP-only and
  NetworkPolicy-restricted to the passenger service, staff-admin-service and
  monitoring. Staff-admin-service may egress to flight-service on 8080 for the
  authorised dashboard list.
- The Python media service is a separate private workload (recommended on the 6 GB Linux server). Passenger-messaging-service must reach it on its private address/port 8090; add an explicit egress `ipBlock` for that host, and do not expose `/v1/process` publicly. See [media-processing.md](media-processing.md) and `deploy/media/docker-compose.yml`.
- Passenger and staff pods may egress 443 to public addresses for the OIDC
  discovery/JWKS/token/userinfo calls. The dev PostgreSQL accepts 5432 only
  from the three service pods (without that policy the default deny would break
  every connection).
- Public entry points are expected to be ingress-nginx for
  passenger-messaging-service (`/api/**` only) and staff-admin-service
  (`/`, `/login`, `/oauth2/**`, `/login/oauth2/**`, `/dashboard`, `/css/**` and
  `/api/**`; terminate TLS there so `SESSION_COOKIE_SECURE=true` works). Block
  `/internal/**` at the ingress as well as in the service security chain, for
  example with an nginx annotation:

  ```yaml
  nginx.ingress.kubernetes.io/server-snippet: |
    location ~ ^/internal/ { deny all; return 404; }
  ```

- The base manifests do not include an Ingress object because hostnames and
  TLS are environment-specific. Do not expose `/internal/**` publicly.
- A managed database outside the cluster needs an explicit egress
  `ipBlock` (CIDR) in the three egress policies; the in-cluster `postgres`
  pod selector does not match it.

## Production checklist

- [ ] OIDC provider configured; issuer/JWKS/audience set and verified
- [ ] `prod-config-patch.yaml` edited with the managed PostgreSQL host and
      per-service DB users, plus DB CIDR egress policies
- [ ] `INTERNAL_TOKEN` generated with high entropy and rotated per environment
- [ ] Per-service DB roles with least privilege (no cross-schema access)
- [ ] Backups and PITR for PostgreSQL; Flyway migrations reviewed
- [ ] `ddl-auto=validate` confirmed (Flyway owns the schema)
- [ ] Ingress blocks `/internal/**`, enables TLS, sets request size/timeouts
- [ ] Image digests pinned and scanned; registry pull secret configured
- [ ] HorizontalPodAutoscaler considered once request/latency budgets exist
- [ ] Logs shipped without passenger personal data
- [ ] Alerts on: outbox backlog, tracking job lease expiry, provider error rate,
      delivery task backlog
- [ ] Telegram stays disabled (`TELEGRAM_ENABLED=false`) until a real-bot
      manual run is recorded and the token is mounted from a Secret; run only
      one polling consumer per `TELEGRAM_BOT_KEY` per environment
- [ ] Disaster drill: provider outage keeps last-known data; outbox drains after
      passenger service recovery

## Rollback

- Blue/green or rolling via Deployment `maxUnavailable: 0`/`maxSurge: 1`
  (defaults) with PDBs in place.
- Flyway migrations are forward-only in this foundation; destructive changes
  need an expand/contract migration pair before rollback is safe.
