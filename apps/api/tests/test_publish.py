import asyncio
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from uuid import UUID, uuid4

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import delete, select, update

from iptv_api.dependencies import session_factory
from iptv_api.main import app
from iptv_api.models import (
    Admin,
    AuditLog,
    CurrentPublishedVersion,
    DraftChannel,
    PublishedVersion,
    VodEpisode,
    VodTitle,
)
from iptv_api.schemas import build_published_snapshot
from iptv_api.security import decrypt_source_secret, encrypt_source_secret
from iptv_api.services.probe import ProbeResult
from iptv_api.services.publish import (
    PublishInProgress,
    PublishRejected,
    PublishService,
    get_publish_job,
)
from iptv_api.services.stream_profile import StreamCharacteristics
from iptv_api.services.hls_readiness import HlsCharacteristics


class BrokenRecordingCoordinator:
    def __init__(self) -> None:
        self.calls = 0

    def request_reconcile(self) -> None:
        self.calls += 1
        raise RuntimeError("recorder unavailable")


class FakeProbe:
    def __init__(
        self,
        *,
        compatible: bool = True,
        processing_profile: str = "copy",
        audio_codec: str = "aac",
        av_offset_ms: int = 0,
    ) -> None:
        self.compatible = compatible
        self.processing_profile = processing_profile
        self.audio_codec = audio_codec
        self.av_offset_ms = av_offset_ms
        self.sources = []

    def probe(self, source) -> ProbeResult:
        self.sources.append(source)
        characteristics = StreamCharacteristics(
            video_codec="h264",
            video_profile="High",
            video_level=41,
            pixel_format="yuv420p",
            width=1920,
            height=1080,
            frame_rate=25.0,
            video_bitrate_bps=3_872_000,
            audio_codec=self.audio_codec,
            audio_sample_rate=48_000,
            audio_channels=2,
            audio_bitrate_bps=128_000,
            gop_seconds=2.0,
            av_offset_ms=self.av_offset_ms,
            timestamp_discontinuities=0,
            decode_errors=0,
        )
        return ProbeResult(
            video_codec="h264",
            audio_codec=self.audio_codec,
            width=1920,
            height=1080,
            frame_rate=25.0,
            bitrate_bps=4_000_000,
            compatible=self.compatible,
            characteristics=characteristics,
            processing_profile=(
                self.processing_profile if self.compatible else None
            ),
        )


class FakeStreamManager:
    def __init__(self) -> None:
        self.events: list[str] = []
        self.candidates: list[tuple[UUID, object]] = []
        self.ready_paths: list[tuple[str, int]] = []
        self.activated = []
        self.restored: list[list] = []
        self.stopped_candidates: list[UUID] = []
        self.stopped_channels: list[UUID] = []
        self.fail_path_prefix: str | None = None
        self.fail_stop_candidates = False
        self.fail_restore = False
        self.verified_outputs: list[tuple[object, HlsCharacteristics]] = []

    async def start_candidate(self, job_id, spec) -> str:
        self.events.append(f"candidate:{spec.slug}")
        self.candidates.append((job_id, spec))
        return f"/_candidate/{job_id}/{spec.slug}"

    async def wait_ready(
        self, path: str, timeout_seconds: int
    ) -> HlsCharacteristics:
        self.ready_paths.append((path, timeout_seconds))
        if self.fail_path_prefix and path.startswith(self.fail_path_prefix):
            raise TimeoutError("候选流未就绪")
        return HlsCharacteristics("h264", "aac", 1920, 1080, 25.0, 4_192_000)

    async def mark_hls_ready(
        self, spec, characteristics: HlsCharacteristics
    ) -> None:
        self.verified_outputs.append((spec, characteristics))

    async def activate(self, spec) -> None:
        self.events.append(f"activate:{spec.slug}")
        self.activated.append(spec)

    async def restore(self, specs: list) -> None:
        self.restored.append(specs)
        if self.fail_restore:
            raise RuntimeError("restore exploded")

    async def stop_candidates(self, job_id: UUID) -> None:
        self.events.append("stop-candidates")
        self.stopped_candidates.append(job_id)
        if self.fail_stop_candidates:
            raise RuntimeError("cleanup exploded")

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


@pytest.mark.asyncio
async def test_publish_routes_require_admin_authentication() -> None:
    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        assert (await client.get("/api/v1/admin/publish/current")).status_code == 401
        job = await client.get(f"/api/v1/admin/publish/jobs/{UUID(int=1)}")
        assert job.status_code == 401
        assert (await client.post("/api/v1/admin/publish")).status_code == 401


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
            "name": item.name,
            "enabled": item.enabled,
            "source_type": item.source_type,
            "source_url": item.source_url,
            "source_username": item.source_username,
            "source_password_encrypted": item.source_password_encrypted,
            "source_headers_encrypted": dict(item.source_headers_encrypted),
            "source_mode": item.source_mode,
            "multicast_address": item.multicast_address,
            "multicast_port": item.multicast_port,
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
    assert manager.events.index("stop-candidates") < manager.events.index(
        "activate:cctv1"
    )
    assert manager.stopped_candidates == [result.job_id]
    assert len(manager.verified_outputs) == 1
    assert manager.verified_outputs[0][0].slug == "cctv1"
    assert manager.verified_outputs[0][1].audio_codec == "aac"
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
    assert "source_url" not in private
    assert decrypt_source_secret(private["source_url_encrypted"]) == (
        "rtsp://new.example/cctv1"
    )
    assert private["source_password_encrypted"] != "new-password"
    assert "new-secret" not in str(private)
    assert private["processing_profile"] == "copy"
    assert private["probe_characteristics"]["video_codec"] == "h264"
    assert private["probe_characteristics"]["audio_codec"] == "aac"
    assert manager.activated[0].processing_profile == "copy"


@pytest.mark.asyncio
async def test_publish_persists_audio_transcode_profile_in_executable_snapshot(
    db_session, publish_state
) -> None:
    manager = FakeStreamManager()
    probe = FakeProbe(
        processing_profile="audio_transcode",
        audio_codec="mp2",
    )
    service = PublishService(db_session, probe, manager, FakeWsHub())

    result = await service.publish(publish_state.actor_id)

    persisted = await db_session.get(PublishedVersion, result.id)
    assert persisted is not None
    private = persisted.private_source_payload_encrypted["channels"][0]
    assert private["processing_profile"] == "audio_transcode"
    assert private["probe_characteristics"]["video_codec"] == "h264"
    assert private["probe_characteristics"]["audio_codec"] == "mp2"
    assert manager.candidates[0][1].processing_profile == "audio_transcode"
    assert manager.activated[0].processing_profile == "audio_transcode"


def _vod_episode(title_id: UUID, *, number: int, enabled: bool = True) -> VodEpisode:
    return VodEpisode(
        title_id=title_id,
        episode_number=number,
        name=f"第 {number} 集",
        storage_key=f"{uuid4()}.mp4",
        original_filename=f"episode-{number}.mp4",
        content_type="video/mp4",
        size_bytes=1024,
        duration_ms=60_000,
        width=1280,
        height=720,
        video_codec="h264",
        audio_codec="aac",
        sort_order=number,
        enabled=enabled,
    )


@pytest.mark.asyncio
async def test_snapshot_includes_only_enabled_vod_in_stable_order(db_session) -> None:
    await db_session.execute(delete(VodEpisode))
    await db_session.execute(delete(VodTitle))
    first = VodTitle(
        title="先显示",
        category="animation",
        introduction="动画介绍",
        sort_order=10,
        enabled=True,
    )
    second = VodTitle(
        title="后显示",
        category="movie",
        introduction="电影介绍",
        sort_order=20,
        enabled=True,
    )
    hidden = VodTitle(
        title="已停用",
        category="variety",
        introduction="",
        sort_order=0,
        enabled=False,
    )
    db_session.add_all([first, second, hidden])
    await db_session.flush()
    db_session.add_all(
        [
            _vod_episode(first.id, number=2),
            _vod_episode(first.id, number=1),
            _vod_episode(first.id, number=3, enabled=False),
            _vod_episode(second.id, number=1),
            _vod_episode(hidden.id, number=1),
        ]
    )
    await db_session.flush()

    snapshot = await db_session.run_sync(build_published_snapshot)

    assert [item["title"] for item in snapshot.public_payload["vod"]] == [
        "先显示",
        "后显示",
    ]
    assert [
        item["episode_number"]
        for item in snapshot.public_payload["vod"][0]["episodes"]
    ] == [1, 2]
    assert "original_filename" not in str(snapshot.public_payload["vod"])
    await db_session.rollback()


@pytest.mark.asyncio
async def test_publish_rejects_enabled_vod_without_episode(
    db_session, publish_state, tmp_path
) -> None:
    await db_session.execute(delete(VodEpisode))
    await db_session.execute(delete(VodTitle))
    await db_session.commit()
    title = VodTitle(
        title="空节目",
        category="tv_series",
        introduction="",
        enabled=True,
    )
    db_session.add(title)
    await db_session.commit()
    title_id = title.id
    service = PublishService(
        db_session,
        FakeProbe(),
        FakeStreamManager(),
        FakeWsHub(),
        vod_dir=tmp_path,
    )

    with pytest.raises(PublishRejected, match="至少需要一个"):
        await service.publish(publish_state.actor_id)

    await db_session.execute(delete(VodTitle).where(VodTitle.id == title_id))
    await db_session.commit()


@pytest.mark.asyncio
async def test_publish_rejects_missing_vod_file(
    db_session, publish_state, tmp_path
) -> None:
    await db_session.execute(delete(VodEpisode))
    await db_session.execute(delete(VodTitle))
    await db_session.commit()
    title = VodTitle(
        title="文件缺失",
        category="movie",
        introduction="",
        enabled=True,
    )
    db_session.add(title)
    await db_session.flush()
    episode = _vod_episode(title.id, number=1)
    db_session.add(episode)
    await db_session.commit()
    title_id = title.id
    episode_id = episode.id
    service = PublishService(
        db_session,
        FakeProbe(),
        FakeStreamManager(),
        FakeWsHub(),
        vod_dir=tmp_path,
    )

    with pytest.raises(PublishRejected, match="本地文件不存在"):
        await service.publish(publish_state.actor_id)

    await db_session.execute(delete(VodEpisode).where(VodEpisode.id == episode_id))
    await db_session.execute(delete(VodTitle).where(VodTitle.id == title_id))
    await db_session.commit()


@pytest.mark.asyncio
async def test_publish_accepts_existing_vod_file(
    db_session, publish_state, tmp_path: Path
) -> None:
    await db_session.execute(delete(VodEpisode))
    await db_session.execute(delete(VodTitle))
    await db_session.commit()
    title = VodTitle(
        title="可发布电影",
        category="movie",
        introduction="本地演示",
        enabled=True,
    )
    db_session.add(title)
    await db_session.flush()
    episode = _vod_episode(title.id, number=1)
    db_session.add(episode)
    media_dir = tmp_path / "media"
    media_dir.mkdir()
    (media_dir / episode.storage_key).write_bytes(b"local-media")
    await db_session.commit()
    service = PublishService(
        db_session,
        FakeProbe(),
        FakeStreamManager(),
        FakeWsHub(),
        vod_dir=tmp_path,
    )

    result = await service.publish(publish_state.actor_id)

    persisted = await db_session.get(PublishedVersion, result.id)
    assert persisted is not None
    assert persisted.public_payload["vod"][0]["title"] == "可发布电影"
    await db_session.execute(delete(VodEpisode).where(VodEpisode.id == episode.id))
    await db_session.execute(delete(VodTitle).where(VodTitle.id == title.id))
    await db_session.commit()


@pytest.mark.asyncio
async def test_publish_skips_probe_when_only_channel_metadata_changes(
    db_session, publish_state
) -> None:
    channel = publish_state.channel
    channel.name = f"{channel.name}（更新）"
    channel.source_mode = "unicast"
    channel.source_type = "rtsp"
    channel.source_url = "rtsp://old.example/cctv1"
    channel.source_username = None
    channel.source_password_encrypted = None
    channel.source_headers_encrypted = {}
    probe = FakeProbe(compatible=False)
    manager = FakeStreamManager()
    service = PublishService(db_session, probe, manager, FakeWsHub())

    result = await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == result.id
    assert probe.sources == []
    assert manager.candidates == []
    assert manager.activated == []


@pytest.mark.asyncio
async def test_multicast_probe_failure_keeps_current_version(
    db_session, publish_state
) -> None:
    channel = publish_state.channel
    channel.source_mode = "multicast"
    channel.multicast_address = "239.3.1.129"
    channel.multicast_port = 8008
    probe = FakeProbe(compatible=False)
    manager = FakeStreamManager()
    hub = FakeWsHub()
    service = PublishService(db_session, probe, manager, hub)

    with pytest.raises(PublishRejected):
        await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == publish_state.old_version_id
    assert len(probe.sources) == 1
    assert probe.sources[0].source_type == "udp_multicast"
    assert probe.sources[0].source_url.startswith("udp://@239.3.1.129:8008?")
    assert manager.candidates == []
    assert manager.activated == []
    assert hub.events == []


@pytest.mark.asyncio
async def test_publish_encrypts_url_userinfo_and_query_token(
    db_session, publish_state
) -> None:
    secret_url = "rtsp://url-user:url-pass@new.example/cctv1?token=query-secret"
    publish_state.channel.source_url = secret_url
    service = PublishService(
        db_session, FakeProbe(), FakeStreamManager(), FakeWsHub()
    )

    result = await service.publish(publish_state.actor_id)

    persisted = await db_session.get(PublishedVersion, result.id)
    assert persisted is not None
    private = persisted.private_source_payload_encrypted["channels"][0]
    assert "source_url" not in private
    assert secret_url not in str(private)
    assert decrypt_source_secret(private["source_url_encrypted"]) == secret_url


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
@pytest.mark.parametrize(
    ("fail_cleanup", "fail_restore", "expected_fragments"),
    [
        (True, False, ["candidate_cleanup", "cleanup exploded"]),
        (False, True, ["production_restore", "restore exploded"]),
        (
            True,
            True,
            [
                "candidate_cleanup",
                "cleanup exploded",
                "production_restore",
                "restore exploded",
            ],
        ),
    ],
)
async def test_rollback_failure_is_audited_explicitly_and_attempts_both_steps(
    db_session,
    publish_state,
    fail_cleanup,
    fail_restore,
    expected_fragments,
) -> None:
    manager = FakeStreamManager()
    manager.fail_path_prefix = "/_candidate/"
    manager.fail_stop_candidates = fail_cleanup
    manager.fail_restore = fail_restore
    service = PublishService(db_session, FakeProbe(), manager, FakeWsHub())

    with pytest.raises(PublishRejected) as rejected:
        await service.publish(publish_state.actor_id)

    job = await get_publish_job(db_session, rejected.value.job_id)
    assert job is not None
    assert job.status == "rollback_failed"
    for fragment in expected_fragments:
        assert fragment in job.message
    assert manager.stopped_candidates == [rejected.value.job_id]
    assert len(manager.restored) == 1


@pytest.mark.asyncio
async def test_corrupt_previous_snapshot_is_recorded_as_publish_failure(
    db_session, publish_state
) -> None:
    await db_session.execute(delete(CurrentPublishedVersion))
    corrupt = PublishedVersion(
        public_payload={
            "channels": [
                {
                    "id": str(publish_state.channel.id),
                    "slug": "cctv1",
                    "media_path": "/live/cctv1",
                }
            ]
        },
        private_source_payload_encrypted={
            "channels": [
                {
                    "id": str(publish_state.channel.id),
                    "slug": "cctv1",
                    "source_type": "rtsp",
                    "source_url_encrypted": "not-a-fernet-token",
                    "source_username": None,
                    "source_password_encrypted": None,
                    "source_headers_encrypted": {},
                }
            ]
        },
    )
    db_session.add(corrupt)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=corrupt.id))
    await db_session.commit()
    service = PublishService(
        db_session, FakeProbe(), FakeStreamManager(), FakeWsHub()
    )

    with pytest.raises(PublishRejected) as rejected:
        await service.publish(publish_state.actor_id)

    job = await get_publish_job(db_session, rejected.value.job_id)
    assert job is not None
    assert job.status == "failed"


@pytest.mark.asyncio
async def test_commit_failure_rolls_back_runtime_and_records_failure(
    db_session, publish_state, monkeypatch
) -> None:
    manager = FakeStreamManager()
    service = PublishService(db_session, FakeProbe(), manager, FakeWsHub())
    original_commit = db_session.commit
    attempts = 0

    async def fail_first_commit() -> None:
        nonlocal attempts
        attempts += 1
        if attempts == 1:
            raise RuntimeError("commit exploded")
        await original_commit()

    monkeypatch.setattr(db_session, "commit", fail_first_commit)

    with pytest.raises(PublishRejected) as rejected:
        await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == publish_state.old_version_id
    assert manager.stopped_candidates == [rejected.value.job_id] * 2
    assert len(manager.restored) == 1
    job = await get_publish_job(db_session, rejected.value.job_id)
    assert job is not None
    assert job.status == "failed"


@pytest.mark.asyncio
async def test_only_removed_channel_commit_failure_restores_old_streams(
    db_session, publish_state, monkeypatch
) -> None:
    channel_id = publish_state.channel.id
    publish_state.channel.enabled = False
    manager = FakeStreamManager()
    service = PublishService(db_session, FakeProbe(), manager, FakeWsHub())
    original_commit = db_session.commit
    attempts = 0

    async def fail_first_commit() -> None:
        nonlocal attempts
        attempts += 1
        if attempts == 1:
            raise RuntimeError("commit exploded")
        await original_commit()

    monkeypatch.setattr(db_session, "commit", fail_first_commit)

    with pytest.raises(PublishRejected) as rejected:
        await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == publish_state.old_version_id
    assert manager.candidates == []
    assert manager.activated == []
    assert manager.stopped_channels == [channel_id]
    assert len(manager.restored) == 1
    assert [spec.source_url for spec in manager.restored[0]] == [
        "rtsp://old.example/cctv1"
    ]
    job = await get_publish_job(db_session, rejected.value.job_id)
    assert job is not None
    assert job.status == "failed"


@pytest.mark.asyncio
async def test_broadcast_failure_does_not_turn_committed_publish_into_error(
    db_session, publish_state
) -> None:
    class BrokenHub:
        async def broadcast(self, event: dict) -> None:
            raise RuntimeError("broadcast exploded")

    service = PublishService(
        db_session, FakeProbe(), FakeStreamManager(), BrokenHub()
    )

    result = await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    assert current is not None
    assert current.published_version_id == result.id


@pytest.mark.asyncio
async def test_recorder_notification_failure_does_not_change_committed_live_publish(
    db_session, publish_state
) -> None:
    coordinator = BrokenRecordingCoordinator()
    manager = FakeStreamManager()
    hub = FakeWsHub()
    service = PublishService(
        db_session,
        FakeProbe(),
        manager,
        hub,
        recording_coordinator=coordinator,
    )

    result = await service.publish(publish_state.actor_id)

    current = await db_session.scalar(select(CurrentPublishedVersion))
    audit = await db_session.get(AuditLog, result.job_id)
    assert current is not None
    assert current.published_version_id == result.id
    assert audit is not None
    assert audit.action == "发布成功"
    assert manager.restored == []
    assert hub.events == [{"type": "config_published", "version": result.version}]
    assert coordinator.calls == 1


@pytest.mark.asyncio
async def test_probe_and_ready_stages_run_channels_concurrently(
    db_session, publish_state
) -> None:
    second = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv2")
    )
    assert second is not None
    second.enabled = True
    second.source_type = "rtsp"
    second.source_url = "rtsp://new.example/cctv2"

    class ConcurrentProbe(FakeProbe):
        def __init__(self) -> None:
            super().__init__()
            self.active = 0
            self.max_active = 0
            self.lock = threading.Lock()

        def probe(self, source) -> ProbeResult:
            with self.lock:
                self.active += 1
                self.max_active = max(self.max_active, self.active)
            time.sleep(0.05)
            with self.lock:
                self.active -= 1
            return super().probe(source)

    class ConcurrentManager(FakeStreamManager):
        def __init__(self) -> None:
            super().__init__()
            self.active_by_stage = {"candidate": 0, "production": 0}
            self.max_by_stage = {"candidate": 0, "production": 0}

        async def wait_ready(self, path: str, timeout_seconds: int) -> None:
            stage = "candidate" if path.startswith("/_candidate/") else "production"
            self.active_by_stage[stage] += 1
            self.max_by_stage[stage] = max(
                self.max_by_stage[stage], self.active_by_stage[stage]
            )
            await asyncio.sleep(0.05)
            self.active_by_stage[stage] -= 1
            await super().wait_ready(path, timeout_seconds)

    probe = ConcurrentProbe()
    manager = ConcurrentManager()
    service = PublishService(db_session, probe, manager, FakeWsHub())

    await service.publish(publish_state.actor_id)

    assert probe.max_active >= 2
    assert manager.max_by_stage == {"candidate": 2, "production": 2}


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
