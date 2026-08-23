from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    database_url: str = "postgresql+asyncpg://iptv:iptv@postgres:5432/iptv"
    secret_key: str = "change-me-for-local-development"
    session_cookie_secure: bool = False
    source_encryption_key: str = "9A8jwQfpBthp8_FTYtTeY2U72qgpPFQszuumMo7Sehs="
    public_rtsp_host: str = ""
    public_rtsp_port: int = 8554
    public_hls_port: int = 8888
    mediamtx_api_url: str = "http://mediamtx:9997"
    assets_dir: Path = Path("/data/assets")
    vod_dir: Path = Path("/data/vod")
    recordings_dir: Path = Path("/recordings")
