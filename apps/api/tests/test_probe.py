import json
import os
import signal
import subprocess
from dataclasses import dataclass, field
from typing import Any

import pytest
from argon2 import PasswordHasher
from httpx import ASGITransport, AsyncClient
from sqlalchemy import select

from iptv_api.main import app
from iptv_api.models import Admin, DraftChannel
from iptv_api.routes.admin_content import get_source_probe
from iptv_api.security import encrypt_source_secret
from iptv_api.services.mediamtx import (
    HttpResponse,
    MediaMtxClient,
    MediaMtxConnectionError,
    MediaMtxSchemaError,
    UrlLibTransport,
)
from iptv_api.services.probe import (
    ProbeParseError,
    ProbeExecutionError,
    ProbeTimeout,
    SourceCredentials,
    SourceProbe,
    SubprocessRunner,
)


@pytest.fixture
def ffprobe_h264_aac_payload() -> dict[str, Any]:
    return {
        "streams": [
            {
                "codec_type": "video",
                "codec_name": "h264",
                "profile": "High",
                "level": 41,
                "pix_fmt": "yuv420p",
                "width": 1920,
                "height": 1080,
                "avg_frame_rate": "30000/1001",
                "bit_rate": "4500000",
                "start_time": "0.040000",
            },
            {
                "codec_type": "audio",
                "codec_name": "aac",
                "sample_rate": "48000",
                "channels": 2,
                "bit_rate": "128000",
                "start_time": "0.060000",
            },
        ],
        "format": {"bit_rate": "4628000"},
    }


@pytest.fixture
def ffprobe_vp9_opus_payload() -> dict[str, Any]:
    return {
        "streams": [
            {
                "codec_type": "video",
                "codec_name": "vp9",
                "width": 1920,
                "height": 1080,
                "avg_frame_rate": "25/1",
            },
            {"codec_type": "audio", "codec_name": "opus"},
        ],
        "format": {"bit_rate": "1500000"},
    }


@dataclass
class FakeRunner:
    output: str
    commands: list[tuple[list[str], int]] = field(default_factory=list)

    def run(self, command: list[str], timeout_seconds: int) -> str:
        self.commands.append((command, timeout_seconds))
        return self.output


@dataclass
class FakeResponse:
    status_code: int
    payload: object

    def json(self) -> object:
        return self.payload


@dataclass
class FakeHttpTransport:
    responses: dict[str, FakeResponse]
    requests: list[str] = field(default_factory=list)

    def get(self, url: str) -> FakeResponse:
        self.requests.append(url)
        return self.responses[url]


def test_probe_accepts_h264_aac_1080p(ffprobe_h264_aac_payload) -> None:
    result = SourceProbe().parse(ffprobe_h264_aac_payload)

    assert result.compatible is True
    assert result.video_codec == "h264"
    assert result.audio_codec == "aac"
    assert (result.width, result.height) == (1920, 1080)
    assert result.frame_rate == pytest.approx(30000 / 1001)
    assert result.bitrate_bps == 4_628_000
    assert result.processing_profile == "copy"
    assert result.characteristics.video_profile == "High"
    assert result.characteristics.video_level == 41
    assert result.characteristics.pixel_format == "yuv420p"
    assert result.characteristics.av_offset_ms == 20


def test_probe_rejects_hevc_for_phase_one_video_copy() -> None:
    result = SourceProbe().parse(
        {
            "streams": [
                {
                    "codec_type": "video",
                    "codec_name": "hevc",
                    "width": 1280,
                    "height": 720,
                    "avg_frame_rate": "50/1",
                },
                {
                    "codec_type": "audio",
                    "codec_name": "aac",
                    "sample_rate": "48000",
                    "channels": 2,
                },
            ],
            "format": {"bit_rate": "2500000"},
        }
    )

    assert result.compatible is False
    assert result.video_codec == "hevc"
    assert result.bitrate_bps == 2_500_000
    assert result.processing_profile is None


def test_probe_rejects_vp9_opus(ffprobe_vp9_opus_payload) -> None:
    assert SourceProbe().parse(ffprobe_vp9_opus_payload).compatible is False


def test_probe_selects_audio_transcode_for_h264_ac3() -> None:
    result = SourceProbe().parse(
        {
            "streams": [
                {
                    "codec_type": "video",
                    "codec_name": "h264",
                    "width": 1920,
                    "height": 1080,
                    "avg_frame_rate": "25/1",
                    "bit_rate": "4000000",
                },
                {
                    "codec_type": "audio",
                    "codec_name": "ac3",
                    "sample_rate": "48000",
                    "channels": 2,
                    "bit_rate": "384000",
                },
            ],
            "format": {"bit_rate": "4400000"},
        }
    )

    assert result.compatible is True
    assert result.audio_codec == "ac3"
    assert result.processing_profile == "audio_transcode"


def test_probe_estimates_gop_and_counts_backward_packet_timestamps(
    ffprobe_h264_aac_payload,
) -> None:
    result = SourceProbe().parse(
        ffprobe_h264_aac_payload,
        frame_payload={
            "frames": [
                {"key_frame": 1, "best_effort_timestamp_time": "0.0"},
                {"key_frame": 0, "best_effort_timestamp_time": "1.0"},
                {"key_frame": 1, "best_effort_timestamp_time": "2.0"},
                {"key_frame": 1, "best_effort_timestamp_time": "4.1"},
            ]
        },
        packet_payload={
            "packets": [
                {"stream_index": 0, "pts_time": "0.0", "dts_time": "0.0"},
                {"stream_index": 0, "pts_time": "1.0", "dts_time": "1.0"},
                {"stream_index": 0, "pts_time": "0.8", "dts_time": "0.7"},
            ]
        },
        decode_errors=1,
    )

    assert result.compatible is True
    assert result.characteristics.gop_seconds == pytest.approx(2.05)
    assert result.characteristics.timestamp_discontinuities == 1
    assert result.characteristics.decode_errors == 1


def test_probe_commands_request_timing_and_keyframe_samples() -> None:
    probe = SourceProbe()

    metadata = probe.build_command("hls", "https://fixture/live/index.m3u8")
    frames = probe.build_frame_command("hls", "https://fixture/live/index.m3u8")
    packets = probe.build_packet_command("hls", "https://fixture/live/index.m3u8")

    metadata_fields = metadata[metadata.index("-show_entries") + 1]
    assert "profile" in metadata_fields
    assert "level" in metadata_fields
    assert "pix_fmt" in metadata_fields
    assert "sample_rate" in metadata_fields
    assert "channels" in metadata_fields
    assert "start_time" in metadata_fields
    assert frames[frames.index("-show_entries") + 1] == (
        "frame=key_frame,best_effort_timestamp_time"
    )
    assert packets[packets.index("-show_entries") + 1] == (
        "packet=stream_index,pts_time,dts_time"
    )


def test_probe_rejects_unknown_audio() -> None:
    """Audio codecs the relay cannot re-encode (e.g. exotic/unsupported by ffmpeg)
    must still be rejected at publish time."""
    assert (
        SourceProbe()
        .parse(
            {
                "streams": [
                    {
                        "codec_type": "video",
                        "codec_name": "h264",
                        "width": 1280,
                        "height": 720,
                        "avg_frame_rate": "25/1",
                    },
                    {"codec_type": "audio", "codec_name": "flac"},
                ],
                "format": {"bit_rate": "2000000"},
            }
        )
        .compatible
        is False
    )


@pytest.mark.parametrize(
    ("source_type", "url", "requires_rtsp_tcp"),
    [
        ("hls", "https://fixture/live/index.m3u8", False),
        ("http_stream", "http://fixture/live/channel.ts", False),
        ("http_stream", "https://fixture/live/channel.ts", False),
        ("rtsp", "rtsp://fixture/source/cctv1", True),
        (
            "udp_multicast",
            "udp://@239.3.1.129:8008?reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000",
            False,
        ),
    ],
)
def test_probe_builds_supported_input_commands(
    source_type, url, requires_rtsp_tcp
) -> None:
    command = SourceProbe().build_command(source_type, url)

    assert ("-rtsp_transport" in command) is requires_rtsp_tcp
    assert command[0] == "ffprobe"
    assert command[command.index("-protocol_whitelist") + 1]
    if requires_rtsp_tcp:
        assert command[command.index("-rtsp_transport") + 1] == "tcp"


def test_probe_builds_udp_multicast_command_without_unicast_options() -> None:
    source_url = (
        "udp://@239.3.1.129:8008?"
        "reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000"
    )

    command = SourceProbe().build_command("udp_multicast", source_url)

    assert command[-1] == source_url
    assert command[command.index("-protocol_whitelist") + 1] == "udp"
    assert "-rtsp_transport" not in command
    assert "-headers" not in command


def test_probe_decrypts_credentials_only_for_runner(
    ffprobe_h264_aac_payload,
) -> None:
    runner = FakeRunner(json.dumps(ffprobe_h264_aac_payload))
    probe = SourceProbe(runner=runner)

    result = probe.probe(
        SourceCredentials(
            source_type="hls",
            source_url="https://fixture/live/index.m3u8?token=private-token",
            source_username="source-user",
            source_password_encrypted=encrypt_source_secret("source-password"),
            source_headers_encrypted={
                "Authorization": encrypt_source_secret("Bearer private-header")
            },
        )
    )

    command, timeout_seconds = runner.commands[0]
    assert result.compatible is True
    assert timeout_seconds == 30
    assert "source-password" in command[-1]
    assert "Authorization: Bearer private-header" in command


def test_probe_runs_short_strict_decode_validation(ffprobe_h264_aac_payload) -> None:
    runner = FakeRunner(json.dumps(ffprobe_h264_aac_payload))

    result = SourceProbe(runner=runner).probe(
        SourceCredentials(
            source_type="hls",
            source_url="https://fixture/live/index.m3u8",
            source_username=None,
            source_password_encrypted=None,
            source_headers_encrypted={},
        )
    )

    assert result.compatible is True
    assert len(runner.commands) == 4
    command, timeout_seconds = runner.commands[3]
    assert command[0] == "ffmpeg"
    assert command[command.index("-t") + 1] == "5"
    assert command[command.index("-err_detect") + 1] == "explode"
    assert "-xerror" not in command
    assert command[-3:] == ["-f", "null", "-"]
    assert timeout_seconds == 30


def test_probe_rejects_source_when_strict_decode_fails(
    ffprobe_h264_aac_payload,
) -> None:
    class DecodeFailureRunner:
        def run(self, command: list[str], timeout_seconds: int) -> str:
            if command[0] == "ffmpeg":
                raise ProbeExecutionError()
            return json.dumps(ffprobe_h264_aac_payload)

    with pytest.raises(ProbeExecutionError):
        SourceProbe(runner=DecodeFailureRunner()).probe(
            SourceCredentials(
                source_type="hls",
                source_url="https://fixture/live/index.m3u8",
                source_username=None,
                source_password_encrypted=None,
                source_headers_encrypted={},
            )
        )


def test_probe_retries_one_transient_timeout(ffprobe_h264_aac_payload) -> None:
    class FlakyRunner:
        def __init__(self) -> None:
            self.calls = 0

        def run(self, command: list[str], timeout_seconds: int) -> str:
            self.calls += 1
            if self.calls == 1:
                raise ProbeTimeout()
            return json.dumps(ffprobe_h264_aac_payload)

    runner = FlakyRunner()

    result = SourceProbe(runner=runner).probe(
        SourceCredentials(
            source_type="hls",
            source_url="https://fixture/live/index.m3u8",
            source_username=None,
            source_password_encrypted=None,
            source_headers_encrypted={},
        )
    )

    assert result.compatible is True
    assert runner.calls == 5


def test_probe_rejects_non_object_json_root() -> None:
    probe = SourceProbe(runner=FakeRunner("[]"))

    with pytest.raises(ProbeParseError) as exc_info:
        probe.probe(
            SourceCredentials(
                source_type="hls",
                source_url="https://fixture/live/index.m3u8",
                source_username=None,
                source_password_encrypted=None,
                source_headers_encrypted={},
            )
        )

    assert exc_info.value.detail() == {
        "code": "source_probe_parse_failed",
        "message": "无法解析直播源媒体信息",
    }


def test_subprocess_runner_terminates_process_group_on_timeout(monkeypatch) -> None:
    terminated: list[tuple[int, signal.Signals]] = []

    class FakeProcess:
        pid = 1234
        returncode = None

        def communicate(self, timeout: int) -> tuple[str, str]:
            raise subprocess.TimeoutExpired("ffprobe", timeout)

        def wait(self, timeout: int) -> int:
            self.returncode = -signal.SIGTERM
            return self.returncode

        def terminate(self) -> None:
            terminated.append((self.pid, signal.SIGTERM))

    monkeypatch.setattr(subprocess, "Popen", lambda *args, **kwargs: FakeProcess())
    if os.name == "posix":
        monkeypatch.setattr(
            os, "killpg", lambda pid, sig: terminated.append((pid, sig))
        )

    with pytest.raises(ProbeTimeout):
        SubprocessRunner().run(["ffprobe", "https://fixture/live.m3u8"], 15)

    assert terminated == [(1234, signal.SIGTERM)]


def test_subprocess_runner_waits_after_forced_kill(monkeypatch) -> None:
    terminate_signal = signal.SIGTERM
    kill_signal = getattr(signal, "SIGKILL", signal.SIGTERM)
    events: list[str] = []

    class FakeProcess:
        pid = 4321
        returncode = None

        def __init__(self) -> None:
            self.wait_calls = 0

        def communicate(self, timeout: int) -> tuple[str, str]:
            raise subprocess.TimeoutExpired("ffprobe", timeout)

        def wait(self, timeout: int | None = None) -> int:
            self.wait_calls += 1
            if self.wait_calls == 1:
                raise subprocess.TimeoutExpired("ffprobe", timeout)
            self.returncode = -kill_signal
            return self.returncode

        def terminate(self) -> None:
            events.append("terminate")

        def kill(self) -> None:
            events.append("kill")

    process = FakeProcess()
    monkeypatch.setattr(subprocess, "Popen", lambda *args, **kwargs: process)
    if os.name == "posix":
        monkeypatch.setattr(
            os,
            "killpg",
            lambda pid, sig: events.append(
                "terminate" if sig == terminate_signal else "kill"
            ),
        )

    with pytest.raises(ProbeTimeout):
        SubprocessRunner().run(["ffprobe", "https://fixture/live.m3u8"], 15)

    assert events == ["terminate", "kill"]
    assert process.wait_calls == 2


def test_mediamtx_path_ready_treats_not_ready_and_404_as_false() -> None:
    transport = FakeHttpTransport(
        {
            "http://mediamtx:9997/v3/paths/get/live/not-ready": FakeResponse(
                200, {"name": "live/not-ready", "ready": False}
            ),
            "http://mediamtx:9997/v3/paths/get/live/missing": FakeResponse(404, {}),
        }
    )
    client = MediaMtxClient(transport=transport)

    assert client.path_ready("/live/not-ready") is False
    assert client.path_ready("/live/missing") is False


def test_mediamtx_path_ready_returns_ready_status() -> None:
    transport = FakeHttpTransport(
        {
            "http://mediamtx:9997/v3/paths/get/live/cctv1": FakeResponse(
                200, {"name": "live/cctv1", "ready": True}
            ),
        }
    )

    assert MediaMtxClient(transport=transport).path_ready("/live/cctv1") is True


def test_mediamtx_lists_paths_and_sessions() -> None:
    transport = FakeHttpTransport(
        {
            "http://mediamtx:9997/v3/paths/list": FakeResponse(
                200, {"itemCount": 1, "pageCount": 1, "items": [{"name": "live/cctv1"}]}
            ),
            "http://mediamtx:9997/v3/rtspsessions/list": FakeResponse(
                200, {"itemCount": 1, "pageCount": 1, "items": [{"id": "session-1"}]}
            ),
        }
    )
    client = MediaMtxClient(transport=transport)

    assert client.list_paths() == [{"name": "live/cctv1"}]
    assert client.list_sessions() == [{"id": "session-1"}]


def test_mediamtx_lists_all_session_pages() -> None:
    transport = FakeHttpTransport(
        {
            "http://mediamtx:9997/v3/rtspsessions/list": FakeResponse(
                200,
                {
                    "itemCount": 101,
                    "pageCount": 2,
                    "items": [{"id": f"session-{index}"} for index in range(100)],
                },
            ),
            "http://mediamtx:9997/v3/rtspsessions/list?page=1": FakeResponse(
                200,
                {"itemCount": 101, "pageCount": 2, "items": [{"id": "session-100"}]},
            ),
        }
    )

    sessions = MediaMtxClient(transport=transport).list_sessions()

    assert len(sessions) == 101
    assert sessions[-1] == {"id": "session-100"}


def test_mediamtx_accepts_empty_zero_page_list() -> None:
    transport = FakeHttpTransport(
        {
            "http://mediamtx:9997/v3/paths/list": FakeResponse(
                200, {"itemCount": 0, "pageCount": 0, "items": []}
            )
        }
    )

    assert MediaMtxClient(transport=transport).list_paths() == []


def test_mediamtx_rejects_unexpected_control_schema() -> None:
    transport = FakeHttpTransport(
        {
            "http://mediamtx:9997/v3/paths/list": FakeResponse(200, {"paths": []}),
        }
    )

    with pytest.raises(MediaMtxSchemaError):
        MediaMtxClient(transport=transport).list_paths()


def test_mediamtx_wraps_transport_failure() -> None:
    class FailingTransport:
        def get(self, url: str) -> FakeResponse:
            raise OSError("network unavailable")

    with pytest.raises(MediaMtxConnectionError):
        MediaMtxClient(transport=FailingTransport()).list_paths()


def test_urllib_transport_sends_json_with_the_requested_method(monkeypatch) -> None:
    captured: dict[str, object] = {}

    class Response:
        status = 200

        def __enter__(self):
            return self

        def __exit__(self, exc_type, exc, traceback) -> None:
            return None

        def read(self) -> bytes:
            return b'{"status":"ok"}'

    def fake_urlopen(request, timeout):
        captured["request"] = request
        captured["timeout"] = timeout
        return Response()

    monkeypatch.setattr("iptv_api.services.mediamtx.urlopen", fake_urlopen)

    response = UrlLibTransport().request(
        "POST", "http://recorder-mediamtx:9997/v3/config/paths/add/live%2Fcctv1", b'{"record":true}'
    )

    request = captured["request"]
    assert request.get_method() == "POST"
    assert request.data == b'{"record":true}'
    assert request.get_header("Content-type") == "application/json"
    assert captured["timeout"] == 5
    assert response == HttpResponse(200, b'{"status":"ok"}')


@pytest.fixture
async def probe_client(db_session):
    admin = await db_session.scalar(select(Admin).where(Admin.username == "admin"))
    assert admin is not None
    original_hash = admin.password_hash
    admin.password_hash = PasswordHasher().hash("correct-password")
    await db_session.commit()

    async with AsyncClient(
        transport=ASGITransport(app=app), base_url="http://testserver"
    ) as client:
        login = await client.post(
            "/api/v1/admin/auth/login",
            json={"username": "admin", "password": "correct-password"},
        )
        assert login.status_code == 200
        client.headers["X-CSRF-Token"] = login.json()["csrf_token"]
        yield client

    admin.password_hash = original_hash
    await db_session.commit()


@pytest.mark.asyncio
async def test_probe_route_uses_persisted_draft_without_mutating_it(
    probe_client, db_session, monkeypatch, ffprobe_h264_aac_payload
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    original = (
        channel.source_type,
        channel.source_url,
        channel.source_username,
        channel.source_password_encrypted,
        dict(channel.source_headers_encrypted),
    )
    channel.source_type = "hls"
    channel.source_url = "https://fixture/live/index.m3u8?token=private-token"
    channel.source_username = "source-user"
    channel.source_password_encrypted = encrypt_source_secret("source-password")
    channel.source_headers_encrypted = {
        "Authorization": encrypt_source_secret("Bearer private-header")
    }
    await db_session.commit()
    persisted = (
        channel.source_type,
        channel.source_url,
        channel.source_username,
        channel.source_password_encrypted,
        dict(channel.source_headers_encrypted),
    )

    runner = FakeRunner(json.dumps(ffprobe_h264_aac_payload))
    monkeypatch.setitem(
        app.dependency_overrides,
        get_source_probe,
        lambda: SourceProbe(runner=runner),
    )
    try:
        response = await probe_client.post(
            f"/api/v1/admin/draft/channels/{channel.id}/probe"
        )

        await db_session.refresh(channel)
        assert response.status_code == 200
        payload = response.json()
        assert payload["compatible"] is True
        assert payload["processing_profile"] == "copy"
        assert payload["video_profile"] == "High"
        assert payload["video_level"] == 41
        assert payload["pixel_format"] == "yuv420p"
        assert payload["video_bitrate_bps"] == 4_500_000
        assert payload["audio_sample_rate"] == 48_000
        assert payload["audio_channels"] == 2
        assert payload["audio_bitrate_bps"] == 128_000
        assert payload["gop_seconds"] is None
        assert payload["av_offset_ms"] == 20
        assert payload["timestamp_discontinuities"] == 0
        assert payload["decode_errors"] == 0
        assert "private-token" not in response.text
        assert "source-password" not in response.text
        assert "private-header" not in response.text
        assert (
            channel.source_type,
            channel.source_url,
            channel.source_username,
            channel.source_password_encrypted,
            channel.source_headers_encrypted,
        ) == persisted
    finally:
        app.dependency_overrides.pop(get_source_probe, None)
        (
            channel.source_type,
            channel.source_url,
            channel.source_username,
            channel.source_password_encrypted,
            channel.source_headers_encrypted,
        ) = original
        await db_session.commit()


@pytest.mark.asyncio
async def test_probe_route_uses_selected_multicast_source_without_mutating_it(
    probe_client, db_session, monkeypatch, ffprobe_h264_aac_payload
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    original = (
        channel.source_mode,
        channel.multicast_address,
        channel.multicast_port,
    )
    channel.source_mode = "multicast"
    channel.multicast_address = "239.3.1.129"
    channel.multicast_port = 8008
    await db_session.commit()
    persisted = (
        channel.source_mode,
        channel.multicast_address,
        channel.multicast_port,
    )

    runner = FakeRunner(json.dumps(ffprobe_h264_aac_payload))
    monkeypatch.setitem(
        app.dependency_overrides,
        get_source_probe,
        lambda: SourceProbe(runner=runner),
    )
    try:
        response = await probe_client.post(
            f"/api/v1/admin/draft/channels/{channel.id}/probe"
        )

        await db_session.refresh(channel)
        probe_command = runner.commands[0][0]
        assert response.status_code == 200
        assert probe_command[-1] == (
            "udp://@239.3.1.129:8008?"
            "reuse=1&fifo_size=5000000&overrun_nonfatal=1&timeout=5000000"
        )
        assert "-rtsp_transport" not in probe_command
        assert (
            channel.source_mode,
            channel.multicast_address,
            channel.multicast_port,
        ) == persisted
    finally:
        app.dependency_overrides.pop(get_source_probe, None)
        (
            channel.source_mode,
            channel.multicast_address,
            channel.multicast_port,
        ) = original
        await db_session.commit()


@pytest.mark.asyncio
async def test_probe_route_returns_structured_error_for_non_object_ffprobe_json(
    probe_client, db_session, monkeypatch
) -> None:
    channel = await db_session.scalar(
        select(DraftChannel).where(DraftChannel.slug == "cctv1")
    )
    assert channel is not None
    original = (
        channel.source_type,
        channel.source_url,
        channel.source_username,
        channel.source_password_encrypted,
        dict(channel.source_headers_encrypted),
    )
    channel.source_type = "hls"
    channel.source_url = "https://fixture/live/index.m3u8?token=private-token"
    channel.source_username = "source-user"
    channel.source_password_encrypted = encrypt_source_secret("source-password")
    channel.source_headers_encrypted = {
        "Authorization": encrypt_source_secret("Bearer private-header")
    }
    await db_session.commit()
    monkeypatch.setitem(
        app.dependency_overrides,
        get_source_probe,
        lambda: SourceProbe(runner=FakeRunner("[]")),
    )
    try:
        response = await probe_client.post(
            f"/api/v1/admin/draft/channels/{channel.id}/probe"
        )

        assert response.status_code == 502
        assert response.json() == {
            "detail": {
                "code": "source_probe_parse_failed",
                "message": "无法解析直播源媒体信息",
            }
        }
        assert "private-token" not in response.text
        assert "source-password" not in response.text
        assert "private-header" not in response.text
    finally:
        app.dependency_overrides.pop(get_source_probe, None)
        (
            channel.source_type,
            channel.source_url,
            channel.source_username,
            channel.source_password_encrypted,
            channel.source_headers_encrypted,
        ) = original
        await db_session.commit()
