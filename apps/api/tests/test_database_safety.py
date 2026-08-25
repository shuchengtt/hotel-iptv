import os
import subprocess
from pathlib import Path
from uuid import uuid4

import asyncpg
import pytest
from sqlalchemy import text

from conftest import require_test_database
from iptv_api.config import Settings


def test_require_test_database_accepts_explicit_test_database() -> None:
    require_test_database("postgresql+asyncpg://iptv:secret@db:5432/iptv_test")


def test_require_test_database_rejects_non_test_database() -> None:
    for database_name in ("iptv", "latest", "contest"):
        with pytest.raises(pytest.UsageError, match="test database"):
            require_test_database(
                f"postgresql+asyncpg://iptv:secret@db:5432/{database_name}"
            )


@pytest.mark.asyncio
async def test_stream_runtime_health_migration_columns_exist(db_session) -> None:
    rows = await db_session.execute(
        text(
            "SELECT column_name FROM information_schema.columns "
            "WHERE table_name = 'stream_runtimes'"
        )
    )
    columns = {row[0] for row in rows}

    assert {
        "processing_profile",
        "input_video_codec",
        "input_audio_codec",
        "output_video_codec",
        "output_audio_codec",
        "width",
        "height",
        "frame_rate",
        "bitrate_bps",
        "gop_seconds",
        "av_offset_ms",
        "hls_ready",
        "recent_log",
    } <= columns


@pytest.mark.asyncio
async def test_stream_runtime_processing_profile_constraint(db_session) -> None:
    constraints = await db_session.execute(
        text(
            "SELECT pg_get_constraintdef(oid) FROM pg_constraint "
            "WHERE conname = 'ck_stream_runtimes_processing_profile'"
        )
    )
    definition = constraints.scalar_one()

    assert "copy" in definition
    assert "audio_transcode" in definition
    assert "audio_resync" in definition


@pytest.mark.asyncio
async def test_cctv_scope_migration_preserves_sources_and_published_pointer() -> None:
    database_name = f"iptv_cctv_scope_{uuid4().hex}"
    database_url = _database_url(database_name)
    admin = await asyncpg.connect(_database_url("postgres", asyncpg=True))
    connection = None
    try:
        await admin.execute(f'CREATE DATABASE "{database_name}"')
        _run_alembic(database_url, "upgrade", "0010_live_stream_health")
        connection = await asyncpg.connect(_database_url(database_name, asyncpg=True))
        await connection.execute("DELETE FROM draft_channels")
        seeded = []
        numbers = [91, 2, 30, 4, 50, 6, 70, 8, 90, 10]
        for index in range(1, 11):
            seeded.append((uuid4(), numbers[index - 1], f"cctv{index}"))
        seeded.extend([
            (uuid4(), 5, "cctv5plus"),
            (uuid4(), 1, "cctv11"),
            (uuid4(), 55, "hunan-satellite"),
        ])
        for row_id, number, slug in seeded:
            await connection.execute(
                "INSERT INTO draft_channels "
                "(id, number, name, slug, sort_order, enabled, source_type, source_url, media_path) "
                "VALUES ($1, $2, $3, $4, $5, true, 'rtsp', $6, $7)",
                row_id,
                number,
                slug,
                slug,
                100 - number,
                f"rtsp://source.local/{slug}",
                f"/live/{slug}",
            )
        published_id = await connection.fetchval(
            "INSERT INTO published_versions (id, public_payload, private_source_payload_encrypted) "
            "VALUES ($1, '{}'::jsonb, '{}'::jsonb) RETURNING id",
            uuid4(),
        )
        await connection.execute(
            "INSERT INTO current_published_version (singleton, published_version_id) VALUES (true, $1)",
            published_id,
        )
        before = {
            row["slug"]: (row["id"], row["source_url"])
            for row in await connection.fetch(
                "SELECT id, slug, source_url FROM draft_channels"
            )
        }
        await connection.close()
        connection = None

        _run_alembic(database_url, "upgrade", "head")
        connection = await asyncpg.connect(_database_url(database_name, asyncpg=True))
        rows = await connection.fetch(
            "SELECT id, slug, number, sort_order, enabled, source_url "
            "FROM draft_channels ORDER BY slug"
        )
        by_slug = {row["slug"]: row for row in rows}

        assert {row["slug"] for row in rows if row["enabled"]} == {
            f"cctv{number}" for number in range(1, 11)
        }
        for number in range(1, 11):
            row = by_slug[f"cctv{number}"]
            assert (row["number"], row["sort_order"]) == (number, number)
        assert by_slug["cctv5plus"]["number"] == 55
        for slug in ("cctv5plus", "cctv11", "hunan-satellite"):
            assert by_slug[slug]["enabled"] is False
            assert (by_slug[slug]["id"], by_slug[slug]["source_url"]) == before[slug]
        assert await connection.fetchval(
            "SELECT published_version_id FROM current_published_version WHERE singleton"
        ) == published_id
    finally:
        if connection is not None:
            await connection.close()
        await admin.execute(
            "SELECT pg_terminate_backend(pid) FROM pg_stat_activity "
            "WHERE datname = $1 AND pid <> pg_backend_pid()",
            database_name,
        )
        await admin.execute(f'DROP DATABASE IF EXISTS "{database_name}"')
        await admin.close()


def _database_url(database_name: str, *, asyncpg: bool = False) -> str:
    driver = "postgresql://" if asyncpg else "postgresql+asyncpg://"
    return driver + Settings().database_url.split("://", maxsplit=1)[1].rsplit(
        "/", maxsplit=1
    )[0] + f"/{database_name}"


def _run_alembic(database_url: str, *arguments: str) -> None:
    environment = os.environ | {
        "DATABASE_URL": database_url,
        "ADMIN_BOOTSTRAP_PASSWORD": "cctv-scope-migration-test-password",
    }
    result = subprocess.run(
        ["alembic", *arguments],
        cwd=Path(__file__).resolve().parents[1],
        env=environment,
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stdout + result.stderr
