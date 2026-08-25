import asyncio
import json
import os
import signal

import pytest

from iptv_api.services.hls_readiness import (
    FfprobeHlsRunner,
    HlsCharacteristics,
    HlsReadinessProbe,
    HlsReadinessTimeout,
)


def ready_payload(*, audio_codec: str = "aac", include_audio: bool = True) -> str:
    streams = [
        {
            "index": 0,
            "codec_type": "video",
            "codec_name": "h264",
            "width": 1920,
            "height": 1080,
            "avg_frame_rate": "25/1",
            "bit_rate": "4000000",
        }
    ]
    packets = [{"stream_index": 0, "size": "1200", "dts_time": "12.000"}]
    if include_audio:
        streams.append(
            {
                "index": 1,
                "codec_type": "audio",
                "codec_name": audio_codec,
                "bit_rate": "192000",
            }
        )
        packets.append({"stream_index": 1, "size": "512", "dts_time": "12.040"})
    return json.dumps(
        {
            "streams": streams,
            "packets": packets,
            "format": {"bit_rate": "4192000"},
        }
    )


class FakeClock:
    def __init__(self) -> None:
        self.value = 0.0
        self.sleeps: list[float] = []

    def __call__(self) -> float:
        return self.value

    async def sleep(self, delay: float) -> None:
        self.sleeps.append(delay)
        self.value += delay


class FakeRunner:
    def __init__(self, responses: list[str]) -> None:
        self.responses = responses
        self.calls: list[tuple[str, float]] = []

    async def run(self, url: str, timeout_seconds: float) -> str:
        self.calls.append((url, timeout_seconds))
        index = min(len(self.calls) - 1, len(self.responses) - 1)
        return self.responses[index]


@pytest.mark.asyncio
async def test_wait_retries_delayed_playlist_until_decodable_media() -> None:
    runner = FakeRunner(["{}", ready_payload()])
    clock = FakeClock()
    probe = HlsReadinessProbe(runner=runner, clock=clock, sleep=clock.sleep)

    result = await probe.wait("/live/cctv1", 2.0)

    assert result.video_codec == "h264"
    assert result.audio_codec == "aac"
    assert result.width == 1920
    assert result.height == 1080
    assert result.frame_rate == 25.0
    assert result.bitrate_bps == 4_192_000
    assert result.sample_signature
    assert clock.sleeps == [0.25]
    assert len(runner.calls) == 2


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "first_payload",
    [
        json.dumps({"streams": [], "packets": []}),
        ready_payload(include_audio=False),
        ready_payload(audio_codec="mp2"),
        "not-json",
    ],
)
async def test_wait_retries_incomplete_or_incompatible_hls(
    first_payload: str,
) -> None:
    runner = FakeRunner([first_payload, ready_payload()])
    clock = FakeClock()
    probe = HlsReadinessProbe(runner=runner, clock=clock, sleep=clock.sleep)

    result = await probe.wait("live/cctv1", 2.0)

    assert result.audio_codec == "aac"
    assert len(runner.calls) == 2


@pytest.mark.asyncio
async def test_wait_times_out_with_one_shared_deadline() -> None:
    runner = FakeRunner(["{}"])
    clock = FakeClock()
    probe = HlsReadinessProbe(runner=runner, clock=clock, sleep=clock.sleep)

    with pytest.raises(HlsReadinessTimeout, match="本地 HLS"):
        await probe.wait("/live/cctv1", 0.5)

    assert clock.value == pytest.approx(0.5)
    assert [call[1] for call in runner.calls] == [0.5, 0.25]


@pytest.mark.asyncio
async def test_wait_propagates_cancellation_to_active_runner() -> None:
    class BlockingRunner:
        def __init__(self) -> None:
            self.started = asyncio.Event()
            self.cancelled = False

        async def run(self, url: str, timeout_seconds: float) -> str:
            self.started.set()
            try:
                await asyncio.Event().wait()
            except asyncio.CancelledError:
                self.cancelled = True
                raise
            raise AssertionError("unreachable")

    runner = BlockingRunner()
    probe = HlsReadinessProbe(runner=runner)
    task = asyncio.create_task(probe.wait("/live/cctv1", 20.0))
    await runner.started.wait()

    task.cancel()

    with pytest.raises(asyncio.CancelledError):
        await task
    assert runner.cancelled is True


@pytest.mark.asyncio
async def test_hls_url_is_fixed_origin_and_encoded_by_path_segment() -> None:
    runner = FakeRunner([ready_payload()])
    probe = HlsReadinessProbe(runner=runner)

    await probe.wait("/live/room name/%2F", 2.0)

    assert runner.calls[0][0] == (
        "http://mediamtx:8888/live/room%20name/%252F/index.m3u8"
    )


@pytest.mark.asyncio
@pytest.mark.parametrize("path", ["/live/../outside", "http://evil.example/live"])
async def test_hls_path_cannot_escape_fixed_mediamtx_origin(path: str) -> None:
    probe = HlsReadinessProbe(runner=FakeRunner([ready_payload()]))

    with pytest.raises(ValueError, match="媒体路径"):
        await probe.wait(path, 2.0)


@pytest.mark.asyncio
async def test_ffprobe_runner_terminates_process_group_on_timeout(
    monkeypatch,
) -> None:
    if os.name == "nt":
        pytest.skip("API 容器使用 POSIX 进程组")

    class BlockingProcess:
        def __init__(self) -> None:
            self.pid = 4321
            self.returncode = None
            self.finished = asyncio.Event()

        async def communicate(self):
            await asyncio.Event().wait()

        async def wait(self) -> int:
            await self.finished.wait()
            assert self.returncode is not None
            return self.returncode

    process = BlockingProcess()
    signals: list[tuple[int, signal.Signals]] = []

    async def fake_create_subprocess_exec(*args, **kwargs):
        assert kwargs["start_new_session"] is True
        return process

    def fake_killpg(pid: int, sent_signal: signal.Signals) -> None:
        signals.append((pid, sent_signal))
        process.returncode = -int(sent_signal)
        process.finished.set()

    monkeypatch.setattr(asyncio, "create_subprocess_exec", fake_create_subprocess_exec)
    monkeypatch.setattr(os, "killpg", fake_killpg)

    with pytest.raises(TimeoutError):
        await FfprobeHlsRunner().run(
            "http://mediamtx:8888/live/cctv1/index.m3u8", 0.001
        )

    assert signals == [(4321, signal.SIGTERM)]
    assert process.returncode == -signal.SIGTERM
