import json
from collections.abc import Mapping
from datetime import UTC, datetime, timedelta
from typing import Annotated, Literal
from uuid import UUID

import asyncio

from fastapi import (
    APIRouter,
    Depends,
    Header,
    HTTPException,
    Request,
    Response,
    WebSocket,
    WebSocketDisconnect,
    status,
)
from fastapi.responses import FileResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import get_db_session, session_factory
from iptv_api.config import Settings
from iptv_api.models import Asset, AuditLog, PublishedVersion, Terminal
from iptv_api.services.assets import safe_asset_path
from iptv_api.services.diagnostic_rate_limit import (
    playback_diagnostic_limiter,
    playback_diagnostic_retention_gate,
)
from iptv_api.services.terminal_config import (
    TerminalConfigurationUnavailable,
    authenticate_terminal,
    config_etag,
    current_published_version,
    project_terminal_configuration,
    register_terminal,
    update_terminal_heartbeat,
)
from iptv_api.services.weather import (
    OpenMeteoWeatherProvider,
    WeatherService,
    WeatherSnapshot,
)


router = APIRouter(prefix="/api/v1/terminal", tags=["terminal"])
websocket_router = APIRouter(tags=["terminal-websocket"])
_weather_service = WeatherService(OpenMeteoWeatherProvider())


class RegisterRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    installation_id: str = Field(min_length=1, max_length=255)
    app_version: str = Field(min_length=1, max_length=64)

    @field_validator("installation_id", "app_version")
    @classmethod
    def strip_non_blank(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("不能为空")
        return value


class HeartbeatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    android_version: str = Field(min_length=1, max_length=64)
    app_version: str = Field(min_length=1, max_length=64)
    current_channel_id: UUID | None = None
    configuration_version: int | None = Field(default=None, ge=1)

    @field_validator("android_version", "app_version")
    @classmethod
    def strip_version(cls, value: str) -> str:
        value = value.strip()
        if not value:
            raise ValueError("不能为空")
        return value


class DiagnosticChannel(BaseModel):
    model_config = ConfigDict(extra="forbid")

    id: UUID
    number: int = Field(ge=1, le=999)
    name: str = Field(min_length=1, max_length=255)


class DiagnosticDevice(BaseModel):
    model_config = ConfigDict(extra="forbid")

    manufacturer: str = Field(min_length=1, max_length=128)
    model: str = Field(min_length=1, max_length=128)
    hardware: str = Field(min_length=1, max_length=128)
    board: str = Field(min_length=1, max_length=128)
    cpu_abi: str = Field(min_length=1, max_length=64)
    api_level: int = Field(ge=19, le=100)


class DiagnosticVideo(BaseModel):
    model_config = ConfigDict(extra="forbid")

    decoder_name: str | None = Field(default=None, max_length=255)
    decoder_kind: Literal["hardware", "software", "unknown"]
    codec: str | None = Field(default=None, max_length=128)
    width: int | None = Field(default=None, ge=1, le=8192)
    height: int | None = Field(default=None, ge=1, le=8192)
    frame_rate: float | None = Field(default=None, ge=0, le=240)


class DiagnosticMetrics(BaseModel):
    model_config = ConfigDict(extra="forbid")

    startup_ms: int | None = Field(default=None, ge=0)
    rebuffer_count: int = Field(ge=0)
    rebuffer_ms: int = Field(ge=0)
    dropped_frames: int = Field(ge=0)
    audio_underruns: int = Field(ge=0)
    received_bytes: int = Field(ge=0)
    buffered_duration_ms: int = Field(ge=0)


class PlaybackDiagnosticRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    session_id: UUID
    event: Literal[
        "start",
        "decoder_initialized",
        "first_frame",
        "sample",
        "buffering_start",
        "buffering_end",
        "dropped_frames",
        "audio_underrun",
        "player_error",
        "stop",
    ]
    captured_at: datetime
    channel: DiagnosticChannel
    device: DiagnosticDevice
    video: DiagnosticVideo
    metrics: DiagnosticMetrics
    protocol: Literal["hls", "rtsp"] | None = None
    media_path: str | None = Field(default=None, min_length=1, max_length=1024)
    fallback_state: Literal["primary", "rtsp_fallback"] | None = None
    generation: int | None = Field(default=None, ge=1)
    audio_codec: str | None = Field(default=None, max_length=128)
    audio_decoder: str | None = Field(default=None, max_length=255)

    @field_validator("media_path")
    @classmethod
    def validate_media_path(cls, value: str | None) -> str | None:
        if value is None:
            return None
        if not value.startswith("/") or "?" in value or "#" in value:
            raise ValueError("media_path must be a sanitized absolute path")
        return value


def diagnostic_level(event: str) -> str:
    if event == "player_error":
        return "error"
    if event in {"buffering_start", "dropped_frames", "audio_underrun"}:
        return "warning"
    return "info"


def request_ip(request: Request) -> str | None:
    forwarded = request.headers.get("x-forwarded-for", "").split(",", 1)[0].strip()
    if forwarded:
        return forwarded[:64]
    return request.client.host[:64] if request.client is not None else None


def get_terminal_settings() -> Settings:
    return Settings()


def get_weather_service() -> WeatherService:
    return _weather_service


async def require_terminal(
    db: Annotated[AsyncSession, Depends(get_db_session)],
    authorization: Annotated[str | None, Header()] = None,
    x_device_id: Annotated[str | None, Header(alias="X-Device-Id")] = None,
) -> Terminal:
    unauthorized = HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail="终端凭据无效",
        headers={"WWW-Authenticate": "Bearer"},
    )
    if authorization is None or x_device_id is None:
        raise unauthorized
    scheme, separator, token = authorization.partition(" ")
    if separator != " " or scheme.lower() != "bearer" or not token:
        raise unauthorized
    try:
        device_id = UUID(x_device_id)
    except ValueError:
        raise unauthorized from None
    if await db.get(Terminal, device_id) is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail={
                "code": "terminal_not_registered",
                "message": "终端注册记录不存在，请重新注册",
            },
        )
    terminal = await authenticate_terminal(db, device_id=device_id, token=token)
    if terminal is None:
        raise unauthorized
    return terminal


def unavailable_configuration() -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
        detail={
            "code": "configuration_not_published",
            "message": "暂无已发布配置，请稍后重试",
            "retryable": True,
        },
        headers={"Retry-After": "5"},
    )


def current_published_channel_media_path(
    version: PublishedVersion | None, channel_id: UUID
) -> str | None:
    if version is None or not isinstance(version.public_payload, Mapping):
        return None
    channels = version.public_payload.get("channels")
    if not isinstance(channels, list):
        return None
    for channel in channels:
        if not isinstance(channel, Mapping) or channel.get("enabled") is False:
            continue
        channel_value = channel.get("id")
        if not isinstance(channel_value, str):
            continue
        try:
            published_id = UUID(channel_value)
        except ValueError:
            continue
        if published_id != channel_id:
            continue
        return normalized_published_media_path(channel.get("media_path"))
    return None


def normalized_published_media_path(value: object) -> str | None:
    if not isinstance(value, str):
        return None
    media_path = value.strip()
    if not media_path.startswith("/"):
        return None
    parts = media_path.split("/")[1:]
    if not parts or any(not part or part in {".", ".."} for part in parts):
        return None
    return media_path


def published_hotel_address(version: PublishedVersion | None) -> str:
    if version is None or not isinstance(version.public_payload, Mapping):
        return ""
    hotel = version.public_payload.get("hotel")
    if not isinstance(hotel, Mapping):
        return ""
    address = hotel.get("address")
    return address.strip() if isinstance(address, str) else ""


def weather_payload(snapshot: WeatherSnapshot | None) -> dict[str, object]:
    if snapshot is None:
        return {
            "available": False,
            "city": None,
            "weatherText": None,
            "temperatureC": None,
            "observedAt": None,
            "stale": False,
        }
    return {
        "available": True,
        "city": snapshot.city,
        "weatherText": snapshot.condition,
        "temperatureC": snapshot.temperature_c,
        "observedAt": snapshot.observed_at,
        "stale": snapshot.stale,
    }


@router.post("/register")
async def register(
    payload: RegisterRequest,
    request: Request,
    response: Response,
    db: Annotated[AsyncSession, Depends(get_db_session)],
) -> dict[str, object]:
    terminal, token = await register_terminal(
        db,
        installation_id=payload.installation_id,
        app_version=payload.app_version,
        ip_address=request_ip(request),
    )
    if token is None:
        response.status_code = status.HTTP_200_OK
        return {"device_id": str(terminal.id), "already_registered": True}
    response.status_code = status.HTTP_201_CREATED
    return {
        "device_id": str(terminal.id),
        "token": token,
        "already_registered": False,
    }


@router.get("/config")
async def configuration(
    request: Request,
    _: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
    settings: Annotated[Settings, Depends(get_terminal_settings)],
    if_none_match: Annotated[str | None, Header(alias="If-None-Match")] = None,
):
    version = await current_published_version(db)
    if version is None:
        raise unavailable_configuration()
    etag = config_etag(version.version)
    if if_none_match == etag:
        return Response(status_code=status.HTTP_304_NOT_MODIFIED, headers={"ETag": etag})
    try:
        payload = await project_terminal_configuration(
            db,
            version,
            api_base_url=str(request.base_url).rstrip("/"),
            request_host=request.url.hostname or "",
            settings=settings,
        )
    except TerminalConfigurationUnavailable as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail={"code": "configuration_invalid", "message": str(exc), "retryable": True},
            headers={"Retry-After": "5"},
        ) from None
    return Response(
        content=json.dumps(payload, ensure_ascii=False),
        media_type="application/json",
        headers={"ETag": etag, "Cache-Control": "private, no-cache"},
    )


@router.get("/version")
async def configuration_version(
    _: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
) -> dict[str, object]:
    version = await current_published_version(db)
    if version is None:
        raise unavailable_configuration()
    return {"version": version.version, "etag": config_etag(version.version)}


@router.get("/weather")
async def weather(
    _: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
    service: Annotated[WeatherService, Depends(get_weather_service)],
) -> dict[str, object]:
    version = await current_published_version(db)
    address = published_hotel_address(version)
    if not address:
        return weather_payload(None)
    snapshot = await service.current(address)
    return weather_payload(snapshot)


@router.post("/heartbeat")
async def heartbeat(
    payload: HeartbeatRequest,
    request: Request,
    terminal: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
) -> dict[str, str]:
    try:
        await update_terminal_heartbeat(
            db,
            terminal,
            ip_address=request_ip(request),
            android_version=payload.android_version,
            app_version=payload.app_version,
            current_channel_id=payload.current_channel_id,
            configuration_version=payload.configuration_version,
        )
    except ValueError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT, detail=str(exc)
        ) from None
    return {"status": "ok", "server_time": datetime.now(UTC).isoformat()}


@router.post("/playback-diagnostics", status_code=status.HTTP_202_ACCEPTED)
async def playback_diagnostics(
    payload: PlaybackDiagnosticRequest,
    terminal: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
) -> dict[str, str]:
    if not await playback_diagnostic_limiter.allow(terminal.id):
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail="Playback diagnostic rate limit exceeded",
        )
    if await playback_diagnostic_retention_gate.should_cleanup():
        await db.execute(
            delete(AuditLog).where(
                AuditLog.action == "terminal.playback_diagnostic",
                AuditLog.created_at < datetime.now(UTC) - timedelta(days=7),
            )
        )
    row = AuditLog(
        terminal_id=terminal.id,
        level=diagnostic_level(payload.event),
        action="terminal.playback_diagnostic",
        details=payload.model_dump(mode="json"),
    )
    db.add(row)
    await db.commit()
    return {"status": "accepted", "log_id": str(row.id)}


@router.get("/assets/{storage_key}", name="terminal_asset")
async def terminal_asset(
    storage_key: str,
    _: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
    settings: Annotated[Settings, Depends(get_terminal_settings)],
):
    asset = await db.scalar(select(Asset).where(Asset.storage_key == storage_key))
    if asset is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    path = safe_asset_path(settings.assets_dir, asset.storage_key)
    if not path.is_file():
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="资源不存在")
    return FileResponse(path, media_type=asset.content_type, filename=asset.original_filename)


@websocket_router.websocket("/ws/terminal")
async def terminal_websocket(
    websocket: WebSocket,
    device_id: UUID,
    token: str,
) -> None:
    async with session_factory() as db:
        terminal = await authenticate_terminal(db, device_id=device_id, token=token)
    if terminal is None:
        await websocket.close(code=1008, reason="终端凭据无效")
        return

    hub = websocket.app.state.ws_hub
    await websocket.accept()
    await hub.add(websocket)
    try:
        while True:
            try:
                message = await asyncio.wait_for(
                    websocket.receive_json(),
                    timeout=hub.receive_timeout_seconds,
                )
            except TimeoutError:
                await websocket.close(code=1001, reason="终端连接超时")
                return
            if isinstance(message, dict) and message.get("type") == "ping":
                await websocket.send_json({"type": "pong"})
    except WebSocketDisconnect:
        pass
    finally:
        await hub.remove(websocket)
