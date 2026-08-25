import hashlib
import hmac
import secrets
from collections.abc import Mapping
from datetime import UTC, datetime
from pathlib import Path
from urllib.parse import quote
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.config import Settings
from iptv_api.models import (
    Asset,
    CurrentPublishedVersion,
    PublishedVersion,
    Terminal,
)
from iptv_api.services.vod_media import VodMediaError, safe_vod_media_path


TERMINAL_ONLINE_SECONDS = 90


class TerminalConfigurationUnavailable(RuntimeError):
    pass


def hash_terminal_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


async def authenticate_terminal(
    session: AsyncSession, *, device_id: UUID, token: str
) -> Terminal | None:
    terminal = await session.get(Terminal, device_id)
    if terminal is None or not hmac.compare_digest(
        terminal.token_hash, hash_terminal_token(token)
    ):
        return None
    return terminal


async def register_terminal(
    session: AsyncSession,
    *,
    installation_id: str,
    app_version: str,
    ip_address: str | None,
) -> tuple[Terminal, str | None]:
    terminal = await session.scalar(
        select(Terminal).where(Terminal.installation_id == installation_id)
    )
    if terminal is not None:
        terminal.app_version = app_version
        terminal.ip_address = ip_address
        terminal.last_seen_at = datetime.now(UTC)
        await session.commit()
        await session.refresh(terminal)
        return terminal, None

    token = secrets.token_urlsafe(32)
    terminal = Terminal(
        installation_id=installation_id,
        token_hash=hash_terminal_token(token),
        app_version=app_version,
        ip_address=ip_address,
        last_seen_at=datetime.now(UTC),
    )
    session.add(terminal)
    try:
        await session.commit()
    except IntegrityError:
        await session.rollback()
        existing = await session.scalar(
            select(Terminal).where(Terminal.installation_id == installation_id)
        )
        if existing is None:
            raise
        existing.app_version = app_version
        existing.ip_address = ip_address
        existing.last_seen_at = datetime.now(UTC)
        await session.commit()
        await session.refresh(existing)
        return existing, None
    await session.refresh(terminal)
    return terminal, token


async def current_published_version(
    session: AsyncSession,
) -> PublishedVersion | None:
    pointer = await session.scalar(
        select(CurrentPublishedVersion).where(
            CurrentPublishedVersion.singleton.is_(True)
        )
    )
    if pointer is None:
        return None
    return await session.get(PublishedVersion, pointer.published_version_id)


def config_etag(version: int) -> str:
    # server_time changes on every projection; the version identifies semantic config.
    return f'W/"iptv-config-{version}"'


async def project_terminal_configuration(
    session: AsyncSession,
    version: PublishedVersion,
    *,
    api_base_url: str,
    request_host: str,
    settings: Settings,
) -> dict[str, object]:
    payload = version.public_payload if isinstance(version.public_payload, Mapping) else {}
    hotel = payload.get("hotel")
    channels = _mapping_list(payload.get("channels"))
    announcements = _mapping_list(payload.get("announcements"))
    vod = _mapping_list(payload.get("vod"))
    asset_ids = _asset_ids(hotel, channels, vod)
    assets = {}
    if asset_ids:
        rows = (await session.scalars(select(Asset).where(Asset.id.in_(asset_ids)))).all()
        assets = {str(asset.id): asset.storage_key for asset in rows}

    host = settings.public_rtsp_host.strip() or request_host
    rtsp_authority = _host_for_url(host)
    if settings.public_rtsp_port:
        rtsp_authority = f"{rtsp_authority}:{settings.public_rtsp_port}"
    hls_authority = _host_for_url(host)
    if settings.public_hls_port:
        hls_authority = f"{hls_authority}:{settings.public_hls_port}"

    return {
        "version": version.version,
        "etag": config_etag(version.version),
        "server_time": datetime.now(UTC).isoformat(),
        "hotel": _project_hotel(hotel, assets, api_base_url),
        "channels": [
            _project_channel(
                channel,
                assets,
                api_base_url,
                rtsp_authority=rtsp_authority,
                hls_authority=hls_authority,
            )
            for channel in channels
        ],
        "announcements": [_project_announcement(item) for item in announcements],
        "vod": [
            _project_vod_title(item, assets, api_base_url, settings.vod_dir)
            for item in vod
        ],
    }


async def update_terminal_heartbeat(
    session: AsyncSession,
    terminal: Terminal,
    *,
    ip_address: str | None,
    android_version: str,
    app_version: str,
    current_channel_id: UUID | None,
    configuration_version: int | None,
) -> Terminal:
    published_version: PublishedVersion | None = None
    if configuration_version is not None:
        published_version = await session.scalar(
            select(PublishedVersion).where(
                PublishedVersion.version == configuration_version
            )
        )
        if published_version is None:
            raise ValueError("上报的配置版本不存在")
    elif current_channel_id is not None:
        published_version = await current_published_version(session)

    if current_channel_id is not None:
        valid_ids: set[UUID] = set()
        if published_version is not None and isinstance(
            published_version.public_payload, Mapping
        ):
            for item in _mapping_list(published_version.public_payload.get("channels")):
                value = item.get("id")
                if not isinstance(value, str):
                    continue
                try:
                    valid_ids.add(UUID(value))
                except ValueError:
                    continue
        if current_channel_id not in valid_ids:
            raise ValueError("当前频道不在已发布配置中")
    terminal.ip_address = ip_address
    terminal.android_version = android_version
    terminal.app_version = app_version
    terminal.current_channel_id = current_channel_id
    terminal.configuration_version = configuration_version
    terminal.last_seen_at = datetime.now(UTC)
    await session.commit()
    await session.refresh(terminal)
    return terminal


def terminal_status(
    terminal: Terminal, *, now: datetime | None = None
) -> dict[str, object]:
    current_time = now or datetime.now(UTC)
    last_seen = terminal.last_seen_at
    online = (
        last_seen is not None
        and last_seen.timestamp()
        >= current_time.timestamp() - TERMINAL_ONLINE_SECONDS
    )
    return {
        "device_id": str(terminal.id),
        "installation_id": terminal.installation_id,
        "ip_address": terminal.ip_address,
        "android_version": terminal.android_version,
        "app_version": terminal.app_version,
        "current_channel_id": (
            str(terminal.current_channel_id) if terminal.current_channel_id else None
        ),
        "configuration_version": terminal.configuration_version,
        "last_seen_at": last_seen.isoformat() if last_seen else None,
        "online": online,
    }


def _mapping_list(value: object) -> list[Mapping[str, object]]:
    if not isinstance(value, list):
        return []
    return [item for item in value if isinstance(item, Mapping)]


def _asset_ids(
    hotel: object,
    channels: list[Mapping[str, object]],
    vod: list[Mapping[str, object]],
) -> set[UUID]:
    values: list[object] = []
    if isinstance(hotel, Mapping):
        values.append(hotel.get("logo_asset_id"))
        gallery = hotel.get("gallery_asset_ids")
        if isinstance(gallery, list):
            values.extend(gallery)
    values.extend(channel.get("logo_asset_id") for channel in channels)
    values.extend(title.get("cover_asset_id") for title in vod)
    result: set[UUID] = set()
    for value in values:
        if not isinstance(value, str):
            continue
        try:
            result.add(UUID(value))
        except ValueError:
            continue
    return result


def _asset_url(
    asset_id: object, assets: Mapping[str, str], api_base_url: str
) -> str | None:
    if not isinstance(asset_id, str):
        return None
    storage_key = assets.get(asset_id)
    if storage_key is None:
        return None
    return (
        f"{api_base_url.rstrip('/')}/api/v1/terminal/assets/"
        f"{quote(storage_key, safe='')}"
    )


def _project_hotel(
    value: object, assets: Mapping[str, str], api_base_url: str
) -> dict[str, object] | None:
    if not isinstance(value, Mapping):
        return None
    gallery = value.get("gallery_asset_ids")
    gallery_ids = gallery if isinstance(gallery, list) else []
    return {
        "name": _text(value.get("name")),
        "welcome_message": _text(value.get("welcome_message")),
        "description": _text(value.get("description")),
        "phone": _text(value.get("phone")),
        "address": _text(value.get("address")),
        "logo_url": _asset_url(value.get("logo_asset_id"), assets, api_base_url),
        "gallery_urls": [
            url
            for asset_id in gallery_ids
            if (url := _asset_url(asset_id, assets, api_base_url)) is not None
        ],
    }


def _project_channel(
    value: Mapping[str, object],
    assets: Mapping[str, str],
    api_base_url: str,
    *,
    rtsp_authority: str,
    hls_authority: str,
) -> dict[str, object]:
    media_path = _media_path(value.get("media_path"))
    return {
        "id": _text(value.get("id")),
        "number": value.get("number") if isinstance(value.get("number"), int) else 0,
        "name": _text(value.get("name")),
        "slug": _text(value.get("slug")),
        "sort_order": (
            value.get("sort_order") if isinstance(value.get("sort_order"), int) else 0
        ),
        "logo_url": _asset_url(value.get("logo_asset_id"), assets, api_base_url),
        "preferred_protocol": "hls",
        "rtsp_url": f"rtsp://{rtsp_authority}{media_path}",
        "hls_url": (
            f"http://{hls_authority}/live-hls"
            f"{media_path}/index.m3u8"
        ),
    }


def _project_announcement(value: Mapping[str, object]) -> dict[str, object]:
    return {
        "id": _text(value.get("id")),
        "title": _text(value.get("title")),
        "summary": _text(value.get("summary")),
        "content": _text(value.get("content")),
        "starts_at": _text(value.get("starts_at")),
        "ends_at": _text(value.get("ends_at")),
        "sort_order": (
            value.get("sort_order") if isinstance(value.get("sort_order"), int) else 0
        ),
    }


def _project_vod_title(
    value: Mapping[str, object],
    assets: Mapping[str, str],
    api_base_url: str,
    vod_dir: Path,
) -> dict[str, object]:
    episodes = _mapping_list(value.get("episodes"))
    return {
        "id": _text(value.get("id")),
        "title": _text(value.get("title")),
        "category": _text(value.get("category")),
        "cover_url": _asset_url(value.get("cover_asset_id"), assets, api_base_url),
        "introduction": _text(value.get("introduction")),
        "sort_order": (
            value.get("sort_order") if isinstance(value.get("sort_order"), int) else 0
        ),
        "episodes": [
            _project_vod_episode(episode, api_base_url, vod_dir)
            for episode in episodes
        ],
    }


def _project_vod_episode(
    value: Mapping[str, object], api_base_url: str, vod_dir: Path
) -> dict[str, object]:
    storage_key = _text(value.get("storage_key"))
    try:
        safe_vod_media_path(vod_dir, storage_key)
    except VodMediaError as exc:
        raise TerminalConfigurationUnavailable("发布配置中的点播文件路径无效") from exc
    return {
        "id": _text(value.get("id")),
        "episode_number": (
            value.get("episode_number")
            if isinstance(value.get("episode_number"), int)
            else 0
        ),
        "name": _text(value.get("name")),
        "media_url": (
            f"{api_base_url.rstrip('/')}/vod-media/"
            f"{quote(storage_key, safe='')}"
        ),
        "duration_ms": (
            value.get("duration_ms") if isinstance(value.get("duration_ms"), int) else 0
        ),
        "width": value.get("width") if isinstance(value.get("width"), int) else 0,
        "height": value.get("height") if isinstance(value.get("height"), int) else 0,
        "video_codec": _text(value.get("video_codec")),
        "audio_codec": _text(value.get("audio_codec")),
        "sort_order": (
            value.get("sort_order") if isinstance(value.get("sort_order"), int) else 0
        ),
    }


def _media_path(value: object) -> str:
    if not isinstance(value, str) or not value.startswith("/"):
        raise TerminalConfigurationUnavailable("发布配置中的频道路径无效")
    return value


def _host_for_url(host: str) -> str:
    normalized = host.strip().strip("[]")
    if not normalized:
        raise TerminalConfigurationUnavailable("无法确定 RTSP 服务地址")
    return f"[{normalized}]" if ":" in normalized else normalized


def _text(value: object) -> str:
    return value if isinstance(value, str) else ""
