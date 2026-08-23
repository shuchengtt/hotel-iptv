import asyncio
import re
from collections.abc import Mapping
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Annotated, Any, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, status
from pydantic import BaseModel, ConfigDict, field_serializer, field_validator, model_validator
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import (
    AdminSession,
    get_db_session,
    require_admin_session,
    require_csrf,
)
from iptv_api.routes.terminal import normalized_published_media_path
from iptv_api.routes.terminal_catchup import (
    CatchupManifestResponse,
    TimespanResponse,
    build_catchup_manifest_response,
)
from iptv_api.services.audit import record_recording_cleanup
from iptv_api.services.recording_storage import RecordingStorageError, validate_channel_path
from iptv_api.services.recordings import (
    MAX_RECORDING_RETENTION,
    RecorderError,
    RecorderPlaybackClient,
    RecordingManagerClient,
    RecordingTimespan,
    merge_timespans,
    recording_gaps,
)
from iptv_api.services.terminal_config import current_published_version


router = APIRouter(prefix="/api/v1/admin/recordings", tags=["admin-recordings"])
UTC_RFC3339 = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z$")
RECORDING_SERVICE_ERROR = "录像服务暂不可用"
RECORDING_CAPACITY_STATE_ERROR = "录像容量状态异常，已按服务异常处理"
RecordingCapacityState = Literal["normal", "warning", "paused", "offline", "error"]


def utc_rfc3339(value: datetime) -> str:
    return value.astimezone(UTC).isoformat().replace("+00:00", "Z")


@dataclass(frozen=True)
class PublishedRecordingChannel:
    channel_id: UUID
    number: int
    name: str
    sort_order: int
    path: str


class RecorderStatusResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    state: str
    last_error: str | None


class RecordingOverviewResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    state: RecordingCapacityState
    retention_hours: int
    total_bytes: int | None
    used_bytes: int | None
    free_bytes: int | None
    pause_threshold_bytes: int | None
    estimated_writable_seconds: int | None
    recorder: RecorderStatusResponse
    alert: str | None
    service_error: str | None


class RecordingChannelResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    channel_id: UUID
    number: int
    name: str
    recorder_state: str
    earliest: datetime | None
    latest: datetime | None
    playable_seconds: int
    gap_count: int
    last_write: datetime | None
    ranges: list[TimespanResponse]
    gaps: list[TimespanResponse]

    @field_serializer("earliest", "latest", "last_write")
    def serialize_time(self, value: datetime | None) -> str | None:
        return None if value is None else utc_rfc3339(value)


class RecordingChannelsResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    items: list[RecordingChannelResponse]
    service_error: str | None


class CleanupRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    channel_ids: list[UUID] | None = None
    cutoff: datetime | None = None

    @field_validator("channel_ids")
    @classmethod
    def require_non_empty_ids(cls, value: list[UUID] | None) -> list[UUID] | None:
        if value is not None and not value:
            raise ValueError("频道范围不能为空")
        return value

    @field_validator("cutoff", mode="before")
    @classmethod
    def require_utc_rfc3339(cls, value: object) -> object:
        if value is not None and (
            not isinstance(value, str) or UTC_RFC3339.fullmatch(value) is None
        ):
            raise ValueError("截止时间必须是 UTC RFC 3339 字符串")
        return value

    @field_validator("cutoff")
    @classmethod
    def normalize_utc(cls, value: datetime | None) -> datetime | None:
        if value is None:
            return None
        if value.tzinfo is None or value.utcoffset() is None:
            raise ValueError("截止时间必须包含 UTC 时区")
        return value.astimezone(UTC)

    @model_validator(mode="after")
    def require_scope(self) -> "CleanupRequest":
        if not self.channel_ids and self.cutoff is None:
            raise ValueError("必须指定频道或截止时间")
        return self


class CleanupResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    deleted_count: int
    skipped_active_count: int
    reclaimed_bytes: int


def _coordinator_status(request: Request) -> RecorderStatusResponse:
    coordinator = getattr(request.app.state, "recording_coordinator", None)
    if coordinator is None:
        return RecorderStatusResponse(state="pending_sync", last_error=None)
    value = coordinator.status()
    return RecorderStatusResponse(
        state=value.get("state") if isinstance(value.get("state"), str) else "pending_sync",
        last_error=value.get("last_error") if isinstance(value.get("last_error"), str) else None,
    )


def _alert_for_state(state: str) -> str | None:
    return {
        "warning": "空间预警",
        "paused": "暂停录像",
        "offline": "磁盘离线",
        "error": "服务异常",
    }.get(state)


def _normalize_capacity_state(value: object) -> tuple[RecordingCapacityState, bool]:
    if value == "normal":
        return "normal", False
    if value == "warning":
        return "warning", False
    if value == "paused":
        return "paused", False
    if value == "offline":
        return "offline", False
    if value == "error":
        return "error", False
    return "error", True


def _estimated_writable_seconds(storage: Mapping[str, Any]) -> int | None:
    free_bytes = storage.get("free_bytes")
    used_bytes = storage.get("used_bytes")
    if (
        not isinstance(free_bytes, int)
        or isinstance(free_bytes, bool)
        or not isinstance(used_bytes, int)
        or isinstance(used_bytes, bool)
        or free_bytes < 0
        or used_bytes <= 0
    ):
        return None
    return int(free_bytes * MAX_RECORDING_RETENTION.total_seconds() / used_bytes)


def _parse_manager_time(value: object) -> datetime | None:
    if not isinstance(value, str):
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    if parsed.tzinfo is None or parsed.utcoffset() is None:
        return None
    return parsed.astimezone(UTC)


async def _current_published_recording_channels(
    db: AsyncSession,
) -> list[PublishedRecordingChannel]:
    version = await current_published_version(db)
    if version is None or not isinstance(version.public_payload, Mapping):
        return []
    payload = version.public_payload.get("channels")
    if not isinstance(payload, list):
        return []
    result: list[PublishedRecordingChannel] = []
    for value in payload:
        if not isinstance(value, Mapping) or value.get("enabled") is False:
            continue
        raw_id = value.get("id")
        if not isinstance(raw_id, str):
            continue
        try:
            channel_id = UUID(raw_id)
        except ValueError:
            continue
        media_path = normalized_published_media_path(value.get("media_path"))
        if media_path is None:
            continue
        path = media_path.lstrip("/")
        try:
            validate_channel_path(path)
        except RecordingStorageError:
            continue
        result.append(
            PublishedRecordingChannel(
                channel_id=channel_id,
                number=value.get("number") if isinstance(value.get("number"), int) else 0,
                name=value.get("name") if isinstance(value.get("name"), str) else "",
                sort_order=(
                    value.get("sort_order")
                    if isinstance(value.get("sort_order"), int)
                    else 0
                ),
                path=path,
            )
        )
    return sorted(
        result,
        key=lambda item: (item.sort_order, item.number, item.name, str(item.channel_id)),
    )


async def _recording_timespans(
    recorder: RecorderPlaybackClient,
    path: str,
    start: datetime,
    end: datetime,
) -> list[RecordingTimespan]:
    values = await asyncio.to_thread(recorder.list_timespans, path, start, end)
    return merge_timespans(
        RecordingTimespan(max(value.start, start), min(value.end, end))
        for value in values
        if value.end > start and value.start < end
    )


@router.get("/overview", response_model=RecordingOverviewResponse)
async def overview(
    request: Request,
    _: Annotated[AdminSession, Depends(require_admin_session)],
) -> RecordingOverviewResponse:
    coordinator = _coordinator_status(request)
    try:
        storage = await asyncio.to_thread(RecordingManagerClient().storage)
    except RecorderError:
        return RecordingOverviewResponse(
            state="error",
            retention_hours=int(MAX_RECORDING_RETENTION.total_seconds() // 3600),
            total_bytes=None,
            used_bytes=None,
            free_bytes=None,
            pause_threshold_bytes=None,
            estimated_writable_seconds=None,
            recorder=coordinator,
            alert="服务异常",
            service_error=RECORDING_SERVICE_ERROR,
        )
    state_name, invalid_state = _normalize_capacity_state(storage.get("state"))
    return RecordingOverviewResponse(
        state=state_name,
        retention_hours=int(MAX_RECORDING_RETENTION.total_seconds() // 3600),
        total_bytes=storage.get("total_bytes"),
        used_bytes=storage.get("used_bytes"),
        free_bytes=storage.get("free_bytes"),
        pause_threshold_bytes=storage.get("pause_threshold_bytes"),
        estimated_writable_seconds=_estimated_writable_seconds(storage),
        recorder=coordinator,
        alert=_alert_for_state(state_name),
        service_error=RECORDING_CAPACITY_STATE_ERROR if invalid_state else None,
    )


@router.get("/channels", response_model=RecordingChannelsResponse)
async def channels(
    request: Request,
    _: Annotated[AdminSession, Depends(require_admin_session)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
) -> RecordingChannelsResponse:
    published = await _current_published_recording_channels(db)
    coordinator = _coordinator_status(request)
    service_error: str | None = None
    try:
        channel_payload = await asyncio.to_thread(RecordingManagerClient().channels)
    except RecorderError:
        last_writes: dict[str, datetime] = {}
        service_error = RECORDING_SERVICE_ERROR
    else:
        last_writes = {
            value["path"]: parsed
            for value in channel_payload["channels"]
            if (parsed := _parse_manager_time(value.get("last_write"))) is not None
        }

    now = datetime.now(UTC)
    window_start = now - MAX_RECORDING_RETENTION
    recorder = RecorderPlaybackClient()
    rows: list[RecordingChannelResponse] = []
    for channel in published:
        try:
            ranges = await _recording_timespans(
                recorder, channel.path, window_start, now
            )
        except RecorderError:
            ranges = []
            service_error = RECORDING_SERVICE_ERROR
        gaps = recording_gaps(ranges, window_start, now)
        rows.append(
            RecordingChannelResponse(
                channel_id=channel.channel_id,
                number=channel.number,
                name=channel.name,
                recorder_state=coordinator.state,
                earliest=ranges[0].start if ranges else None,
                latest=ranges[-1].end if ranges else None,
                playable_seconds=int(
                    sum((value.end - value.start).total_seconds() for value in ranges)
                ),
                gap_count=len(gaps) if ranges else 0,
                last_write=last_writes.get(channel.path),
                ranges=[TimespanResponse(start=value.start, end=value.end) for value in ranges],
                gaps=[TimespanResponse(start=value.start, end=value.end) for value in gaps],
            )
        )
    return RecordingChannelsResponse(items=rows, service_error=service_error)


@router.get(
    "/channels/{channel_id}/manifest",
    response_model=CatchupManifestResponse,
)
async def manifest(
    channel_id: UUID,
    start: datetime,
    _: Annotated[AdminSession, Depends(require_admin_session)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
) -> CatchupManifestResponse:
    return await build_catchup_manifest_response(channel_id, start, db)


@router.post("/cleanup", response_model=CleanupResponse)
async def cleanup(
    payload: CleanupRequest,
    _: Annotated[AdminSession, Depends(require_csrf)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
) -> CleanupResponse:
    published = await _current_published_recording_channels(db)
    paths_by_id = {item.channel_id: item.path for item in published}
    selected_ids = list(dict.fromkeys(payload.channel_ids or []))
    if any(channel_id not in paths_by_id for channel_id in selected_ids):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="频道不在当前已发布配置中",
        )
    selected_paths = (
        [paths_by_id[channel_id] for channel_id in selected_ids]
        if selected_ids
        else [item.path for item in published]
    )
    if not selected_paths:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="当前没有可清理的已发布频道",
        )
    try:
        result = await asyncio.to_thread(
            RecordingManagerClient().cleanup,
            channel_paths=selected_paths,
            cutoff=payload.cutoff,
        )
    except RecorderError:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail=RECORDING_SERVICE_ERROR,
        ) from None

    deleted_count = len(result["deleted_paths"])
    skipped_active_count = len(result["skipped_active_paths"])
    record_recording_cleanup(
        db,
        actor_admin_id=_.admin.id,
        channel_ids=selected_ids,
        cutoff=payload.cutoff,
        deleted_count=deleted_count,
        skipped_active_count=skipped_active_count,
        reclaimed_bytes=result["reclaimed_bytes"],
    )
    await db.commit()
    return CleanupResponse(
        deleted_count=deleted_count,
        skipped_active_count=skipped_active_count,
        reclaimed_bytes=result["reclaimed_bytes"],
    )
