from datetime import UTC, datetime, timedelta
import json
import os
import subprocess
from uuid import uuid4

import asyncpg
import pytest
from sqlalchemy import select, update
from sqlalchemy.exc import DBAPIError, IntegrityError
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine

from iptv_api.config import Settings
from iptv_api.models import (
    CurrentPublishedVersion,
    DraftAnnouncement,
    DraftChannel,
    PublishedVersion,
    StreamRuntime,
)
from iptv_api.schemas import build_published_snapshot


@pytest.mark.asyncio
async def test_seed_contains_eight_expected_channels(db_session) -> None:
    channels = (
        await db_session.scalars(select(DraftChannel).order_by(DraftChannel.number))
    ).all()

    assert [item.number for item in channels] == [1, 2, 4, 5, 6, 7, 8, 13]
    assert [item.name for item in channels] == [
        "CCTV-1 综合",
        "CCTV-2 财经",
        "CCTV-4 中文国际",
        "CCTV-5 体育",
        "CCTV-5+ 体育赛事",
        "CCTV-6 电影",
        "CCTV-8 电视剧",
        "CCTV-13 新闻",
    ]
    assert [item.media_path for item in channels] == [
        "/live/cctv1",
        "/live/cctv2",
        "/live/cctv4",
        "/live/cctv5",
        "/live/cctv5plus",
        "/live/cctv6",
        "/live/cctv8",
        "/live/cctv13",
    ]
    assert all(item.source_url == "" and item.enabled is False for item in channels)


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
    await db_session.flush()

    snapshot = await db_session.run_sync(build_published_snapshot)

    public_payload = json.dumps(snapshot.public_payload)
    private_payload = json.dumps(snapshot.private_source_payload)
    assert "source_url" not in public_payload
    assert "private-cctv1" not in public_payload
    assert "encrypted-password" not in public_payload
    assert "private-cctv1" in private_payload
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
        cwd="/app",
        env=environment,
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stdout + result.stderr
