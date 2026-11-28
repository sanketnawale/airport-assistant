FROM python:3.13-slim-bookworm

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    HF_HOME=/cache/huggingface \
    PADDLE_PDX_CACHE_HOME=/cache/paddlex \
    MEDIA_MODEL_DIR=/models \
    MEDIA_CACHE_DIR=/cache \
    HOME=/tmp \
    XDG_CACHE_HOME=/cache

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        libgomp1 libgl1 libglib2.0-0 libsm6 libxext6 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app ./app
RUN useradd --system --uid 10002 media \
    && mkdir -p /models /cache \
    && chown -R media:media /models /cache /app
USER media

EXPOSE 8090
HEALTHCHECK --interval=30s --timeout=5s --start-period=240s --retries=5 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8090/health/live', timeout=3)"

CMD ["uvicorn", "app.asgi:app", "--host", "0.0.0.0", "--port", "8090", "--workers", "1"]
