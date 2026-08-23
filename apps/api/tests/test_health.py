import asyncio

import pytest

import iptv_api.main as main_module
from fastapi.testclient import TestClient

from iptv_api.main import app


def test_liveness_returns_ok() -> None:
    response = TestClient(app).get("/health/live")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_readiness_returns_ok() -> None:
    original = main_module.check_dependency_readiness

    async def ready() -> dict[str, str]:
        return {"postgres": "up", "mediamtx": "up"}

    main_module.check_dependency_readiness = ready
    try:
        response = TestClient(app).get("/health/ready")
    finally:
        main_module.check_dependency_readiness = original
    assert response.status_code == 200
    assert response.json() == {
        "status": "ready",
        "dependencies": {"postgres": "up", "mediamtx": "up"},
    }


def test_readiness_reports_dependency_failure() -> None:
    original = main_module.check_dependency_readiness

    async def broken() -> dict[str, str]:
        return {"postgres": "up", "mediamtx": "down"}

    main_module.check_dependency_readiness = broken
    try:
        response = TestClient(app).get("/health/ready")
    finally:
        main_module.check_dependency_readiness = original
    assert response.status_code == 503
    assert response.json() == {
        "status": "not_ready",
        "dependencies": {"postgres": "up", "mediamtx": "down"},
    }


@pytest.mark.asyncio
async def test_readiness_times_out_a_stalled_postgres_check(monkeypatch) -> None:
    class StalledSession:
        async def __aenter__(self):
            return self

        async def __aexit__(self, *_):
            return None

        async def execute(self, _):
            await asyncio.sleep(60)

    monkeypatch.setattr(main_module, "session_factory", lambda: StalledSession())
    monkeypatch.setattr(main_module, "READINESS_TIMEOUT_SECONDS", 0.1)
    monkeypatch.setattr(
        main_module.MediaMtxClient,
        "list_paths",
        lambda self: [],
    )

    dependencies = await asyncio.wait_for(
        main_module.check_dependency_readiness(), timeout=0.5
    )

    assert dependencies == {"postgres": "down", "mediamtx": "up"}


@pytest.mark.asyncio
async def test_lifespan_starts_live_api_when_recording_services_are_unavailable(
    monkeypatch,
) -> None:
    events: list[str] = []

    class FakeMediaMtx:
        def list_paths(self) -> list[dict]:
            events.append("live-readiness")
            return []

    class FakeStreamManager:
        def __init__(self, media_client) -> None:
            self.media_client = media_client

        async def restore(self, specs) -> None:
            events.append("live-restored")

        async def shutdown(self) -> None:
            events.append("live-shutdown")

    class FakeCoordinator:
        async def start(self) -> None:
            events.append("recording-started")

        async def shutdown(self) -> None:
            events.append("recording-shutdown")

    class FakeSession:
        async def __aenter__(self):
            return self

        async def __aexit__(self, *_):
            return None

    monkeypatch.setattr(main_module, "MediaMtxClient", FakeMediaMtx)
    monkeypatch.setattr(main_module, "StreamManager", FakeStreamManager)
    monkeypatch.setattr(main_module, "RecordingCoordinator", lambda **_: FakeCoordinator())
    monkeypatch.setattr(main_module, "session_factory", lambda: FakeSession())

    async def empty_specs(_):
        return []

    monkeypatch.setattr(main_module, "load_current_stream_specs", empty_specs)

    async with main_module.lifespan(app):
        assert events == ["live-readiness", "live-restored", "recording-started"]

    assert events == [
        "live-readiness",
        "live-restored",
        "recording-started",
        "recording-shutdown",
        "live-shutdown",
    ]
