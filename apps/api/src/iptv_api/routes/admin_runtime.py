import asyncio
import base64
import json
from collections.abc import Mapping
from datetime import UTC, datetime
from typing import Any
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, Request, status
from sqlalchemy import and_, func, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import AdminSession, get_db_session, require_admin_session
from iptv_api.models import (
    AuditLog,
    CurrentPublishedVersion,
    PublishedVersion,
    StreamRuntime,
    Terminal,
)
from iptv_api.services.mediamtx import MediaMtxClient, MediaMtxError
from iptv_api.services.terminal_config import terminal_status


router = APIRouter(prefix="/api/v1/admin/runtime", tags=["admin-runtime"])
SENSITIVE_KEYS = ("password", "token", "authorization", "cookie", "secret")


def _media_client(request: Request) -> MediaMtxClient:
    return getattr(request.app.state, "media_client", MediaMtxClient())


def _session_kind(session: Mapping[str, Any]) -> str:
    state = str(session.get("state", "")).lower()
    if state in {"publish", "publisher", "publishing"}:
        return "publisher"
    if state in {"read", "reader", "reading"}:
        return "reader"
    return "other"


def _parse_time(value: object) -> datetime | None:
    if not isinstance(value, str):
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed.replace(tzinfo=parsed.tzinfo or UTC).astimezone(UTC)


def _session_bitrate(session: Mapping[str, Any], now: datetime) -> int:
    for key in ("bitrate", "bitRate", "bitrateBps"):
        value = session.get(key)
        if isinstance(value, (int, float)) and value >= 0:
            return int(value)
    created = _parse_time(session.get("created"))
    if created is None:
        return 0
    age = max((now - created).total_seconds(), 1.0)
    byte_key = "bytesSent" if _session_kind(session) == "reader" else "bytesReceived"
    byte_count = session.get(byte_key)
    if not isinstance(byte_count, (int, float)) or byte_count < 0:
        return 0
    return int(byte_count * 8 / age)


def _redact(value: Any, key: str = "") -> Any:
    if any(marker in key.lower() for marker in SENSITIVE_KEYS):
        return "***"
    if isinstance(value, dict):
        return {str(item_key): _redact(item, str(item_key)) for item_key, item in value.items()}
    if isinstance(value, list):
        return [_redact(item) for item in value]
    return value


def _serialize_log(row: AuditLog) -> dict[str, Any]:
    return {
        "id": str(row.id),
        "level": row.level,
        "action": row.action,
        "actor_admin_id": str(row.actor_admin_id) if row.actor_admin_id else None,
        "channel_id": str(row.channel_id) if row.channel_id else None,
        "terminal_id": str(row.terminal_id) if row.terminal_id else None,
        "details": _redact(row.details),
        "created_at": row.created_at.isoformat(),
    }


def _encode_cursor(row: AuditLog) -> str:
    raw = json.dumps(
        {"created_at": row.created_at.isoformat(), "id": str(row.id)},
        separators=(",", ":"),
    ).encode()
    return base64.urlsafe_b64encode(raw).decode().rstrip("=")


def _decode_cursor(cursor: str) -> tuple[datetime, UUID]:
    try:
        padded = cursor + "=" * (-len(cursor) % 4)
        payload = json.loads(base64.urlsafe_b64decode(padded).decode())
        created_at = _parse_time(payload["created_at"])
        if created_at is None:
            raise ValueError
        return created_at, UUID(payload["id"])
    except (KeyError, TypeError, ValueError, json.JSONDecodeError) as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="日志游标无效",
        ) from exc


async def _media_state(media_client: MediaMtxClient) -> tuple[list[dict], list[dict]]:
    try:
        return await asyncio.gather(
            asyncio.to_thread(media_client.list_paths),
            asyncio.to_thread(media_client.list_sessions),
        )
    except MediaMtxError:
        raise
    except Exception as exc:
        raise MediaMtxError() from exc


async def build_runtime_summary(
    session: AsyncSession, media_client: MediaMtxClient
) -> dict[str, Any]:
    paths, sessions = await _media_state(media_client)
    channel_states = dict(
        (await session.execute(select(StreamRuntime.state, func.count()).group_by(StreamRuntime.state))).all()
    )
    terminal_rows = (await session.scalars(select(Terminal))).all()
    online_count = sum(bool(terminal_status(item)["online"]) for item in terminal_rows)
    recent_errors = (
        await session.scalars(
            select(AuditLog)
            .where(AuditLog.level == "error")
            .order_by(AuditLog.created_at.desc(), AuditLog.id.desc())
            .limit(5)
        )
    ).all()
    kinds = [_session_kind(item) for item in sessions]
    now = datetime.now(UTC)
    return {
        "channels": {
            "total": sum(channel_states.values()),
            "running": channel_states.get("running", 0),
            "reconnecting": channel_states.get("reconnecting", 0),
            "error": channel_states.get("error", 0),
        },
        "paths": {
            "total": len(paths),
            "ready": sum(item.get("ready") is True for item in paths),
        },
        "rtsp_sessions": {
            "total": len(sessions),
            "publishers": kinds.count("publisher"),
            "readers": kinds.count("reader"),
        },
        "aggregate_bitrate_bps": sum(_session_bitrate(item, now) for item in sessions),
        "terminals": {"total": len(terminal_rows), "online": online_count},
        "recent_errors": [_serialize_log(item) for item in recent_errors],
        "generated_at": now.isoformat(),
    }


async def list_runtime_streams(
    session: AsyncSession, media_client: MediaMtxClient
) -> list[dict[str, Any]]:
    paths, sessions = await _media_state(media_client)
    path_map = {str(item.get("name", "")).lstrip("/"): item for item in paths}
    pointer = await session.scalar(
        select(CurrentPublishedVersion).where(
            CurrentPublishedVersion.singleton.is_(True)
        )
    )
    if pointer is None:
        return []
    version = await session.get(PublishedVersion, pointer.published_version_id)
    if version is None:
        return []
    channels = version.public_payload.get("channels", [])
    channel_ids = [UUID(item["id"]) for item in channels]
    runtimes = {
        item.channel_id: item
        for item in (
            await session.scalars(
                select(StreamRuntime).where(StreamRuntime.channel_id.in_(channel_ids))
            )
        ).all()
    }
    result = []
    for channel in sorted(
        channels, key=lambda item: (item.get("sort_order", 0), item.get("number", 0))
    ):
        channel_id = UUID(channel["id"])
        runtime = runtimes.get(channel_id)
        media_path = str(channel["media_path"])
        path_name = media_path.lstrip("/")
        result.append(
            {
                "channel_id": str(channel_id),
                "number": channel["number"],
                "name": channel["name"],
                "media_path": media_path,
                "state": runtime.state if runtime else "disabled",
                "retry_count": runtime.retry_count if runtime else 0,
                "last_error": runtime.last_error if runtime else None,
                "last_started_at": runtime.last_started_at.isoformat()
                if runtime and runtime.last_started_at
                else None,
                "path_ready": path_map.get(path_name, {}).get("ready") is True,
                "publishers": sum(
                    _session_kind(item) == "publisher"
                    and str(item.get("path", "")).lstrip("/") == path_name
                    for item in sessions
                ),
                "readers": sum(
                    _session_kind(item) == "reader"
                    and str(item.get("path", "")).lstrip("/") == path_name
                    for item in sessions
                ),
                "processing_profile": runtime.processing_profile if runtime else None,
                "input_video_codec": runtime.input_video_codec if runtime else None,
                "input_audio_codec": runtime.input_audio_codec if runtime else None,
                "output_video_codec": runtime.output_video_codec if runtime else None,
                "output_audio_codec": runtime.output_audio_codec if runtime else None,
                "width": runtime.width if runtime else None,
                "height": runtime.height if runtime else None,
                "frame_rate": runtime.frame_rate if runtime else None,
                "bitrate_bps": runtime.bitrate_bps if runtime else None,
                "gop_seconds": runtime.gop_seconds if runtime else None,
                "av_offset_ms": runtime.av_offset_ms if runtime else None,
                "hls_ready": runtime.hls_ready if runtime else None,
                "recent_log": runtime.recent_log if runtime else None,
            }
        )
    return result


async def list_runtime_terminals(session: AsyncSession) -> list[dict[str, object]]:
    terminals = (
        await session.scalars(select(Terminal).order_by(Terminal.created_at.desc()))
    ).all()
    return [terminal_status(item) for item in terminals]


async def list_runtime_logs(
    session: AsyncSession,
    *,
    cursor: str | None = None,
    limit: int = 50,
    level: str | None = None,
    channel_id: UUID | None = None,
    terminal_id: UUID | None = None,
    starts_at: datetime | None = None,
    ends_at: datetime | None = None,
) -> dict[str, Any]:
    statement = select(AuditLog)
    if level:
        statement = statement.where(AuditLog.level == level)
    if channel_id:
        statement = statement.where(AuditLog.channel_id == channel_id)
    if terminal_id:
        statement = statement.where(AuditLog.terminal_id == terminal_id)
    if starts_at:
        statement = statement.where(AuditLog.created_at >= starts_at)
    if ends_at:
        statement = statement.where(AuditLog.created_at <= ends_at)
    if cursor:
        created_at, row_id = _decode_cursor(cursor)
        statement = statement.where(
            or_(
                AuditLog.created_at < created_at,
                and_(AuditLog.created_at == created_at, AuditLog.id < row_id),
            )
        )
    rows = (
        await session.scalars(
            statement.order_by(AuditLog.created_at.desc(), AuditLog.id.desc()).limit(limit + 1)
        )
    ).all()
    has_more = len(rows) > limit
    page = rows[:limit]
    return {
        "items": [_serialize_log(item) for item in page],
        "next_cursor": _encode_cursor(page[-1]) if has_more and page else None,
    }


@router.get("/summary")
async def summary(
    request: Request,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> dict[str, Any]:
    try:
        return await build_runtime_summary(db, _media_client(request))
    except MediaMtxError as exc:
        raise HTTPException(status_code=503, detail=exc.message) from None


@router.get("/streams")
async def streams(
    request: Request,
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> list[dict[str, Any]]:
    try:
        return await list_runtime_streams(db, _media_client(request))
    except MediaMtxError as exc:
        raise HTTPException(status_code=503, detail=exc.message) from None


@router.get("/terminals")
async def terminals(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
) -> list[dict[str, object]]:
    return await list_runtime_terminals(db)


@router.get("/logs")
async def logs(
    _: AdminSession = Depends(require_admin_session),
    db: AsyncSession = Depends(get_db_session),
    cursor: str | None = None,
    limit: int = Query(default=50, ge=1, le=200),
    level: str | None = None,
    channel_id: UUID | None = None,
    terminal_id: UUID | None = None,
    starts_at: datetime | None = None,
    ends_at: datetime | None = None,
) -> dict[str, Any]:
    return await list_runtime_logs(
        db,
        cursor=cursor,
        limit=limit,
        level=level,
        channel_id=channel_id,
        terminal_id=terminal_id,
        starts_at=starts_at,
        ends_at=ends_at,
    )
