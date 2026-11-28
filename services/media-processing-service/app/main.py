import asyncio
import hmac
import os
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from pathlib import Path
from threading import Lock

from fastapi import FastAPI, File, Form, Header, HTTPException, Request, UploadFile
from fastapi.responses import JSONResponse

from .config import Settings
from .models import LocalModels, ProcessingBackend
from .validation import MediaValidationError, validate_audio, validate_image


def create_app(settings: Settings | None = None,
               backend: ProcessingBackend | None = None) -> FastAPI:
    settings = settings or Settings()
    settings.prepare()
    backend = backend or LocalModels(settings)
    backend.start()

    executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix="media")

    @asynccontextmanager
    async def lifespan(_app):
        yield
        executor.shutdown(wait=False, cancel_futures=False)

    app = FastAPI(title="CloudNova media processing", docs_url=None, redoc_url=None,
                  lifespan=lifespan)
    processing_lock = Lock()
    app.state.settings = settings
    app.state.backend = backend

    @app.middleware("http")
    async def limit_body(request: Request, call_next):
        length = request.headers.get("content-length")
        if length is not None:
            try:
                if int(length) > settings.max_upload_bytes + 2_000_000:
                    return JSONResponse(status_code=413,
                                        content={"error_code": "upload_too_large"})
            except ValueError:
                return JSONResponse(status_code=400, content={"error_code": "bad_content_length"})
        return await call_next(request)

    def require_token(x_media_token: str | None) -> None:
        if not x_media_token or not hmac.compare_digest(x_media_token, settings.token):
            raise HTTPException(status_code=401, detail={"error_code": "unauthorized"})

    @app.get("/health/live")
    async def live():
        return {"status": "live"}

    @app.get("/health/ready")
    async def ready():
        status = backend.readiness()
        return JSONResponse(status_code=200 if backend.ready() else 503, content=status)

    @app.post("/v1/process")
    async def process(kind: str = Form(...),
                      file: UploadFile = File(...),
                      x_media_token: str | None = Header(default=None)):
        require_token(x_media_token)
        kind = kind.strip().lower()
        if kind not in {"voice", "photo"}:
            raise HTTPException(status_code=400, detail={"error_code": "unsupported_kind"})
        if not processing_lock.acquire(blocking=False):
            raise HTTPException(status_code=429, detail={"error_code": "busy"})
        if not backend.ready():
            processing_lock.release()
            raise HTTPException(status_code=503, detail={"error_code": "models_not_ready"})

        started = time.perf_counter()
        temp_path: Path | None = None
        image = None
        release_by_callback = False
        try:
            data = await file.read(settings.max_upload_bytes + 1)
            if len(data) > settings.max_upload_bytes:
                return JSONResponse(status_code=413,
                                    content={"error_code": "upload_too_large"})
            if kind == "photo":
                image = validate_image(data, settings)
                future = executor.submit(backend.ocr, image)
            else:
                validate_audio(data, settings)
                fd, name = tempfile.mkstemp(prefix="media-audio-", suffix=".audio",
                                             dir=settings.cache_dir)
                os.close(fd)
                temp_path = Path(name)
                os.chmod(temp_path, 0o600)
                temp_path.write_bytes(data)
                future = executor.submit(backend.transcribe, temp_path)

            try:
                result = await asyncio.wait_for(
                    asyncio.shield(asyncio.wrap_future(future)),
                    timeout=settings.processing_timeout_seconds,
                )
            except asyncio.TimeoutError:
                release_by_callback = True
                future.add_done_callback(lambda _: processing_lock.release())
                raise HTTPException(status_code=504, detail={"error_code": "processing_timeout"})

            if kind == "photo":
                text = result if isinstance(result, str) else str(result)
                language = None
            else:
                text, language = result
            text = (text or "").strip()
            elapsed_ms = int((time.perf_counter() - started) * 1000)
            if not text:
                return {
                    "status": "no_speech" if kind == "voice" else "unreadable",
                    "kind": kind,
                    "elapsed_ms": elapsed_ms,
                }
            return {
                "status": "ok",
                "kind": kind,
                "text": text,
                "language": language,
                "elapsed_ms": elapsed_ms,
            }
        except MediaValidationError as exc:
            return JSONResponse(status_code=exc.status_code,
                                content={"error_code": exc.code})
        finally:
            if image is not None:
                image.close()
            if temp_path is not None:
                try:
                    temp_path.unlink(missing_ok=True)
                except OSError:
                    pass
            if not release_by_callback:
                processing_lock.release()

    return app
