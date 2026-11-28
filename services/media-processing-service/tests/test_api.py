import io
import time
import wave

from fastapi.testclient import TestClient
from PIL import Image

from app.config import Settings
from app.main import create_app


class FakeBackend:
    def __init__(self, photo_text="KL1234 16 NOV 2026 DEPARTURE",
                 voice_text="KL1234 16 NOV 2026 DEPARTURE", delay=0):
        self.photo_text = photo_text
        self.voice_text = voice_text
        self.delay = delay

    def start(self):
        pass

    def ready(self):
        return True

    def readiness(self):
        return {"models_ready": True, "whisper_ready": True, "ocr_ready": True}

    def transcribe(self, path):
        if self.delay:
            time.sleep(self.delay)
        return self.voice_text, "en"

    def ocr(self, image):
        if self.delay:
            time.sleep(self.delay)
        return self.photo_text


def settings(tmp_path, **overrides):
    values = dict(
        token="test-media-token",
        model_dir=tmp_path / "models",
        cache_dir=tmp_path / "cache",
        max_upload_bytes=1_000_000,
        processing_timeout_seconds=2,
        load_models=False,
    )
    values.update(overrides)
    return Settings(**values)


def image_bytes():
    image = Image.new("RGB", (800, 500), "white")
    buffer = io.BytesIO()
    image.save(buffer, format="JPEG")
    return buffer.getvalue()


def wav_bytes(seconds=1):
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as audio:
        audio.setnchannels(1)
        audio.setsampwidth(2)
        audio.setframerate(16_000)
        audio.writeframes(b"\x00\x00" * (16_000 * seconds))
    return buffer.getvalue()


def client(tmp_path, backend=None, **overrides):
    app = create_app(settings(tmp_path, **overrides), backend or FakeBackend())
    return TestClient(app)


def test_health_distinguishes_live_and_ready(tmp_path):
    with client(tmp_path) as api:
        assert api.get("/health/live").status_code == 200
        ready = api.get("/health/ready")
        assert ready.status_code == 200
        assert ready.json()["models_ready"] is True


def test_requires_token(tmp_path):
    with client(tmp_path) as api:
        response = api.post("/v1/process", data={"kind": "photo"},
                            files={"file": ("ticket.jpg", image_bytes(), "image/jpeg")})
        assert response.status_code == 401


def test_photo_ocr_success(tmp_path):
    with client(tmp_path) as api:
        response = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "photo"},
            files={"file": ("ticket.jpg", image_bytes(), "image/jpeg")},
        )
        assert response.status_code == 200
        assert response.json()["status"] == "ok"
        assert "KL1234" in response.json()["text"]


def test_voice_transcription_success(tmp_path):
    with client(tmp_path) as api:
        response = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "voice"},
            files={"file": ("voice.ogg", wav_bytes(), "audio/wav")},
        )
        assert response.status_code == 200
        assert response.json()["status"] == "ok"
        assert response.json()["language"] == "en"


def test_unreadable_photo_and_silent_audio(tmp_path):
    with client(tmp_path, FakeBackend(photo_text="", voice_text="")) as api:
        photo = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "photo"},
            files={"file": ("ticket.jpg", image_bytes(), "image/jpeg")},
        )
        assert photo.status_code == 200
        assert photo.json()["status"] == "unreadable"
        voice = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "voice"},
            files={"file": ("voice.ogg", wav_bytes(), "audio/wav")},
        )
        assert voice.status_code == 200
        assert voice.json()["status"] == "no_speech"


def test_malformed_image_and_audio_are_rejected(tmp_path):
    with client(tmp_path) as api:
        image = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "photo"},
            files={"file": ("ticket.jpg", b"not-an-image", "image/jpeg")},
        )
        assert image.status_code == 415
        audio = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "voice"},
            files={"file": ("voice.ogg", b"not-audio", "audio/ogg")},
        )
        assert audio.status_code == 415


def test_oversized_upload_is_rejected(tmp_path):
    with client(tmp_path, max_upload_bytes=100) as api:
        response = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "photo"},
            files={"file": ("ticket.jpg", image_bytes(), "image/jpeg")},
        )
        assert response.status_code == 413


def test_processing_timeout(tmp_path):
    with client(tmp_path, FakeBackend(delay=2), processing_timeout_seconds=1) as api:
        response = api.post(
            "/v1/process",
            headers={"X-Media-Token": "test-media-token"},
            data={"kind": "voice"},
            files={"file": ("voice.ogg", wav_bytes(), "audio/wav")},
        )
        assert response.status_code == 504
