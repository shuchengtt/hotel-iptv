import asyncio
from collections.abc import Awaitable, Callable
from uuid import uuid4

import pytest
from sqlalchemy import delete

from iptv_api.models import CurrentPublishedVersion, PublishedVersion
from iptv_api.services.recording_coordinator import (
    RecordingCoordinator,
    RecordingSpec,
    load_current_recording_specs,
)
from iptv_api.services.recordings import RecorderConnectionError


class FakeRecorderControl:
    def __init__(self, configs: dict[str, dict] | None = None) -> None:
        self.configs = configs or {}
        self.events: list[tuple[str, str, dict | None]] = []
        self.fail = False

    def list_path_configs(self) -> list[dict]:
        if self.fail:
            raise RecorderConnectionError()
        return [{"name": name, **config} for name, config in self.configs.items()]

    def add_path(self, name: str, config: dict) -> None:
        self.events.append(("add", name, dict(config)))
        self.configs[name] = dict(config)

    def replace_path(self, name: str, config: dict) -> None:
        self.events.append(("replace", name, dict(config)))
        self.configs[name] = dict(config)

    def delete_path(self, name: str) -> bool:
        self.events.append(("delete", name, None))
        self.configs.pop(name, None)
        return True


class FakeRecordingManager:
    def __init__(self, state: str = "normal") -> None:
        self.state = state
        self.ordinary_cleanup_calls = 0
        self.emergency_cleanup_targets: list[int] = []
        self.fail = False
        self.emergency_error: Exception | None = None
        self.recovers_after_cleanup = False
        self.total_bytes = 100
        self.free_bytes = 50
        self.pause_threshold_bytes = 25

    def storage(self) -> dict:
        if self.fail:
            raise RecorderConnectionError()
        return {
            "state": self.state,
            "total_bytes": self.total_bytes,
            "used_bytes": self.total_bytes - self.free_bytes,
            "free_bytes": self.free_bytes,
            "pause_threshold_bytes": self.pause_threshold_bytes,
        }

    def cleanup(self) -> dict:
        self.ordinary_cleanup_calls += 1
        return {"deleted_paths": [], "skipped_active_paths": [], "reclaimed_bytes": 0}

    def emergency_cleanup(self, *, target_free_bytes: int) -> dict:
        self.emergency_cleanup_targets.append(target_free_bytes)
        if self.emergency_error is not None:
            raise self.emergency_error
        if self.recovers_after_cleanup:
            self.state = "normal"
            self.free_bytes = target_free_bytes
        return {"deleted_paths": [], "skipped_active_paths": [], "reclaimed_bytes": 0}


async def eventually(predicate: Callable[[], bool]) -> None:
    loop = asyncio.get_running_loop()
    deadline = loop.time() + 2
    while loop.time() < deadline:
        if predicate():
            return
        await asyncio.sleep(0.01)
    raise AssertionError("condition was not reached")


def coordinator_for(
    specs: list[RecordingSpec],
    control: FakeRecorderControl,
    manager: FakeRecordingManager,
) -> RecordingCoordinator:
    async def load_specs() -> list[RecordingSpec]:
        return specs

    return RecordingCoordinator(
        recorder_control=control,
        recording_manager=manager,
        load_specs=load_specs,
        interval_seconds=3600,
    )


@pytest.mark.asyncio
async def test_load_current_recording_specs_uses_only_published_public_channels(
    db_session,
) -> None:
    channel_id = uuid4()
    await db_session.execute(delete(CurrentPublishedVersion))
    version = PublishedVersion(
        public_payload={
            "channels": [
                {"id": str(channel_id), "media_path": "/live/cctv1"},
            ]
        },
        private_source_payload_encrypted={"channels": "must not be read"},
    )
    db_session.add(version)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=version.id))
    await db_session.flush()

    assert await load_current_recording_specs(db_session) == [
        RecordingSpec(
            channel_id=channel_id,
            path="live/cctv1",
            source_url="rtsp://mediamtx:8554/live/cctv1",
        )
    ]


@pytest.mark.asyncio
async def test_reconcile_adds_missing_replaces_changed_and_deletes_stale_paths() -> None:
    wanted = RecordingSpec(uuid4(), "live/cctv1", "rtsp://mediamtx:8554/live/cctv1")
    control = FakeRecorderControl(
        {
            "live/cctv1": {
                "source": "rtsp://old.example/cctv1",
                "sourceOnDemand": True,
                "rtspTransport": "udp",
                "record": False,
            },
            "live/stale": {"source": "rtsp://mediamtx:8554/live/stale"},
        }
    )
    coordinator = coordinator_for([wanted], control, FakeRecordingManager())

    await coordinator.start()
    coordinator.request_reconcile()
    await eventually(lambda: len(control.events) == 2)
    await eventually(lambda: coordinator.status()["state"] == "synced")
    await coordinator.shutdown()

    assert control.events == [
        (
            "replace",
            "live/cctv1",
            {
                "source": "rtsp://mediamtx:8554/live/cctv1",
                "sourceOnDemand": False,
                "rtspTransport": "tcp",
                "record": True,
            },
        ),
        ("delete", "live/stale", None),
    ]


@pytest.mark.asyncio
async def test_reconcile_adds_missing_path_with_recording_enabled() -> None:
    wanted = RecordingSpec(uuid4(), "live/cctv1", "rtsp://mediamtx:8554/live/cctv1")
    control = FakeRecorderControl()
    coordinator = coordinator_for([wanted], control, FakeRecordingManager())

    await coordinator.start()
    coordinator.request_reconcile()
    await eventually(lambda: bool(control.events))
    await coordinator.shutdown()

    assert control.events == [
        (
            "add",
            "live/cctv1",
            {
                "source": "rtsp://mediamtx:8554/live/cctv1",
                "sourceOnDemand": False,
                "rtspTransport": "tcp",
                "record": True,
            },
        )
    ]


@pytest.mark.asyncio
async def test_paused_capacity_disables_recording_and_recovery_restores_it() -> None:
    wanted = RecordingSpec(uuid4(), "live/cctv1", "rtsp://mediamtx:8554/live/cctv1")
    control = FakeRecorderControl()
    manager = FakeRecordingManager(state="paused")
    coordinator = coordinator_for([wanted], control, manager)

    await coordinator.start()
    try:
        coordinator.request_reconcile()
        await eventually(lambda: bool(control.events))
        assert manager.emergency_cleanup_targets == [25]
        assert manager.ordinary_cleanup_calls == 0
        assert control.events[-1][2] is not None
        assert control.events[-1][2]["record"] is False

        manager.state = "normal"
        coordinator.request_reconcile()
        await eventually(lambda: len(control.events) == 2)
    finally:
        await coordinator.shutdown()

    assert control.events[-1] == (
        "replace",
        "live/cctv1",
        {
            "source": "rtsp://mediamtx:8554/live/cctv1",
            "sourceOnDemand": False,
            "rtspTransport": "tcp",
            "record": True,
        },
    )


@pytest.mark.asyncio
async def test_cleanup_rejection_still_disables_recording_on_small_volume() -> None:
    wanted = RecordingSpec(uuid4(), "live/cctv1", "rtsp://mediamtx:8554/live/cctv1")
    control = FakeRecorderControl(
        {
            "live/cctv1": {
                "source": "rtsp://mediamtx:8554/live/cctv1",
                "sourceOnDemand": False,
                "rtspTransport": "tcp",
                "record": True,
            }
        }
    )
    manager = FakeRecordingManager(state="paused")
    manager.total_bytes = 50 * 1024**3
    manager.free_bytes = 1
    manager.pause_threshold_bytes = 50 * 1024**3
    manager.emergency_error = RuntimeError("target rejected")
    coordinator = coordinator_for([wanted], control, manager)

    await coordinator.start()
    try:
        coordinator.request_reconcile()
        await eventually(lambda: bool(control.events))
        await eventually(lambda: coordinator.status()["last_error"] == "录像清理失败")
    finally:
        await coordinator.shutdown()

    assert manager.emergency_cleanup_targets == [50 * 1024**3]
    assert control.events == [
        (
            "replace",
            "live/cctv1",
            {
                "source": "rtsp://mediamtx:8554/live/cctv1",
                "sourceOnDemand": False,
                "rtspTransport": "tcp",
                "record": False,
            },
        )
    ]
    assert coordinator.status() == {
        "state": "pending_sync",
        "last_error": "录像清理失败",
    }


@pytest.mark.asyncio
async def test_successful_cleanup_restores_recording_after_capacity_recovers() -> None:
    wanted = RecordingSpec(uuid4(), "live/cctv1", "rtsp://mediamtx:8554/live/cctv1")
    control = FakeRecorderControl(
        {
            "live/cctv1": {
                "source": "rtsp://mediamtx:8554/live/cctv1",
                "sourceOnDemand": False,
                "rtspTransport": "tcp",
                "record": False,
            }
        }
    )
    manager = FakeRecordingManager(state="paused")
    manager.recovers_after_cleanup = True
    coordinator = coordinator_for([wanted], control, manager)

    await coordinator.start()
    try:
        coordinator.request_reconcile()
        await eventually(lambda: bool(control.events))
        await eventually(lambda: coordinator.status()["state"] == "synced")
    finally:
        await coordinator.shutdown()

    assert control.events[-1][2] is not None
    assert control.events[-1][2]["record"] is True
    assert coordinator.status() == {"state": "synced", "last_error": None}


@pytest.mark.asyncio
async def test_recorder_or_manager_failure_is_recorded_for_retry_without_raising() -> None:
    wanted = RecordingSpec(uuid4(), "live/cctv1", "rtsp://mediamtx:8554/live/cctv1")
    control = FakeRecorderControl()
    manager = FakeRecordingManager()
    manager.fail = True
    coordinator = coordinator_for([wanted], control, manager)

    await coordinator.start()
    coordinator.request_reconcile()
    await eventually(lambda: coordinator.status()["last_error"] == "录像服务异常")
    await coordinator.shutdown()

    assert control.events == []
    assert coordinator.status()["last_error"] == "录像服务异常"


@pytest.mark.asyncio
async def test_repeated_publish_notifications_coalesce_to_one_pending_reconcile() -> None:
    wanted = RecordingSpec(uuid4(), "live/cctv1", "rtsp://mediamtx:8554/live/cctv1")
    control = FakeRecorderControl()
    coordinator = coordinator_for([wanted], control, FakeRecordingManager())

    await coordinator.start()
    coordinator.request_reconcile()
    coordinator.request_reconcile()
    coordinator.request_reconcile()
    await eventually(lambda: bool(control.events))
    await asyncio.sleep(0)
    await coordinator.shutdown()

    assert control.events == [
        (
            "add",
            "live/cctv1",
            {
                "source": "rtsp://mediamtx:8554/live/cctv1",
                "sourceOnDemand": False,
                "rtspTransport": "tcp",
                "record": True,
            },
        )
    ]


@pytest.mark.asyncio
async def test_shutdown_cancels_and_joins_background_task() -> None:
    coordinator = coordinator_for([], FakeRecorderControl(), FakeRecordingManager())

    await coordinator.start()
    task = coordinator._task
    await coordinator.shutdown()

    assert task is not None
    assert task.done()
    assert coordinator._task is None
