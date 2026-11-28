#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVICE="$(cd "$SCRIPT_DIR/../../services/media-processing-service" && pwd)"

export MEDIA_TOKEN="${MEDIA_TOKEN:-wsl-media-token}"
export MEDIA_HOST="127.0.0.1"
export MEDIA_PORT="8090"
export MEDIA_MODEL_DIR="${MEDIA_MODEL_DIR:-$SERVICE/models}"
export MEDIA_CACHE_DIR="${MEDIA_CACHE_DIR:-$SERVICE/cache}"
export MEDIA_LOAD_MODELS="${MEDIA_LOAD_MODELS:-true}"

cd "$SERVICE"
exec "${MEDIA_PYTHON:-$HOME/cloudnova-media-venv/bin/python}" \
  -m uvicorn app.asgi:app --host 127.0.0.1 --port 8090 --workers 1
