import base64
from datetime import UTC, datetime, timedelta
from io import BytesIO
import json
import os
from pathlib import Path
import subprocess
from uuid import uuid4

import asyncpg
import pytest
from httpx import ASGITransport, AsyncClient
from PIL import Image
from sqlalchemy import delete, select, update
from sqlalchemy.exc import DBAPIError, IntegrityError
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine

from iptv_api.config import Settings
from iptv_api.main import app
from iptv_api.models import (
    Admin,
    Asset,
    CurrentPublishedVersion,
    DraftAnnouncement,
    DraftChannel,
    DraftHotel,
    PublishedVersion,
    StreamRuntime,
)
from iptv_api.schemas import build_published_snapshot
from iptv_api.security import decrypt_source_secret


@pytest.fixture
async def admin_client(db_session):
    from argon2 import PasswordHasher

    admin = await db_session.scalar(select(Admin).where(Admin.username == "admin"))
    assert admin is not None
    admin.password_hash = PasswordHasher().hash("correct-password")
    admin.failed_login_count = 0
    admin.locked_until = None
    hotel = await db_session.scalar(select(DraftHotel).order_by(DraftHotel.created_at).limit(1))
    assert hotel is not None
    original_hotel = {
        "name": hotel.name,
        "welcome_message": hotel.welcome_message,
        "description": hotel.description,
        "phone": hotel.phone,
        "address": hotel.address,
        "logo_asset_id": hotel.logo_asset_id,
        "gallery_asset_ids": list(hotel.gallery_asset_ids),
    }
    channels = (await db_session.scalars(select(DraftChannel))).all()
    original_channels = {
        channel.id: {
            "number": channel.number,
            "name": channel.name,
            "slug": channel.slug,
            "logo_asset_id": channel.logo_asset_id,
            "sort_order": channel.sort_order,
            "enabled": channel.enabled,
            "source_type": channel.source_type,
            "source_url": channel.source_url,
            "source_username": channel.source_username,
            "source_password_encrypted": channel.source_password_encrypted,
            "source_headers_encrypted": dict(channel.source_headers_encrypted),
            "source_mode": channel.source_mode,
            "multicast_address": channel.multicast_address,
            "multicast_port": channel.multicast_port,
            "media_path": channel.media_path,
        }
        for channel in channels
    }
    original_announcement_ids = set(
        (await db_session.scalars(select(DraftAnnouncement.id))).all()
    )
    original_asset_ids = set((await db_session.scalars(select(Asset.id))).all())
    await db_session.commit()

    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        login = await client.post(
            "/api/v1/admin/auth/login",
            json={"username": "admin", "password": "correct-password"},
        )
        assert login.status_code == 200
        client.headers["X-CSRF-Token"] = login.json()["csrf_token"]
        yield client

    hotel = await db_session.get(DraftHotel, hotel.id)
    assert hotel is not None
    for key, value in original_hotel.items():
        setattr(hotel, key, value)
    for channel_id, values in original_channels.items():
        channel = await db_session.get(DraftChannel, channel_id)
        assert channel is not None
        for key, value in values.items():
            setattr(channel, key, value)
    created_announcements = (
        await db_session.scalars(
            select(DraftAnnouncement).where(
                DraftAnnouncement.id.not_in(original_announcement_ids)
            )
        )
    ).all()
    for item in created_announcements:
        await db_session.delete(item)
    created_assets = (
        await db_session.scalars(select(Asset).where(Asset.id.not_in(original_asset_ids)))
    ).all()
    for item in created_assets:
        await db_session.delete(item)
    await db_session.commit()


@pytest.mark.asyncio
async def test_draft_update_does_not_change_published_snapshot(
    admin_client, db_session
) -> None:
    version = PublishedVersion(
        public_payload={"hotel": {"welcome_message": "published message"}},
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(version)
    await db_session.commit()

    response = await admin_client.patch(
        "/api/v1/admin/draft/hotel", json={"welcome_message": "draft message"}
    )

    assert response.status_code == 200
    await db_session.refresh(version)
    assert version.public_payload["hotel"]["welcome_message"] == "published message"


@pytest.mark.asyncio
async def test_channel_source_secrets_are_encrypted_and_masked(
    admin_client, db_session
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None

    response = await admin_client.patch(
        f"/api/v1/admin/draft/channels/{channel.id}",
        json={
            "source_type": "hls",
            "source_url": "https://upstream.example/live.m3u8",
            "source_username": "source-user",
            "source_password": "source-password",
            "source_headers": {
                "Authorization": "Bearer source-token",
                "X-Api-Key": "private-key",
            },
        },
    )

    assert response.status_code == 200
    body = response.json()
    assert body["source_password"] == "********"
    assert body["source_headers"] == {
        "Authorization": "********",
        "X-Api-Key": "********",
    }
    await db_session.refresh(channel)
    assert channel.source_password_encrypted not in (None, "source-password")
    assert "source-token" not in json.dumps(channel.source_headers_encrypted)


@pytest.mark.asyncio
async def test_channel_persists_multicast_without_changing_unicast_secrets(
    admin_client, db_session
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    original_url = channel.source_url
    original_password = channel.source_password_encrypted
    original_headers = dict(channel.source_headers_encrypted)

    response = await admin_client.patch(
        f"/api/v1/admin/draft/channels/{channel.id}",
        json={
            "source_mode": "multicast",
            "multicast_address": "239.3.1.129",
            "multicast_port": 8008,
        },
    )

    assert response.status_code == 200
    assert response.json()["source_mode"] == "multicast"
    assert response.json()["multicast_address"] == "239.3.1.129"
    assert response.json()["multicast_port"] == 8008
    await db_session.refresh(channel)
    assert channel.source_url == original_url
    assert channel.source_password_encrypted == original_password
    assert channel.source_headers_encrypted == original_headers


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "payload",
    [
        {
            "source_mode": "multicast",
            "multicast_address": "192.168.1.10",
            "multicast_port": 8008,
        },
        {
            "source_mode": "multicast",
            "multicast_address": "239.3.1.129",
        },
    ],
)
async def test_channel_rejects_invalid_multicast_source(
    admin_client, db_session, payload
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv2")
    )
    assert channel is not None

    response = await admin_client.patch(
        f"/api/v1/admin/draft/channels/{channel.id}", json=payload
    )

    assert response.status_code == 422


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "payload",
    [
        {"number": 0},
        {"slug": "Upper_Case"},
        {"source_type": "rtsp", "source_url": "https://user:pass@example.test/live"},
    ],
)
async def test_channel_update_rejects_invalid_values_without_echoing_secrets(
    admin_client, db_session, payload
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv2")
    )
    assert channel is not None

    response = await admin_client.patch(
        f"/api/v1/admin/draft/channels/{channel.id}", json=payload
    )

    assert response.status_code == 422
    assert "user:pass" not in response.text
    assert "example.test" not in response.text


@pytest.mark.asyncio
async def test_channel_create_rejects_duplicate_number_and_slug(
    admin_client,
) -> None:
    response = await admin_client.post(
        "/api/v1/admin/draft/channels",
        json={
            "number": 1,
            "name": "duplicate",
            "slug": "cctv1",
            "source_type": "hls",
            "source_url": "",
        },
    )

    assert response.status_code == 409


@pytest.mark.asyncio
async def test_hotel_rejects_blank_name_and_welcome_message(admin_client) -> None:
    name = await admin_client.patch(
        "/api/v1/admin/draft/hotel", json={"name": "  "}
    )
    welcome = await admin_client.patch(
        "/api/v1/admin/draft/hotel", json={"welcome_message": ""}
    )

    assert name.status_code == 422
    assert welcome.status_code == 422


@pytest.mark.asyncio
async def test_announcement_crud_validates_time_window(admin_client) -> None:
    starts_at = datetime.now(UTC)
    invalid = await admin_client.post(
        "/api/v1/admin/draft/announcements",
        json={
            "title": "maintenance",
            "summary": "summary",
            "content": "content",
            "starts_at": starts_at.isoformat(),
            "ends_at": (starts_at - timedelta(minutes=1)).isoformat(),
        },
    )
    assert invalid.status_code == 422

    created = await admin_client.post(
        "/api/v1/admin/draft/announcements",
        json={
            "title": "maintenance",
            "summary": "summary",
            "content": "content",
            "starts_at": starts_at.isoformat(),
            "ends_at": (starts_at + timedelta(hours=1)).isoformat(),
        },
    )
    assert created.status_code == 201

    deleted = await admin_client.delete(
        f"/api/v1/admin/draft/announcements/{created.json()['id']}"
    )
    assert deleted.status_code == 204


PNG_1X1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk"
    "+A8AAQUBAScY42YAAAAASUVORK5CYII="
)


@pytest.mark.asyncio
async def test_asset_upload_decodes_image_and_serves_only_recorded_key(admin_client) -> None:
    uploaded = await admin_client.post(
        "/api/v1/admin/assets",
        files={"file": ("logo.png", PNG_1X1, "image/png")},
    )

    assert uploaded.status_code == 201
    body = uploaded.json()
    assert body["storage_key"].endswith(".png")
    served = await admin_client.get(f"/api/v1/admin/assets/content/{body['storage_key']}")
    assert served.status_code == 200
    assert served.content == PNG_1X1

    missing = await admin_client.get("/api/v1/admin/assets/content/not-recorded.png")
    traversal = await admin_client.get(
        "/api/v1/admin/assets/content/%2E%2E%2Fnot-recorded.png"
    )
    assert missing.status_code == 404
    assert traversal.status_code in (404, 422)


@pytest.mark.asyncio
async def test_asset_upload_rejects_spoofed_and_oversized_content(admin_client) -> None:
    spoofed = await admin_client.post(
        "/api/v1/admin/assets",
        files={"file": ("logo.png", b"not an image", "image/png")},
    )
    oversized = await admin_client.post(
        "/api/v1/admin/assets",
        files={"file": ("logo.png", b"0" * (8 * 1024 * 1024 + 1), "image/png")},
    )

    assert spoofed.status_code == 422
    assert oversized.status_code == 413


@pytest.mark.asyncio
async def test_asset_upload_accepts_jpeg_and_webp(admin_client) -> None:
    for image_format, content_type, extension in (
        ("JPEG", "image/jpeg", ".jpg"),
        ("WEBP", "image/webp", ".webp"),
    ):
        output = BytesIO()
        Image.new("RGB", (1, 1), "white").save(output, format=image_format)
        response = await admin_client.post(
            "/api/v1/admin/assets",
            files={"file": (f"logo{extension}", output.getvalue(), content_type)},
        )
        assert response.status_code == 201
        assert response.json()["storage_key"].endswith(extension)


@pytest.mark.asyncio
async def test_asset_upload_rejects_dimension_above_4096(admin_client) -> None:
    output = BytesIO()
    Image.new("1", (4097, 1)).save(output, format="PNG")

    response = await admin_client.post(
        "/api/v1/admin/assets",
        files={"file": ("too-wide.png", output.getvalue(), "image/png")},
    )

    assert response.status_code == 422


@pytest.mark.asyncio
async def test_seed_contains_normalized_cctv_channels(db_session) -> None:
    channels = (
        await db_session.scalars(select(DraftChannel).order_by(DraftChannel.number))
    ).all()

    assert [item.number for item in channels] == [*range(1, 11), 13, 55]
    assert [item.name for item in channels] == [
        "CCTV-1 综合",
        "CCTV-2 财经",
        "CCTV-3 综艺",
        "CCTV-4 中文国际",
        "CCTV-5 体育",
        "CCTV-6 电影",
        "CCTV-7 国防军事",
        "CCTV-8 电视剧",
        "CCTV-9 纪录",
        "CCTV-10 科教",
        "CCTV-13 新闻",
        "CCTV-5+ 体育赛事",
    ]
    assert [item.media_path for item in channels] == [
        *(f"/live/cctv{number}" for number in range(1, 11)),
        "/live/cctv13",
        "/live/cctv5plus",
    ]
    assert all(item.source_url == "" for item in channels)
    assert {item.slug for item in channels if item.enabled} == {
        f"cctv{number}" for number in range(1, 11)
    }


@pytest.mark.asyncio
async def test_snapshot_excludes_private_source_data(db_session) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    channel.enabled = True
    channel.source_type = "rtsp"
    channel.source_url = "rtsp://upstream.example/private-cctv1"
    channel.source_username = "private-user"
    channel.source_password_encrypted = "encrypted-password"
    channel.source_headers_encrypted = {"authorization": "encrypted-header"}
    channel.source_mode = "multicast"
    channel.multicast_address = "239.3.1.129"
    channel.multicast_port = 8008
    await db_session.flush()

    snapshot = await db_session.run_sync(build_published_snapshot)

    public_payload = json.dumps(snapshot.public_payload)
    private_payload = json.dumps(snapshot.private_source_payload)
    assert "source_url" not in public_payload
    assert "private-cctv1" not in public_payload
    assert "encrypted-password" not in public_payload
    assert "private-cctv1" not in private_payload
    private_channel = snapshot.private_source_payload["channels"][0]
    assert private_channel["source_mode"] == "multicast"
    assert private_channel["multicast_address"] == "239.3.1.129"
    assert private_channel["multicast_port"] == 8008
    assert decrypt_source_secret(private_channel["source_url_encrypted"]) == (
        "rtsp://upstream.example/private-cctv1"
    )
    assert "encrypted-password" in private_payload


@pytest.mark.asyncio
async def test_database_rejects_source_url_with_wrong_scheme(db_session) -> None:
    channel = DraftChannel(
        number=99,
        name="测试频道",
        slug="test-channel",
        source_type="rtsp",
        source_url="https://upstream.example/channel.m3u8",
        media_path="/live/test-channel",
    )
    db_session.add(channel)

    with pytest.raises(IntegrityError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_database_rejects_announcement_without_a_time_window(db_session) -> None:
    starts_at = datetime.now(UTC)
    announcement = DraftAnnouncement(
        title="测试公告",
        summary="测试摘要",
        content="测试正文",
        starts_at=starts_at,
        ends_at=starts_at - timedelta(minutes=1),
    )
    db_session.add(announcement)

    with pytest.raises(IntegrityError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_stream_runtime_accepts_only_declared_states(db_session) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    db_session.add(StreamRuntime(channel_id=channel.id, state="unknown"))

    with pytest.raises(IntegrityError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_published_versions_receive_monotonically_increasing_numbers(db_session) -> None:
    first = PublishedVersion(
        public_payload={"channels": []},
        private_source_payload_encrypted={"channels": []},
    )
    second = PublishedVersion(
        public_payload={"channels": []},
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add_all([first, second])

    await db_session.flush()

    assert first.version >= 1
    assert second.version == first.version + 1


@pytest.mark.asyncio
async def test_published_version_rejects_explicit_version(db_session) -> None:
    db_session.add(
        PublishedVersion(
            version=999,
            public_payload={"channels": []},
            private_source_payload_encrypted={"channels": []},
        )
    )

    with pytest.raises(DBAPIError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_published_version_cannot_be_updated(db_session) -> None:
    version = PublishedVersion(
        public_payload={"channels": []},
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(version)
    await db_session.flush()
    version.public_payload = {"channels": [{"number": 1}]}

    with pytest.raises(DBAPIError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_published_version_cannot_be_deleted(db_session) -> None:
    version = PublishedVersion(
        public_payload={"channels": []},
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(version)
    await db_session.flush()
    await db_session.delete(version)

    with pytest.raises(DBAPIError):
        await db_session.flush()


@pytest.mark.asyncio
async def test_current_version_pointer_promotes_atomically_without_mutating_snapshot(
    db_session,
) -> None:
    await db_session.execute(delete(CurrentPublishedVersion))

    first = PublishedVersion(
        public_payload={"hotel": {"welcome_message": "版本一"}},
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(first)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=first.id))
    await db_session.flush()

    second = PublishedVersion(
        public_payload={"hotel": {"welcome_message": "版本二"}},
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(second)
    await db_session.flush()
    await db_session.execute(
        update(CurrentPublishedVersion)
        .where(CurrentPublishedVersion.singleton.is_(True))
        .values(published_version_id=second.id)
    )
    await db_session.flush()

    current = await db_session.scalar(
        select(CurrentPublishedVersion).where(CurrentPublishedVersion.singleton.is_(True))
    )
    first_after_promotion = await db_session.get(PublishedVersion, first.id)
    assert current is not None
    assert current.published_version_id == second.id
    assert first_after_promotion is not None
    assert first_after_promotion.public_payload == {
        "hotel": {"welcome_message": "版本一"}
    }
    assert (
        await db_session.scalars(select(CurrentPublishedVersion.published_version_id))
    ).all() == [second.id]


@pytest.mark.asyncio
async def test_published_version_migration_round_trip_preserves_current_pointer() -> None:
    database_name = f"iptv_roundtrip_{uuid4().hex}"
    database_url = _database_url(database_name)
    admin_connection = await asyncpg.connect(_database_url("postgres", asyncpg=True))
    engine = None
    try:
        await admin_connection.execute(f'CREATE DATABASE "{database_name}"')
        _run_alembic(database_url, "upgrade", "head")

        engine = create_async_engine(database_url)
        session_factory = async_sessionmaker(engine, expire_on_commit=False)
        async with session_factory() as session:
            first = PublishedVersion(
                public_payload={"hotel": {"welcome_message": "版本一"}},
                private_source_payload_encrypted={"channels": []},
            )
            second = PublishedVersion(
                public_payload={"hotel": {"welcome_message": "版本二"}},
                private_source_payload_encrypted={"channels": []},
            )
            session.add_all([first, second])
            await session.flush()
            session.add(CurrentPublishedVersion(published_version_id=second.id))
            await session.commit()
            first_id, second_id = first.id, second.id

        await engine.dispose()
        engine = None
        _run_alembic(database_url, "downgrade", "0002_harden_published_versions")

        round_trip_connection = await asyncpg.connect(_database_url(database_name, asyncpg=True))
        try:
            current_id = await round_trip_connection.fetchval(
                "SELECT id FROM published_versions WHERE is_current"
            )
            assert current_id == second_id
            current_count = await round_trip_connection.fetchval(
                "SELECT count(*) FROM published_versions WHERE is_current"
            )
            assert current_count == 1
        finally:
            await round_trip_connection.close()

        _run_alembic(database_url, "upgrade", "head")
        round_trip_connection = await asyncpg.connect(_database_url(database_name, asyncpg=True))
        try:
            pointer_id = await round_trip_connection.fetchval(
                "SELECT published_version_id FROM current_published_version"
            )
            assert pointer_id == second_id
            with pytest.raises(asyncpg.PostgresError):
                await round_trip_connection.execute(
                    "UPDATE published_versions SET public_payload = '{}'::jsonb WHERE id = $1",
                    first_id,
                )
            with pytest.raises(asyncpg.PostgresError):
                await round_trip_connection.execute(
                    "DELETE FROM published_versions WHERE id = $1", first_id
                )
        finally:
            await round_trip_connection.close()
    finally:
        if engine is not None:
            await engine.dispose()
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
        "ADMIN_BOOTSTRAP_PASSWORD": "round-trip-test-bootstrap-password",
    }
    result = subprocess.run(
        ["alembic", *arguments],
        cwd=Path(__file__).resolve().parents[1],
        env=environment,
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stdout + result.stderr
