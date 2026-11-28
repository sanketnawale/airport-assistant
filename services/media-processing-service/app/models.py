import os
import threading
from pathlib import Path
from typing import Protocol

from PIL import Image

from .config import Settings


class ProcessingBackend(Protocol):
    def start(self) -> None: ...
    def ready(self) -> bool: ...
    def readiness(self) -> dict: ...
    def transcribe(self, path: Path) -> tuple[str, str | None]: ...
    def ocr(self, image: Image.Image) -> str: ...


class LocalModels:
    def __init__(self, settings: Settings):
        self.settings = settings
        self._whisper = None
        self._ocr = None
        self._whisper_ready = False
        self._ocr_ready = False
        self._whisper_error: str | None = None
        self._ocr_error: str | None = None
        self._thread: threading.Thread | None = None

    def start(self) -> None:
        if not self.settings.load_models:
            self._whisper_error = "model_loading_disabled"
            self._ocr_error = "model_loading_disabled"
            return
        os.environ.setdefault("HF_HOME", str(self.settings.cache_dir / "huggingface"))
        os.environ.setdefault("HUGGINGFACE_HUB_CACHE",
                              str(self.settings.cache_dir / "huggingface" / "hub"))
        os.environ.setdefault("PADDLE_PDX_CACHE_HOME",
                              str(self.settings.cache_dir / "paddlex"))
        os.environ.setdefault("FLAGS_use_mkldnn", "0")
        self._thread = threading.Thread(target=self._load, name="model-loader", daemon=True)
        self._thread.start()

    def _load(self) -> None:
        try:
            from faster_whisper import WhisperModel

            self._whisper = WhisperModel(
                self.settings.whisper_model,
                device=self.settings.whisper_device,
                compute_type=self.settings.whisper_compute_type,
                download_root=str(self.settings.model_dir / "whisper"),
            )
            self._whisper_ready = True
        except Exception as exc:
            self._whisper_error = exc.__class__.__name__

        try:
            from paddleocr import PaddleOCR

            try:
                self._ocr = PaddleOCR(
                    text_detection_model_name="PP-OCRv5_mobile_det",
                    text_recognition_model_name="PP-OCRv5_mobile_rec",
                    use_doc_orientation_classify=False,
                    use_doc_unwarping=False,
                    use_textline_orientation=False,
                    enable_mkldnn=False,
                    lang=self.settings.ocr_lang,
                )
            except TypeError:
                self._ocr = PaddleOCR(
                    lang=self.settings.ocr_lang,
                    use_doc_orientation_classify=False,
                    use_doc_unwarping=False,
                    use_textline_orientation=False,
                    enable_mkldnn=False,
                )
            self._ocr_ready = True
        except Exception as exc:
            self._ocr_error = exc.__class__.__name__

    def ready(self) -> bool:
        return self._whisper_ready and self._ocr_ready

    def readiness(self) -> dict:
        return {
            "models_ready": self.ready(),
            "whisper_ready": self._whisper_ready,
            "ocr_ready": self._ocr_ready,
            "whisper_model": self.settings.whisper_model,
            "whisper_compute_type": self.settings.whisper_compute_type,
            "ocr_mobile_models": True,
            "whisper_error": self._whisper_error,
            "ocr_error": self._ocr_error,
        }

    def transcribe(self, path: Path) -> tuple[str, str | None]:
        if self._whisper is None:
            raise RuntimeError("whisper_not_ready")
        segments, info = self._whisper.transcribe(
            str(path),
            vad_filter=True,
            beam_size=1,
            condition_on_previous_text=False,
        )
        text = " ".join(segment.text.strip() for segment in segments if segment.text.strip())
        return text, getattr(info, "language", None)

    def ocr(self, image: Image.Image) -> str:
        if self._ocr is None:
            raise RuntimeError("ocr_not_ready")
        import numpy as np

        array = np.array(image)
        try:
            result = self._ocr.predict(array)
            texts = self._extract_predict_texts(result)
        except Exception:
            texts = []
        if not texts:
            try:
                result = self._ocr.ocr(array, cls=False)
                texts = [
                    line[1][0]
                    for page in (result or [])
                    for line in (page or [])
                    if len(line) > 1 and line[1] and line[1][0]
                ]
            except Exception:
                texts = []
        return "\n".join(text for text in texts if text and text.strip())

    @staticmethod
    def _extract_predict_texts(result) -> list[str]:
        texts: list[str] = []
        for page in result or []:
            data = getattr(page, "json", None)
            if callable(data):
                data = data()
            if isinstance(data, dict):
                direct = data.get("rec_texts")
                if isinstance(direct, list):
                    texts.extend(str(value) for value in direct)
                    continue
                nested = data.get("res")
                if isinstance(nested, dict) and isinstance(nested.get("rec_texts"), list):
                    texts.extend(str(value) for value in nested["rec_texts"])
                    continue
            direct = getattr(page, "rec_texts", None)
            if isinstance(direct, list):
                texts.extend(str(value) for value in direct)
        return texts
