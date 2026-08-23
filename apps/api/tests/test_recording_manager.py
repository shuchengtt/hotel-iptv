from collections import namedtuple
from datetime import UTC, datetime

from fastapi.testclient import TestClient
import pytest


DiskUsage = namedtuple("DiskUsage", "total used free")


def write_segment(root, channel, timestamp, size=1):
    directory = root.joinpath(*channel.split("/"))
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{timestamp:%Y-%m-%d_%H-%M-%S-%f}.mp4"
    path.write_bytes(b"x" * size)
    return path


def test_recording_manager_compose_service_is_private_and_mounts_only_the_recording_root() -> None:
    from pathlib import Path

    root = Path(__file__).resolve().parents[3]
    compose = (root / "compose.recording.yaml").read_text(encoding="utf-8")
    service = compose.split("  recording-manager:", 1)[1]

    assert 'profiles: ["recording"]' in service
    assert 'image: ${IPTV_API_IMAGE:-iptv-implementation-api:latest}' in service
    assert 'command: ["uvicorn", "iptv_api.recording_manager:app", "--host", "0.0.0.0", "--port", "8010"]' in service
    assert "RECORDINGS_DIR: /recordings" in service
    assert "${IPTV_RECORDINGS_PATH:?IPTV_RECORDINGS_PATH is required}:/recordings" in service
    assert "      - backend" in service
    assert "ports:" not in service


def test_manager_exposes_only_private_storage_and_filesystem_channel_data(tmp_path, monkeypatch) -> None:
    import iptv_api.recording_manager as manager
    from iptv_api.services.recording_storage import RecordingStorage

    write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 3)
    monkeypatch.setattr(
        manager,
        "storage",
        RecordingStorage(tmp_path, disk_usage=lambda _: DiskUsage(100, 80, 20)),
    )
    client = TestClient(manager.app)

    storage = client.get("/internal/v1/storage")
    channels = client.get("/internal/v1/channels")

    assert storage.status_code == 200
    assert storage.json() == {
        "state": "paused",
        "total_bytes": 100,
        "used_bytes": 80,
        "free_bytes": 20,
        "pause_threshold_bytes": 50 * 1024**3,
    }
    assert channels.status_code == 200
    assert channels.json()["channels"][0]["path"] == "news"
    assert channels.json()["channels"][0]["last_write"].endswith("Z")
    assert client.get("/health/live").status_code == 404


def test_manager_cleanup_rejects_unknown_fields_and_raw_paths(tmp_path, monkeypatch) -> None:
    import iptv_api.recording_manager as manager
    from iptv_api.services.recording_storage import RecordingStorage

    monkeypatch.setattr(manager, "storage", RecordingStorage(tmp_path))
    client = TestClient(manager.app)

    assert client.post("/internal/v1/cleanup", json={"unexpected": True}).status_code == 422
    response = client.post(
        "/internal/v1/cleanup",
        json={"channel_paths": ["../outside"], "cutoff": "2026-08-24T08:00:00Z"},
    )

    assert response.status_code == 422
    assert "频道路径" in str(response.json()["detail"])


def test_manager_cleanup_returns_normalized_deleted_and_active_paths(tmp_path, monkeypatch) -> None:
    import iptv_api.recording_manager as manager
    from iptv_api.services.recording_storage import RecordingStorage

    class TestRemoval:
        def unlink(self, *, root, channel_parts, filename) -> None:
            root.joinpath(*channel_parts, filename).unlink()

    old = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 3)
    active = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 4)
    monkeypatch.setattr(manager, "storage", RecordingStorage(tmp_path, removal=TestRemoval()))

    response = TestClient(manager.app).post(
        "/internal/v1/cleanup",
        json={"channel_paths": ["news"], "cutoff": "2026-08-24T08:30:00Z"},
    )

    assert response.status_code == 200
    assert response.json() == {
        "deleted_paths": ["news/" + old.name],
        "skipped_active_paths": ["news/" + active.name],
        "reclaimed_bytes": 3,
    }


def test_manager_emergency_cleanup_stops_when_target_free_space_is_restored(
    tmp_path, monkeypatch
) -> None:
    import iptv_api.recording_manager as manager
    from iptv_api.services.recording_storage import RecordingStorage

    class TestRemoval:
        def unlink(self, *, root, channel_parts, filename) -> None:
            root.joinpath(*channel_parts, filename).unlink()

    oldest = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 5)
    retained = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8, 1), 7)
    active = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 11)
    monkeypatch.setattr(
        manager,
        "storage",
        RecordingStorage(
            tmp_path,
            disk_usage=lambda _: DiskUsage(100, 90, 10),
            removal=TestRemoval(),
            allocated_size=lambda stat: stat.st_size,
        ),
    )

    client = TestClient(manager.app)
    response = client.post(
        "/internal/v1/emergency-cleanup", json={"target_free_bytes": 15}
    )

    assert response.status_code == 200
    assert response.json() == {
        "deleted_paths": ["news/" + oldest.name],
        "skipped_active_paths": ["news/" + active.name],
        "reclaimed_bytes": 5,
    }
    assert not oldest.exists()
    assert retained.exists()
    assert active.exists()
    for invalid_target in (0, -1, True, 1.5, "15", 100, 101):
        assert client.post(
            "/internal/v1/emergency-cleanup",
            json={"target_free_bytes": invalid_target},
        ).status_code == 422
    assert retained.exists()
    assert active.exists()


@pytest.mark.parametrize("cutoff", [0, 1.5, True, False])
def test_manager_cleanup_rejects_non_rfc3339_cutoff_json_values(tmp_path, monkeypatch, cutoff) -> None:
    import iptv_api.recording_manager as manager
    from iptv_api.services.recording_storage import RecordingStorage

    monkeypatch.setattr(manager, "storage", RecordingStorage(tmp_path))

    response = TestClient(manager.app).post(
        "/internal/v1/cleanup",
        json={"cutoff": cutoff},
    )

    assert response.status_code == 422


@pytest.mark.parametrize(
    "cutoff",
    [
        "0",
        "2026-08-24 08:30:00Z",
        "2026-08-24T08:30:00",
        "2026-08-24T08:30:00+0800",
        "2026-08-24T08:30:00+8:00",
        "2026-08-24T08:30:00+08:000",
    ],
)
def test_manager_cleanup_rejects_non_rfc3339_cutoff_strings(tmp_path, monkeypatch, cutoff) -> None:
    import iptv_api.recording_manager as manager
    from iptv_api.services.recording_storage import RecordingStorage

    monkeypatch.setattr(manager, "storage", RecordingStorage(tmp_path))

    response = TestClient(manager.app).post(
        "/internal/v1/cleanup",
        json={"cutoff": cutoff},
    )

    assert response.status_code == 422


@pytest.mark.parametrize(
    "cutoff",
    [
        "2026-08-24T08:30:00Z",
        "2026-08-24T08:30:00.123456Z",
        "2026-08-24T08:30:00+08:00",
        "2026-08-24T08:30:00-08:00",
    ],
)
def test_cleanup_request_accepts_rfc3339_cutoff_strings(cutoff) -> None:
    from iptv_api.recording_manager import CleanupRequest

    request = CleanupRequest(cutoff=cutoff)

    assert request.cutoff is not None
    assert request.cutoff.tzinfo is UTC
