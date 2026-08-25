import asyncio
import logging
import shlex
from collections.abc import Awaitable, Callable, Mapping
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Literal, Protocol, cast
from urllib.parse import quote, urlsplit, urlunsplit
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from iptv_api.dependencies import session_factory as default_session_factory
from iptv_api.models import CurrentPublishedVersion, PublishedVersion, StreamRuntime
from iptv_api.security import MASK, decrypt_source_secret
from iptv_api.services.bounded_log import BoundedLineBuffer
from iptv_api.services.hls_readiness import HlsCharacteristics, HlsReadinessProbe
from iptv_api.services.mediamtx import MediaMtxClient
from iptv_api.services.source_input import (
    SourceType,
    published_multicast_source_url,
    published_source_mode,
)
from iptv_api.services.stream_profile import ProcessingProfile


StreamState = Literal["disabled", "starting", "running", "reconnecting", "error"]
ProcessFactory = Callable[..., Awaitable["ManagedProcess"]]
Sleep = Callable[[float], Awaitable[None]]
WorkerKey = tuple[Literal["production", "candidate"], UUID, UUID]
HLS_HEALTH_RETRY_TIMEOUT_SECONDS = 20
HLS_HEALTH_CHECK_INTERVAL_SECONDS = 10
HLS_HEALTH_FAILURE_LIMIT = 3


logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class StreamSpec:
    channel_id: UUID
    slug: str
    source_type: SourceType
    source_url: str
    source_headers: dict[str, str]
    source_username: str | None
    source_password: str | None
    output_path: str
    processing_profile: ProcessingProfile = "copy"
    input_video_codec: str | None = None
    input_audio_codec: str | None = None
    gop_seconds: float | None = None
    av_offset_ms: int | None = None


@dataclass(frozen=True)
class StreamHealthUpdate:
    processing_profile: ProcessingProfile | None = None
    input_video_codec: str | None = None
    input_audio_codec: str | None = None
    output_video_codec: str | None = None
    output_audio_codec: str | None = None
    width: int | None = None
    height: int | None = None
    frame_rate: float | None = None
    bitrate_bps: int | None = None
    gop_seconds: float | None = None
    av_offset_ms: int | None = None
    hls_ready: bool | None = None
    recent_log: str | None = None
    return_code: int | None = None


class ProcessStderr(Protocol):
    async def readline(self) -> bytes: ...


class ManagedProcess(Protocol):
    returncode: int | None
    stderr: ProcessStderr | None

    async def wait(self) -> int: ...

    def terminate(self) -> None: ...

    def kill(self) -> None: ...


class RuntimeStore(Protocol):
    async def update(
        self,
        channel_id: UUID,
        state: StreamState,
        retry_count: int,
        last_error: str | None = None,
        *,
        health: StreamHealthUpdate | None = None,
    ) -> None: ...


class DatabaseRuntimeStore:
    def __init__(
        self,
        session_factory: async_sessionmaker[AsyncSession] = default_session_factory,
    ) -> None:
        self._session_factory = session_factory

    async def update(
        self,
        channel_id: UUID,
        state: StreamState,
        retry_count: int,
        last_error: str | None = None,
        *,
        health: StreamHealthUpdate | None = None,
    ) -> None:
        async with self._session_factory() as session:
            runtime = await session.scalar(
                select(StreamRuntime).where(StreamRuntime.channel_id == channel_id)
            )
            if runtime is None:
                runtime = StreamRuntime(channel_id=channel_id)
                session.add(runtime)
            runtime.state = state
            runtime.retry_count = retry_count
            runtime.last_error = last_error
            if health is not None:
                for field_name in (
                    "processing_profile",
                    "input_video_codec",
                    "input_audio_codec",
                    "output_video_codec",
                    "output_audio_codec",
                    "width",
                    "height",
                    "frame_rate",
                    "bitrate_bps",
                    "gop_seconds",
                    "av_offset_ms",
                    "hls_ready",
                    "recent_log",
                ):
                    value = getattr(health, field_name)
                    if value is not None:
                        setattr(runtime, field_name, value)
                if health.return_code is not None:
                    runtime.recent_log = health.recent_log
            now = datetime.now(UTC)
            if state == "running":
                runtime.last_started_at = now
            if state == "disabled":
                runtime.last_stopped_at = now
            await session.commit()


@dataclass
class _Worker:
    task: asyncio.Task[None]
    stopping: asyncio.Event
    process: ManagedProcess | None = None
    stderr_task: asyncio.Task[None] | None = None
    log_buffer: BoundedLineBuffer | None = None


def retry_delay(retry_index: int) -> int:
    schedule = (1, 2, 5, 10, 30)
    return schedule[min(max(retry_index, 0), len(schedule) - 1)]


async def _spawn_ffmpeg(*command: str) -> ManagedProcess:
    return cast(
        ManagedProcess,
        await asyncio.create_subprocess_exec(
            *command,
            stdout=asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.PIPE,
        ),
    )


class StreamManager:
    def __init__(
        self,
        media_client: MediaMtxClient | None = None,
        runtime_store: RuntimeStore | None = None,
        process_factory: ProcessFactory = _spawn_ffmpeg,
        sleep: Sleep = asyncio.sleep,
        hls_readiness_probe: HlsReadinessProbe | None = None,
        output_base_url: str = "rtmp://mediamtx:1935",
        terminate_timeout_seconds: float = 5.0,
    ) -> None:
        self.media_client = media_client or MediaMtxClient()
        self._runtime_store = runtime_store or DatabaseRuntimeStore()
        self._process_factory = process_factory
        self._sleep = sleep
        self._hls_readiness_probe = hls_readiness_probe or HlsReadinessProbe()
        self._output_base_url = output_base_url.rstrip("/")
        self._terminate_timeout_seconds = terminate_timeout_seconds
        self._workers: dict[WorkerKey, _Worker] = {}
        self._lock = asyncio.Lock()

    def build_command(self, spec: StreamSpec, output_path: str) -> list[str]:
        command = ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "warning"]
        if spec.source_type == "rtsp":
            command.extend(["-rtsp_transport", "tcp"])
        elif spec.source_type == "http_stream":
            command.extend(
                [
                    "-reconnect",
                    "1",
                    "-reconnect_streamed",
                    "1",
                    "-reconnect_delay_max",
                    "2",
                ]
            )
        elif spec.source_type == "udp_multicast":
            pass
        elif spec.source_type != "hls":
            raise ValueError("不支持的直播源类型")

        if spec.source_type in {"hls", "http_stream"}:
            command.append("-re")

        if spec.source_headers:
            header_lines = "".join(
                f"{key}: {value}\r\n" for key, value in spec.source_headers.items()
            )
            command.extend(["-headers", header_lines])

        command.extend(
            [
                "-i",
                _url_with_credentials(
                    spec.source_url, spec.source_username, spec.source_password
                ),
                "-map",
                "0:v:0",
                "-map",
                "0:a:0?",
                "-c:v",
                "copy",
                *self._audio_output_arguments(spec.processing_profile),
                "-fflags",
                "+genpts+discardcorrupt",
                "-avoid_negative_ts",
                "make_zero",
                "-f",
                "flv",
                self._output_url(output_path),
            ]
        )
        return command

    @staticmethod
    def _audio_output_arguments(
        processing_profile: ProcessingProfile,
    ) -> list[str]:
        if processing_profile == "copy":
            return ["-c:a", "copy"]
        if processing_profile not in {"audio_transcode", "audio_resync"}:
            raise ValueError("不支持的直播处理模式")
        arguments = [
            "-c:a",
            "aac",
            "-profile:a",
            "aac_low",
            "-ar",
            "48000",
            "-ac",
            "2",
            "-b:a",
            "192k",
        ]
        if processing_profile == "audio_resync":
            arguments.extend(["-af", "aresample=async=1:first_pts=0"])
        return arguments

    def describe_command(self, spec: StreamSpec, output_path: str) -> str:
        redacted = self.build_command(spec, output_path)
        for option in ("-headers",):
            if option in redacted:
                redacted[redacted.index(option) + 1] = MASK
        redacted[redacted.index("-i") + 1] = f"{MASK}://source"
        return shlex.join(redacted)

    async def start_candidate(self, job_id: UUID, spec: StreamSpec) -> str:
        path = f"/_candidate/{job_id}/{spec.slug}"
        await self._start(
            ("candidate", job_id, spec.channel_id),
            spec,
            path,
            persist_runtime=False,
        )
        return path

    async def stop_candidates(self, job_id: UUID) -> None:
        async with self._lock:
            keys = [
                key
                for key in self._workers
                if key[0] == "candidate" and key[1] == job_id
            ]
            for key in keys:
                await self._stop_worker_locked(key)

    async def wait_ready(
        self, path: str, timeout_seconds: int
    ) -> HlsCharacteristics:
        loop = asyncio.get_running_loop()
        deadline = loop.time() + timeout_seconds
        while loop.time() < deadline:
            if await asyncio.to_thread(self.media_client.path_ready, path):
                remaining = deadline - loop.time()
                if remaining <= 0:
                    break
                return await self._hls_readiness_probe.wait(path, remaining)
            await self._sleep(min(0.25, max(0.0, deadline - loop.time())))
        raise TimeoutError(f"媒体路径未在 {timeout_seconds} 秒内就绪")

    async def mark_hls_ready(
        self, spec: StreamSpec, characteristics: HlsCharacteristics
    ) -> None:
        await self._update(
            spec.channel_id,
            "running",
            0,
            None,
            True,
            health=StreamHealthUpdate(
                processing_profile=spec.processing_profile,
                input_video_codec=spec.input_video_codec,
                input_audio_codec=spec.input_audio_codec,
                output_video_codec=characteristics.video_codec,
                output_audio_codec=characteristics.audio_codec,
                width=characteristics.width,
                height=characteristics.height,
                frame_rate=characteristics.frame_rate,
                bitrate_bps=characteristics.bitrate_bps,
                gop_seconds=spec.gop_seconds,
                av_offset_ms=spec.av_offset_ms,
                hls_ready=True,
            ),
        )

    async def activate(self, spec: StreamSpec) -> None:
        await self._start(
            ("production", spec.channel_id, spec.channel_id),
            spec,
            spec.output_path,
            persist_runtime=True,
        )

    async def restore(self, specs: list[StreamSpec]) -> None:
        wanted = {spec.channel_id for spec in specs}
        active_production = {
            key[1] for key in self._workers if key[0] == "production"
        }
        for channel_id in active_production - wanted:
            await self.stop(channel_id)
        await asyncio.gather(*(self.activate(spec) for spec in specs))

    async def stop(self, channel_id: UUID) -> None:
        await self._stop_worker(("production", channel_id, channel_id))

    async def _stop_worker(self, key: WorkerKey) -> None:
        async with self._lock:
            await self._stop_worker_locked(key)

    async def _stop_worker_locked(self, key: WorkerKey) -> None:
        worker = self._workers.pop(key, None)
        if worker is None:
            return
        worker.stopping.set()
        await self._stop_process(worker)
        if not worker.task.done():
            worker.task.cancel()
        await asyncio.gather(worker.task, return_exceptions=True)

    async def shutdown(self) -> None:
        async with self._lock:
            for key in list(self._workers):
                await self._stop_worker_locked(key)

    async def _start(
        self,
        key: WorkerKey,
        spec: StreamSpec,
        output_path: str,
        *,
        persist_runtime: bool,
    ) -> None:
        async with self._lock:
            await self._stop_worker_locked(key)
            stopping = asyncio.Event()
            task = asyncio.create_task(
                self._supervise(key, spec, output_path, stopping, persist_runtime),
                name=f"ffmpeg-{spec.slug}-{key}",
            )
            self._workers[key] = _Worker(task=task, stopping=stopping)

    async def _supervise(
        self,
        key: WorkerKey,
        spec: StreamSpec,
        output_path: str,
        stopping: asyncio.Event,
        persist_runtime: bool,
    ) -> None:
        retry_count = 0
        last_health: StreamHealthUpdate | None = None
        try:
            while not stopping.is_set():
                await self._update(
                    spec.channel_id,
                    "starting",
                    retry_count,
                    None,
                    persist_runtime,
                    health=StreamHealthUpdate(
                        processing_profile=spec.processing_profile,
                        hls_ready=False,
                    ),
                )
                try:
                    process = await self._process_factory(
                        *self.build_command(spec, output_path)
                    )
                except asyncio.CancelledError:
                    raise
                except Exception as exc:
                    retry_count += 1
                    await self._update(
                        spec.channel_id,
                        "error",
                        retry_count,
                        _safe_start_error(exc),
                        persist_runtime,
                    )
                    await self._sleep(retry_delay(retry_count - 1))
                    continue

                worker = self._workers.get(key)
                if worker is None or worker.stopping is not stopping:
                    await self._terminate_process(process)
                    return
                worker.process = process
                worker.log_buffer = BoundedLineBuffer()
                worker.stderr_task = asyncio.create_task(
                    _drain_stderr(process.stderr, worker.log_buffer),
                    name=f"ffmpeg-stderr-{spec.slug}-{key}",
                )
                await self._update(
                    spec.channel_id,
                    "running",
                    retry_count,
                    None,
                    persist_runtime,
                    health=StreamHealthUpdate(
                        processing_profile=spec.processing_profile
                    ),
                )
                health_task = None
                if persist_runtime:
                    health_task = asyncio.create_task(
                        self._monitor_hls_health(
                            key, spec, output_path, stopping, process, retry_count
                        ),
                        name=f"hls-health-{spec.slug}-{key}",
                    )
                try:
                    return_code = await process.wait()
                finally:
                    if health_task is not None:
                        health_task.cancel()
                        await asyncio.gather(health_task, return_exceptions=True)
                await self._finish_stderr(worker, cancel=False)
                recent_log = (
                    worker.log_buffer.text() if worker.log_buffer is not None else ""
                )
                last_health = StreamHealthUpdate(
                    processing_profile=spec.processing_profile,
                    recent_log=recent_log or None,
                    return_code=return_code,
                )
                worker.process = None
                if stopping.is_set():
                    break
                retry_count += 1
                await self._update(
                    spec.channel_id,
                    "reconnecting",
                    retry_count,
                    f"FFmpeg 进程退出，状态码 {return_code}",
                    persist_runtime,
                    health=last_health,
                )
                await self._sleep(retry_delay(retry_count - 1))
        except asyncio.CancelledError:
            raise
        finally:
            if persist_runtime and stopping.is_set():
                await self._update(
                    spec.channel_id,
                    "disabled",
                    retry_count,
                    None,
                    persist_runtime,
                    health=last_health,
                )

    async def _monitor_hls_health(
        self,
        key: WorkerKey,
        spec: StreamSpec,
        output_path: str,
        stopping: asyncio.Event,
        process: ManagedProcess,
        retry_count: int,
    ) -> None:
        marked_ready = False
        consecutive_failures = 0
        stagnant_samples = 0
        last_signature: str | None = None
        while not stopping.is_set() and process.returncode is None:
            try:
                characteristics = await self.wait_ready(
                    output_path, HLS_HEALTH_RETRY_TIMEOUT_SECONDS
                )
            except asyncio.CancelledError:
                raise
            except Exception:
                if stopping.is_set() or process.returncode is not None:
                    return
                consecutive_failures += 1
                if marked_ready and consecutive_failures >= HLS_HEALTH_FAILURE_LIMIT:
                    await self._restart_unhealthy_hls(
                        spec,
                        process,
                        retry_count,
                        "本地 HLS 连续探测失败",
                    )
                    return
                logger.warning(
                    "Live HLS output is not ready; retrying",
                    extra={"channel_id": str(spec.channel_id), "slug": spec.slug},
                )
                await self._sleep(1)
                continue
            consecutive_failures = 0
            worker = self._workers.get(key)
            if (
                worker is None
                or worker.stopping is not stopping
                or worker.process is not process
                or stopping.is_set()
            ):
                return
            if not marked_ready:
                await self.mark_hls_ready(spec, characteristics)
                marked_ready = True
                last_signature = characteristics.sample_signature
            elif characteristics.sample_signature is not None:
                if characteristics.sample_signature == last_signature:
                    stagnant_samples += 1
                else:
                    stagnant_samples = 0
                    last_signature = characteristics.sample_signature
                if stagnant_samples >= HLS_HEALTH_FAILURE_LIMIT:
                    await self._restart_unhealthy_hls(
                        spec,
                        process,
                        retry_count,
                        "本地 HLS 媒体分片停止推进",
                    )
                    return
            await self._sleep(HLS_HEALTH_CHECK_INTERVAL_SECONDS)

    async def _restart_unhealthy_hls(
        self,
        spec: StreamSpec,
        process: ManagedProcess,
        retry_count: int,
        message: str,
    ) -> None:
        await self._update(
            spec.channel_id,
            "running",
            retry_count,
            message,
            True,
            health=StreamHealthUpdate(hls_ready=False),
        )
        await self._terminate_process(process)

    async def _terminate_process(self, process: ManagedProcess) -> None:
        if process.returncode is not None:
            return
        process.terminate()
        try:
            await asyncio.wait_for(
                asyncio.shield(process.wait()), self._terminate_timeout_seconds
            )
        except TimeoutError:
            if process.returncode is None:
                process.kill()
            await process.wait()

    async def _stop_process(self, worker: _Worker) -> None:
        process = worker.process
        if process is None:
            await self._finish_stderr(worker, cancel=True)
            return
        await self._terminate_process(process)
        await self._finish_stderr(worker, cancel=True)
        worker.process = None

    @staticmethod
    async def _finish_stderr(worker: _Worker, *, cancel: bool) -> None:
        task = worker.stderr_task
        if task is None:
            return
        if cancel and not task.done():
            task.cancel()
        await asyncio.gather(task, return_exceptions=True)
        if worker.stderr_task is task:
            worker.stderr_task = None

    async def _update(
        self,
        channel_id: UUID,
        state: StreamState,
        retry_count: int,
        last_error: str | None,
        persist_runtime: bool,
        *,
        health: StreamHealthUpdate | None = None,
    ) -> None:
        if persist_runtime:
            try:
                await self._runtime_store.update(
                    channel_id,
                    state,
                    retry_count,
                    last_error,
                    health=health,
                )
            except Exception:
                logger.exception(
                    "Failed to persist stream runtime state",
                    extra={"channel_id": str(channel_id), "stream_state": state},
                )

    def _output_url(self, path: str) -> str:
        return f"{self._output_base_url}/{path.lstrip('/')}"


async def load_current_stream_specs(session: AsyncSession) -> list[StreamSpec]:
    current = await session.scalar(
        select(CurrentPublishedVersion).where(CurrentPublishedVersion.singleton.is_(True))
    )
    if current is None:
        return []
    version = await session.get(PublishedVersion, current.published_version_id)
    if version is None:
        return []

    public_channels = _channels_by_id(version.public_payload)
    private_channels = version.private_source_payload_encrypted.get("channels", [])
    if not isinstance(private_channels, list):
        raise ValueError("已发布直播源配置格式无效")

    specs: list[StreamSpec] = []
    for private in private_channels:
        if not isinstance(private, Mapping):
            raise ValueError("已发布直播源配置格式无效")
        channel_id = UUID(_required_text(private, "id"))
        public = public_channels.get(str(channel_id))
        if public is None:
            continue
        try:
            source_mode = published_source_mode(private)
        except ValueError as exc:
            raise ValueError(str(exc)) from exc
        if source_mode == "multicast":
            try:
                source_url = published_multicast_source_url(private)
            except ValueError as exc:
                raise ValueError(str(exc)) from exc
            specs.append(
                StreamSpec(
                    channel_id=channel_id,
                    slug=_required_text(private, "slug"),
                    source_type="udp_multicast",
                    source_url=source_url,
                    source_headers={},
                    source_username=None,
                    source_password=None,
                    output_path=_required_text(public, "media_path"),
                    processing_profile=_processing_profile(private),
                    **_probe_health_fields(private),
                )
            )
            continue
        source_type = _required_text(private, "source_type")
        if source_type not in {"hls", "http_stream", "rtsp"}:
            raise ValueError("已发布直播源类型无效")
        password_encrypted = private.get("source_password_encrypted")
        header_values = private.get("source_headers_encrypted", {})
        if not isinstance(header_values, Mapping):
            raise ValueError("已发布直播源请求头格式无效")
        specs.append(
            StreamSpec(
                channel_id=channel_id,
                slug=_required_text(private, "slug"),
                source_type=cast(SourceType, source_type),
                source_url=_source_url(private),
                source_headers={
                    str(key): decrypt_source_secret(str(value))
                    for key, value in header_values.items()
                },
                source_username=_optional_text(private.get("source_username")),
                source_password=(
                    decrypt_source_secret(str(password_encrypted))
                    if password_encrypted
                    else None
                ),
                output_path=_required_text(public, "media_path"),
                processing_profile=_processing_profile(private),
                **_probe_health_fields(private),
            )
        )
    return specs


def _channels_by_id(payload: Mapping[str, object]) -> dict[str, Mapping[str, object]]:
    channels = payload.get("channels", [])
    if not isinstance(channels, list):
        raise ValueError("已发布频道配置格式无效")
    result: dict[str, Mapping[str, object]] = {}
    for channel in channels:
        if not isinstance(channel, Mapping):
            raise ValueError("已发布频道配置格式无效")
        result[_required_text(channel, "id")] = channel
    return result


def _required_text(payload: Mapping[str, object], key: str) -> str:
    value = payload.get(key)
    if not isinstance(value, str) or not value:
        raise ValueError("已发布直播配置缺少必要字段")
    return value


def _optional_text(value: object) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise ValueError("已发布直播配置字段格式无效")
    return value


def _source_url(payload: Mapping[str, object]) -> str:
    encrypted = payload.get("source_url_encrypted")
    if encrypted is not None:
        if not isinstance(encrypted, str) or not encrypted:
            raise ValueError("已发布直播源地址格式无效")
        return decrypt_source_secret(encrypted)
    return _required_text(payload, "source_url")


def _processing_profile(payload: Mapping[str, object]) -> ProcessingProfile:
    value = payload.get("processing_profile", "copy")
    if value not in {"copy", "audio_transcode", "audio_resync"}:
        raise ValueError("已发布直播处理模式无效")
    return cast(ProcessingProfile, value)


def _probe_health_fields(payload: Mapping[str, object]) -> dict[str, object]:
    raw = payload.get("probe_characteristics")
    if not isinstance(raw, Mapping):
        return {}

    def optional_text(key: str) -> str | None:
        value = raw.get(key)
        return value if isinstance(value, str) and value else None

    def optional_float(key: str) -> float | None:
        value = raw.get(key)
        return float(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else None

    def optional_int(key: str) -> int | None:
        value = raw.get(key)
        return int(value) if isinstance(value, (int, float)) and not isinstance(value, bool) else None

    return {
        "input_video_codec": optional_text("video_codec"),
        "input_audio_codec": optional_text("audio_codec"),
        "gop_seconds": optional_float("gop_seconds"),
        "av_offset_ms": optional_int("av_offset_ms"),
    }


def _safe_start_error(exc: Exception) -> str:
    return f"FFmpeg 启动失败（{type(exc).__name__}）"


async def _drain_stderr(
    stderr: ProcessStderr | None, buffer: BoundedLineBuffer
) -> None:
    if stderr is None:
        return
    while True:
        line = await stderr.readline()
        if not line:
            return
        buffer.append(line.decode("utf-8", errors="replace"))


def _url_with_credentials(
    url: str, username: str | None, password: str | None
) -> str:
    if username is None and password is None:
        return url
    parsed = urlsplit(url)
    hostname = parsed.hostname or ""
    if ":" in hostname and not hostname.startswith("["):
        hostname = f"[{hostname}]"
    netloc = hostname if parsed.port is None else f"{hostname}:{parsed.port}"
    userinfo = quote(username or "", safe="")
    if password is not None:
        userinfo = f"{userinfo}:{quote(password, safe='')}"
    return urlunsplit(
        (parsed.scheme, f"{userinfo}@{netloc}", parsed.path, parsed.query, parsed.fragment)
    )
