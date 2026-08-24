import asyncio
import logging
from collections.abc import Mapping
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Any, Protocol, cast
from uuid import UUID, uuid4

from pydantic import BaseModel
from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncSession

from iptv_api.models import (
    AuditLog,
    CurrentPublishedVersion,
    PublishedVersion,
)
from iptv_api.config import Settings
from iptv_api.schemas import build_published_snapshot
from iptv_api.security import decrypt_source_secret
from iptv_api.services.probe import (
    ProbeError,
    ProbeResult,
    SourceCredentials,
    SourceProbe,
)
from iptv_api.services.source_input import (
    published_multicast_source_url,
    published_source_mode,
)
from iptv_api.services.streams import SourceType, StreamManager, StreamSpec
from iptv_api.services.stream_profile import ProcessingProfile
from iptv_api.services.vod_media import VodMediaError, safe_vod_media_path


logger = logging.getLogger(__name__)
PUBLISH_LOCK_KEY = 0x49505456
READY_TIMEOUT_SECONDS = 20


class BroadcastHub(Protocol):
    async def broadcast(self, event: dict[str, Any]) -> None: ...


class RecordingReconciler(Protocol):
    def request_reconcile(self) -> None: ...


class PublishedVersionRead(BaseModel):
    id: UUID
    version: int
    created_at: datetime
    job_id: UUID


class PublishJobRead(BaseModel):
    id: UUID
    status: str
    version: int | None
    message: str
    created_at: datetime


class PublishError(RuntimeError):
    pass


@dataclass(frozen=True)
class _ResolvedSource:
    source_type: SourceType
    source_url: str
    source_headers: dict[str, str]
    source_username: str | None
    source_password: str | None


class PublishInProgress(PublishError):
    def __init__(self) -> None:
        super().__init__("已有发布任务正在执行")


class PublishRejected(PublishError):
    def __init__(self, message: str, job_id: UUID) -> None:
        super().__init__(message)
        self.job_id = job_id


class PublishService:
    def __init__(
        self,
        session: AsyncSession,
        source_probe: SourceProbe,
        stream_manager: StreamManager,
        ws_hub: BroadcastHub,
        *,
        vod_dir: Path | None = None,
        recording_coordinator: RecordingReconciler | None = None,
    ) -> None:
        self._session = session
        self._source_probe = source_probe
        self._stream_manager = stream_manager
        self._ws_hub = ws_hub
        self._vod_dir = vod_dir or Settings().vod_dir
        self._recording_coordinator = recording_coordinator

    async def publish(self, actor_id: UUID) -> PublishedVersionRead:
        job_id = uuid4()
        if not await self._try_acquire_lock():
            await self._session.rollback()
            raise PublishInProgress()

        old_specs: list[StreamSpec] = []
        runtime_started = False
        candidate: PublishedVersion | None = None
        try:
            previous = await self._current_version()
            old_specs = _stream_specs(previous) if previous is not None else []
            snapshot = await self._session.run_sync(build_published_snapshot)
            candidate = PublishedVersion(
                public_payload=snapshot.public_payload,
                private_source_payload_encrypted=snapshot.private_source_payload,
            )
            _validate_vod_files(candidate.public_payload, self._vod_dir)

            _initialize_probe_metadata(candidate, previous)
            new_specs = _stream_specs(candidate)
            changed_specs = _changed_specs(old_specs, new_specs)
            changed_ids = {spec.channel_id for spec in changed_specs}
            probe_results = await self._probe_all(candidate, changed_ids)
            _apply_probe_results(candidate, probe_results)
            new_specs = _stream_specs(candidate)
            changed_specs = [
                spec for spec in new_specs if spec.channel_id in changed_ids
            ]
            removed_ids = _removed_channel_ids(old_specs, new_specs)
            self._session.add(candidate)
            await self._session.flush()

            runtime_started = bool(changed_specs or removed_ids)
            candidate_paths = await asyncio.gather(
                *(
                    self._stream_manager.start_candidate(job_id, spec)
                    for spec in changed_specs
                )
            )
            await asyncio.gather(
                *(
                    self._stream_manager.wait_ready(path, READY_TIMEOUT_SECONDS)
                    for path in candidate_paths
                )
            )

            # Public IPTV sources commonly allow only one connection per client.
            # Release validated candidates before opening production publishers.
            await self._stream_manager.stop_candidates(job_id)

            await asyncio.gather(
                *(self._stream_manager.activate(spec) for spec in changed_specs)
            )
            production_characteristics = await asyncio.gather(
                *(
                    self._stream_manager.wait_ready(
                        spec.output_path, READY_TIMEOUT_SECONDS
                    )
                    for spec in changed_specs
                )
            )
            await asyncio.gather(
                *(
                    self._stream_manager.mark_hls_ready(spec, characteristics)
                    for spec, characteristics in zip(
                        changed_specs, production_characteristics, strict=True
                    )
                )
            )

            await self._set_current(candidate)
            self._record_job(
                job_id,
                actor_id,
                action="发布成功",
                level="info",
                details={
                    "status": "succeeded",
                    "version": candidate.version,
                    "message": "配置发布成功",
                },
            )
            await self._finalize_runtime(removed_ids)
            await self._session.commit()
        except asyncio.CancelledError:
            await self._rollback_runtime(
                job_id, old_specs, restore_production=runtime_started
            )
            await self._session.rollback()
            raise
        except Exception as exc:
            message = _safe_failure_message(exc)
            rollback_errors = await self._rollback_runtime(
                job_id, old_specs, restore_production=runtime_started
            )
            status = "failed"
            if rollback_errors:
                status = "rollback_failed"
                message = _with_rollback_errors(message, rollback_errors)
            await self._session.rollback()
            await self._record_failure(job_id, actor_id, status, message)
            raise PublishRejected(message, job_id) from exc

        assert candidate is not None
        if self._recording_coordinator is not None:
            try:
                self._recording_coordinator.request_reconcile()
            except Exception:
                logger.exception(
                    "Failed to request recording reconciliation for committed publication",
                    extra={"version": candidate.version},
                )
        event = {"type": "config_published", "version": candidate.version}
        try:
            await self._ws_hub.broadcast(event)
        except Exception:
            logger.exception(
                "Failed to broadcast committed published configuration",
                extra={"version": candidate.version},
            )
        return PublishedVersionRead(
            id=candidate.id,
            version=candidate.version,
            created_at=candidate.created_at,
            job_id=job_id,
        )

    async def _try_acquire_lock(self) -> bool:
        result = await self._session.scalar(
            text("SELECT pg_try_advisory_xact_lock(:key)"),
            {"key": PUBLISH_LOCK_KEY},
        )
        return result is True

    async def _current_version(self) -> PublishedVersion | None:
        pointer = await self._session.scalar(
            select(CurrentPublishedVersion).where(
                CurrentPublishedVersion.singleton.is_(True)
            )
        )
        if pointer is None:
            return None
        return await self._session.get(PublishedVersion, pointer.published_version_id)

    async def _probe_all(
        self, candidate: PublishedVersion, channel_ids: set[UUID]
    ) -> dict[UUID, ProbeResult]:
        sources = _source_credentials(candidate, channel_ids)
        results = await asyncio.gather(
            *(
                asyncio.to_thread(self._source_probe.probe, source)
                for _, source in sources
            )
        )
        by_channel: dict[UUID, ProbeResult] = {}
        for (channel_id, _), result in zip(sources, results, strict=True):
            if not result.compatible:
                raise PublishError(
                    "直播源编码或时序不兼容，视频需为 H.264，"
                    "音频需为 AAC、MP2 或 AC3"
                )
            if result.processing_profile is None:
                raise PublishError("直播源未生成可执行处理模式")
            by_channel[channel_id] = result
        return by_channel

    async def _set_current(self, candidate: PublishedVersion) -> None:
        pointer = await self._session.scalar(
            select(CurrentPublishedVersion)
            .where(CurrentPublishedVersion.singleton.is_(True))
            .with_for_update()
        )
        if pointer is None:
            self._session.add(
                CurrentPublishedVersion(published_version_id=candidate.id)
            )
        else:
            pointer.published_version_id = candidate.id

    def _record_job(
        self,
        job_id: UUID,
        actor_id: UUID,
        *,
        action: str,
        level: str,
        details: dict[str, Any],
    ) -> None:
        self._session.add(
            AuditLog(
                id=job_id,
                actor_admin_id=actor_id,
                level=level,
                action=action,
                details=details,
            )
        )

    async def _record_failure(
        self, job_id: UUID, actor_id: UUID, status: str, message: str
    ) -> None:
        self._record_job(
            job_id,
            actor_id,
            action="发布失败",
            level="error",
            details={"status": status, "version": None, "message": message},
        )
        try:
            await self._session.commit()
        except Exception:
            await self._session.rollback()
            logger.exception("Failed to persist publish failure audit")

    async def _rollback_runtime(
        self,
        job_id: UUID,
        old_specs: list[StreamSpec],
        *,
        restore_production: bool,
    ) -> list[tuple[str, Exception]]:
        errors: list[tuple[str, Exception]] = []
        try:
            await self._stream_manager.stop_candidates(job_id)
        except Exception as exc:
            errors.append(("candidate_cleanup", exc))
            logger.exception("Failed to stop candidate streams during rollback")
        if restore_production:
            try:
                await self._stream_manager.restore(old_specs)
            except Exception as exc:
                errors.append(("production_restore", exc))
                logger.exception("Failed to restore production streams during rollback")
        return errors

    async def _finalize_runtime(self, removed_ids: set[UUID]) -> None:
        for channel_id in removed_ids:
            await self._stream_manager.stop(channel_id)


async def get_current_published_version(
    session: AsyncSession,
) -> PublishedVersion | None:
    pointer = await session.scalar(
        select(CurrentPublishedVersion).where(
            CurrentPublishedVersion.singleton.is_(True)
        )
    )
    if pointer is None:
        return None
    return await session.get(PublishedVersion, pointer.published_version_id)


async def get_publish_job(
    session: AsyncSession, job_id: UUID
) -> PublishJobRead | None:
    audit = await session.get(AuditLog, job_id)
    if audit is None or audit.action not in {"发布成功", "发布失败"}:
        return None
    details = audit.details if isinstance(audit.details, Mapping) else {}
    version = details.get("version")
    return PublishJobRead(
        id=audit.id,
        status=str(details.get("status", "unknown")),
        version=int(version) if version is not None else None,
        message=str(details.get("message", "")),
        created_at=audit.created_at,
    )


def _stream_specs(version: PublishedVersion) -> list[StreamSpec]:
    public_channels = _channels_by_id(version.public_payload)
    private_channels = _private_channels(version)
    specs: list[StreamSpec] = []
    for private in private_channels:
        channel_id = UUID(_required_text(private, "id"))
        public = public_channels.get(str(channel_id))
        if public is None:
            raise PublishError("发布快照中的频道公开信息不完整")
        source = _selected_source(private)
        specs.append(
            StreamSpec(
                channel_id=channel_id,
                slug=_required_text(private, "slug"),
                source_type=source.source_type,
                source_url=source.source_url,
                source_headers=source.source_headers,
                source_username=source.source_username,
                source_password=source.source_password,
                output_path=_required_text(public, "media_path"),
                processing_profile=_processing_profile(private),
            )
        )
    return specs


def _source_credentials(
    version: PublishedVersion, channel_ids: set[UUID]
) -> list[tuple[UUID, SourceCredentials]]:
    credentials: list[tuple[UUID, SourceCredentials]] = []
    for private in _private_channels(version):
        channel_id = UUID(_required_text(private, "id"))
        if channel_id not in channel_ids:
            continue
        try:
            mode = published_source_mode(private)
        except ValueError as exc:
            raise PublishError(str(exc)) from exc
        if mode == "multicast":
            try:
                source_url = published_multicast_source_url(private)
            except ValueError as exc:
                raise PublishError(str(exc)) from exc
            credentials.append(
                (
                    channel_id,
                    SourceCredentials(
                        source_type="udp_multicast",
                        source_url=source_url,
                        source_username=None,
                        source_password_encrypted=None,
                        source_headers_encrypted={},
                    ),
                )
            )
            continue
        source_type = _unicast_source_type(private)
        headers = _encrypted_headers(private)
        credentials.append(
            (
                channel_id,
                SourceCredentials(
                    source_type=source_type,
                    source_url=_source_url(private),
                    source_username=_optional_text(private.get("source_username")),
                    source_password_encrypted=_optional_text(
                        private.get("source_password_encrypted")
                    ),
                    source_headers_encrypted={
                        str(key): str(value) for key, value in headers.items()
                    },
                ),
            )
        )
    return credentials


def _initialize_probe_metadata(
    candidate: PublishedVersion, previous: PublishedVersion | None
) -> None:
    previous_by_id = (
        {
            _required_text(channel, "id"): channel
            for channel in _private_channels(previous)
        }
        if previous is not None
        else {}
    )
    channels: list[dict[str, object]] = []
    for channel in _private_channels(candidate):
        value = dict(channel)
        previous_channel = previous_by_id.get(_required_text(channel, "id"))
        if previous_channel is None:
            value["processing_profile"] = "copy"
        else:
            value["processing_profile"] = _processing_profile(previous_channel)
            characteristics = previous_channel.get("probe_characteristics")
            if isinstance(characteristics, Mapping):
                value["probe_characteristics"] = dict(characteristics)
        channels.append(value)
    candidate.private_source_payload_encrypted = {
        **candidate.private_source_payload_encrypted,
        "channels": channels,
    }


def _apply_probe_results(
    candidate: PublishedVersion, results: Mapping[UUID, ProbeResult]
) -> None:
    channels: list[dict[str, object]] = []
    for channel in _private_channels(candidate):
        value = dict(channel)
        result = results.get(UUID(_required_text(channel, "id")))
        if result is not None:
            profile = result.processing_profile
            if profile is None:
                raise PublishError("直播源未生成可执行处理模式")
            characteristics = result.characteristics
            value["processing_profile"] = profile
            value["probe_characteristics"] = {
                "video_codec": characteristics.video_codec,
                "audio_codec": characteristics.audio_codec,
                "video_profile": characteristics.video_profile,
                "video_level": characteristics.video_level,
                "pixel_format": characteristics.pixel_format,
                "width": characteristics.width,
                "height": characteristics.height,
                "frame_rate": characteristics.frame_rate,
                "bitrate_bps": result.bitrate_bps,
                "video_bitrate_bps": characteristics.video_bitrate_bps,
                "audio_sample_rate": characteristics.audio_sample_rate,
                "audio_channels": characteristics.audio_channels,
                "audio_bitrate_bps": characteristics.audio_bitrate_bps,
                "gop_seconds": characteristics.gop_seconds,
                "av_offset_ms": characteristics.av_offset_ms,
                "timestamp_discontinuities": (
                    characteristics.timestamp_discontinuities
                ),
                "decode_errors": characteristics.decode_errors,
            }
        channels.append(value)
    candidate.private_source_payload_encrypted = {
        **candidate.private_source_payload_encrypted,
        "channels": channels,
    }


def _selected_source(private: Mapping[str, object]) -> _ResolvedSource:
    try:
        mode = published_source_mode(private)
    except ValueError as exc:
        raise PublishError(str(exc)) from exc
    if mode == "multicast":
        try:
            source_url = published_multicast_source_url(private)
        except ValueError as exc:
            raise PublishError(str(exc)) from exc
        return _ResolvedSource(
            source_type="udp_multicast",
            source_url=source_url,
            source_headers={},
            source_username=None,
            source_password=None,
        )
    encrypted_password = private.get("source_password_encrypted")
    return _ResolvedSource(
        source_type=_unicast_source_type(private),
        source_url=_source_url(private),
        source_headers={
            key: decrypt_source_secret(value)
            for key, value in _encrypted_headers(private).items()
        },
        source_username=_optional_text(private.get("source_username")),
        source_password=(
            decrypt_source_secret(str(encrypted_password))
            if encrypted_password
            else None
        ),
    )


def _unicast_source_type(private: Mapping[str, object]) -> SourceType:
    source_type = _required_text(private, "source_type")
    if source_type not in {"hls", "http_stream", "rtsp"}:
        raise PublishError("发布快照中的直播源类型无效")
    return cast(SourceType, source_type)


def _encrypted_headers(private: Mapping[str, object]) -> dict[str, str]:
    headers = private.get("source_headers_encrypted", {})
    if not isinstance(headers, Mapping):
        raise PublishError("发布快照中的直播源请求头无效")
    return {str(key): str(value) for key, value in headers.items()}


def _private_channels(version: PublishedVersion) -> list[Mapping[str, object]]:
    channels = version.private_source_payload_encrypted.get("channels", [])
    if not isinstance(channels, list):
        raise PublishError("发布快照中的直播源配置无效")
    if any(not isinstance(channel, Mapping) for channel in channels):
        raise PublishError("发布快照中的直播源配置无效")
    return cast(list[Mapping[str, object]], channels)


def _channels_by_id(
    payload: Mapping[str, object],
) -> dict[str, Mapping[str, object]]:
    channels = payload.get("channels", [])
    if not isinstance(channels, list):
        raise PublishError("发布快照中的频道配置无效")
    result: dict[str, Mapping[str, object]] = {}
    for channel in channels:
        if not isinstance(channel, Mapping):
            raise PublishError("发布快照中的频道配置无效")
        result[_required_text(channel, "id")] = channel
    return result


def _changed_specs(
    old_specs: list[StreamSpec], new_specs: list[StreamSpec]
) -> list[StreamSpec]:
    old_by_id = {spec.channel_id: spec for spec in old_specs}
    return [spec for spec in new_specs if old_by_id.get(spec.channel_id) != spec]


def _removed_channel_ids(
    old_specs: list[StreamSpec], new_specs: list[StreamSpec]
) -> set[UUID]:
    return {spec.channel_id for spec in old_specs} - {
        spec.channel_id for spec in new_specs
    }


def _required_text(value: Mapping[str, object], key: str) -> str:
    item = value.get(key)
    if not isinstance(item, str) or not item:
        raise PublishError(f"发布快照字段 {key} 无效")
    return item


def _optional_text(value: object) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise PublishError("发布快照中的可选文本字段无效")
    return value


def _processing_profile(payload: Mapping[str, object]) -> ProcessingProfile:
    value = payload.get("processing_profile", "copy")
    if value not in {"copy", "audio_transcode", "audio_resync"}:
        raise PublishError("发布快照中的直播处理模式无效")
    return cast(ProcessingProfile, value)


def _source_url(payload: Mapping[str, object]) -> str:
    encrypted = payload.get("source_url_encrypted")
    if encrypted is not None:
        if not isinstance(encrypted, str) or not encrypted:
            raise PublishError("发布快照中的直播源地址格式无效")
        try:
            return decrypt_source_secret(encrypted)
        except ValueError as exc:
            raise PublishError("发布快照中的直播源地址无法解密") from exc
    return _required_text(payload, "source_url")


def _with_rollback_errors(
    message: str, errors: list[tuple[str, Exception]]
) -> str:
    details = "; ".join(
        f"{operation}: {type(exc).__name__}: {exc}"
        for operation, exc in errors
    )
    return f"{message}; rollback_failed: {details}"


def _safe_failure_message(exc: Exception) -> str:
    if isinstance(exc, ProbeError):
        return exc.message
    if isinstance(exc, (PublishError, TimeoutError)):
        return str(exc)
    logger.exception("Unexpected publication failure")
    return "发布执行失败，请检查直播源和媒体服务状态"


def _validate_vod_files(payload: Mapping[str, object], vod_dir: Path) -> None:
    values = payload.get("vod", [])
    if not isinstance(values, list):
        raise PublishError("发布快照中的点播目录无效")
    for title in values:
        if not isinstance(title, Mapping):
            raise PublishError("发布快照中的点播节目信息无效")
        title_name = _required_text(title, "title")
        episodes = title.get("episodes", [])
        if not isinstance(episodes, list) or not episodes:
            raise PublishError(f"点播节目“{title_name}”至少需要一个已启用剧集")
        for episode in episodes:
            if not isinstance(episode, Mapping):
                raise PublishError(f"点播节目“{title_name}”的剧集信息无效")
            episode_name = _required_text(episode, "name")
            storage_key = _required_text(episode, "storage_key")
            try:
                media_path = safe_vod_media_path(vod_dir, storage_key)
            except VodMediaError as exc:
                raise PublishError(
                    f"点播节目“{title_name}”的剧集“{episode_name}”文件路径无效"
                ) from exc
            if not media_path.is_file():
                raise PublishError(
                    f"点播节目“{title_name}”的剧集“{episode_name}”本地文件不存在"
                )
