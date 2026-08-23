import asyncio
import logging
from collections.abc import Awaitable, Callable, Mapping
from dataclasses import dataclass
from typing import Any, Protocol
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from iptv_api.dependencies import session_factory as default_session_factory
from iptv_api.models import CurrentPublishedVersion, PublishedVersion
from iptv_api.services.recordings import RecordingManagerClient, RecorderControlClient


logger = logging.getLogger(__name__)
RECONCILE_INTERVAL_SECONDS = 30


@dataclass(frozen=True)
class RecordingSpec:
    channel_id: UUID
    path: str
    source_url: str


class RecorderControl(Protocol):
    def list_path_configs(self) -> list[dict[str, Any]]: ...

    def add_path(self, name: str, config: Mapping[str, Any]) -> None: ...

    def replace_path(self, name: str, config: Mapping[str, Any]) -> None: ...

    def delete_path(self, name: str) -> bool: ...


class RecordingManager(Protocol):
    def storage(self) -> dict[str, Any]: ...

    def emergency_cleanup(self, *, target_free_bytes: int) -> dict[str, Any]: ...


SpecLoader = Callable[[], Awaitable[list[RecordingSpec]]]


async def load_current_recording_specs(session: AsyncSession) -> list[RecordingSpec]:
    current = await session.scalar(
        select(CurrentPublishedVersion).where(
            CurrentPublishedVersion.singleton.is_(True)
        )
    )
    if current is None:
        return []
    version = await session.get(PublishedVersion, current.published_version_id)
    if version is None:
        return []
    if not isinstance(version.public_payload, Mapping):
        raise ValueError("已发布频道配置格式无效")
    channels = version.public_payload.get("channels")
    if not isinstance(channels, list):
        raise ValueError("已发布频道配置格式无效")

    specs: list[RecordingSpec] = []
    for channel in channels:
        if not isinstance(channel, Mapping):
            raise ValueError("已发布频道配置格式无效")
        channel_id = channel.get("id")
        media_path = channel.get("media_path")
        if not isinstance(channel_id, str) or not isinstance(media_path, str):
            raise ValueError("已发布频道配置格式无效")
        path = media_path.strip().lstrip("/")
        if not path:
            raise ValueError("已发布频道配置格式无效")
        specs.append(
            RecordingSpec(
                channel_id=UUID(channel_id),
                path=path,
                source_url=f"rtsp://mediamtx:8554/{path}",
            )
        )
    return specs


class RecordingCoordinator:
    def __init__(
        self,
        *,
        recorder_control: RecorderControl | None = None,
        recording_manager: RecordingManager | None = None,
        session_factory: async_sessionmaker[AsyncSession] = default_session_factory,
        load_specs: SpecLoader | None = None,
        interval_seconds: float = RECONCILE_INTERVAL_SECONDS,
    ) -> None:
        self._recorder_control = recorder_control or RecorderControlClient()
        self._recording_manager = recording_manager or RecordingManagerClient()
        self._session_factory = session_factory
        self._load_specs = load_specs or self._load_specs_from_database
        self._interval_seconds = interval_seconds
        self._reconcile_requested = asyncio.Event()
        self._task: asyncio.Task[None] | None = None
        self._state = "pending_sync"
        self._last_error: str | None = None

    async def start(self) -> None:
        if self._task is not None:
            return
        self._task = asyncio.create_task(
            self._run(), name="recording-reconcile"
        )
        self.request_reconcile()

    def request_reconcile(self) -> None:
        self._state = "pending_sync"
        self._reconcile_requested.set()

    async def shutdown(self) -> None:
        task = self._task
        self._task = None
        if task is None:
            return
        task.cancel()
        await asyncio.gather(task, return_exceptions=True)

    def status(self) -> dict[str, str | None]:
        return {"state": self._state, "last_error": self._last_error}

    async def _run(self) -> None:
        while True:
            await self._reconcile_requested.wait()
            self._reconcile_requested.clear()
            await self._reconcile()
            try:
                await asyncio.wait_for(
                    self._reconcile_requested.wait(), timeout=self._interval_seconds
                )
            except TimeoutError:
                self._reconcile_requested.set()

    async def _reconcile(self) -> None:
        try:
            specs = await self._load_specs()
            storage = await asyncio.to_thread(self._recording_manager.storage)
            paused = _is_paused(storage)
            cleanup_failed = False
            if paused:
                try:
                    await asyncio.to_thread(
                        self._recording_manager.emergency_cleanup,
                        target_free_bytes=_safe_margin_target(storage),
                    )
                    storage = await asyncio.to_thread(self._recording_manager.storage)
                    paused = _is_paused(storage)
                except asyncio.CancelledError:
                    raise
                except Exception:
                    cleanup_failed = True
                    paused = True
                    logger.exception("Failed to reclaim recording capacity")
            await asyncio.to_thread(self._apply_specs, specs, paused)
        except asyncio.CancelledError:
            raise
        except Exception:
            self._state = "pending_sync"
            self._last_error = "录像服务异常"
            logger.exception("Failed to reconcile recording configuration")
        else:
            self._state = "pending_sync" if cleanup_failed else "synced"
            self._last_error = "录像清理失败" if cleanup_failed else None

    async def _load_specs_from_database(self) -> list[RecordingSpec]:
        async with self._session_factory() as session:
            return await load_current_recording_specs(session)

    def _apply_specs(self, specs: list[RecordingSpec], paused: bool) -> None:
        desired = {
            spec.path: {
                "source": spec.source_url,
                "sourceOnDemand": False,
                "rtspTransport": "tcp",
                "record": not paused,
            }
            for spec in specs
        }
        existing = _configured_paths(self._recorder_control.list_path_configs())
        for path, config in desired.items():
            previous = existing.pop(path, None)
            if previous is None:
                self._recorder_control.add_path(path, config)
            elif any(previous.get(name) != value for name, value in config.items()):
                self._recorder_control.replace_path(path, config)
        for path in existing:
            self._recorder_control.delete_path(path)


def _configured_paths(configs: list[dict[str, Any]]) -> dict[str, Mapping[str, Any]]:
    result: dict[str, Mapping[str, Any]] = {}
    for config in configs:
        if not isinstance(config, Mapping):
            raise ValueError("录像路径配置格式无效")
        name = config.get("name")
        if not isinstance(name, str) or not name:
            raise ValueError("录像路径配置格式无效")
        result[name] = config
    return result


def _is_paused(storage: Mapping[str, Any]) -> bool:
    if storage.get("state") == "paused":
        return True
    free = storage.get("free_bytes")
    threshold = storage.get("pause_threshold_bytes")
    return (
        isinstance(free, int)
        and not isinstance(free, bool)
        and isinstance(threshold, int)
        and not isinstance(threshold, bool)
        and free < threshold
    )


def _safe_margin_target(storage: Mapping[str, Any]) -> int:
    threshold = storage.get("pause_threshold_bytes")
    if not isinstance(threshold, int) or isinstance(threshold, bool) or threshold <= 0:
        raise ValueError("录像安全余量无效")
    return threshold
