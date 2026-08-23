from collections.abc import AsyncIterator
from datetime import UTC, datetime, timedelta
from typing import Any
from uuid import UUID, uuid4

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import get_db_session
from iptv_api.main import app
from iptv_api.models import Admin, AuditLog, CurrentPublishedVersion, PublishedVersion
from iptv_api.services.recordings import (
    RecorderConnectionError,
    RecorderPlaybackClient,
    RecordingManagerClient,
    RecordingTimespan,
)


class FakeRecordingManager:
    def __init__(self) -> None:
        self.storage_payload: dict[str, Any] = {
            "state": "normal",
            "total_bytes": 1_000,
            "used_bytes": 400,
            "free_bytes": 600,
            "pause_threshold_bytes": 100,
        }
        self.channels_payload: dict[str, Any] = {
            "channels": [
                {"path": "live/news", "last_write": "2026-08-24T08:45:00Z"}
            ]
        }
        self.error: Exception | None = None
        self.cleanup_result = {
            "deleted_paths": ["live/news/2026-08-24_08-00-00-000000.mp4"],
            "skipped_active_paths": ["live/news/2026-08-24_09-00-00-000000.mp4"],
            "reclaimed_bytes": 321,
        }
        self.cleanup_calls: list[dict[str, Any]] = []

    def storage(self) -> dict[str, Any]:
        if self.error is not None:
            raise self.error
        return dict(self.storage_payload)

    def channels(self) -> dict[str, Any]:
        if self.error is not None:
            raise self.error
        return {"channels": list(self.channels_payload["channels"])}

    def cleanup(
        self, *, channel_paths: list[str] | None = None, cutoff: datetime | None = None
    ) -> dict[str, Any]:
        if self.error is not None:
            raise self.error
        self.cleanup_calls.append(
            {"channel_paths": channel_paths, "cutoff": cutoff}
        )
        return dict(self.cleanup_result)


class FakeRecorderPlayback:
    def __init__(self) -> None:
        self.timespans: dict[str, list[RecordingTimespan]] = {}
        self.error: Exception | None = None

    def list_timespans(
        self,
        path: str,
        start: datetime | None = None,
        end: datetime | None = None,
    ) -> list[RecordingTimespan]:
        if self.error is not None:
            raise self.error
        return list(self.timespans.get(path, []))


class FakeCoordinator:
    def __init__(self, state: str = "synced", last_error: str | None = None) -> None:
        self.state = state
        self.last_error = last_error

    def status(self) -> dict[str, str | None]:
        return {"state": self.state, "last_error": self.last_error}


@pytest.fixture
def recording_manager(monkeypatch: pytest.MonkeyPatch) -> FakeRecordingManager:
    fake = FakeRecordingManager()
    monkeypatch.setattr(RecordingManagerClient, "storage", lambda _: fake.storage())
    monkeypatch.setattr(RecordingManagerClient, "channels", lambda _: fake.channels())
    monkeypatch.setattr(
        RecordingManagerClient,
        "cleanup",
        lambda _, **kwargs: fake.cleanup(**kwargs),
    )
    return fake


@pytest.fixture
def recorder(monkeypatch: pytest.MonkeyPatch) -> FakeRecorderPlayback:
    fake = FakeRecorderPlayback()
    monkeypatch.setattr(
        RecorderPlaybackClient, "list_timespans", fake.list_timespans
    )
    return fake


@pytest_asyncio.fixture
async def admin_recording_api(
    db_session: AsyncSession,
) -> AsyncIterator[tuple[AsyncClient, UUID, UUID]]:
    from argon2 import PasswordHasher

    admin = await db_session.scalar(select(Admin).where(Admin.username == "admin"))
    assert admin is not None
    admin.password_hash = PasswordHasher().hash("correct-password")
    admin.failed_login_count = 0
    admin.locked_until = None
    previous = await db_session.scalar(select(CurrentPublishedVersion))
    previous_id = previous.published_version_id if previous is not None else None
    await db_session.execute(delete(CurrentPublishedVersion))
    news_id = uuid4()
    sport_id = uuid4()
    version = PublishedVersion(
        public_payload={
            "hotel": {},
            "channels": [
                {
                    "id": str(sport_id),
                    "number": 8,
                    "name": "Sport",
                    "sort_order": 20,
                    "enabled": True,
                    "media_path": "/live/sport",
                },
                {
                    "id": str(news_id),
                    "number": 2,
                    "name": "News",
                    "sort_order": 10,
                    "enabled": True,
                    "media_path": "/live/news",
                },
                {
                    "id": str(uuid4()),
                    "number": 1,
                    "name": "Disabled",
                    "sort_order": 1,
                    "enabled": False,
                    "media_path": "/live/disabled",
                },
            ],
            "announcements": [],
            "vod": [],
        },
        private_source_payload_encrypted={"channels": []},
    )
    db_session.add(version)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=version.id))
    await db_session.commit()

    async def override_db() -> AsyncIterator[AsyncSession]:
        yield db_session

    app.dependency_overrides[get_db_session] = override_db
    old_coordinator = getattr(app.state, "recording_coordinator", None)
    app.state.recording_coordinator = FakeCoordinator()
    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        yield client, news_id, sport_id
    app.dependency_overrides.pop(get_db_session, None)
    if old_coordinator is None:
        del app.state.recording_coordinator
    else:
        app.state.recording_coordinator = old_coordinator
    await db_session.execute(delete(CurrentPublishedVersion))
    if previous_id is not None:
        db_session.add(CurrentPublishedVersion(published_version_id=previous_id))
    await db_session.commit()


async def login(client: AsyncClient) -> str:
    response = await client.post(
        "/api/v1/admin/auth/login",
        json={"username": "admin", "password": "correct-password"},
    )
    assert response.status_code == 200
    return response.json()["csrf_token"]


def parse_utc(value: str) -> datetime:
    assert value.endswith("Z")
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def test_recording_admin_routes_are_registered() -> None:
    expected = {
        "/api/v1/admin/recordings/overview",
        "/api/v1/admin/recordings/channels",
        "/api/v1/admin/recordings/channels/{channel_id}/manifest",
        "/api/v1/admin/recordings/cleanup",
    }
    assert expected <= set(app.openapi()["paths"])


@pytest.mark.asyncio
async def test_recording_admin_routes_require_an_authenticated_admin() -> None:
    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        assert (await client.get("/api/v1/admin/recordings/overview")).status_code == 401
        assert (await client.get("/api/v1/admin/recordings/channels")).status_code == 401
        assert (
            await client.get(
                "/api/v1/admin/recordings/channels/00000000-0000-0000-0000-000000000001/manifest",
                params={"start": "2026-08-24T08:00:00Z"},
            )
        ).status_code == 401
        assert (
            await client.post("/api/v1/admin/recordings/cleanup", json={"cutoff": "2026-08-24T08:00:00Z"})
        ).status_code == 401


@pytest.mark.asyncio
@pytest.mark.parametrize("state", ["normal", "warning", "paused", "offline", "error"])
async def test_overview_exposes_each_capacity_state_and_writable_estimate(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
    state: str,
) -> None:
    client, _, _ = admin_recording_api
    recording_manager.storage_payload["state"] = state
    csrf = await login(client)

    response = await client.get(
        "/api/v1/admin/recordings/overview", headers={"X-CSRF-Token": csrf}
    )

    assert response.status_code == 200
    payload = response.json()
    assert payload["state"] == state
    assert payload["retention_hours"] == 12
    assert payload["estimated_writable_seconds"] == 64_800
    assert payload["recorder"] == {"state": "synced", "last_error": None}
    assert payload["service_error"] is None


@pytest.mark.asyncio
async def test_overview_normalizes_unknown_capacity_state_to_service_error(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
) -> None:
    client, _, _ = admin_recording_api
    recording_manager.storage_payload["state"] = "capacity_unknown"
    await login(client)

    response = await client.get("/api/v1/admin/recordings/overview")

    assert response.status_code == 200
    assert response.json()["state"] == "error"
    assert response.json()["alert"] == "服务异常"
    assert response.json()["service_error"] == "录像容量状态异常，已按服务异常处理"


@pytest.mark.asyncio
async def test_channels_use_published_order_and_recording_aggregates(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
    recorder: FakeRecorderPlayback,
) -> None:
    client, news_id, sport_id = admin_recording_api
    now = datetime.now(UTC).replace(microsecond=0)
    recorder.timespans = {
        "live/news": [
            RecordingTimespan(now - timedelta(hours=3), now - timedelta(hours=2)),
            RecordingTimespan(now - timedelta(hours=2, minutes=30), now - timedelta(hours=1)),
            RecordingTimespan(now - timedelta(minutes=30), now - timedelta(minutes=10)),
        ]
    }
    app.state.recording_coordinator = FakeCoordinator("pending_sync", "录像清理失败")
    await login(client)

    response = await client.get("/api/v1/admin/recordings/channels")

    assert response.status_code == 200
    payload = response.json()
    assert payload["service_error"] is None
    assert [item["channel_id"] for item in payload["items"]] == [
        str(news_id),
        str(sport_id),
    ]
    news = payload["items"][0]
    assert news["number"] == 2
    assert news["name"] == "News"
    assert news["recorder_state"] == "pending_sync"
    assert news["earliest"] == (now - timedelta(hours=3)).isoformat().replace("+00:00", "Z")
    assert news["latest"] == (now - timedelta(minutes=10)).isoformat().replace("+00:00", "Z")
    assert news["playable_seconds"] == 8_400
    assert news["gap_count"] >= 1
    assert parse_utc(news["last_write"]).tzinfo is UTC
    sport = payload["items"][1]
    assert sport["earliest"] is None
    assert sport["latest"] is None
    assert sport["playable_seconds"] == 0
    assert sport["gap_count"] == 0


@pytest.mark.asyncio
async def test_recording_service_failure_degrades_without_failing_main_readiness(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
    recorder: FakeRecorderPlayback,
) -> None:
    client, _, _ = admin_recording_api
    recording_manager.error = RecorderConnectionError("private manager unavailable")
    recorder.error = RecorderConnectionError("private recorder unavailable")
    await login(client)

    overview = await client.get("/api/v1/admin/recordings/overview")
    channels = await client.get("/api/v1/admin/recordings/channels")

    assert overview.status_code == 200
    assert overview.json()["service_error"] == "录像服务暂不可用"
    assert channels.status_code == 200
    assert channels.json()["service_error"] == "录像服务暂不可用"
    assert len(channels.json()["items"]) == 2


@pytest.mark.asyncio
async def test_admin_channel_status_exposes_playable_ranges_and_gaps(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    client, news_id, _ = admin_recording_api
    now = datetime.now(UTC).replace(microsecond=0)
    recorder.timespans = {
        "live/news": [
            RecordingTimespan(now - timedelta(hours=2), now - timedelta(hours=1)),
            RecordingTimespan(now - timedelta(minutes=30), now - timedelta(minutes=5)),
        ]
    }
    await login(client)

    response = await client.get("/api/v1/admin/recordings/channels")

    assert response.status_code == 200
    news = next(item for item in response.json()["items"] if item["channel_id"] == str(news_id))
    assert news["ranges"] == [
        {
            "start": (now - timedelta(hours=2)).isoformat().replace("+00:00", "Z"),
            "end": (now - timedelta(hours=1)).isoformat().replace("+00:00", "Z"),
        },
        {
            "start": (now - timedelta(minutes=30)).isoformat().replace("+00:00", "Z"),
            "end": (now - timedelta(minutes=5)).isoformat().replace("+00:00", "Z"),
        },
    ]
    assert news["gaps"][1] == {
        "start": (now - timedelta(hours=1)).isoformat().replace("+00:00", "Z"),
        "end": (now - timedelta(minutes=30)).isoformat().replace("+00:00", "Z"),
    }
    assert news["gaps"][0]["end"] == (now - timedelta(hours=2)).isoformat().replace("+00:00", "Z")
    assert news["gaps"][2]["start"] == (now - timedelta(minutes=5)).isoformat().replace("+00:00", "Z")


@pytest.mark.asyncio
async def test_admin_manifest_reuses_terminal_catchup_blocks_and_errors(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    client, news_id, _ = admin_recording_api
    now = datetime.now(UTC).replace(microsecond=0)
    recorder.timespans = {
        "/live/news": [RecordingTimespan(now - timedelta(minutes=45), now - timedelta(minutes=5))]
    }
    await login(client)
    start = (now - timedelta(minutes=40)).isoformat().replace("+00:00", "Z")

    response = await client.get(
        f"/api/v1/admin/recordings/channels/{news_id}/manifest", params={"start": start}
    )

    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["requested_start"] == start
    assert payload["blocks"][0]["url"].startswith("/playback/get?")
    assert "recorder-mediamtx" not in payload["blocks"][0]["url"]

    future = await client.get(
        f"/api/v1/admin/recordings/channels/{news_id}/manifest",
        params={"start": (now + timedelta(minutes=1)).isoformat().replace("+00:00", "Z")},
    )
    gap = await client.get(
        f"/api/v1/admin/recordings/channels/{news_id}/manifest",
        params={"start": (now - timedelta(hours=2)).isoformat().replace("+00:00", "Z")},
    )

    assert future.status_code == 422
    assert future.json()["detail"]["code"] == "TIME_IN_FUTURE"
    assert gap.status_code == 409
    assert gap.json()["detail"]["code"] == "RECORDING_GAP"


@pytest.mark.asyncio
async def test_cleanup_requires_csrf_and_uses_only_current_published_channel_ids(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
    db_session: AsyncSession,
) -> None:
    client, news_id, _ = admin_recording_api
    csrf = await login(client)
    cutoff = "2026-08-24T08:30:00Z"

    missing_csrf = await client.post(
        "/api/v1/admin/recordings/cleanup",
        json={"channel_ids": [str(news_id)], "cutoff": cutoff},
    )
    raw_path = await client.post(
        "/api/v1/admin/recordings/cleanup",
        headers={"X-CSRF-Token": csrf},
        json={"channel_paths": ["../../outside"], "cutoff": cutoff},
    )
    cleanup = await client.post(
        "/api/v1/admin/recordings/cleanup",
        headers={"X-CSRF-Token": csrf},
        json={"channel_ids": [str(news_id)], "cutoff": cutoff},
    )

    assert missing_csrf.status_code == 403
    assert raw_path.status_code == 422
    assert cleanup.status_code == 200
    assert cleanup.json() == {
        "deleted_count": 1,
        "skipped_active_count": 1,
        "reclaimed_bytes": 321,
    }
    assert recording_manager.cleanup_calls == [
        {
            "channel_paths": ["live/news"],
            "cutoff": datetime(2026, 8, 24, 8, 30, tzinfo=UTC),
        }
    ]
    audit = await db_session.scalar(
        select(AuditLog)
        .where(AuditLog.action == "recording.cleanup")
        .order_by(AuditLog.created_at.desc())
    )
    assert audit is not None
    assert audit.actor_admin_id is not None
    assert audit.details == {
        "channel_ids": [str(news_id)],
        "cutoff": cutoff,
        "deleted_count": 1,
        "skipped_active_count": 1,
        "reclaimed_bytes": 321,
    }


@pytest.mark.asyncio
async def test_cutoff_only_cleanup_maps_all_current_published_paths_and_excludes_stale_paths(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
    db_session: AsyncSession,
) -> None:
    client, _, _ = admin_recording_api
    csrf = await login(client)
    cutoff = "2026-08-24T08:30:00Z"
    recording_manager.channels_payload["channels"].extend(
        [
            {"path": "live/disabled", "last_write": "2026-08-24T08:45:00Z"},
            {"path": "stale/removed", "last_write": "2026-08-24T08:45:00Z"},
        ]
    )

    response = await client.post(
        "/api/v1/admin/recordings/cleanup",
        headers={"X-CSRF-Token": csrf},
        json={"cutoff": cutoff},
    )

    assert response.status_code == 200
    assert recording_manager.cleanup_calls == [
        {
            "channel_paths": ["live/news", "live/sport"],
            "cutoff": datetime(2026, 8, 24, 8, 30, tzinfo=UTC),
        }
    ]
    audit = await db_session.scalar(
        select(AuditLog)
        .where(AuditLog.action == "recording.cleanup")
        .order_by(AuditLog.created_at.desc())
    )
    assert audit is not None
    assert audit.details["channel_ids"] == []
    assert audit.details["cutoff"] == cutoff


@pytest.mark.asyncio
async def test_cutoff_only_cleanup_rejects_when_no_current_published_channels(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
    db_session: AsyncSession,
) -> None:
    client, _, _ = admin_recording_api
    csrf = await login(client)
    await db_session.execute(delete(CurrentPublishedVersion))
    await db_session.commit()

    response = await client.post(
        "/api/v1/admin/recordings/cleanup",
        headers={"X-CSRF-Token": csrf},
        json={"cutoff": "2026-08-24T08:30:00Z"},
    )

    assert response.status_code == 422
    assert recording_manager.cleanup_calls == []


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "payload",
    [
        {},
        {"channel_ids": []},
        {"channel_ids": [str(uuid4())]},
        {"cutoff": "2026-08-24T08:30:00"},
        {"cutoff": "2026-08-24T16:30:00+08:00"},
        {"cutoff": "not-a-timestamp"},
    ],
)
async def test_cleanup_requires_non_empty_published_scope_and_strict_utc_cutoff(
    admin_recording_api: tuple[AsyncClient, UUID, UUID],
    recording_manager: FakeRecordingManager,
    payload: dict[str, Any],
) -> None:
    client, _, _ = admin_recording_api
    csrf = await login(client)

    response = await client.post(
        "/api/v1/admin/recordings/cleanup",
        headers={"X-CSRF-Token": csrf},
        json=payload,
    )

    assert response.status_code == 422
    assert recording_manager.cleanup_calls == []
