import asyncio
import hashlib
import json
import os
import signal
import time
from collections.abc import Awaitable, Callable, Mapping
from dataclasses import dataclass
from fractions import Fraction
from typing import Any, Protocol
from urllib.parse import quote


HLS_ORIGIN = "http://mediamtx:8888"
POLL_INTERVAL_SECONDS = 0.25


@dataclass(frozen=True)
class HlsCharacteristics:
    video_codec: str
    audio_codec: str
    width: int
    height: int
    frame_rate: float
    bitrate_bps: int
    sample_signature: str | None = None


class HlsReadinessTimeout(TimeoutError):
    pass


class HlsSampleUnavailable(RuntimeError):
    pass


class HlsRunner(Protocol):
    async def run(self, url: str, timeout_seconds: float) -> str: ...


class FfprobeHlsRunner:
    async def run(self, url: str, timeout_seconds: float) -> str:
        command = [
            "ffprobe",
            "-v",
            "error",
            "-protocol_whitelist",
            "file,http,https,tcp,tls,crypto",
            "-read_intervals",
            "%+2",
            "-show_entries",
            (
                "stream=index,codec_type,codec_name,width,height,avg_frame_rate,"
                "bit_rate:packet=stream_index,size,pts_time,dts_time:format=bit_rate"
            ),
            "-of",
            "json",
            url,
        ]
        process = await asyncio.create_subprocess_exec(
            *command,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
            start_new_session=os.name != "nt",
        )
        try:
            stdout, _ = await asyncio.wait_for(
                process.communicate(), timeout=max(timeout_seconds, 0.001)
            )
        except (TimeoutError, asyncio.CancelledError):
            await _terminate_process_group(process)
            raise
        if process.returncode != 0:
            raise HlsSampleUnavailable("本地 HLS 暂不可读")
        return stdout.decode("utf-8", errors="replace")


class HlsReadinessProbe:
    def __init__(
        self,
        runner: HlsRunner | None = None,
        *,
        clock: Callable[[], float] = time.monotonic,
        sleep: Callable[[float], Awaitable[None]] = asyncio.sleep,
    ) -> None:
        self._runner = runner or FfprobeHlsRunner()
        self._clock = clock
        self._sleep = sleep

    async def wait(
        self, path: str, timeout_seconds: float
    ) -> HlsCharacteristics:
        url = _hls_url(path)
        deadline = self._clock() + max(timeout_seconds, 0.0)
        while True:
            remaining = deadline - self._clock()
            if remaining <= 0:
                raise HlsReadinessTimeout("本地 HLS 未在限定时间内就绪")
            try:
                output = await self._runner.run(url, remaining)
                characteristics = _parse_characteristics(output)
            except asyncio.CancelledError:
                raise
            except (HlsSampleUnavailable, TimeoutError):
                characteristics = None
            if characteristics is not None:
                return characteristics
            delay = min(POLL_INTERVAL_SECONDS, deadline - self._clock())
            if delay <= 0:
                raise HlsReadinessTimeout("本地 HLS 未在限定时间内就绪")
            await self._sleep(delay)


def _hls_url(path: str) -> str:
    if not path or "://" in path:
        raise ValueError("媒体路径无效")
    segments = path.strip("/").split("/")
    if not segments or any(segment in {"", ".", ".."} for segment in segments):
        raise ValueError("媒体路径无效")
    encoded_path = "/".join(quote(segment, safe="") for segment in segments)
    return f"{HLS_ORIGIN}/{encoded_path}/index.m3u8"


def _parse_characteristics(output: str) -> HlsCharacteristics | None:
    try:
        payload = json.loads(output)
    except (TypeError, json.JSONDecodeError):
        return None
    if not isinstance(payload, Mapping):
        return None
    streams = payload.get("streams")
    packets = payload.get("packets")
    if not isinstance(streams, list) or not isinstance(packets, list):
        return None
    video = _stream(streams, "video")
    audio = _stream(streams, "audio")
    if video is None or audio is None:
        return None
    try:
        video_codec = str(video["codec_name"]).lower()
        audio_codec = str(audio["codec_name"]).lower()
        width = int(video["width"])
        height = int(video["height"])
        frame_rate = float(Fraction(str(video["avg_frame_rate"])))
    except (KeyError, TypeError, ValueError, ZeroDivisionError):
        return None
    if video_codec != "h264" or audio_codec != "aac":
        return None
    if width <= 0 or height <= 0 or frame_rate <= 0:
        return None
    video_index = _optional_int(video.get("index"))
    audio_index = _optional_int(audio.get("index"))
    if video_index is None or audio_index is None:
        return None
    readable_streams = {
        stream_index
        for packet in packets
        if isinstance(packet, Mapping)
        and (_optional_int(packet.get("size")) or 0) > 0
        and (stream_index := _optional_int(packet.get("stream_index"))) is not None
    }
    if not {video_index, audio_index} <= readable_streams:
        return None
    bitrate_bps = _format_bitrate(payload)
    return HlsCharacteristics(
        video_codec=video_codec,
        audio_codec=audio_codec,
        width=width,
        height=height,
        frame_rate=frame_rate,
        bitrate_bps=bitrate_bps,
        sample_signature=_sample_signature(packets),
    )


def _stream(
    streams: list[object], codec_type: str
) -> Mapping[str, Any] | None:
    return next(
        (
            stream
            for stream in streams
            if isinstance(stream, Mapping)
            and stream.get("codec_type") == codec_type
        ),
        None,
    )


def _format_bitrate(payload: Mapping[str, Any]) -> int:
    format_value = payload.get("format")
    if not isinstance(format_value, Mapping):
        return 0
    return _optional_int(format_value.get("bit_rate")) or 0


def _sample_signature(packets: list[object]) -> str | None:
    sample = [
        {
            "stream_index": packet.get("stream_index"),
            "size": packet.get("size"),
            "pts_time": packet.get("pts_time"),
            "dts_time": packet.get("dts_time"),
        }
        for packet in packets
        if isinstance(packet, Mapping)
    ]
    if not sample:
        return None
    encoded = json.dumps(sample, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


def _optional_int(value: object) -> int | None:
    try:
        return int(value) if value not in (None, "") else None
    except (TypeError, ValueError):
        return None


async def _terminate_process_group(process: asyncio.subprocess.Process) -> None:
    if process.returncode is not None:
        return
    try:
        if os.name == "nt":
            process.terminate()
        else:
            os.killpg(process.pid, signal.SIGTERM)
        await asyncio.wait_for(process.wait(), timeout=1.0)
    except (ProcessLookupError, TimeoutError):
        if process.returncode is None:
            if os.name == "nt":
                process.kill()
            else:
                os.killpg(process.pid, signal.SIGKILL)
            await process.wait()
