# Media processing: voice notes and ticket photos

Status: implemented and exercised with synthetic media and stub/fake endpoints.
The real Telegram voice/photo journey is **not yet manually verified**.

## Boundary

`passenger-messaging-service` remains the conversation and subscription owner.
It downloads Telegram media, stores only a durable job reference, and calls a
private Python service for OCR/transcription. The Python service has no database
access, no Telegram credentials, no public ingress and no write path into the
subscription tables.

```text
Telegram poller -> validate metadata -> durable media_job
      -> download trusted Telegram file -> private temp file
      -> Python /v1/process (OCR or ASR) -> deterministic Java extraction
      -> existing flight adapter search -> existing confirmation card
      -> passenger taps Confirm -> existing subscription activation
```

The pipeline never subscribes automatically. If the flight/date is missing or
ambiguous, the passenger is asked for text input. If the document names another
explicit airport, the configured airport is explained.

## Extraction scope

Deterministic extraction is implemented for:

- flight-like tokens, including `KL1234`, `KL 1234` and OCR output such as
  `FLIGHTKL1234`;
- dates with a full year (`16 NOV 2026`, `16NOV2026`, `16/11/2026`,
  `2026-11-16`);
- explicit `DEPARTURE`/`ARRIVAL` (and Dutch/English variants);
- explicit `AIRPORT: XXX` mismatch reporting.

Missing/ambiguous flight numbers, dates and directions are never guessed.
Free-form destination/time matching such as “Barcelona at ten” is **not
implemented or tested**; that will be a separate extension using the same
deterministic-first boundary.

## Missing-detail follow-up

When media yields only part of the flight identity, the Java service stores the
extracted flight number, date and direction in `telegram_conversation` and sets
state `AWAIT_MEDIA_DETAILS`. It asks only for the missing field:

- date-only reply (`20261122` or `2026-11-22`) merges with the pending flight;
- flight-only reply merges with the pending date;
- both values start a fresh search and replace stale pending details;
- explicit Cancel, `/stop`, `/start`, a new media upload, or a complete new
  search clears pending details;
- conversation versions still reject stale media completions;
- a successful search shows the existing card and never auto-subscribes.

Diagnostics are safe: logs/SQL report job/status/state/version and presence
booleans, never raw audio, transcripts, flight values or chat ids.
## Models and pinned dependencies

- `faster-whisper==1.2.1`, multilingual `small`, CPU, `int8`, VAD enabled.
- `paddlepaddle==3.3.1` and `paddleocr==3.7.0` with PP-OCRv5 **mobile**
  detection/recognition models.
- `av==16.0.1`: faster-whisper 1.2.1 uses `metadata_errors`, which was removed
  in newer PyAV releases.
- Paddle inference is configured with `enable_mkldnn=False` and
  `FLAGS_use_mkldnn=0`; Paddle 3.3.1 oneDNN failed with the PP-OCRv5 mobile
  graph on the available Windows CPU.
- Models are downloaded into ignored `models/` and `cache/` directories. They
  are never committed.
- No Ollama or other LLM is used in the initial extraction flow.
  Ollama is optional and not on the media path. No LLM adapter boundary was added
  because the deterministic flight/date/direction slice is complete. The only
  currently identifiable unmet use case is free-form destination/time matching;
  implementing it also requires airport search, ambiguity handling and
  passenger confirmation, so it must be designed and measured before adding an
  LLM adapter.

Direct dependencies are pinned in
[`services/media-processing-service/requirements.txt`](../services/media-processing-service/requirements.txt).

## Configuration

Python service (`MEDIA_` prefix):

| Variable | Default | Purpose |
| --- | --- | --- |
| `MEDIA_TOKEN` | required | Shared bearer token; the service refuses to start without it |
| `MEDIA_HOST`, `MEDIA_PORT` | `127.0.0.1`, `8090` | Bind address |
| `MEDIA_WHISPER_MODEL` | `small` | faster-whisper model |
| `MEDIA_WHISPER_DEVICE`, `MEDIA_WHISPER_COMPUTE_TYPE` | `cpu`, `int8` | CPU-first setup |
| `MEDIA_MAX_UPLOAD_BYTES` | `10000000` | Upload limit |
| `MEDIA_MAX_AUDIO_SECONDS` | `60` | Decoded audio duration limit |
| `MEDIA_MAX_IMAGE_DIMENSION`, `MEDIA_MAX_IMAGE_PIXELS` | `6000`, `24000000` | Image limits |
| `MEDIA_PROCESSING_TIMEOUT_SECONDS` | `90` | Per-job deadline |
| `MEDIA_LOAD_MODELS` | `true` | Set false only for diagnostics |

Passenger service:

| Variable | Purpose |
| --- | --- |
| `MEDIA_ENABLED` | Opt-in switch, default false |
| `MEDIA_PROCESSING_URL` | Private URL of the Python service |
| `MEDIA_TOKEN` | Same shared token as Python |
| `MEDIA_MAX_QUEUE`, `MEDIA_MAX_PENDING_PER_PASSENGER` | Bounded queue |
| `MEDIA_MAX_PER_PASSENGER_PER_10_MINUTES` | Per-passenger rate limit |
| `MEDIA_MAX_DOWNLOAD_BYTES` | Download cap |
| `MEDIA_MAX_AUDIO_SECONDS`, `MEDIA_MAX_IMAGE_DIMENSION`, `MEDIA_MAX_IMAGE_PIXELS` | Metadata pre-checks |
| `MEDIA_MAX_ATTEMPTS`, `MEDIA_RETRY_BACKOFF_SECONDS` | Bounded retries |
| `MEDIA_TEMP_DIR`, `MEDIA_TEMP_RETENTION_MINUTES` | Private temp files |
| `MEDIA_JOB_RETENTION_HOURS` | Terminal job-row retention |

If `MEDIA_ENABLED=true` but the private service is down or models are not ready,
text commands and flight alerts continue normally. Media jobs retry with a
bounded backoff and then tell the passenger to send the flight number manually.

## Local PowerShell startup

From the repository root:

```powershell
# First run only; installs pinned Python dependencies into the ignored venv
powershell -ExecutionPolicy Bypass -File .\scripts\media\start-media-processing.ps1 `
  -Install -Token "dev-media-token-change-me"

# In a second terminal, wait for both models
powershell -ExecutionPolicy Bypass -File .\scripts\media\check-media-health.ps1

# Passenger service (separate terminal; example env)
$env:MEDIA_ENABLED = "true"
$env:MEDIA_PROCESSING_URL = "http://127.0.0.1:8090"
$env:MEDIA_TOKEN = "dev-media-token-change-me"
# keep the existing Telegram, DB, flight-service and JWT environment
```

The Python service exposes `/health/live` immediately and `/health/ready` only
after both the Whisper and PaddleOCR models are ready. `/v1/process` is not
reachable without `X-Media-Token`.

Run real model checks separately:

```powershell
cd services/media-processing-service
.\.venv\Scripts\python.exe -m pip install -r requirements-dev.txt
$env:MEDIA_MODEL_TESTS = "1"
.\.venv\Scripts\python.exe -m pytest -q tests/test_models_optional.py -s
```

Benchmark on the available hardware:

```powershell
$env:MEDIA_MODEL_DIR = (Resolve-Path .\models)
$env:MEDIA_CACHE_DIR = (Resolve-Path .\cache)
.\.venv\Scripts\python.exe benchmark.py `
  --audio "$env:TEMP\cloudnova-media-test.wav"
```

## Windows host vs WSL

The Windows media service binds `127.0.0.1:8090`; Windows Java reaches it at
`http://127.0.0.1:8090` with no firewall rule. A WSL process cannot reach the
Windows loopback directly. If Java runs in WSL instead, bind the Windows
service to a private interface (not a public one), add an inbound firewall rule
limited to the WSL subnet/private profile, and use the WSL-visible Windows host
address (normally `ip route | awk '/default/{print $3}'`) rather than
`127.0.0.1`.

If the media service runs inside WSL, keep it on WSL loopback. Windows reaches
it through WSL2 localhost forwarding at `http://127.0.0.1:8090`; do not bind it
to `0.0.0.0` unless you also add a host firewall rule. Ollama, if used at all,
stays on WSL `127.0.0.1:11434`; it is optional and is not on the media path.
Never port-forward either service on a public interface.

Exact foreground Windows command from the repository root:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\media\start-media-processing.ps1 `
  -Token "dev-media-token-change-me"
```

Exact WSL command using the already-created Linux venv and the existing model
files (no model duplication):

```bash
cd "/mnt/c/Users/sanke/Documents/Airport Assistant/services/media-processing-service"
MEDIA_TOKEN="dev-media-token-change-me" \
MEDIA_MODEL_DIR="$PWD/models" \
MEDIA_CACHE_DIR="$PWD/cache" \
MEDIA_LOAD_MODELS=true \
/home/sanke/cloudnova-media-venv/bin/python -m uvicorn app.asgi:app \
  --host 127.0.0.1 --port 8090 --workers 1
```

Use one media listener at a time. The Windows launcher is the default for this
repository; the WSL launcher is optional.
## Linux / 6 GB private server

Use `deploy/media/docker-compose.yml`. It binds only to a private interface IP,
requires `MEDIA_TOKEN`, stores models in a named volume, limits the container to
4 GB RAM and 3.5 CPU, and has no public ingress.

```bash
cd deploy/media
cp .env.example .env
# Set MEDIA_BIND_ADDRESS to a private/VPN address reachable only by the
# passenger service, and MEDIA_TOKEN to a random shared secret.
docker compose --env-file .env up -d --build
curl "http://<private-ip>:8090/health/ready"
```

Set the Java service to `MEDIA_PROCESSING_URL=http://<private-ip>:8090` and the
same `MEDIA_TOKEN`. Do not expose port 8090 on a public interface; restrict it
with the host firewall/security group as well.

The Linux 6 GB server is **not available in this run, so its performance is
unmeasured**. The laptop numbers below are not a guarantee for that server.

## Measured on available hardware

Windows 11, Intel Core i5-13420H (8 cores/12 threads), 16 GB RAM, Python 3.13.7,
models loaded from local cache:

| Measurement | Result |
| --- | --- |
| Model load warm cache | 20.03 s |
| RSS after load | 644.2 MB |
| Synthetic ticket OCR | 4.566 s |
| RSS after OCR | 686.5 MB |
| Short synthetic speech transcription | 9.634 s |
| RSS after transcription | 731.3 MB |
| Model disk use | ~464 MB models + ~21 MB Paddle cache |

The transcription test used a synthetic phrase “Flight KL1234, Date 16 November
2026, Departure”; Whisper returned that text with language `en`. A real HTTP
smoke against the running FastAPI service returned OCR in 3102 ms and
transcription in 8733 ms. Raw local model measurement is saved in
`logs/media-benchmark-laptop.json`.

## Durable queue and safety

- `passengers.media_job` is unique on `(telegram_update_id, kind)`.
- A global `media_worker_state` lease allows one OCR/ASR job at a time, including
  across Java replicas.
- Jobs have bounded attempts, lease expiry recovery, terminal-row retention and
  temp-file cleanup after crashes.
- Conversation versioning prevents a late result from overwriting a newer
  search, cancellation, `/stop`, or `/start`.
- `/stop`, confirmation, cancellation and a newer text search cancel pending
  media jobs.
- Downloads use trusted Telegram `getFile`/file endpoints; no token-bearing URL
  is logged.
- Actual bytes are validated in Python: Pillow for images, PyAV for audio, plus
  an upload cap. Filename/MIME declarations are not trusted.
- No OCR/ASR text is stored in PostgreSQL. Temp files are private and deleted
  in `finally`; startup/periodic maintenance removes abandoned files.

## Tests actually executed

- Python: `8 passed, 2 skipped` (real-model tests skipped by default).
- Real model opt-in: both OCR and Whisper tests passed separately.
- Java media unit tests: extraction, intake limits/rate/dedupe, processing
  client, worker retry/failure, result/card/version handling, Telegram media
  routing/download.
- PostgreSQL integration: durable queue lease/claim/requeue/cancel/unique
  constraint; fake Telegram + fake AI + fake flight-service end-to-end voice
  flow; no subscription created before confirmation.
- Full suite after this slice: `132` unit passed (1 opt-in live check skipped) +
  `58` integration passed.

## Manual Telegram checklist

Do not mark these verified automatically. Complete with a test bot and
synthetic media:

1. `/start`, choose language, confirm text search still works.
2. Send a synthetic ticket photo with `KL1234`, `16 NOV 2026`, `DEPARTURE`.
3. Confirm the processing acknowledgment appears once and a current-data flight
   card appears (printed gate/status is not used).
4. Tap Confirm; verify the subscription exists in `/myflights`.
5. Send a short voice note saying the same flight/date/direction; repeat 3–4.
6. Send a photo with no readable flight number; verify the bot asks for text and
   does not subscribe.
7. Send an ambiguous photo with two flight numbers; verify it asks rather than
   guessing.
8. Send a silent/unsupported audio file; verify a safe failure message.
9. Send an oversized/malformed image; verify rejection before the AI call.
10. Send media, then issue `/stop` or start a new text search before completion;
    verify no late card and no automatic subscription.
11. Verify normal flight alerts and text search still work while the media
    service is stopped.

## Known limitations

- No destination/time free-form matching; “Barcelona at ten” is not supported.
- OCR is primarily English/Latin; multilingual ticket layout coverage is not
  measured.
- Dates without a full year are treated as missing rather than guessed.
- Real Telegram media download/decoding was not exercised in this run; tests use
  fake Telegram endpoints.
- Linux 6 GB performance is unmeasured. There is no load/soak test.
- One job at a time is deliberate initially; throughput is not benchmarked.
