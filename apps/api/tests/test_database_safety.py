import pytest
from sqlalchemy import text

from conftest import require_test_database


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
