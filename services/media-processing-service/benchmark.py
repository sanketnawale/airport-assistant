import argparse
import json
import time
from pathlib import Path

import psutil
from PIL import Image, ImageDraw

from app.config import Settings
from app.models import LocalModels


def ticket_image():
    image = Image.new("RGB", (900, 500), "white")
    draw = ImageDraw.Draw(image)
    draw.text((30, 40), "BOARDING PASS", fill="black")
    draw.text((30, 100), "FLIGHT KL1234", fill="black")
    draw.text((30, 160), "DATE 16 NOV 2026", fill="black")
    draw.text((30, 220), "FROM AMS TO BCN", fill="black")
    draw.text((30, 280), "DEPARTURE", fill="black")
    return image


def wait_ready(models, timeout):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if models.ready():
            return
        time.sleep(1)
    raise RuntimeError(f"models not ready: {models.readiness()}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--audio", type=Path)
    parser.add_argument("--timeout", type=int, default=600)
    args = parser.parse_args()

    settings = Settings(
        token="benchmark",
        model_dir=Path("models"),
        cache_dir=Path("cache"),
        load_models=True,
    )
    settings.prepare()
    process = psutil.Process()
    start = time.perf_counter()
    models = LocalModels(settings)
    models.start()
    wait_ready(models, args.timeout)
    load_seconds = time.perf_counter() - start
    rss_after_load = process.memory_info().rss

    image = ticket_image()
    ocr_start = time.perf_counter()
    text = models.ocr(image)
    ocr_seconds = time.perf_counter() - ocr_start
    rss_after_ocr = process.memory_info().rss

    result = {
        "load_seconds": round(load_seconds, 3),
        "rss_after_load_mb": round(rss_after_load / 1024 / 1024, 1),
        "ocr_seconds": round(ocr_seconds, 3),
        "rss_after_ocr_mb": round(rss_after_ocr / 1024 / 1024, 1),
        "ocr_text": text,
        "readiness": models.readiness(),
        "audio": None,
    }
    if args.audio:
        audio_start = time.perf_counter()
        transcript, language = models.transcribe(args.audio)
        result["audio"] = {
            "seconds": round(time.perf_counter() - audio_start, 3),
            "language": language,
            "text": transcript,
            "rss_mb": round(process.memory_info().rss / 1024 / 1024, 1),
        }
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
