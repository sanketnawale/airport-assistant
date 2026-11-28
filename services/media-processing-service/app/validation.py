import io
import warnings

import av
from PIL import Image, ImageFile

from .config import Settings

ImageFile.LOAD_TRUNCATED_IMAGES = False


class MediaValidationError(Exception):
    def __init__(self, code: str, status_code: int = 422):
        super().__init__(code)
        self.code = code
        self.status_code = status_code


def validate_image(data: bytes, settings: Settings) -> Image.Image:
    if not data:
        raise MediaValidationError("empty_file", 400)
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("error", Image.DecompressionBombWarning)
            probe = Image.open(io.BytesIO(data))
            probe.verify()
        image = Image.open(io.BytesIO(data))
        image.load()
    except Exception as exc:
        raise MediaValidationError("invalid_image", 415) from exc
    if image.format not in {"JPEG", "PNG", "WEBP"}:
        raise MediaValidationError("unsupported_image_format", 415)
    if image.width <= 0 or image.height <= 0:
        raise MediaValidationError("invalid_image", 415)
    if image.width > settings.max_image_dimension or image.height > settings.max_image_dimension:
        raise MediaValidationError("image_too_large", 413)
    if image.width * image.height > settings.max_image_pixels:
        raise MediaValidationError("image_too_large", 413)
    return image.convert("RGB")


def validate_audio(data: bytes, settings: Settings) -> float:
    if not data:
        raise MediaValidationError("empty_file", 400)
    try:
        with av.open(io.BytesIO(data)) as container:
            audio = [stream for stream in container.streams if stream.type == "audio"]
            if not audio:
                raise MediaValidationError("no_audio_stream", 415)
            stream = audio[0]
            duration = None
            if stream.duration is not None and stream.time_base is not None:
                duration = float(stream.duration * stream.time_base)
            elif container.duration is not None:
                duration = container.duration / av.time_base
            if duration is None or duration <= 0:
                raise MediaValidationError("invalid_audio_duration", 415)
            if duration > settings.max_audio_seconds:
                raise MediaValidationError("audio_too_long", 413)
            return duration
    except MediaValidationError:
        raise
    except Exception as exc:
        raise MediaValidationError("invalid_audio", 415) from exc
