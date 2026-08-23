from collections.abc import AsyncIterator
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.dependencies import get_db_session
from iptv_api.main import app
from iptv_api.models import CurrentPublishedVersion, PublishedVersion, Terminal
from iptv_api.services.recordings import (
    RecorderConnectionError,
    RecorderPlaybackClient,
    RecordingTimespan,
)


class FakeRecorderPlayback:
    def __init__(self) -> None:
        self.timespans: list[RecordingTimespan] = []
        self.error: Exception | None = None
        self.calls: list[tuple[str, datetime | None, datetime | None]] = []

    def list_timespans(
        self,
        path: str,
        start: datetime | None = None,
        end: datetime | None = None,
    ) -> list[RecordingTimespan]:
        self.calls.append((path, start, end))
        if self.error is not None:
            raise self.error
        return list(self.timespans)


@pytest.fixture
def recorder(monkeypatch: pytest.MonkeyPatch) -> FakeRecorderPlayback:
    fake = FakeRecorderPlayback()
    monkeypatch.setattr(RecorderPlaybackClient, "list_timespans", fake.list_timespans)
    return fake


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


@pytest_asyncio.fixture
async def published_channel(
    db_session: AsyncSession,
) -> AsyncIterator[tuple[UUID, str, UUID]]:
    previous = await db_session.scalar(select(CurrentPublishedVersion))
    previous_id = previous.published_version_id if previous is not None else None
    await db_session.execute(delete(CurrentPublishedVersion))
    channel_id = uuid4()
    disabled_channel_id = uuid4()
    media_path = "/live/published-channel"
    version = PublishedVersion(
        public_payload={
            "hotel": {},
            "channels": [
                {
                    "id": str(channel_id),
                    "media_path": media_path,
                    "name": "Published channel",
                },
                {
                    "id": str(disabled_channel_id),
                    "enabled": False,
                    "media_path": "/live/disabled-channel",
                    "name": "Disabled channel",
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
    try:
        yield channel_id, media_path, disabled_channel_id
    finally:
        await db_session.rollback()
        await db_session.execute(delete(CurrentPublishedVersion))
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


def catchup_url(channel_id: UUID, suffix: str) -> str:
    return f"/api/v1/terminal/channels/{channel_id}/catchup/{suffix}"


def parse_utc(value: str) -> datetime:
    assert value.endswith("Z")
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


@pytest.mark.asyncio
async def test_ranges_requires_existing_terminal_bearer_token_and_device_id(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
) -> None:
    channel_id, _, _ = published_channel

    missing = await terminal_api.get(catchup_url(channel_id, "ranges"))
    headers = await terminal_headers(terminal_api, "catchup-auth")
    wrong_device = await terminal_api.get(
        catchup_url(channel_id, "ranges"),
        headers={**headers, "X-Device-Id": str(uuid4())},
    )

    assert missing.status_code == 401
    assert wrong_device.status_code == 404


@pytest.mark.asyncio
async def test_ranges_uses_only_current_published_channel_id_and_not_raw_path(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    _, media_path, disabled_channel_id = published_channel
    headers = await terminal_headers(terminal_api, "catchup-channel-lookup")

    removed = await terminal_api.get(
        catchup_url(uuid4(), "ranges"), headers=headers
    )
    disabled = await terminal_api.get(
        catchup_url(disabled_channel_id, "ranges"), headers=headers
    )
    raw_path = await terminal_api.get(
        "/api/v1/terminal/channels/%2Flive%2Fpublished-channel/catchup/ranges",
        headers=headers,
    )

    assert removed.status_code == 404
    assert disabled.status_code == 404
    assert raw_path.status_code == 404
    assert recorder.calls == []
    assert media_path not in raw_path.text


@pytest.mark.asyncio
async def test_ranges_returns_utc_window_merged_ranges_and_gaps(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    channel_id, media_path, _ = published_channel
    now = datetime.now(UTC)
    recorder.timespans = [
        RecordingTimespan(now - timedelta(hours=3), now - timedelta(hours=2)),
        RecordingTimespan(now - timedelta(hours=2, minutes=30), now - timedelta(hours=1)),
        RecordingTimespan(now - timedelta(minutes=45), now - timedelta(minutes=15)),
    ]
    response = await terminal_api.get(
        catchup_url(channel_id, "ranges"),
        headers=await terminal_headers(terminal_api, "catchup-ranges"),
    )

    assert response.status_code == 200
    payload = response.json()
    assert set(payload) == {
        "channel_id",
        "window_start",
        "window_end",
        "earliest",
        "latest",
        "ranges",
        "gaps",
        "status",
    }
    assert payload["channel_id"] == str(channel_id)
    assert payload["status"] == "available"
    assert len(payload["ranges"]) == 2
    assert len(payload["gaps"]) == 3
    assert parse_utc(payload["window_start"]).tzinfo is UTC
    assert parse_utc(payload["window_end"]).tzinfo is UTC
    assert all(
        parse_utc(interval["start"]).tzinfo is UTC
        and parse_utc(interval["end"]).tzinfo is UTC
        for interval in payload["ranges"] + payload["gaps"]
    )
    assert recorder.calls[0][0] == media_path
    assert recorder.calls[0][1] is not None and recorder.calls[0][1].tzinfo is UTC
    assert recorder.calls[0][2] is not None and recorder.calls[0][2].tzinfo is UTC


@pytest.mark.asyncio
async def test_ranges_represents_an_empty_recording_state(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    channel_id, _, _ = published_channel
    response = await terminal_api.get(
        catchup_url(channel_id, "ranges"),
        headers=await terminal_headers(terminal_api, "catchup-empty-ranges"),
    )

    assert response.status_code == 200
    payload = response.json()
    assert payload["status"] == "empty"
    assert payload["earliest"] is None
    assert payload["latest"] is None
    assert payload["ranges"] == []
    assert len(payload["gaps"]) == 1


@pytest.mark.asyncio
async def test_ranges_hides_recorder_hostnames_when_recorder_is_unavailable(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    channel_id, _, _ = published_channel
    recorder.error = RecorderConnectionError("http://recorder-mediamtx:9996/list")
    response = await terminal_api.get(
        catchup_url(channel_id, "ranges"),
        headers=await terminal_headers(terminal_api, "catchup-unavailable"),
    )

    assert response.status_code == 503
    assert response.json()["detail"]["code"] == "RECORDER_UNAVAILABLE"
    assert "recorder-mediamtx" not in response.text


@pytest.mark.asyncio
async def test_manifest_rejects_empty_future_and_expired_recording_requests(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    channel_id, _, _ = published_channel
    headers = await terminal_headers(terminal_api, "catchup-manifest-errors")
    now = datetime.now(UTC)
    empty = await terminal_api.get(
        catchup_url(channel_id, "manifest"),
        headers=headers,
        params={"start": (now - timedelta(hours=1)).isoformat()},
    )
    future = await terminal_api.get(
        catchup_url(channel_id, "manifest"),
        headers=headers,
        params={"start": (now + timedelta(minutes=1)).isoformat()},
    )
    expired = await terminal_api.get(
        catchup_url(channel_id, "manifest"),
        headers=headers,
        params={"start": (now - timedelta(hours=12, seconds=1)).isoformat()},
    )

    assert empty.status_code == 404
    assert empty.json()["detail"]["code"] == "NO_RECORDING"
    assert future.status_code == 422
    assert future.json()["detail"]["code"] == "TIME_IN_FUTURE"
    assert expired.status_code == 410
    assert expired.json()["detail"]["code"] == "TIME_EXPIRED"
    assert len(recorder.calls) == 1


@pytest.mark.asyncio
async def test_manifest_rejects_start_inside_gap_and_exposes_next_interval(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    channel_id, _, _ = published_channel
    now = datetime.now(UTC).replace(microsecond=0)
    first_start = now - timedelta(hours=2)
    first_end = now - timedelta(hours=1, minutes=30)
    second_start = now - timedelta(hours=1, minutes=15)
    recorder.timespans = [
        RecordingTimespan(first_start, first_end),
        RecordingTimespan(second_start, now - timedelta(minutes=5)),
    ]
    headers = await terminal_headers(terminal_api, "catchup-gap")
    in_gap = await terminal_api.get(
        catchup_url(channel_id, "manifest"),
        headers=headers,
        params={"start": (first_end + timedelta(minutes=1)).isoformat()},
    )
    manifest = await terminal_api.get(
        catchup_url(channel_id, "manifest"),
        headers=headers,
        params={"start": (first_start + timedelta(minutes=1)).isoformat()},
    )

    assert in_gap.status_code == 409
    assert in_gap.json()["detail"]["code"] == "RECORDING_GAP"
    assert manifest.status_code == 200
    payload = manifest.json()
    assert payload["next_available_start"] == second_start.isoformat().replace("+00:00", "Z")


@pytest.mark.asyncio
async def test_manifest_stops_blocks_at_first_recording_gap(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    channel_id, _, _ = published_channel
    now = datetime.now(UTC).replace(microsecond=0)
    first_start = now - timedelta(hours=3)
    first_end = first_start + timedelta(hours=1)
    second_start = first_end + timedelta(minutes=15)
    recorder.timespans = [
        RecordingTimespan(first_start, first_end),
        RecordingTimespan(second_start, now - timedelta(minutes=5)),
    ]

    response = await terminal_api.get(
        catchup_url(channel_id, "manifest"),
        headers=await terminal_headers(terminal_api, "catchup-stop-at-gap"),
        params={"start": first_start.isoformat()},
    )

    assert response.status_code == 200
    payload = response.json()
    assert [block["start"] for block in payload["blocks"]] == [
        first_start.isoformat().replace("+00:00", "Z"),
        (first_start + timedelta(minutes=30)).isoformat().replace("+00:00", "Z"),
    ]
    assert [block["duration_seconds"] for block in payload["blocks"]] == [1800, 1800]
    assert payload["next_available_start"] == second_start.isoformat().replace(
        "+00:00", "Z"
    )


@pytest.mark.asyncio
async def test_manifest_returns_same_origin_thirty_minute_blocks_without_recorder_hostnames(
    terminal_api: AsyncClient,
    published_channel: tuple[UUID, str, UUID],
    recorder: FakeRecorderPlayback,
) -> None:
    channel_id, _, _ = published_channel
    now = datetime.now(UTC).replace(microsecond=0)
    start = now - timedelta(hours=2)
    recorder.timespans = [RecordingTimespan(start, now - timedelta(minutes=5))]
    response = await terminal_api.get(
        catchup_url(channel_id, "manifest"),
        headers=await terminal_headers(terminal_api, "catchup-blocks"),
        params={"start": start.isoformat()},
    )

    assert response.status_code == 200
    payload = response.json()
    assert set(payload) == {
        "requested_start",
        "actual_start",
        "latest",
        "blocks",
        "next_available_start",
    }
    assert payload["requested_start"] == start.isoformat().replace("+00:00", "Z")
    assert payload["actual_start"] == payload["requested_start"]
    assert payload["latest"].endswith("Z")
    assert payload["next_available_start"] is None
    assert len(payload["blocks"]) >= 2
    assert all(block["duration_seconds"] <= 1800 for block in payload["blocks"])
    assert all(block["url"].startswith("/playback/get?") for block in payload["blocks"])
    assert "recorder-mediamtx" not in response.text
