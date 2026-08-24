from datetime import UTC, datetime, timedelta
from uuid import uuid4

import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select

from iptv_api.main import app
from iptv_api.models import (
    AuditLog,
    CurrentPublishedVersion,
    DraftChannel,
    PublishedVersion,
    StreamRuntime,
    Terminal,
)
from iptv_api.routes.admin_runtime import (
    build_runtime_summary,
    list_runtime_logs,
    list_runtime_streams,
    list_runtime_terminals,
)


class FakeMediaMtx:
    def list_paths(self):
        return [
            {"name": "live/cctv1", "ready": True},
            {"name": "live/cctv2", "ready": False},
        ]

    def list_sessions(self):
        now = datetime.now(UTC)
        return [
            {
                "id": "publisher",
                "state": "publish",
                "path": "live/cctv1",
                "created": (now - timedelta(seconds=10)).isoformat(),
                "bytesReceived": 5_000_000,
                "bytesSent": 0,
            },
            {
                "id": "reader",
                "state": "read",
                "path": "live/cctv1",
                "created": (now - timedelta(seconds=10)).isoformat(),
                "bytesReceived": 0,
                "bytesSent": 5_000_000,
            },
        ]


def test_runtime_routes_are_registered() -> None:
    expected = {
        "/api/v1/admin/runtime/summary",
        "/api/v1/admin/runtime/streams",
        "/api/v1/admin/runtime/terminals",
        "/api/v1/admin/runtime/logs",
    }
    assert expected <= set(app.openapi()["paths"])


@pytest.mark.asyncio
async def test_runtime_routes_require_admin_authentication() -> None:
    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        for path in ("summary", "streams", "terminals", "logs"):
            assert (await client.get(f"/api/v1/admin/runtime/{path}")).status_code == 401


@pytest.mark.asyncio
async def test_runtime_summary_uses_real_media_and_database_state(db_session) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).order_by(DraftChannel.number)
    )
    assert channel is not None
    await db_session.execute(delete(StreamRuntime).where(StreamRuntime.channel_id == channel.id))
    db_session.add(StreamRuntime(channel_id=channel.id, state="running"))
    terminal = Terminal(
        installation_id=f"runtime-{uuid4()}",
        token_hash="hash",
        last_seen_at=datetime.now(UTC),
    )
    db_session.add(terminal)
    await db_session.commit()

    summary = await build_runtime_summary(db_session, FakeMediaMtx())

    assert summary["channels"]["running"] >= 1
    assert summary["paths"]["ready"] == 1
    assert summary["rtsp_sessions"] == {"total": 2, "publishers": 1, "readers": 1}
    assert summary["aggregate_bitrate_bps"] > 0
    assert summary["terminals"]["online"] >= 1

    await db_session.delete(terminal)
    await db_session.execute(delete(StreamRuntime).where(StreamRuntime.channel_id == channel.id))
    await db_session.commit()


@pytest.mark.asyncio
async def test_runtime_streams_and_terminals_are_projected(db_session) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).order_by(DraftChannel.number)
    )
    assert channel is not None
    await db_session.execute(delete(CurrentPublishedVersion))
    await db_session.execute(delete(StreamRuntime).where(StreamRuntime.channel_id == channel.id))
    published = PublishedVersion(
        public_payload={
            "channels": [
                {
                    "id": str(channel.id),
                    "number": channel.number,
                    "name": channel.name,
                    "sort_order": channel.sort_order,
                    "media_path": channel.media_path,
                }
            ]
        },
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(published)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=published.id))
    db_session.add(
        StreamRuntime(
            channel_id=channel.id,
            state="reconnecting",
            retry_count=2,
            processing_profile="audio_resync",
            input_video_codec="h264",
            input_audio_codec="mp2",
            output_video_codec="h264",
            output_audio_codec="aac",
            width=1920,
            height=1080,
            frame_rate=25.0,
            bitrate_bps=4_128_000,
            gop_seconds=2.4,
            av_offset_ms=140,
            hls_ready=True,
            recent_log="[mpegts] DTS out of order",
        )
    )
    terminal = Terminal(
        installation_id=f"terminal-{uuid4()}",
        token_hash="hash",
        current_channel_id=channel.id,
        last_seen_at=datetime.now(UTC) - timedelta(seconds=91),
    )
    db_session.add(terminal)
    await db_session.flush()

    streams = await list_runtime_streams(db_session, FakeMediaMtx())
    terminals = await list_runtime_terminals(db_session)

    stream = next(item for item in streams if item["channel_id"] == str(channel.id))
    assert stream["state"] == "reconnecting"
    assert stream["path_ready"] is True
    assert stream | {
        "processing_profile": "audio_resync",
        "input_video_codec": "h264",
        "input_audio_codec": "mp2",
        "output_video_codec": "h264",
        "output_audio_codec": "aac",
        "width": 1920,
        "height": 1080,
        "frame_rate": 25.0,
        "bitrate_bps": 4_128_000,
        "gop_seconds": 2.4,
        "av_offset_ms": 140,
        "hls_ready": True,
        "recent_log": "[mpegts] DTS out of order",
    } == stream
    item = next(item for item in terminals if item["device_id"] == str(terminal.id))
    assert item["online"] is False

    await db_session.rollback()


@pytest.mark.asyncio
async def test_runtime_streams_use_current_published_channel_metadata(db_session) -> None:
    channel = await db_session.scalar(select(DraftChannel).order_by(DraftChannel.number))
    assert channel is not None
    await db_session.execute(delete(CurrentPublishedVersion))
    await db_session.execute(delete(StreamRuntime).where(StreamRuntime.channel_id == channel.id))
    published = PublishedVersion(
        public_payload={
            "hotel": None,
            "channels": [
                {
                    "id": str(channel.id),
                    "number": 101,
                    "name": "已发布频道",
                    "slug": "published-channel",
                    "sort_order": 1,
                    "media_path": "/live/cctv1",
                }
            ],
            "announcements": [],
        },
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(published)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=published.id))
    db_session.add(StreamRuntime(channel_id=channel.id, state="running"))
    channel.name = "未发布草稿名称"
    channel.media_path = "/live/unpublished-draft"
    await db_session.flush()
    try:
        streams = await list_runtime_streams(db_session, FakeMediaMtx())
        assert streams == [
            {
                "channel_id": str(channel.id),
                "number": 101,
                "name": "已发布频道",
                "media_path": "/live/cctv1",
                "state": "running",
                "retry_count": 0,
                "last_error": None,
                "last_started_at": None,
                "path_ready": True,
                "publishers": 1,
                "readers": 1,
                "processing_profile": "copy",
                "input_video_codec": None,
                "input_audio_codec": None,
                "output_video_codec": None,
                "output_audio_codec": None,
                "width": None,
                "height": None,
                "frame_rate": None,
                "bitrate_bps": None,
                "gop_seconds": None,
                "av_offset_ms": None,
                "hls_ready": False,
                "recent_log": None,
            }
        ]
    finally:
        await db_session.rollback()


@pytest.mark.asyncio
async def test_runtime_logs_filter_and_cursor_without_secret_leak(db_session) -> None:
    terminal = Terminal(installation_id=f"logs-{uuid4()}", token_hash="hash")
    db_session.add(terminal)
    await db_session.flush()
    rows = [
        AuditLog(
            terminal_id=terminal.id,
            level="error",
            action=f"runtime.error.{uuid4()}",
            details={"password": "secret", "message": "failed"},
        ),
        AuditLog(
            terminal_id=terminal.id,
            level="info",
            action=f"runtime.info.{uuid4()}",
            details={"token": "secret"},
        ),
        AuditLog(
            terminal_id=terminal.id,
            level="error",
            action=f"runtime.error.{uuid4()}",
            details={"authorization": "secret"},
        ),
    ]
    db_session.add_all(rows)
    await db_session.commit()
    try:
        first = await list_runtime_logs(db_session, level="error", limit=1)
        assert len(first["items"]) == 1
        assert "secret" not in str(first["items"][0]["details"])
        assert first["next_cursor"] is not None
        second = await list_runtime_logs(
            db_session, cursor=first["next_cursor"], limit=10
        )
        assert all(
            item["id"] != first["items"][0]["id"] for item in second["items"]
        )
    finally:
        await db_session.execute(
            delete(AuditLog).where(AuditLog.id.in_([row.id for row in rows]))
        )
        await db_session.delete(terminal)
        await db_session.commit()
