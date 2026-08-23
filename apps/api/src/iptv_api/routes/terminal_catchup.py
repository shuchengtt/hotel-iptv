import asyncio
from datetime import UTC, datetime, timedelta
from typing import Annotated, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, status
from pydantic import BaseModel, ConfigDict, field_serializer
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import get_db_session
from iptv_api.models import Terminal
from iptv_api.routes.terminal import (
    current_published_channel_media_path,
    require_terminal,
)
from iptv_api.services.recordings import (
    MAX_RECORDING_RETENTION,
    RecorderError,
    RecorderPlaybackClient,
    RecordingTimespan,
    build_playback_blocks,
    merge_timespans,
    recording_gaps,
)
from iptv_api.services.terminal_config import current_published_version


router = APIRouter(prefix="/api/v1/terminal", tags=["terminal-catchup"])


def utc_rfc3339(value: datetime) -> str:
    return value.astimezone(UTC).isoformat().replace("+00:00", "Z")


class TimespanResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    start: datetime
    end: datetime

    @field_serializer("start", "end")
    def serialize_time(self, value: datetime) -> str:
        return utc_rfc3339(value)


class CatchupRangesResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    channel_id: UUID
    window_start: datetime
    window_end: datetime
    earliest: datetime | None
    latest: datetime | None
    ranges: list[TimespanResponse]
    gaps: list[TimespanResponse]
    status: Literal["available", "empty"]

    @field_serializer("window_start", "window_end", "earliest", "latest")
    def serialize_time(self, value: datetime | None) -> str | None:
        return None if value is None else utc_rfc3339(value)


class PlaybackBlockResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    start: datetime
    duration_seconds: float
    url: str

    @field_serializer("start")
    def serialize_start(self, value: datetime) -> str:
        return utc_rfc3339(value)


class CatchupManifestResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    requested_start: datetime
    actual_start: datetime
    latest: datetime
    blocks: list[PlaybackBlockResponse]
    next_available_start: datetime | None

    @field_serializer(
        "requested_start", "actual_start", "latest", "next_available_start"
    )
    def serialize_time(self, value: datetime | None) -> str | None:
        return None if value is None else utc_rfc3339(value)


def get_recorder_playback_client() -> RecorderPlaybackClient:
    return RecorderPlaybackClient()


def catchup_error(code: str, status_code: int, message: str) -> HTTPException:
    return HTTPException(
        status_code=status_code,
        detail={"code": code, "message": message},
    )


def require_aware_utc(value: datetime) -> datetime:
    if value.tzinfo is None or value.utcoffset() is None:
        raise catchup_error(
            "INVALID_TIMESTAMP",
            status.HTTP_422_UNPROCESSABLE_CONTENT,
            "开始时间必须包含时区",
        )
    return value.astimezone(UTC)


async def resolve_published_media_path(db: AsyncSession, channel_id: UUID) -> str:
    version = await current_published_version(db)
    media_path = current_published_channel_media_path(version, channel_id)
    if media_path is None:
        raise catchup_error(
            "CHANNEL_NOT_AVAILABLE",
            status.HTTP_404_NOT_FOUND,
            "频道不在当前已发布配置中",
        )
    return media_path


async def load_recording_ranges(
    client: RecorderPlaybackClient,
    media_path: str,
    window_start: datetime,
    window_end: datetime,
) -> list[RecordingTimespan]:
    try:
        timespans = await asyncio.to_thread(
            client.list_timespans, media_path, window_start, window_end
        )
    except RecorderError:
        raise catchup_error(
            "RECORDER_UNAVAILABLE",
            status.HTTP_503_SERVICE_UNAVAILABLE,
            "录像服务暂不可用",
        ) from None
    return merge_timespans(
        RecordingTimespan(
            max(item.start, window_start), min(item.end, window_end)
        )
        for item in timespans
        if item.end > window_start and item.start < window_end
    )


async def build_catchup_manifest_response(
    channel_id: UUID,
    start: datetime,
    db: AsyncSession,
    recorder: RecorderPlaybackClient | None = None,
) -> CatchupManifestResponse:
    requested_start = require_aware_utc(start)
    now = datetime.now(UTC)
    window_start = now - MAX_RECORDING_RETENTION
    if requested_start >= now:
        raise catchup_error(
            "TIME_IN_FUTURE",
            status.HTTP_422_UNPROCESSABLE_CONTENT,
            "开始时间不能晚于当前时间",
        )
    if requested_start < window_start:
        raise catchup_error(
            "TIME_EXPIRED",
            status.HTTP_410_GONE,
            "开始时间已超出录像保留范围",
        )

    media_path = await resolve_published_media_path(db, channel_id)
    ranges = await load_recording_ranges(
        recorder or get_recorder_playback_client(), media_path, window_start, now
    )
    if not ranges:
        raise catchup_error(
            "NO_RECORDING",
            status.HTTP_404_NOT_FOUND,
            "该频道暂无录像",
        )
    interval_index = next(
        (
            index
            for index, interval in enumerate(ranges)
            if interval.start <= requested_start < interval.end
        ),
        None,
    )
    if interval_index is None:
        raise catchup_error(
            "RECORDING_GAP",
            status.HTTP_409_CONFLICT,
            "该时间段无录像",
        )

    blocks = build_playback_blocks(
        media_path,
        requested_start,
        ranges,
        now=now,
        retention=MAX_RECORDING_RETENTION,
    )
    if not blocks:
        raise catchup_error(
            "RECORDING_GAP",
            status.HTTP_409_CONFLICT,
            "该时间段无录像",
        )
    return CatchupManifestResponse(
        requested_start=requested_start,
        actual_start=blocks[0].start,
        latest=ranges[-1].end,
        blocks=[
            PlaybackBlockResponse(
                start=block.start,
                duration_seconds=block.duration_seconds,
                url=block.url,
            )
            for block in blocks
        ],
        next_available_start=(
            ranges[interval_index + 1].start
            if interval_index + 1 < len(ranges)
            else None
        ),
    )


@router.get(
    "/channels/{channel_id}/catchup/ranges",
    response_model=CatchupRangesResponse,
)
async def catchup_ranges(
    channel_id: UUID,
    _: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
    recorder: Annotated[RecorderPlaybackClient, Depends(get_recorder_playback_client)],
) -> CatchupRangesResponse:
    media_path = await resolve_published_media_path(db, channel_id)
    window_end = datetime.now(UTC)
    window_start = window_end - MAX_RECORDING_RETENTION
    ranges = await load_recording_ranges(recorder, media_path, window_start, window_end)
    return CatchupRangesResponse(
        channel_id=channel_id,
        window_start=window_start,
        window_end=window_end,
        earliest=ranges[0].start if ranges else None,
        latest=ranges[-1].end if ranges else None,
        ranges=[TimespanResponse(start=item.start, end=item.end) for item in ranges],
        gaps=[
            TimespanResponse(start=item.start, end=item.end)
            for item in recording_gaps(ranges, window_start, window_end)
        ],
        status="available" if ranges else "empty",
    )


@router.get(
    "/channels/{channel_id}/catchup/manifest",
    response_model=CatchupManifestResponse,
)
async def catchup_manifest(
    channel_id: UUID,
    start: Annotated[datetime, Query()],
    _: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
    recorder: Annotated[RecorderPlaybackClient, Depends(get_recorder_playback_client)],
) -> CatchupManifestResponse:
    return await build_catchup_manifest_response(channel_id, start, db, recorder)
