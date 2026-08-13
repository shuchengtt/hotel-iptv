import json
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

import pytest
import pytest_asyncio
from fastapi.testclient import TestClient
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import get_db_session
from iptv_api.main import app
from iptv_api.models import (
    Asset,
    CurrentPublishedVersion,
    DraftChannel,
    PublishedVersion,
    Terminal,
)
from iptv_api.services import terminal_config
from iptv_api.services.ws_hub import WsHub


@pytest_asyncio.fixture
async def terminal_api(db_session: AsyncSession) -> AsyncIterator[AsyncClient]:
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
    await db_session.execute(delete(Terminal))
    await db_session.commit()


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


@pytest.mark.asyncio
async def test_config_projects_only_public_fields_and_supports_etag_cache(
    terminal_api: AsyncClient,
    published_terminal_config: tuple[PublishedVersion, DraftChannel, Asset],
) -> None:
    version, _, asset = published_terminal_config
    headers = await terminal_headers(terminal_api, "config-install")

    response = await terminal_api.get("/api/v1/terminal/config", headers=headers)

    assert response.status_code == 200
    assert response.headers["etag"] == f'"iptv-config-{version.version}"'
    payload = response.json()
    assert payload["version"] == version.version
    assert payload["hotel"]["logo_url"] == (
        f"http://hotel.local:8080/api/v1/terminal/assets/{asset.storage_key}"
    )
    assert payload["hotel"]["gallery_urls"] == [payload["hotel"]["logo_url"]]
    assert payload["channels"][0]["rtsp_url"] == (
        "rtsp://hotel.local:8554/live/cctv1"
    )
    assert payload["channels"][0]["logo_url"] == payload["hotel"]["logo_url"]
    assert payload["announcements"][0]["title"] == "停水通知"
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
        "etag": f'"iptv-config-{version.version}"',
    }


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
