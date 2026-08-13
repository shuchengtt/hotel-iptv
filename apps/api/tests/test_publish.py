import asyncio
from dataclasses import dataclass
from uuid import UUID

import pytest
import pytest_asyncio
from sqlalchemy import delete, select, update

from iptv_api.dependencies import session_factory
from iptv_api.main import app
from iptv_api.models import (
    Admin,
    AuditLog,
    CurrentPublishedVersion,
    DraftChannel,
    PublishedVersion,
)
from iptv_api.security import encrypt_source_secret
from iptv_api.services.probe import ProbeResult
from iptv_api.services.publish import (
    PublishInProgress,
    PublishRejected,
    PublishService,
    get_publish_job,
)


class FakeProbe:
    def __init__(self, *, compatible: bool = True) -> None:
        self.compatible = compatible
        self.sources = []

    def probe(self, source) -> ProbeResult:
        self.sources.append(source)
        return ProbeResult(
            video_codec="h264",
            audio_codec="aac",
            width=1920,
            height=1080,
            frame_rate=25.0,
            bitrate_bps=4_000_000,
            compatible=self.compatible,
        )


class FakeStreamManager:
    def __init__(self) -> None:
        self.candidates: list[tuple[UUID, object]] = []
        self.ready_paths: list[tuple[str, int]] = []
        self.activated = []
        self.restored: list[list] = []
        self.stopped_candidates: list[UUID] = []
        self.stopped_channels: list[UUID] = []
        self.fail_path_prefix: str | None = None

    async def start_candidate(self, job_id, spec) -> str:
        self.candidates.append((job_id, spec))
        return f"/_candidate/{job_id}/{spec.slug}"

    async def wait_ready(self, path: str, timeout_seconds: int) -> None:
        self.ready_paths.append((path, timeout_seconds))
        if self.fail_path_prefix and path.startswith(self.fail_path_prefix):
            raise TimeoutError("候选流未就绪")

    async def activate(self, spec) -> None:
        self.activated.append(spec)

    async def restore(self, specs: list) -> None:
        self.restored.append(specs)

    async def stop_candidates(self, job_id: UUID) -> None:
        self.stopped_candidates.append(job_id)

    async def stop(self, channel_id: UUID) -> None:
        self.stopped_channels.append(channel_id)


class FakeWsHub:
    def __init__(self) -> None:
        self.events: list[dict] = []

    async def broadcast(self, event: dict) -> None:
        self.events.append(event)


def test_publish_routes_are_registered() -> None:
    expected = {
        "/api/v1/admin/publish",
        "/api/v1/admin/publish/current",
        "/api/v1/admin/publish/jobs/{job_id}",
    }

    assert expected <= set(app.openapi()["paths"])


@dataclass
class PublishState:
    actor_id: UUID
    channel: DraftChannel
    old_version_id: UUID
    old_version_number: int
    previous_current_id: UUID | None
    original_channels: dict[UUID, dict]


@pytest_asyncio.fixture
async def publish_state(db_session) -> PublishState:
    channels = (await db_session.scalars(select(DraftChannel))).all()
    admin = await db_session.scalar(select(Admin).order_by(Admin.created_at).limit(1))
    assert channels and admin is not None
    channel = next(item for item in channels if item.slug == "cctv1")
    previous_current = await db_session.scalar(select(CurrentPublishedVersion))
    previous_current_id = (
        previous_current.published_version_id if previous_current else None
    )
    original_channels = {
        item.id: {
            "enabled": item.enabled,
            "source_type": item.source_type,
            "source_url": item.source_url,
            "source_username": item.source_username,
            "source_password_encrypted": item.source_password_encrypted,
            "source_headers_encrypted": dict(item.source_headers_encrypted),
        }
        for item in channels
    }

    await db_session.execute(delete(CurrentPublishedVersion))
    for item in channels:
        item.enabled = item.id == channel.id
    channel.source_type = "rtsp"
    channel.source_url = "rtsp://new.example/cctv1"
    channel.source_username = "viewer"
    channel.source_password_encrypted = encrypt_source_secret("new-password")
    channel.source_headers_encrypted = {
        "Authorization": encrypt_source_secret("Bearer new-secret")
    }
    old_version = PublishedVersion(
        public_payload={
            "hotel": None,
            "channels": [
                {
                    "id": str(channel.id),
                    "number": channel.number,
                    "name": channel.name,
                    "slug": channel.slug,
                    "logo_asset_id": None,
                    "sort_order": channel.sort_order,
                    "media_path": channel.media_path,
                }
            ],
            "announcements": [],
        },
        private_source_payload_encrypted={
            "channels": [
                {
                    "id": str(channel.id),
                    "slug": channel.slug,
                    "source_type": "rtsp",
                    "source_url": "rtsp://old.example/cctv1",
                    "source_username": None,
                    "source_password_encrypted": None,
                    "source_headers_encrypted": {},
                }
            ]
        },
    )
    db_session.add(old_version)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=old_version.id))
    await db_session.commit()

    state = PublishState(
        actor_id=admin.id,
        channel=channel,
        old_version_id=old_version.id,
        old_version_number=old_version.version,
        previous_current_id=previous_current_id,
        original_channels=original_channels,
    )
    try:
        yield state
    finally:
        await db_session.rollback()
        await db_session.execute(delete(CurrentPublishedVersion))
        db_session.expunge_all()
        if state.previous_current_id is not None:
            db_session.add(
                CurrentPublishedVersion(
                    published_version_id=state.previous_current_id
                )
            )
        for channel_id, values in original_channels.items():
            await db_session.execute(
                update(DraftChannel)
                .where(DraftChannel.id == channel_id)
                .values(**values)
            )
        await db_session.execute(
            delete(AuditLog).where(
                AuditLog.action.in_(["发布成功", "发布失败"]),
                AuditLog.actor_admin_id == state.actor_id,
            )
        )
        await db_session.commit()


@pytest.mark.asyncio
async def test_publish_switches_only_after_candidate_and_production_are_ready(
    db_session, publish_state
) -> None:
    manager = FakeStreamManager()
    hub = FakeWsHub()
    service = PublishService(db_session, FakeProbe(), manager, hub)

    result = await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == result.id
    assert result.version > publish_state.old_version_number
    assert manager.ready_paths[0][0].startswith("/_candidate/")
    assert manager.ready_paths[0][1] == 20
    assert manager.ready_paths[1] == ("/live/cctv1", 20)
    assert [spec.source_url for spec in manager.activated] == [
        "rtsp://new.example/cctv1"
    ]
    assert manager.stopped_candidates == [result.job_id]
    assert hub.events == [{"type": "config_published", "version": result.version}]
    job = await get_publish_job(db_session, result.job_id)
    assert job is not None
    assert (job.status, job.version, job.message) == (
        "succeeded",
        result.version,
        "配置发布成功",
    )

    persisted = await db_session.get(PublishedVersion, result.id)
    assert persisted is not None
    assert "source_url" not in str(persisted.public_payload)
    private = persisted.private_source_payload_encrypted["channels"][0]
    assert private["source_password_encrypted"] != "new-password"
    assert "new-secret" not in str(private)


@pytest.mark.asyncio
async def test_failed_candidate_keeps_old_version_and_restores_old_specs(
    db_session, publish_state
) -> None:
    manager = FakeStreamManager()
    manager.fail_path_prefix = "/_candidate/"
    hub = FakeWsHub()
    service = PublishService(db_session, FakeProbe(), manager, hub)

    with pytest.raises(PublishRejected) as rejected:
        await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == publish_state.old_version_id
    assert len(manager.restored) == 1
    assert [spec.source_url for spec in manager.restored[0]] == [
        "rtsp://old.example/cctv1"
    ]
    assert manager.stopped_candidates == [rejected.value.job_id]
    assert hub.events == []
    failure = await db_session.get(AuditLog, rejected.value.job_id)
    assert failure is not None
    assert failure.action == "发布失败"
    assert failure.level == "error"


@pytest.mark.asyncio
async def test_incompatible_source_rejects_before_starting_candidate(
    db_session, publish_state
) -> None:
    manager = FakeStreamManager()
    service = PublishService(db_session, FakeProbe(compatible=False), manager, FakeWsHub())

    with pytest.raises(PublishRejected):
        await service.publish(publish_state.actor_id)

    assert manager.candidates == []
    assert manager.activated == []


@pytest.mark.asyncio
async def test_partial_production_failure_restores_previous_production(
    db_session, publish_state
) -> None:
    manager = FakeStreamManager()
    manager.fail_path_prefix = "/live/"
    hub = FakeWsHub()
    service = PublishService(db_session, FakeProbe(), manager, hub)

    with pytest.raises(PublishRejected):
        await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == publish_state.old_version_id
    assert len(manager.activated) == 1
    assert [spec.source_url for spec in manager.restored[0]] == [
        "rtsp://old.example/cctv1"
    ]
    assert hub.events == []


@pytest.mark.asyncio
async def test_postgres_advisory_lock_rejects_duplicate_publish(
    db_session, publish_state
) -> None:
    entered = asyncio.Event()
    release = asyncio.Event()

    class BlockingStreamManager(FakeStreamManager):
        async def wait_ready(self, path: str, timeout_seconds: int) -> None:
            await super().wait_ready(path, timeout_seconds)
            if path.startswith("/_candidate/"):
                entered.set()
                await release.wait()

    first_manager = BlockingStreamManager()
    first = PublishService(db_session, FakeProbe(), first_manager, FakeWsHub())
    first_task = asyncio.create_task(first.publish(publish_state.actor_id))
    await asyncio.wait_for(entered.wait(), timeout=2)

    async with session_factory() as second_session:
        second = PublishService(
            second_session, FakeProbe(), FakeStreamManager(), FakeWsHub()
        )
        with pytest.raises(PublishInProgress):
            await second.publish(publish_state.actor_id)

    release.set()
    await first_task


@pytest.mark.asyncio
async def test_publish_lock_is_held_until_candidate_cleanup_finishes(
    db_session, publish_state
) -> None:
    cleanup_entered = asyncio.Event()
    release_cleanup = asyncio.Event()

    class BlockingCleanupManager(FakeStreamManager):
        async def stop_candidates(self, job_id: UUID) -> None:
            self.stopped_candidates.append(job_id)
            cleanup_entered.set()
            await release_cleanup.wait()

    first = PublishService(
        db_session, FakeProbe(), BlockingCleanupManager(), FakeWsHub()
    )
    first_task = asyncio.create_task(first.publish(publish_state.actor_id))
    await asyncio.wait_for(cleanup_entered.wait(), timeout=2)

    try:
        async with session_factory() as second_session:
            second = PublishService(
                second_session, FakeProbe(), FakeStreamManager(), FakeWsHub()
            )
            with pytest.raises(PublishInProgress):
                await second.publish(publish_state.actor_id)
    finally:
        release_cleanup.set()
        await first_task
