import io
import os
import time
import wave

import pytest
from PIL import Image, ImageDraw

from app.config import Settings
from app.models import LocalModels

pytestmark = pytest.mark.skipif(
    os.getenv("MEDIA_MODEL_TESTS") != "1",
    reason="real model tests are opt-in via MEDIA_MODEL_TESTS=1",
)


def settings(tmp_path):
    return Settings(
        token="test-media-token",
        model_dir=tmp_path / "models",
        cache_dir=tmp_path / "cache",
        whisper_model="small",
        whisper_device="cpu",
        whisper_compute_type="int8",
        load_models=True,
    )


def wait_ready(models, timeout=600):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if models.ready():
            return
        time.sleep(1)
    pytest.fail(f"models did not become ready: {models.readiness()}")


def ticket_image():
    image = Image.new("RGB", (900, 500), "white")
    draw = ImageDraw.Draw(image)
    draw.text((30, 40), "BOARDING PASS", fill="black")
    draw.text((30, 100), "FLIGHT KL1234", fill="black")
    draw.text((30, 160), "DATE 16 NOV 2026", fill="black")
    draw.text((30, 220), "FROM AMS TO BCN", fill="black")
    draw.text((30, 280), "DEPARTURE", fill="black")
    return image


def silent_wav(seconds=1):
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as audio:
        audio.setnchannels(1)
        audio.setsampwidth(2)
        audio.setframerate(16_000)
        audio.writeframes(b"\x00\x00" * (16_000 * seconds))
    return buffer.getvalue()


def test_real_paddleocr_mobile_models_read_synthetic_ticket(tmp_path):
    models = LocalModels(settings(tmp_path))
    models.start()
    wait_ready(models)
    text = models.ocr(ticket_image())
    assert "KL1234" in text.replace(" ", "")


def test_real_faster_whisper_small_int8_loads_and_handles_silence(tmp_path):
    models = LocalModels(settings(tmp_path))
    models.start()
    wait_ready(models)
    path = tmp_path / "silence.wav"
    path.write_bytes(silent_wav())
    text, language = models.transcribe(path)
    assert isinstance(text, str)
    assert text.strip() == ""
