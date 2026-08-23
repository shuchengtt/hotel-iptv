import re
from datetime import UTC, datetime

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, ConfigDict, field_validator

from iptv_api.config import Settings
from iptv_api.services.recording_storage import (
    CleanupResult,
    RecordingStorage,
    RecordingStorageError,
    StorageStatus,
    normalize_utc,
    validate_channel_path,
)


storage = RecordingStorage(Settings().recordings_dir)
app = FastAPI(title="IPTV Recording Manager", version="1.0.0")
RFC3339_CUTOFF = re.compile(
    r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$"
)


class StorageResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    state: str
    total_bytes: int | None
    used_bytes: int | None
    free_bytes: int | None
    pause_threshold_bytes: int | None


class ChannelResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    path: str
    last_write: str


class ChannelsResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    channels: list[ChannelResponse]


class CleanupRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    channel_paths: list[str] | None = None
    cutoff: datetime | None = None

    @field_validator("channel_paths")
    @classmethod
    def validate_channels(cls, value: list[str] | None) -> list[str] | None:
        if value is None:
            return None
        try:
            for channel in value:
                validate_channel_path(channel)
        except RecordingStorageError as exc:
            raise ValueError(str(exc)) from exc
        return value

    @field_validator("cutoff", mode="before")
    @classmethod
    def require_rfc3339_cutoff(cls, value: object) -> object:
        if value is not None and (
            not isinstance(value, str) or RFC3339_CUTOFF.fullmatch(value) is None
        ):
            raise ValueError("截止时间必须是 RFC 3339 字符串")
        return value

    @field_validator("cutoff")
    @classmethod
    def validate_cutoff(cls, value: datetime | None) -> datetime | None:
        if value is None:
            return None
        try:
            return normalize_utc(value)
        except RecordingStorageError as exc:
            raise ValueError(str(exc)) from exc


class CleanupResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    deleted_paths: list[str]
    skipped_active_paths: list[str]
    reclaimed_bytes: int


class EmergencyCleanupRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    target_free_bytes: int

    @field_validator("target_free_bytes", mode="before")
    @classmethod
    def validate_target_free_bytes(cls, value: object) -> object:
        if not isinstance(value, int) or isinstance(value, bool) or value <= 0:
            raise ValueError("目标可用空间无效")
        return value


def rfc3339(value: datetime) -> str:
    return value.astimezone(UTC).isoformat().replace("+00:00", "Z")


def storage_response(status: StorageStatus) -> StorageResponse:
    return StorageResponse(**status.__dict__)


def cleanup_response(result: CleanupResult) -> CleanupResponse:
    return CleanupResponse(**result.__dict__)


@app.get("/internal/v1/storage", response_model=StorageResponse)
def get_storage() -> StorageResponse:
    return storage_response(storage.storage_status())


@app.get("/internal/v1/channels", response_model=ChannelsResponse)
def get_channels() -> ChannelsResponse:
    return ChannelsResponse(
        channels=[
            ChannelResponse(path=item.path, last_write=rfc3339(item.last_write))
            for item in storage.channel_last_writes()
        ]
    )


@app.post("/internal/v1/cleanup", response_model=CleanupResponse)
def post_cleanup(request: CleanupRequest) -> CleanupResponse:
    try:
        result = storage.cleanup(
            channels=request.channel_paths,
            cutoff=request.cutoff,
        )
    except RecordingStorageError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    return cleanup_response(result)


@app.post("/internal/v1/emergency-cleanup", response_model=CleanupResponse)
def post_emergency_cleanup(request: EmergencyCleanupRequest) -> CleanupResponse:
    status = storage.storage_status()
    if (
        status.total_bytes is None
        or request.target_free_bytes >= status.total_bytes
    ):
        raise HTTPException(status_code=422, detail="目标可用空间无效")
    try:
        result = storage.emergency_cleanup(target_free_bytes=request.target_free_bytes)
    except RecordingStorageError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    return cleanup_response(result)
