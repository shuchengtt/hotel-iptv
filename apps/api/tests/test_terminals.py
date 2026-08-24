import asyncio
import json
import logging
import os
import subprocess
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import UUID, uuid4

import asyncpg
import pytest
import pytest_asyncio
from fastapi.testclient import TestClient
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from iptv_api.config import Settings
from iptv_api.dependencies import get_db_session
from iptv_api.main import app
from iptv_api.models import (
    Asset,
    AuditLog,
    CurrentPublishedVersion,
    DraftChannel,
    DraftHotel,
    PublishedVersion,
    Terminal,
)
from iptv_api.services import terminal_config
from iptv_api.services.diagnostic_rate_limit import playback_diagnostic_retention_gate
from iptv_api.services.weather import WeatherService, WeatherSnapshot
from iptv_api.services.ws_hub import WsHub
from iptv_api.routes.terminal import get_weather_service


@pytest_asyncio.fixture
async def terminal_api(db_session: AsyncSession) -> AsyncIterator[AsyncClient]:
    await playback_diagnostic_retention_gate.reset()
    await db_session.execute(delete(AuditLog))
    await db_session.execute(delete(Terminal))
    await db_session.commit()
    async def override_db() -> AsyncIterator[AsyncSession]:
        yield db_session

    app.dependency_overrides[get_db_session] = override_db
    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://hotel.local:8080"
    ) as client:
        yield client
    app.dependency_overrides.pop(get_db_session, None)
    await db_session.rollback()
    await db_session.execute(delete(AuditLog))
    await db_session.execute(delete(Terminal))
    await db_session.commit()


def playback_diagnostic_payload() -> dict[str, object]:
    return {
        "session_id": str(uuid4()),
        "event": "sample",
        "captured_at": "2026-08-21T08:15:30Z",
        "channel": {"id": str(uuid4()), "number": 1, "name": "CCTV-1"},
        "device": {
            "manufacturer": "Example",
            "model": "Legacy Box",
            "hardware": "legacy-hw",
            "board": "legacy-board",
            "cpu_abi": "armeabi-v7a",
            "api_level": 19,
        },
        "video": {
            "decoder_name": None,
            "decoder_kind": "unknown",
            "codec": None,
            "width": None,
            "height": None,
            "frame_rate": None,
        },
        "metrics": {
            "startup_ms": None,
            "rebuffer_count": 0,
            "rebuffer_ms": 0,
            "dropped_frames": 0,
            "audio_underruns": 0,
            "received_bytes": 0,
            "buffered_duration_ms": 0,
        },
    }


@pytest.mark.asyncio
async def test_registration_returns_once_only_hashed_credentials(
    terminal_api: AsyncClient, db_session: AsyncSession
) -> None:
    first = await terminal_api.post(
        "/api/v1/terminal/register",
        json={"installation_id": "install-1", "app_version": "1.0.0"},
    )

    assert first.status_code == 201
    device_id = UUID(first.json()["device_id"])
    raw_token = first.json()["token"]
    assert raw_token
    terminal = await db_session.get(Terminal, device_id)
    assert terminal is not None
    assert terminal.token_hash != raw_token
    assert raw_token not in terminal.token_hash

    repeated = await terminal_api.post(
        "/api/v1/terminal/register",
        json={"installation_id": "install-1", "app_version": "1.1.0"},
    )

    assert repeated.status_code == 200
    assert repeated.json() == {
        "device_id": str(device_id),
        "already_registered": True,
    }
    await db_session.refresh(terminal)
    assert terminal.app_version == "1.1.0"
    assert len((await db_session.scalars(select(Terminal))).all()) == 1


@pytest.mark.asyncio
async def test_registration_rejects_blank_installation_id(
    terminal_api: AsyncClient,
) -> None:
    response = await terminal_api.post(
        "/api/v1/terminal/register",
        json={"installation_id": "   ", "app_version": "1.0.0"},
    )

    assert response.status_code == 422


@pytest_asyncio.fixture
async def published_terminal_config(
    db_session: AsyncSession,
) -> AsyncIterator[tuple[PublishedVersion, DraftChannel, Asset]]:
    previous = await db_session.scalar(select(CurrentPublishedVersion))
    previous_id = previous.published_version_id if previous is not None else None
    await db_session.execute(delete(CurrentPublishedVersion))
    channel = await db_session.scalar(
        select(DraftChannel).order_by(DraftChannel.number).limit(1)
    )
    assert channel is not None
    asset = Asset(
        storage_key=f"terminal-logo-{uuid4()}.png",
        original_filename="logo.png",
        content_type="image/png",
        size_bytes=128,
    )
    db_session.add(asset)
    await db_session.flush()
    now = datetime.now(UTC)
    version = PublishedVersion(
        public_payload={
            "hotel": {
                "name": "演示酒店",
                "logo_asset_id": str(asset.id),
                "welcome_message": "欢迎入住",
                "description": "酒店图文介绍",
                "phone": "010-12345678",
                "address": "北京市",
                "gallery_asset_ids": [str(asset.id)],
                "source_url": "rtsp://must-not-leak/hotel",
            },
            "channels": [
                {
                    "id": str(channel.id),
                    "number": channel.number,
                    "name": channel.name,
                    "slug": channel.slug,
                    "logo_asset_id": str(asset.id),
                    "sort_order": channel.sort_order,
                    "media_path": channel.media_path,
                    "source_url": "rtsp://must-not-leak/channel",
                    "source_password": "must-not-leak",
                }
            ],
            "announcements": [
                {
                    "id": "announcement-1",
                    "title": "停水通知",
                    "summary": "今晚检修",
                    "content": "请提前储水",
                    "starts_at": (now - timedelta(hours=1)).isoformat(),
                    "ends_at": (now + timedelta(hours=1)).isoformat(),
                    "sort_order": 1,
                    "source_url": "https://must-not-leak/announcement",
                }
            ],
            "vod": [
                {
                    "id": str(uuid4()),
                    "title": "本地电影",
                    "category": "movie",
                    "cover_asset_id": str(asset.id),
                    "introduction": "本地演示影片",
                    "sort_order": 1,
                    "episodes": [
                        {
                            "id": str(uuid4()),
                            "episode_number": 1,
                            "name": "正片",
                            "storage_key": f"{uuid4()}.mp4",
                            "duration_ms": 90_000,
                            "width": 1920,
                            "height": 1080,
                            "video_codec": "h264",
                            "audio_codec": "aac",
                            "sort_order": 1,
                        }
                    ],
                }
            ],
        },
        private_source_payload_encrypted={
            "channels": [{"source_url_encrypted": "encrypted-secret"}]
        },
    )
    db_session.add(version)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=version.id))
    await db_session.commit()
    asset_id = asset.id
    try:
        yield version, channel, asset
    finally:
        await db_session.rollback()
        await db_session.execute(delete(CurrentPublishedVersion))
        await db_session.execute(delete(Asset).where(Asset.id == asset_id))
        if previous_id is not None:
            db_session.add(CurrentPublishedVersion(published_version_id=previous_id))
        await db_session.commit()


async def terminal_headers(client: AsyncClient, installation_id: str) -> dict[str, str]:
    registration = await client.post(
        "/api/v1/terminal/register",
        json={"installation_id": installation_id, "app_version": "1.0.0"},
    )
    assert registration.status_code == 201
    return {
        "Authorization": f"Bearer {registration.json()['token']}",
        "X-Device-Id": registration.json()["device_id"],
    }


UNAVAILABLE_WEATHER_BODY = {
    "available": False,
    "city": None,
    "weatherText": None,
    "temperatureC": None,
    "observedAt": None,
    "stale": False,
}


class FakeWeatherService:
    def __init__(
        self,
        snapshot: WeatherSnapshot | None,
        error: Exception | None = None,
    ) -> None:
        self.snapshot = snapshot
        self.error = error
        self.addresses: list[str] = []

    async def current(self, address: str) -> WeatherSnapshot | None:
        self.addresses.append(address)
        if self.error is not None:
            raise self.error
        return self.snapshot


class FailingGeocodeProvider:
    async def geocode(self, query: str) -> None:
        raise OSError("weather provider offline")

    async def current(self, location: object) -> WeatherSnapshot:
        raise AssertionError("weather lookup must not follow a failed geocode")


class UnavailableGeocodeProvider:
    async def geocode(self, query: str) -> None:
        return None

    async def current(self, location: object) -> WeatherSnapshot:
        raise AssertionError("weather lookup must not follow an unavailable geocode")


@pytest.mark.asyncio
async def test_terminal_weather_serializes_binding_contract_from_published_address(
    terminal_api: AsyncClient,
    db_session: AsyncSession,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    published_version, _, _ = published_terminal_config
    published_version.public_payload["hotel"]["address"] = "河南省南阳市卧龙区"
    await db_session.commit()
    service = FakeWeatherService(
        WeatherSnapshot("南阳", "多云", 10.0, "2026-08-14T03:20:00Z")
    )
    app.dependency_overrides[get_weather_service] = lambda: service
    headers = await terminal_headers(terminal_api, "weather-published-install")

    try:
        response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    finally:
        app.dependency_overrides.pop(get_weather_service, None)

    assert response.status_code == 200
    assert response.json() == {
        "available": True,
        "city": "南阳",
        "weatherText": "多云",
        "temperatureC": 10.0,
        "observedAt": "2026-08-14T03:20:00Z",
        "stale": False,
    }
    assert service.addresses == ["河南省南阳市卧龙区"]


@pytest.mark.asyncio
async def test_terminal_weather_requires_credentials(terminal_api: AsyncClient) -> None:
    response = await terminal_api.get("/api/v1/terminal/weather")

    assert response.status_code == 401


@pytest.mark.asyncio
async def test_terminal_weather_returns_unavailable_body(
    terminal_api: AsyncClient,
) -> None:
    app.dependency_overrides[get_weather_service] = lambda: FakeWeatherService(None)
    headers = await terminal_headers(terminal_api, "weather-unavailable-install")

    try:
        response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    finally:
        app.dependency_overrides.pop(get_weather_service, None)

    assert response.status_code == 200
    assert response.json() == UNAVAILABLE_WEATHER_BODY


@pytest.mark.asyncio
async def test_terminal_weather_without_published_version_does_not_call_service(
    terminal_api: AsyncClient, db_session: AsyncSession
) -> None:
    pointer = await db_session.scalar(select(CurrentPublishedVersion))
    previous_id = pointer.published_version_id if pointer is not None else None
    await db_session.execute(delete(CurrentPublishedVersion))
    await db_session.commit()
    service = FakeWeatherService(
        WeatherSnapshot("南阳", "多云", 10.0, "2026-08-14T03:20:00Z")
    )
    app.dependency_overrides[get_weather_service] = lambda: service
    headers = await terminal_headers(terminal_api, "weather-no-published-install")

    try:
        response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    finally:
        app.dependency_overrides.pop(get_weather_service, None)
        if previous_id is not None:
            db_session.add(CurrentPublishedVersion(published_version_id=previous_id))
        await db_session.commit()

    assert response.status_code == 200
    assert response.json() == UNAVAILABLE_WEATHER_BODY
    assert service.addresses == []


@pytest.mark.asyncio
async def test_terminal_weather_blank_published_address_does_not_call_service(
    terminal_api: AsyncClient,
    db_session: AsyncSession,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    published_version, _, _ = published_terminal_config
    published_version.public_payload["hotel"]["address"] = "   "
    await db_session.commit()
    service = FakeWeatherService(
        WeatherSnapshot("南阳", "多云", 10.0, "2026-08-14T03:20:00Z")
    )
    app.dependency_overrides[get_weather_service] = lambda: service
    headers = await terminal_headers(terminal_api, "weather-blank-address-install")

    try:
        response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    finally:
        app.dependency_overrides.pop(get_weather_service, None)

    assert response.status_code == 200
    assert response.json() == UNAVAILABLE_WEATHER_BODY
    assert service.addresses == []


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "provider",
    [FailingGeocodeProvider(), UnavailableGeocodeProvider()],
    ids=["provider-error", "geocode-unavailable"],
)
async def test_terminal_weather_returns_unavailable_for_geocoding_failure(
    terminal_api: AsyncClient,
    caplog: pytest.LogCaptureFixture,
    provider: FailingGeocodeProvider | UnavailableGeocodeProvider,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    service = WeatherService(provider)
    app.dependency_overrides[get_weather_service] = lambda: service
    headers = await terminal_headers(terminal_api, "weather-geocode-failure-install")
    caplog.set_level(logging.WARNING, logger="iptv_api.services.weather")

    try:
        response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    finally:
        app.dependency_overrides.pop(get_weather_service, None)

    assert response.status_code == 200
    assert response.json() == UNAVAILABLE_WEATHER_BODY
    if isinstance(provider, FailingGeocodeProvider):
        assert "Weather geocoding failed" in caplog.messages


@pytest.mark.asyncio
async def test_terminal_weather_uses_current_published_address_not_draft(
    terminal_api: AsyncClient,
    db_session: AsyncSession,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    published_version, _, _ = published_terminal_config
    published_version.public_payload["hotel"]["address"] = "河南省南阳市卧龙区"
    draft = await db_session.scalar(select(DraftHotel).order_by(DraftHotel.created_at))
    assert draft is not None
    previous_draft_address = draft.address
    draft.address = "草稿地址不得用于天气查询"
    await db_session.commit()
    service = FakeWeatherService(
        WeatherSnapshot("南阳", "多云", 10.0, "2026-08-14T03:20:00Z")
    )
    app.dependency_overrides[get_weather_service] = lambda: service
    headers = await terminal_headers(terminal_api, "weather-published-over-draft-install")

    try:
        response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    finally:
        app.dependency_overrides.pop(get_weather_service, None)
        draft.address = previous_draft_address
        await db_session.commit()

    assert response.status_code == 200
    assert service.addresses == ["河南省南阳市卧龙区"]


@pytest.mark.asyncio
async def test_terminal_weather_does_not_mask_unexpected_service_failures(
    terminal_api: AsyncClient,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    app.dependency_overrides[get_weather_service] = lambda: FakeWeatherService(
        None, RuntimeError("unexpected test failure")
    )
    headers = await terminal_headers(terminal_api, "weather-unexpected-failure-install")

    try:
        with pytest.raises(RuntimeError, match="unexpected test failure"):
            await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    finally:
        app.dependency_overrides.pop(get_weather_service, None)


@pytest.mark.asyncio
async def test_config_projects_only_public_fields_and_supports_etag_cache(
    terminal_api: AsyncClient,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    version, _, asset = published_terminal_config
    headers = await terminal_headers(terminal_api, "config-install")

    response = await terminal_api.get("/api/v1/terminal/config", headers=headers)

    assert response.status_code == 200
    assert response.headers["etag"] == f'W/"iptv-config-{version.version}"'
    payload = response.json()
    assert payload["version"] == version.version
    assert payload["hotel"]["logo_url"] == (
        f"http://hotel.local:8080/api/v1/terminal/assets/{asset.storage_key}"
    )
    assert payload["hotel"]["gallery_urls"] == [payload["hotel"]["logo_url"]]
    assert payload["channels"][0]["rtsp_url"] == (
        "rtsp://hotel.local:8554/live/cctv1"
    )
    assert payload["channels"][0]["preferred_protocol"] == "hls"
    assert payload["channels"][0]["hls_url"] == (
        "http://hotel.local:8080/live-hls/live/cctv1/index.m3u8"
    )
    assert payload["channels"][0]["logo_url"] == payload["hotel"]["logo_url"]
    assert payload["announcements"][0]["title"] == "停水通知"
    assert payload["vod"][0]["cover_url"] == payload["hotel"]["logo_url"]
    assert payload["vod"][0]["episodes"][0]["media_url"].startswith(
        "http://hotel.local:8080/vod-media/"
    )
    assert "storage_key" not in payload["vod"][0]["episodes"][0]
    assert "server_time" in payload
    serialized = json.dumps(payload, ensure_ascii=False)
    assert "source_url" not in serialized
    assert "source_password" not in serialized
    assert "must-not-leak" not in serialized
    assert "private_source_payload" not in serialized

    cached = await terminal_api.get(
        "/api/v1/terminal/config",
        headers={**headers, "If-None-Match": response.headers["etag"]},
    )
    assert cached.status_code == 304
    assert cached.content == b""
    assert cached.headers["etag"] == response.headers["etag"]

    current = await terminal_api.get("/api/v1/terminal/version", headers=headers)
    assert current.status_code == 200
    assert current.json() == {
        "version": version.version,
        "etag": f'W/"iptv-config-{version.version}"',
    }


@pytest.mark.asyncio
async def test_terminal_projection_treats_legacy_payload_without_vod_as_empty(
    db_session: AsyncSession,
) -> None:
    version = PublishedVersion(
        public_payload={"hotel": None, "channels": [], "announcements": []},
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(version)
    await db_session.flush()

    payload = await terminal_config.project_terminal_configuration(
        db_session,
        version,
        api_base_url="http://hotel.local:8080",
        request_host="hotel.local",
        settings=Settings(),
    )

    assert payload["vod"] == []
    await db_session.rollback()


@pytest.mark.asyncio
async def test_terminal_token_is_bound_to_device(
    terminal_api: AsyncClient,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    first = await terminal_headers(terminal_api, "bound-install-1")
    second = await terminal_headers(terminal_api, "bound-install-2")

    mismatch = await terminal_api.get(
        "/api/v1/terminal/config",
        headers={
            "Authorization": first["Authorization"],
            "X-Device-Id": second["X-Device-Id"],
        },
    )
    missing = await terminal_api.get("/api/v1/terminal/config")

    assert mismatch.status_code == 401
    assert missing.status_code == 401


@pytest.mark.asyncio
async def test_unknown_terminal_can_be_distinguished_for_re_registration(
    terminal_api: AsyncClient,
) -> None:
    response = await terminal_api.get(
        "/api/v1/terminal/config",
        headers={
            "Authorization": "Bearer stale-token",
            "X-Device-Id": str(uuid4()),
        },
    )

    assert response.status_code == 404
    assert response.json()["detail"]["code"] == "terminal_not_registered"


@pytest.mark.asyncio
async def test_no_current_configuration_returns_retryable_status(
    terminal_api: AsyncClient, db_session: AsyncSession
) -> None:
    pointer = await db_session.scalar(select(CurrentPublishedVersion))
    previous_id = pointer.published_version_id if pointer is not None else None
    await db_session.execute(delete(CurrentPublishedVersion))
    await db_session.commit()
    headers = await terminal_headers(terminal_api, "empty-config-install")
    try:
        response = await terminal_api.get("/api/v1/terminal/config", headers=headers)
        version = await terminal_api.get("/api/v1/terminal/version", headers=headers)
    finally:
        if previous_id is not None:
            db_session.add(CurrentPublishedVersion(published_version_id=previous_id))
            await db_session.commit()

    assert response.status_code == 503
    assert response.headers["retry-after"] == "5"
    assert response.json()["detail"] == {
        "code": "configuration_not_published",
        "message": "暂无已发布配置，请稍后重试",
        "retryable": True,
    }
    assert version.status_code == 503


@pytest.mark.asyncio
async def test_heartbeat_persists_terminal_runtime_fields(
    terminal_api: AsyncClient,
    db_session: AsyncSession,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    version, channel, _ = published_terminal_config
    headers = await terminal_headers(terminal_api, "heartbeat-install")
    before = datetime.now(UTC)

    response = await terminal_api.post(
        "/api/v1/terminal/heartbeat",
        headers={**headers, "X-Forwarded-For": "10.20.30.41, 172.18.0.1"},
        json={
            "android_version": "Android 12",
            "app_version": "1.2.3",
            "current_channel_id": str(channel.id),
            "configuration_version": version.version,
        },
    )

    assert response.status_code == 200
    assert response.json()["status"] == "ok"
    terminal = await db_session.get(Terminal, UUID(headers["X-Device-Id"]))
    assert terminal is not None
    await db_session.refresh(terminal)
    assert terminal.ip_address == "10.20.30.41"
    assert terminal.android_version == "Android 12"
    assert terminal.app_version == "1.2.3"
    assert terminal.current_channel_id == channel.id
    assert terminal.configuration_version == version.version
    assert terminal.last_seen_at is not None and terminal.last_seen_at >= before


@pytest.mark.asyncio
async def test_playback_diagnostic_is_validated_and_persisted(
    terminal_api: AsyncClient,
    db_session: AsyncSession,
) -> None:
    headers = await terminal_headers(terminal_api, "diagnostic-install")
    session_id = uuid4()
    channel_id = uuid4()

    response = await terminal_api.post(
        "/api/v1/terminal/playback-diagnostics",
        headers=headers,
        json={
            "session_id": str(session_id),
            "event": "dropped_frames",
            "captured_at": "2026-08-21T08:15:30Z",
            "channel": {
                "id": str(channel_id),
                "number": 3,
                "name": "CCTV-3 综艺",
            },
            "device": {
                "manufacturer": "Example",
                "model": "Legacy Box",
                "hardware": "legacy-hw",
                "board": "legacy-board",
                "cpu_abi": "armeabi-v7a",
                "api_level": 19,
            },
            "video": {
                "decoder_name": "OMX.vendor.h264.decoder",
                "decoder_kind": "hardware",
                "codec": "video/avc",
                "width": 1920,
                "height": 1080,
                "frame_rate": 25.0,
            },
            "metrics": {
                "startup_ms": 2450,
                "rebuffer_count": 2,
                "rebuffer_ms": 1700,
                "dropped_frames": 48,
                "audio_underruns": 1,
                "received_bytes": 16777216,
                "buffered_duration_ms": 950,
            },
            "protocol": "hls",
            "media_path": "/live-hls/live/cctv3/index.m3u8",
            "fallback_state": "primary",
            "generation": 4,
            "audio_codec": "audio/mp4a-latm",
            "audio_decoder": "c2.android.aac.decoder",
        },
    )

    assert response.status_code == 202
    log_id = UUID(response.json()["log_id"])
    row = await db_session.get(AuditLog, log_id)
    assert row is not None
    assert row.terminal_id == UUID(headers["X-Device-Id"])
    assert row.channel_id is None
    assert row.action == "terminal.playback_diagnostic"
    assert row.level == "warning"
    assert row.details["session_id"] == str(session_id)
    assert row.details["channel"]["id"] == str(channel_id)
    assert row.details["video"]["decoder_name"] == "OMX.vendor.h264.decoder"
    assert row.details["metrics"]["dropped_frames"] == 48
    assert row.details["protocol"] == "hls"
    assert row.details["media_path"] == "/live-hls/live/cctv3/index.m3u8"
    assert row.details["generation"] == 4


@pytest.mark.asyncio
async def test_playback_diagnostic_rejects_invalid_or_unauthorized_payload(
    terminal_api: AsyncClient,
) -> None:
    payload = {
        "session_id": str(uuid4()),
        "event": "sample",
        "captured_at": "2026-08-21T08:15:30Z",
        "channel": {"id": str(uuid4()), "number": 1, "name": "CCTV-1"},
        "device": {
            "manufacturer": "Example",
            "model": "Legacy Box",
            "hardware": "legacy-hw",
            "board": "legacy-board",
            "cpu_abi": "armeabi-v7a",
            "api_level": 19,
        },
        "video": {
            "decoder_name": None,
            "decoder_kind": "unknown",
            "codec": None,
            "width": None,
            "height": None,
            "frame_rate": None,
        },
        "metrics": {
            "startup_ms": None,
            "rebuffer_count": 0,
            "rebuffer_ms": 0,
            "dropped_frames": -1,
            "audio_underruns": 0,
            "received_bytes": 0,
            "buffered_duration_ms": 0,
        },
    }

    unauthorized = await terminal_api.post(
        "/api/v1/terminal/playback-diagnostics", json=payload
    )
    headers = await terminal_headers(terminal_api, "invalid-diagnostic-install")
    invalid = await terminal_api.post(
        "/api/v1/terminal/playback-diagnostics", headers=headers, json=payload
    )

    assert unauthorized.status_code == 401
    assert invalid.status_code == 422


@pytest.mark.asyncio
async def test_playback_diagnostic_rate_limits_each_terminal(
    terminal_api: AsyncClient,
) -> None:
    headers = await terminal_headers(terminal_api, "rate-limited-diagnostic-install")

    responses = [
        await terminal_api.post(
            "/api/v1/terminal/playback-diagnostics",
            headers=headers,
            json=playback_diagnostic_payload(),
        )
        for _ in range(31)
    ]

    assert all(response.status_code == 202 for response in responses[:30])
    assert responses[30].status_code == 429


@pytest.mark.asyncio
async def test_playback_diagnostic_removes_only_expired_diagnostic_logs(
    terminal_api: AsyncClient,
    db_session: AsyncSession,
) -> None:
    headers = await terminal_headers(terminal_api, "diagnostic-retention-install")
    terminal_id = UUID(headers["X-Device-Id"])
    expired_diagnostic = AuditLog(
        terminal_id=terminal_id,
        action="terminal.playback_diagnostic",
        details={},
        created_at=datetime.now(UTC) - timedelta(days=8),
    )
    expired_other = AuditLog(
        terminal_id=terminal_id,
        action="terminal.heartbeat",
        details={},
        created_at=datetime.now(UTC) - timedelta(days=8),
    )
    db_session.add_all([expired_diagnostic, expired_other])
    await db_session.commit()

    response = await terminal_api.post(
        "/api/v1/terminal/playback-diagnostics",
        headers=headers,
        json=playback_diagnostic_payload(),
    )

    assert response.status_code == 202
    assert await db_session.get(AuditLog, expired_diagnostic.id) is None
    assert await db_session.get(AuditLog, expired_other.id) is not None


@pytest.mark.asyncio
async def test_heartbeat_rejects_channel_outside_current_configuration(
    terminal_api: AsyncClient,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    version, _, _ = published_terminal_config
    headers = await terminal_headers(terminal_api, "invalid-channel-install")

    response = await terminal_api.post(
        "/api/v1/terminal/heartbeat",
        headers=headers,
        json={
            "android_version": "Android 12",
            "app_version": "1.2.3",
            "current_channel_id": str(uuid4()),
            "configuration_version": version.version,
        },
    )

    assert response.status_code == 422


@pytest.mark.asyncio
async def test_heartbeat_validates_channel_against_reported_published_version(
    terminal_api: AsyncClient,
    db_session: AsyncSession,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    current, _, _ = published_terminal_config
    old_channel_id = uuid4()
    old = PublishedVersion(
        public_payload={
            "hotel": {},
            "channels": [{"id": str(old_channel_id), "media_path": "/live/old"}],
            "announcements": [],
        },
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(old)
    await db_session.commit()
    headers = await terminal_headers(terminal_api, "old-version-heartbeat")

    accepted = await terminal_api.post(
        "/api/v1/terminal/heartbeat",
        headers=headers,
        json={
            "android_version": "Android 12",
            "app_version": "1.2.3",
            "current_channel_id": str(old_channel_id),
            "configuration_version": old.version,
        },
    )
    unknown_version = await terminal_api.post(
        "/api/v1/terminal/heartbeat",
        headers=headers,
        json={
            "android_version": "Android 12",
            "app_version": "1.2.3",
            "current_channel_id": str(old_channel_id),
            "configuration_version": current.version + old.version + 1000,
        },
    )

    assert accepted.status_code == 200
    assert unknown_version.status_code == 422


@pytest.mark.asyncio
async def test_concurrent_registration_integrity_conflict_returns_stable_device_id(
    monkeypatch,
) -> None:
    installation_id = f"concurrent-{uuid4()}"
    engine = create_async_engine(Settings().database_url)
    factory = async_sessionmaker(engine, expire_on_commit=False)
    first_selected = asyncio.Event()
    allow_first_insert = asyncio.Event()
    original_scalar = AsyncSession.scalar

    async def synchronized_scalar(self, statement, *args, **kwargs):
        result = await original_scalar(self, statement, *args, **kwargs)
        if result is None and "terminals.installation_id" in str(statement):
            if not first_selected.is_set():
                first_selected.set()
                await allow_first_insert.wait()
            else:
                allow_first_insert.set()
        return result

    monkeypatch.setattr(AsyncSession, "scalar", synchronized_scalar)
    try:
        async with factory() as first_session, factory() as second_session:
            first_task = asyncio.create_task(
                terminal_config.register_terminal(
                    first_session,
                    installation_id=installation_id,
                    app_version="1.0.0",
                    ip_address="10.0.0.1",
                )
            )
            await first_selected.wait()
            second_task = asyncio.create_task(
                terminal_config.register_terminal(
                    second_session,
                    installation_id=installation_id,
                    app_version="1.0.1",
                    ip_address="10.0.0.2",
                )
            )
            first_result, second_result = await asyncio.gather(first_task, second_task)
    finally:
        monkeypatch.undo()
        async with factory() as cleanup:
            await cleanup.execute(
                delete(Terminal).where(Terminal.installation_id == installation_id)
            )
            await cleanup.commit()
        await engine.dispose()

    assert first_result[0].id == second_result[0].id
    assert sum(token is not None for _, token in (first_result, second_result)) == 1


@pytest.mark.asyncio
async def test_terminal_channel_fk_migration_round_trip() -> None:
    database_name = f"iptv_terminal_fk_{uuid4().hex}"
    database_url = _database_url(database_name)
    admin_connection = await asyncpg.connect(_database_url("postgres", asyncpg=True))
    connection = None
    try:
        await admin_connection.execute(f'CREATE DATABASE "{database_name}"')
        _run_alembic(database_url, "upgrade", "head")
        _run_alembic(database_url, "upgrade", "head")
        connection = await asyncpg.connect(_database_url(database_name, asyncpg=True))
        constraints = await connection.fetch(
            "SELECT conname FROM pg_constraint "
            "WHERE conrelid = 'terminals'::regclass AND contype = 'f'"
        )
        assert all("current_channel_id" not in row["conname"] for row in constraints)
        assert await connection.fetchval(
            "SELECT format_type(atttypid, atttypmod) FROM pg_attribute "
            "WHERE attrelid = 'terminals'::regclass "
            "AND attname = 'current_channel_id'"
        ) == "uuid"
        assert await connection.fetchval(
            "SELECT EXISTS (SELECT 1 FROM pg_indexes "
            "WHERE tablename = 'terminals' "
            "AND indexname = 'ix_terminals_current_channel_id')"
        ) is True
        terminal_id = uuid4()
        old_published_channel_id = uuid4()
        await connection.execute(
            "INSERT INTO terminals "
            "(id, installation_id, token_hash, current_channel_id) VALUES ($1, $2, $3, $4)",
            terminal_id,
            "migration-old-published-channel",
            "hash",
            old_published_channel_id,
        )
        await connection.close()
        connection = None

        _run_alembic(database_url, "downgrade", "0004_admin_sessions")
        connection = await asyncpg.connect(_database_url(database_name, asyncpg=True))
        assert await connection.fetchval(
            "SELECT current_channel_id FROM terminals WHERE id = $1", terminal_id
        ) == old_published_channel_id
        downgraded_fk = await connection.fetchrow(
            "SELECT convalidated FROM pg_constraint "
            "WHERE conrelid = 'terminals'::regclass "
            "AND conname = 'terminals_current_channel_id_fkey'"
        )
        assert downgraded_fk is not None
        assert downgraded_fk["convalidated"] is False
        await connection.close()
        connection = None
        _run_alembic(database_url, "upgrade", "head")
    finally:
        if connection is not None:
            await connection.close()
        await admin_connection.execute(
            "SELECT pg_terminate_backend(pid) FROM pg_stat_activity "
            "WHERE datname = $1 AND pid <> pg_backend_pid()",
            database_name,
        )
        await admin_connection.execute(f'DROP DATABASE IF EXISTS "{database_name}"')
        await admin_connection.close()


def _database_url(database_name: str, *, asyncpg: bool = False) -> str:
    driver = "postgresql://" if asyncpg else "postgresql+asyncpg://"
    return driver + Settings().database_url.split("://", maxsplit=1)[1].rsplit(
        "/", maxsplit=1
    )[0] + f"/{database_name}"


def _run_alembic(database_url: str, *arguments: str) -> None:
    environment = os.environ | {
        "DATABASE_URL": database_url,
        "ADMIN_BOOTSTRAP_PASSWORD": "terminal-migration-test-password",
    }
    result = subprocess.run(
        ["alembic", *arguments],
        cwd=Path(__file__).resolve().parents[1],
        env=environment,
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stdout + result.stderr


def test_terminal_status_marks_heartbeat_older_than_90_seconds_offline() -> None:
    now = datetime.now(UTC)
    terminal = Terminal(
        installation_id="status-install",
        token_hash="hash",
        last_seen_at=now - timedelta(seconds=91),
    )

    assert terminal_config.terminal_status(terminal, now=now)["online"] is False
    terminal.last_seen_at = now - timedelta(seconds=90)
    assert terminal_config.terminal_status(terminal, now=now)["online"] is True


class FakeWsSession:
    def __init__(self, terminal: Terminal | None) -> None:
        self.terminal = terminal

    async def get(self, model, device_id):
        assert model is Terminal
        if self.terminal is None or self.terminal.id != device_id:
            return None
        return self.terminal

    async def __aenter__(self):
        return self

    async def __aexit__(self, exc_type, exc, traceback) -> None:
        return None


class FakeWsSessionFactory:
    def __init__(self, terminal: Terminal | None) -> None:
        self.terminal = terminal

    def __call__(self) -> FakeWsSession:
        return FakeWsSession(self.terminal)


@asynccontextmanager
async def noop_lifespan(_):
    yield


def test_terminal_websocket_authenticates_broadcasts_and_cleans_up(
    monkeypatch,
) -> None:
    device_id = uuid4()
    raw_token = "terminal-websocket-token"
    terminal = Terminal(
        id=device_id,
        installation_id="websocket-install",
        token_hash=terminal_config.hash_terminal_token(raw_token),
    )
    hub = WsHub(receive_timeout_seconds=1)
    monkeypatch.setattr(app.state, "ws_hub", hub, raising=False)
    monkeypatch.setattr(
        "iptv_api.routes.terminal.session_factory",
        FakeWsSessionFactory(terminal),
    )
    monkeypatch.setattr(app.router, "lifespan_context", noop_lifespan)

    with TestClient(app) as client:
        with client.websocket_connect(
            f"/ws/terminal?device_id={device_id}&token={raw_token}"
        ) as websocket:
            assert hub.connection_count == 1
            websocket.send_json({"type": "ping"})
            assert websocket.receive_json() == {"type": "pong"}
            client.portal.call(
                hub.broadcast,
                {
                    "type": "config_published",
                    "version": 27,
                    "source_url": "rtsp://must-not-leak",
                },
            )
            assert websocket.receive_json() == {
                "type": "config_published",
                "version": 27,
            }
        assert hub.connection_count == 0


def test_terminal_websocket_rejects_token_for_another_device(monkeypatch) -> None:
    terminal = Terminal(
        id=uuid4(),
        installation_id="wrong-device-install",
        token_hash=terminal_config.hash_terminal_token("right-token"),
    )
    monkeypatch.setattr(app.state, "ws_hub", WsHub(), raising=False)
    monkeypatch.setattr(
        "iptv_api.routes.terminal.session_factory",
        FakeWsSessionFactory(terminal),
    )
    monkeypatch.setattr(app.router, "lifespan_context", noop_lifespan)

    with TestClient(app) as client:
        with pytest.raises(Exception):
            with client.websocket_connect(
                f"/ws/terminal?device_id={uuid4()}&token=right-token"
            ):
                pass


@pytest.mark.asyncio
async def test_ws_hub_only_sends_public_publish_event_fields() -> None:
    class RecordingConnection:
        def __init__(self) -> None:
            self.events: list[dict] = []

        async def send_json(self, payload) -> None:
            self.events.append(dict(payload))

    connection = RecordingConnection()
    hub = WsHub()
    await hub.add(connection)

    await hub.broadcast(
        {
            "type": "config_published",
            "version": 3,
            "source_url": "rtsp://must-not-leak",
            "private_source_payload": {"password": "must-not-leak"},
        }
    )

    assert connection.events == [{"type": "config_published", "version": 3}]
