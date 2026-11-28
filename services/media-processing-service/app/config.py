from pathlib import Path

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    token: str = Field(default="", validation_alias="MEDIA_TOKEN")
    host: str = "127.0.0.1"
    port: int = 8090
    model_dir: Path = Path("models")
    cache_dir: Path = Path("cache")
    whisper_model: str = "small"
    whisper_device: str = "cpu"
    whisper_compute_type: str = "int8"
    ocr_lang: str = "en"
    max_upload_bytes: int = 10_000_000
    max_image_pixels: int = 24_000_000
    max_image_dimension: int = 6000
    max_audio_seconds: int = 60
    processing_timeout_seconds: int = 90
    load_models: bool = True
    log_level: str = "INFO"

    model_config = SettingsConfigDict(env_prefix="MEDIA_", extra="ignore",
                                      populate_by_name=True)

    def prepare(self) -> None:
        self.model_dir.mkdir(parents=True, exist_ok=True)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        if not self.token:
            raise RuntimeError("MEDIA_TOKEN must be set; the endpoint is never unauthenticated")
