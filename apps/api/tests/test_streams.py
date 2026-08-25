import asyncio
from dataclasses import replace
from uuid import uuid4

import pytest
from sqlalchemy import delete, select

from iptv_api.models import (
    CurrentPublishedVersion,
    DraftChannel,
    PublishedVersion,
    StreamRuntime,
)
from iptv_api.security import encrypt_source_secret
from iptv_api.services.streams import (
    DatabaseRuntimeStore,
    StreamHealthUpdate,
    StreamManager,
    StreamSpec,
    load_current_stream_specs,
    retry_delay,
)
from iptv_api.services.hls_readiness import HlsCharacteristics


class FakeRuntimeStore:
    def __init__(self) -> None:
        self.updates: list[dict] = []

    async def update(
        self, channel_id, state, retry_count, last_error=None, *, health=None
    ) -> None:
        self.updates.append(
            {
                "channel_id": channel_id,
                "state": state,
                "retry_count": retry_count,
                "last_error": last_error,
                "health": health,
            }
        )


class FakeStderr:
    def __init__(self, lines: list[bytes] | None = None) -> None:
        self.lines = list(lines or [])

    async def readline(self) -> bytes:
        await asyncio.sleep(0)
        return self.lines.pop(0) if self.lines else b""


class BlockingStderr:
    def __init__(self) -> None:
        self.started = asyncio.Event()
        self.cancelled = False

    async def readline(self) -> bytes:
        self.started.set()
        try:
            await asyncio.Event().wait()
        except asyncio.CancelledError:
            self.cancelled = True
            raise
        raise AssertionError("unreachable")


class FakeProcess:
    def __init__(
        self,
        *,
        return_code: int | None = None,
        stop_on_terminate: bool = True,
        stderr_lines: list[bytes] | None = None,
        stderr: FakeStderr | BlockingStderr | None = None,
    ):
        self.returncode = return_code
        self.stop_on_terminate = stop_on_terminate
        self.terminated = False
        self.killed = False
        self.stderr = stderr or FakeStderr(stderr_lines)
        self._finished = asyncio.Event()
        if return_code is not None:
            self._finished.set()

    async def wait(self) -> int:
        await self._finished.wait()
        assert self.returncode is not None
        return self.returncode

    def terminate(self) -> None:
        self.terminated = True
        if self.stop_on_terminate:
            self.returncode = -15
            self._finished.set()

    def kill(self) -> None:
        self.killed = True
        self.returncode = -9
        self._finished.set()


class DelayedTerminateProcess(FakeProcess):
    def __init__(self) -> None:
        super().__init__(stop_on_terminate=False)

    def finish_termination(self) -> None:
        self.returncode = -15
        self._finished.set()


class FakeProcessFactory:
    def __init__(self, processes: list[FakeProcess]):
        self.processes = processes
        self.commands: list[tuple[str, ...]] = []

    async def __call__(self, *command: str) -> FakeProcess:
        self.commands.append(command)
        return self.processes.pop(0)


class FakeMediaMtx:
    def __init__(self) -> None:
        self.health_checks = 0

    def list_paths(self) -> list[dict]:
        self.health_checks += 1
        return []

    def path_ready(self, path: str) -> bool:
        return True


class FakeHlsReadiness:
    def __init__(self) -> None:
        self.calls: list[tuple[str, float]] = []

    async def wait(self, path: str, timeout_seconds: float) -> HlsCharacteristics:
        self.calls.append((path, timeout_seconds))
        return HlsCharacteristics("h264", "aac", 1920, 1080, 25.0, 4_192_000)


@pytest.fixture
def stream_spec() -> StreamSpec:
    return StreamSpec(
        channel_id=uuid4(),
        slug="cctv1",
        source_type="rtsp",
        source_url="rtsp://upstream.example/live",
        source_headers={},
        source_username=None,
        source_password=None,
        output_path="/live/cctv1",
    )


def test_stream_spec_defaults_historical_snapshots_to_copy(stream_spec) -> None:
    assert stream_spec.processing_profile == "copy"


@pytest.fixture
def stream_manager() -> StreamManager:
    return StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FakeRuntimeStore(),
    )


def test_command_remuxes_without_reencoding_to_internal_rtmp(
    stream_manager, stream_spec
) -> None:
    command = stream_manager.build_command(stream_spec, "/live/cctv1")

    assert command[command.index("-c:v") + 1] == "copy"
    assert command[command.index("-c:a") + 1] == "copy"
    assert command[command.index("-fflags") + 1] == "+genpts+discardcorrupt"
    assert "libx264" not in command
    assert "aac" not in command
    assert command.count("-rtsp_transport") == 1
    assert "-flags" not in command
    assert command[command.index("-f") + 1] == "flv"
    assert command[-1] == "rtmp://mediamtx:1935/live/cctv1"
    assert command[command.index("-map") + 1] == "0:v:0"
    assert "0:a:0?" in command


@pytest.mark.parametrize(
    "source_type", ["hls", "http_stream", "rtsp", "udp_multicast"]
)
def test_command_supports_each_input_type(
    stream_manager, stream_spec, source_type
) -> None:
    command = stream_manager.build_command(
        replace(stream_spec, source_type=source_type), "/live/cctv1"
    )

    assert command[command.index("-c:v") + 1] == "copy"
    assert command[-1] == "rtmp://mediamtx:1935/live/cctv1"


def test_command_remuxes_udp_multicast_without_unicast_options(
    stream_manager, stream_spec
) -> None:
    source_url = (
        "udp://@239.3.1.129:8008?"
        "reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000"
    )
    multicast_spec = replace(
        stream_spec,
        source_type="udp_multicast",
        source_url=source_url,
        source_headers={},
        source_username=None,
        source_password=None,
    )

    command = stream_manager.build_command(multicast_spec, "/live/cctv1")

    assert command[command.index("-i") + 1] == source_url
    assert command[command.index("-c:v") + 1] == "copy"
    assert "-rtsp_transport" not in command
    assert "-reconnect" not in command
    assert "-headers" not in command


@pytest.mark.parametrize("profile", ["copy", "audio_transcode", "audio_resync"])
def test_no_processing_profile_reencodes_or_overrides_video(
    stream_manager, stream_spec, profile
) -> None:
    command = stream_manager.build_command(
        replace(stream_spec, processing_profile=profile), "/live/cctv1"
    )

    assert command[command.index("-c:v") + 1] == "copy"
    assert "libx264" not in command
    assert "scale" not in " ".join(command)
    assert "-r" not in command
    assert "-b:v" not in command


@pytest.mark.asyncio
async def test_wait_ready_requires_mediamtx_path_then_decodable_hls() -> None:
    hls = FakeHlsReadiness()
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FakeRuntimeStore(),
        hls_readiness_probe=hls,
    )

    result = await manager.wait_ready("/live/cctv1", 20)

    assert result.video_codec == "h264"
    assert len(hls.calls) == 1
    assert hls.calls[0][0] == "/live/cctv1"
    assert 0 < hls.calls[0][1] <= 20


@pytest.mark.asyncio
async def test_mark_hls_ready_persists_only_verified_output(stream_spec) -> None:
    store = FakeRuntimeStore()
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=store,
        hls_readiness_probe=FakeHlsReadiness(),
    )
    characteristics = HlsCharacteristics(
        "h264", "aac", 1920, 1080, 25.0, 4_192_000
    )

    await manager.mark_hls_ready(stream_spec, characteristics)

    health = store.updates[-1]["health"]
    assert store.updates[-1]["state"] == "running"
    assert health.hls_ready is True
    assert health.output_video_codec == "h264"
    assert health.output_audio_codec == "aac"
    assert health.width == 1920
    assert health.height == 1080
    assert health.frame_rate == 25.0
    assert health.bitrate_bps == 4_192_000


@pytest.mark.asyncio
async def test_restore_marks_each_decodable_hls_output_ready(stream_spec) -> None:
    process = FakeProcess()
    store = FakeRuntimeStore()
    hls = FakeHlsReadiness()
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=store,
        process_factory=FakeProcessFactory([process]),
        hls_readiness_probe=hls,
    )
    restored = replace(
        stream_spec,
        input_video_codec="h264",
        input_audio_codec="mp2",
        gop_seconds=2.0,
        av_offset_ms=40,
    )

    await manager.restore([restored])

    await _eventually(
        lambda: any(
            item["health"] is not None and item["health"].hls_ready is True
            for item in store.updates
        )
    )
    assert [call[0] for call in hls.calls] == ["/live/cctv1"]
    health = next(
        item["health"]
        for item in reversed(store.updates)
        if item["health"] is not None and item["health"].hls_ready is True
    )
    assert health.hls_ready is True
    assert health.input_video_codec == "h264"
    assert health.input_audio_codec == "mp2"
    assert health.output_video_codec == "h264"
    assert health.output_audio_codec == "aac"
    assert health.gop_seconds == 2.0
    assert health.av_offset_ms == 40
    await manager.shutdown()


@pytest.mark.asyncio
async def test_live_worker_retries_hls_health_after_restore_race(stream_spec) -> None:
    class FlakyHlsReadiness:
        def __init__(self) -> None:
            self.calls = 0
            self.ready = asyncio.Event()

        async def wait(self, path: str, timeout_seconds: float) -> HlsCharacteristics:
            self.calls += 1
            if self.calls == 1:
                raise TimeoutError("stale HLS muxer disappeared")
            self.ready.set()
            return HlsCharacteristics("h264", "aac", 1920, 1080, 25.0, 4_192_000)

    async def fast_sleep(_: float) -> None:
        await asyncio.sleep(0)

    store = FakeRuntimeStore()
    hls = FlakyHlsReadiness()
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=store,
        process_factory=FakeProcessFactory([FakeProcess()]),
        hls_readiness_probe=hls,
        sleep=fast_sleep,
    )

    await manager.activate(stream_spec)
    await asyncio.wait_for(hls.ready.wait(), timeout=1)
    assert any(
        item["health"] is not None and item["health"].hls_ready is True
        for item in store.updates
    )

    assert hls.calls == 2
    await manager.shutdown()


@pytest.mark.asyncio
async def test_live_worker_restarts_process_when_ready_hls_stops_advancing(
    stream_spec,
) -> None:
    class StalledHlsReadiness:
        def __init__(self) -> None:
            self.calls = 0
            self.fourth_call = asyncio.Event()

        async def wait(self, path: str, timeout_seconds: float) -> HlsCharacteristics:
            self.calls += 1
            if self.calls >= 4:
                self.fourth_call.set()
            return HlsCharacteristics(
                "h264", "aac", 1920, 1080, 25.0, 4_192_000,
                sample_signature="frozen-sample",
            )

    async def fast_sleep(_: float) -> None:
        await asyncio.sleep(0)

    stalled_process = FakeProcess(stop_on_terminate=False)
    replacement_process = FakeProcess()
    store = FakeRuntimeStore()
    hls = StalledHlsReadiness()
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=store,
        process_factory=FakeProcessFactory([stalled_process, replacement_process]),
        hls_readiness_probe=hls,
        sleep=fast_sleep,
        terminate_timeout_seconds=0.01,
    )

    await manager.activate(stream_spec)
    try:
        await asyncio.wait_for(hls.fourth_call.wait(), timeout=1)
        await _eventually(lambda: stalled_process.terminated, attempts=1000)
        await asyncio.wait_for(stalled_process._finished.wait(), timeout=1)
        await _eventually(
            lambda: len(manager._process_factory.commands) == 2,
            attempts=1000,
        )

        assert hls.calls >= 4
        assert stalled_process.killed is True
        assert any(
            item["health"] is not None and item["health"].hls_ready is False
            for item in store.updates
        )
    finally:
        await manager.shutdown()


def test_audio_transcode_profile_normalizes_only_audio(
    stream_manager, stream_spec
) -> None:
    command = stream_manager.build_command(
        replace(stream_spec, processing_profile="audio_transcode"),
        "/live/cctv1",
    )

    assert command[command.index("-c:v") + 1] == "copy"
    assert command[command.index("-c:a") + 1] == "aac"
    assert command[command.index("-ar") + 1] == "48000"
    assert command[command.index("-ac") + 1] == "2"
    assert command[command.index("-b:a") + 1] == "192k"
    assert "-af" not in command


def test_audio_resync_profile_normalizes_and_resamples_audio(
    stream_manager, stream_spec
) -> None:
    command = stream_manager.build_command(
        replace(stream_spec, processing_profile="audio_resync"),
        "/live/cctv1",
    )

    assert command[command.index("-c:v") + 1] == "copy"
    assert command[command.index("-c:a") + 1] == "aac"
    assert command[command.index("-af") + 1] == (
        "aresample=async=1:first_pts=0"
    )
    assert command[command.index("-ar") + 1] == "48000"
    assert command[command.index("-ac") + 1] == "2"
    assert command[command.index("-b:a") + 1] == "192k"


def test_unknown_processing_profile_is_rejected(stream_manager, stream_spec) -> None:
    with pytest.raises(ValueError, match="处理模式"):
        stream_manager.build_command(
            replace(stream_spec, processing_profile="invalid"),  # type: ignore[arg-type]
            "/live/cctv1",
        )


@pytest.mark.parametrize("source_type", ["hls", "http_stream"])
def test_http_inputs_are_paced_at_the_native_frame_rate(
    stream_manager, stream_spec, source_type
) -> None:
    command = stream_manager.build_command(
        replace(stream_spec, source_type=source_type), "/live/cctv1"
    )

    assert command.count("-re") == 1
    assert command.index("-re") < command.index("-i")


@pytest.mark.parametrize("source_type", ["rtsp", "udp_multicast"])
def test_non_http_inputs_are_not_rate_limited(
    stream_manager, stream_spec, source_type
) -> None:
    command = stream_manager.build_command(
        replace(stream_spec, source_type=source_type), "/live/cctv1"
    )

    assert "-re" not in command


def test_command_description_redacts_source_credentials(
    stream_manager, stream_spec
) -> None:
    protected = replace(
        stream_spec,
        source_url="https://url-user:url-pass@upstream.example/live.m3u8?token=secret",
        source_type="hls",
        source_username="config-user",
        source_password="config-pass",
        source_headers={"Authorization": "Bearer header-secret"},
    )

    description = stream_manager.describe_command(protected, protected.output_path)

    assert "url-user" not in description
    assert "url-pass" not in description
    assert "secret" not in description
    assert "config-user" not in description
    assert "config-pass" not in description
    assert "header-secret" not in description
    assert "********" in description


def test_command_embeds_encoded_credentials_in_input_url(
    stream_manager, stream_spec
) -> None:
    protected = replace(
        stream_spec,
        source_username="hotel viewer",
        source_password="p@ss/word",
    )

    command = stream_manager.build_command(protected, protected.output_path)

    assert command[command.index("-i") + 1] == (
        "rtsp://hotel%20viewer:p%40ss%2Fword@upstream.example/live"
    )
    assert "-user" not in command
    assert "-password" not in command


def test_retry_schedule_is_bounded() -> None:
    assert retry_delay(0) == 1
    assert retry_delay(1) == 2
    assert retry_delay(2) == 5
    assert retry_delay(3) == 10
    assert retry_delay(4) == 30
    assert retry_delay(20) == 30


@pytest.mark.asyncio
async def test_child_exit_reconnects_without_creating_two_live_children(
    stream_spec,
) -> None:
    first = FakeProcess(return_code=7)
    second = FakeProcess()
    factory = FakeProcessFactory([first, second])
    store = FakeRuntimeStore()
    delays: list[float] = []

    async def immediate_sleep(delay: float) -> None:
        delays.append(delay)

    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=store,
        process_factory=factory,
        sleep=immediate_sleep,
    )

    await manager.activate(stream_spec)
    await _eventually(lambda: len(factory.commands) == 2)

    assert delays == [1]
    assert [item["state"] for item in store.updates[:5]] == [
        "starting",
        "running",
        "reconnecting",
        "starting",
        "running",
    ]
    assert store.updates[2]["retry_count"] == 1
    assert first.returncode == 7
    assert second.returncode is None

    await manager.stop(stream_spec.channel_id)
    assert second.terminated is True


@pytest.mark.asyncio
async def test_ffmpeg_stderr_is_drained_and_latest_safe_excerpt_is_persisted(
    stream_spec,
) -> None:
    secret_line = (
        b"open rtsp://viewer:password@source.example/live?token=query-secret\n"
    )
    noisy_lines = [f"warning {index}\n".encode() for index in range(150)]
    first = FakeProcess(
        return_code=7,
        stderr_lines=[*noisy_lines, secret_line],
    )
    second = FakeProcess()
    factory = FakeProcessFactory([first, second])
    store = FakeRuntimeStore()

    async def immediate_sleep(_: float) -> None:
        return None

    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=store,
        process_factory=factory,
        sleep=immediate_sleep,
    )

    await manager.activate(stream_spec)
    await _eventually(lambda: len(factory.commands) == 2, attempts=400)
    reconnect = next(item for item in store.updates if item["state"] == "reconnecting")
    health = reconnect["health"]

    assert health is not None
    assert health.recent_log is not None
    assert "warning 149" in health.recent_log
    assert "warning 0" not in health.recent_log
    assert "viewer" not in health.recent_log
    assert "password" not in health.recent_log
    assert "query-secret" not in health.recent_log
    assert health.return_code == 7
    assert len(health.recent_log.encode("utf-8")) <= 16_384

    await asyncio.wait_for(manager.shutdown(), timeout=0.2)


@pytest.mark.asyncio
async def test_same_job_can_run_one_candidate_per_channel(stream_spec) -> None:
    job_id = uuid4()
    second_spec = replace(stream_spec, channel_id=uuid4(), slug="cctv2")
    first_process = FakeProcess()
    second_process = FakeProcess()
    factory = FakeProcessFactory([first_process, second_process])
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FakeRuntimeStore(),
        process_factory=factory,
    )

    try:
        first_path = await manager.start_candidate(job_id, stream_spec)
        second_path = await manager.start_candidate(job_id, second_spec)
        await _eventually(lambda: len(factory.commands) == 2)

        assert first_path == f"/_candidate/{job_id}/cctv1"
        assert second_path == f"/_candidate/{job_id}/cctv2"
        assert first_process.returncode is None
        assert second_process.returncode is None
    finally:
        await manager.shutdown()


@pytest.mark.asyncio
async def test_stop_candidates_stops_only_publishers_for_requested_job(
    stream_spec,
) -> None:
    job_id = uuid4()
    other_job_id = uuid4()
    second_spec = replace(stream_spec, channel_id=uuid4(), slug="cctv2")
    first_process = FakeProcess()
    second_process = FakeProcess()
    other_process = FakeProcess()
    factory = FakeProcessFactory([first_process, second_process, other_process])
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FakeRuntimeStore(),
        process_factory=factory,
    )

    await manager.start_candidate(job_id, stream_spec)
    await manager.start_candidate(job_id, second_spec)
    await manager.start_candidate(other_job_id, stream_spec)
    await _eventually(lambda: len(factory.commands) == 3)

    await manager.stop_candidates(job_id)

    assert first_process.terminated is True
    assert second_process.terminated is True
    assert other_process.returncode is None

    await manager.shutdown()
    assert other_process.terminated is True


@pytest.mark.asyncio
async def test_concurrent_replacement_for_same_worker_key_leaves_one_child(
    stream_spec,
) -> None:
    first_process = DelayedTerminateProcess()
    second_process = FakeProcess()
    third_process = FakeProcess()
    factory = FakeProcessFactory([first_process, second_process, third_process])
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FakeRuntimeStore(),
        process_factory=factory,
        terminate_timeout_seconds=1,
    )
    await manager.activate(stream_spec)
    await _eventually(lambda: len(factory.commands) == 1)

    first_replacement = asyncio.create_task(manager.activate(stream_spec))
    await _eventually(lambda: first_process.terminated)
    second_replacement = asyncio.create_task(manager.activate(stream_spec))
    await asyncio.sleep(0)
    first_process.finish_termination()
    await asyncio.gather(first_replacement, second_replacement)
    await _eventually(lambda: len(factory.commands) == 3)

    assert second_process.terminated is True
    assert third_process.returncode is None

    await manager.shutdown()
    assert first_process.returncode == -15
    assert second_process.returncode == -15
    assert third_process.terminated is True
    assert third_process.returncode == -15


@pytest.mark.asyncio
async def test_replacement_and_shutdown_join_blocked_stderr_tasks(stream_spec) -> None:
    first_stderr = BlockingStderr()
    second_stderr = BlockingStderr()
    first_process = FakeProcess(stderr=first_stderr)
    second_process = FakeProcess(stderr=second_stderr)
    factory = FakeProcessFactory([first_process, second_process])
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FakeRuntimeStore(),
        process_factory=factory,
    )

    await manager.activate(stream_spec)
    await asyncio.wait_for(first_stderr.started.wait(), timeout=0.1)

    await manager.activate(stream_spec)
    await asyncio.wait_for(second_stderr.started.wait(), timeout=0.1)

    assert first_stderr.cancelled is True
    assert first_process.terminated is True
    assert second_process.returncode is None

    await manager.shutdown()

    assert second_stderr.cancelled is True
    assert second_process.terminated is True


@pytest.mark.asyncio
async def test_runtime_store_failure_does_not_stop_reconnection_or_orphan_child(
    stream_spec,
) -> None:
    class FailingRuntimeStore(FakeRuntimeStore):
        async def update(
            self, channel_id, state, retry_count, last_error=None, *, health=None
        ) -> None:
            await super().update(
                channel_id, state, retry_count, last_error, health=health
            )
            if state in {"running", "reconnecting"}:
                raise RuntimeError("database unavailable")

    first_process = FakeProcess(return_code=7)
    second_process = FakeProcess()
    factory = FakeProcessFactory([first_process, second_process])
    delays: list[float] = []

    async def immediate_sleep(delay: float) -> None:
        delays.append(delay)

    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FailingRuntimeStore(),
        process_factory=factory,
        sleep=immediate_sleep,
    )

    await manager.activate(stream_spec)
    await _eventually(lambda: len(factory.commands) == 2)

    assert delays == [1]
    assert second_process.returncode is None

    await manager.shutdown()
    assert second_process.terminated is True


@pytest.mark.asyncio
async def test_failed_channel_does_not_cancel_running_sibling(stream_spec) -> None:
    healthy_spec = replace(stream_spec, channel_id=uuid4(), slug="cctv2")
    healthy_process = FakeProcess()
    retry_gate = asyncio.Event()

    async def factory(*command: str) -> FakeProcess:
        if "rtsp://upstream.example/live" in command:
            raise OSError("cannot spawn")
        return healthy_process

    async def blocked_sleep(_: float) -> None:
        await retry_gate.wait()

    store = FakeRuntimeStore()
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=store,
        process_factory=factory,
        sleep=blocked_sleep,
    )

    await manager.activate(stream_spec)
    await manager.activate(
        replace(healthy_spec, source_url="rtsp://healthy.example/live")
    )
    await _eventually(
        lambda: any(
            item["channel_id"] == healthy_spec.channel_id
            and item["state"] == "running"
            for item in store.updates
        )
    )

    assert healthy_process.returncode is None
    assert any(
        item["channel_id"] == stream_spec.channel_id and item["state"] == "error"
        for item in store.updates
    )

    await asyncio.wait_for(manager.shutdown(), timeout=0.1)


@pytest.mark.asyncio
async def test_shutdown_kills_child_that_ignores_graceful_termination(
    stream_spec,
) -> None:
    process = FakeProcess(stop_on_terminate=False)
    factory = FakeProcessFactory([process])
    manager = StreamManager(
        media_client=FakeMediaMtx(),
        runtime_store=FakeRuntimeStore(),
        process_factory=factory,
        terminate_timeout_seconds=0.01,
    )
    await manager.activate(stream_spec)
    await _eventually(lambda: len(factory.commands) == 1)

    await manager.shutdown()

    assert process.terminated is True
    assert process.killed is True
    assert process.returncode == -9


@pytest.mark.asyncio
async def test_database_runtime_store_persists_state(db_session) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    channel_id = channel.id
    await db_session.execute(
        delete(StreamRuntime).where(StreamRuntime.channel_id == channel_id)
    )
    await db_session.commit()
    store = DatabaseRuntimeStore()

    health = StreamHealthUpdate(
        processing_profile="audio_transcode",
        input_video_codec="h264",
        input_audio_codec="mp2",
        output_video_codec="h264",
        output_audio_codec="aac",
        width=1920,
        height=1080,
        frame_rate=25.0,
        bitrate_bps=4_000_000,
        gop_seconds=2.0,
        av_offset_ms=40,
        hls_ready=True,
        recent_log="safe warning",
        return_code=7,
    )
    await store.update(
        channel_id,
        "reconnecting",
        3,
        "upstream exited with code 7",
        health=health,
    )

    db_session.expire_all()
    runtime = await db_session.scalar(
        select(StreamRuntime).where(StreamRuntime.channel_id == channel_id)
    )
    assert runtime is not None
    assert runtime.state == "reconnecting"
    assert runtime.retry_count == 3
    assert runtime.last_error == "upstream exited with code 7"
    assert runtime.processing_profile == "audio_transcode"
    assert runtime.input_video_codec == "h264"
    assert runtime.input_audio_codec == "mp2"
    assert runtime.output_video_codec == "h264"
    assert runtime.output_audio_codec == "aac"
    assert runtime.width == 1920
    assert runtime.height == 1080
    assert runtime.frame_rate == 25.0
    assert runtime.bitrate_bps == 4_000_000
    assert runtime.gop_seconds == 2.0
    assert runtime.av_offset_ms == 40
    assert runtime.hls_ready is True
    assert runtime.recent_log == "safe warning"

    await store.update(
        channel_id,
        "reconnecting",
        4,
        "upstream exited with code 8",
        health=StreamHealthUpdate(recent_log=None, return_code=8),
    )
    db_session.expire_all()
    runtime = await db_session.scalar(
        select(StreamRuntime).where(StreamRuntime.channel_id == channel_id)
    )
    assert runtime is not None
    assert runtime.recent_log is None

    await db_session.delete(runtime)
    await db_session.commit()


@pytest.mark.asyncio
async def test_load_current_stream_specs_decrypts_private_snapshot(db_session) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    await db_session.execute(delete(CurrentPublishedVersion))
    version = PublishedVersion(
        public_payload={
            "channels": [
                {
                    "id": str(channel.id),
                    "slug": "cctv1",
                    "media_path": "/live/cctv1",
                }
            ]
        },
        private_source_payload_encrypted={
            "channels": [
                {
                    "id": str(channel.id),
                    "slug": "cctv1",
                    "source_type": "rtsp",
                    "source_url_encrypted": encrypt_source_secret(
                        "rtsp://url-user:url-pass@upstream.example/live?token=secret"
                    ),
                    "source_username": "viewer",
                    "source_password_encrypted": encrypt_source_secret("password"),
                    "source_headers_encrypted": {
                        "X-Hotel": encrypt_source_secret("demo")
                    },
                    "processing_profile": "audio_transcode",
                    "probe_characteristics": {
                        "video_codec": "h264",
                        "audio_codec": "mp2",
                        "gop_seconds": 2.0,
                        "av_offset_ms": 40,
                    },
                }
            ]
        },
    )
    db_session.add(version)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=version.id))
    await db_session.flush()

    specs = await load_current_stream_specs(db_session)

    assert specs == [
        StreamSpec(
            channel_id=channel.id,
            slug="cctv1",
            source_type="rtsp",
            source_url="rtsp://url-user:url-pass@upstream.example/live?token=secret",
            source_headers={"X-Hotel": "demo"},
            source_username="viewer",
            source_password="password",
            output_path="/live/cctv1",
            processing_profile="audio_transcode",
            input_video_codec="h264",
            input_audio_codec="mp2",
            gop_seconds=2.0,
            av_offset_ms=40,
        )
    ]


@pytest.mark.asyncio
async def test_load_current_stream_specs_accepts_legacy_plaintext_url(
    db_session,
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    await db_session.execute(delete(CurrentPublishedVersion))
    version = PublishedVersion(
        public_payload={
            "channels": [
                {
                    "id": str(channel.id),
                    "slug": "cctv1",
                    "media_path": "/live/cctv1",
                }
            ]
        },
        private_source_payload_encrypted={
            "channels": [
                {
                    "id": str(channel.id),
                    "slug": "cctv1",
                    "source_type": "rtsp",
                    "source_url": "rtsp://legacy.example/live",
                    "source_username": None,
                    "source_password_encrypted": None,
                    "source_headers_encrypted": {},
                }
            ]
        },
    )
    db_session.add(version)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=version.id))
    await db_session.flush()

    specs = await load_current_stream_specs(db_session)

    assert specs[0].source_url == "rtsp://legacy.example/live"
    assert specs[0].source_type == "rtsp"
    assert specs[0].processing_profile == "copy"


@pytest.mark.asyncio
async def test_load_current_stream_specs_resolves_selected_multicast_source(
    db_session,
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    await db_session.execute(delete(CurrentPublishedVersion))
    version = PublishedVersion(
        public_payload={
            "channels": [
                {
                    "id": str(channel.id),
                    "slug": "cctv1",
                    "media_path": "/live/cctv1",
                }
            ]
        },
        private_source_payload_encrypted={
            "channels": [
                {
                    "id": str(channel.id),
                    "slug": "cctv1",
                    "source_mode": "multicast",
                    "source_type": "rtsp",
                    "source_url_encrypted": encrypt_source_secret(
                        "rtsp://retained.example/live"
                    ),
                    "source_username": "retained-user",
                    "source_password_encrypted": encrypt_source_secret(
                        "retained-password"
                    ),
                    "source_headers_encrypted": {
                        "X-Retained": encrypt_source_secret("retained-header")
                    },
                    "multicast_address": "239.3.1.129",
                    "multicast_port": 8008,
                }
            ]
        },
    )
    db_session.add(version)
    await db_session.flush()
    db_session.add(CurrentPublishedVersion(published_version_id=version.id))
    await db_session.flush()

    specs = await load_current_stream_specs(db_session)

    assert specs == [
        StreamSpec(
            channel_id=channel.id,
            slug="cctv1",
            source_type="udp_multicast",
            source_url=(
                "udp://@239.3.1.129:8008?"
                "reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000"
            ),
            source_headers={},
            source_username=None,
            source_password=None,
            output_path="/live/cctv1",
        )
    ]


async def _eventually(predicate, attempts: int = 100) -> None:
    for _ in range(attempts):
        if predicate():
            return
        await asyncio.sleep(0)
    raise AssertionError("condition was not reached")
