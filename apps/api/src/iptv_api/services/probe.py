import ipaddress
import json
import os
import signal
import subprocess
from collections.abc import Mapping
from dataclasses import dataclass
from statistics import fmean
from typing import Any, Protocol
from urllib.parse import quote, urlsplit, urlunsplit

from iptv_api.security import decrypt_source_secret
from iptv_api.services.source_input import SourceType
from iptv_api.services.stream_profile import (
    ProcessingProfile,
    StreamCharacteristics,
    UnsupportedStreamError,
    select_processing_profile,
)


PROBE_TIMEOUT_SECONDS = 30
PROBE_ATTEMPTS = 2

# The relay only remuxes, so source codecs must be directly supported by the
# downstream RTSP clients without transcoding.
@dataclass(frozen=True)
class ProbeResult:
    video_codec: str
    audio_codec: str
    width: int
    height: int
    frame_rate: float
    bitrate_bps: int
    compatible: bool
    characteristics: StreamCharacteristics
    processing_profile: ProcessingProfile | None


@dataclass(frozen=True)
class SourceCredentials:
    source_type: SourceType
    source_url: str
    source_username: str | None
    source_password_encrypted: str | None
    source_headers_encrypted: Mapping[str, str]


class ProbeError(RuntimeError):
    code = "source_probe_failed"
    message = "直播源检测失败"
    status_code = 422

    def detail(self) -> dict[str, str]:
        return {"code": self.code, "message": self.message}


class ProbeInputError(ProbeError):
    code = "source_probe_invalid"
    message = "直播源配置无效"


class ProbeTimeout(ProbeError):
    code = "source_probe_timeout"
    message = "直播源检测超时"
    status_code = 504


class ProbeExecutionError(ProbeError):
    code = "source_probe_execution_failed"
    message = "直播源检测执行失败"
    status_code = 502


class ProbeParseError(ProbeError):
    code = "source_probe_parse_failed"
    message = "无法解析直播源媒体信息"
    status_code = 502


class ProbeRunner(Protocol):
    def run(self, command: list[str], timeout_seconds: int) -> str: ...


class SubprocessRunner:
    def run(self, command: list[str], timeout_seconds: int) -> str:
        try:
            process = subprocess.Popen(
                command,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                start_new_session=True,
            )
        except OSError as exc:
            raise ProbeExecutionError() from exc
        try:
            stdout, stderr = process.communicate(timeout=timeout_seconds)
        except subprocess.TimeoutExpired as exc:
            self._terminate_process_group(process)
            raise ProbeTimeout() from exc
        if process.returncode != 0:
            raise ProbeExecutionError()
        return stderr if command[0] == "ffmpeg" else stdout

    @staticmethod
    def _terminate_process_group(process: subprocess.Popen[str]) -> None:
        if os.name == "posix":
            try:
                os.killpg(process.pid, signal.SIGTERM)
            except ProcessLookupError:
                return
        else:
            process.terminate()
        try:
            process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            if os.name == "posix":
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            else:
                process.kill()
            process.wait()


class SourceProbe:
    _protocol_whitelists = {
        "hls": "crypto,data,http,https,tcp,tls",
        "http_stream": "crypto,data,http,https,tcp,tls",
        "rtsp": "rtsp,tcp",
        "udp_multicast": "udp",
    }

    def __init__(self, runner: ProbeRunner | None = None) -> None:
        self._runner = runner or SubprocessRunner()

    def build_command(
        self,
        source_type: SourceType,
        source_url: str,
        headers: Mapping[str, str] | None = None,
    ) -> list[str]:
        self._validate_source(source_type, source_url)
        command = [
            "ffprobe",
            "-v",
            "error",
            "-protocol_whitelist",
            self._protocol_whitelists[source_type],
            "-show_entries",
            (
                "stream=index,codec_type,codec_name,profile,level,pix_fmt,width,height,"
                "avg_frame_rate,bit_rate,sample_rate,channels,start_time:format=bit_rate"
            ),
            "-of",
            "json",
        ]
        if source_type == "rtsp":
            command.extend(["-rtsp_transport", "tcp"])
        if headers:
            command.extend(["-headers", self._header_value(headers)])
        command.append(source_url)
        return command

    def build_frame_command(
        self,
        source_type: SourceType,
        source_url: str,
        headers: Mapping[str, str] | None = None,
    ) -> list[str]:
        return self._build_sample_command(
            source_type,
            source_url,
            "frame=key_frame,best_effort_timestamp_time",
            "v:0",
            headers,
        )

    def build_packet_command(
        self,
        source_type: SourceType,
        source_url: str,
        headers: Mapping[str, str] | None = None,
    ) -> list[str]:
        return self._build_sample_command(
            source_type,
            source_url,
            "packet=stream_index,pts_time,dts_time",
            None,
            headers,
        )

    def build_decode_command(
        self,
        source_type: SourceType,
        source_url: str,
        headers: Mapping[str, str] | None = None,
    ) -> list[str]:
        self._validate_source(source_type, source_url)
        command = [
            "ffmpeg",
            "-nostdin",
            "-hide_banner",
            "-loglevel",
            "warning",
            "-err_detect",
            "explode",
            "-protocol_whitelist",
            self._protocol_whitelists[source_type],
        ]
        if source_type == "rtsp":
            command.extend(["-rtsp_transport", "tcp"])
        if headers:
            command.extend(["-headers", self._header_value(headers)])
        command.extend(
            [
                "-i",
                source_url,
                "-t",
                "5",
                "-map",
                "0:v:0",
                "-map",
                "0:a:0?",
                "-f",
                "null",
                "-",
            ]
        )
        return command

    def probe(self, source: SourceCredentials) -> ProbeResult:
        source_url, headers = self._execution_source(source)
        output = self._run_with_retries(
            self.build_command(source.source_type, source_url, headers)
        )
        try:
            payload = json.loads(output)
        except (TypeError, json.JSONDecodeError) as exc:
            raise ProbeParseError() from exc
        if not isinstance(payload, Mapping):
            raise ProbeParseError()
        result = self.parse(payload)
        if not result.compatible:
            return result
        frame_payload = self._json_object(
            self._run_with_retries(
                self.build_frame_command(source.source_type, source_url, headers)
            )
        )
        packet_payload = self._json_object(
            self._run_with_retries(
                self.build_packet_command(source.source_type, source_url, headers)
            )
        )
        decode_log = self._run_with_retries(
            self.build_decode_command(source.source_type, source_url, headers)
        )
        return self.parse(
            payload,
            frame_payload=frame_payload,
            packet_payload=packet_payload,
            decode_errors=self._decode_error_count(decode_log),
        )

    def parse(
        self,
        payload: Mapping[str, Any],
        *,
        frame_payload: Mapping[str, Any] | None = None,
        packet_payload: Mapping[str, Any] | None = None,
        decode_errors: int = 0,
    ) -> ProbeResult:
        streams = payload.get("streams")
        if not isinstance(streams, list):
            raise ProbeParseError()
        video = next(
            (stream for stream in streams if isinstance(stream, dict) and stream.get("codec_type") == "video"),
            None,
        )
        audio = next(
            (stream for stream in streams if isinstance(stream, dict) and stream.get("codec_type") == "audio"),
            None,
        )
        if video is None or audio is None:
            raise ProbeParseError()
        try:
            video_codec = str(video["codec_name"]).lower()
            audio_codec = str(audio["codec_name"]).lower()
            width = int(video["width"])
            height = int(video["height"])
            frame_rate = self._frame_rate(video.get("avg_frame_rate", "0/1"))
            bitrate_bps = self._bitrate(payload, video)
        except (KeyError, TypeError, ValueError, ZeroDivisionError) as exc:
            raise ProbeParseError() from exc
        characteristics = StreamCharacteristics(
            video_codec=video_codec,
            video_profile=self._optional_str(video.get("profile")),
            video_level=self._optional_int(video.get("level")),
            pixel_format=self._optional_str(video.get("pix_fmt")),
            width=width,
            height=height,
            frame_rate=frame_rate,
            video_bitrate_bps=self._optional_int(video.get("bit_rate")) or 0,
            audio_codec=audio_codec,
            audio_sample_rate=self._optional_int(audio.get("sample_rate")) or 0,
            audio_channels=self._optional_int(audio.get("channels")) or 0,
            audio_bitrate_bps=self._optional_int(audio.get("bit_rate")) or 0,
            gop_seconds=self._gop_seconds(frame_payload),
            av_offset_ms=self._av_offset_ms(video, audio),
            timestamp_discontinuities=self._timestamp_discontinuities(
                packet_payload
            ),
            decode_errors=max(0, decode_errors),
        )
        try:
            processing_profile = select_processing_profile(characteristics)
        except UnsupportedStreamError:
            processing_profile = None
        return ProbeResult(
            video_codec=video_codec,
            audio_codec=audio_codec,
            width=width,
            height=height,
            frame_rate=frame_rate,
            bitrate_bps=bitrate_bps,
            compatible=processing_profile is not None,
            characteristics=characteristics,
            processing_profile=processing_profile,
        )

    def _build_sample_command(
        self,
        source_type: SourceType,
        source_url: str,
        entries: str,
        select_streams: str | None,
        headers: Mapping[str, str] | None,
    ) -> list[str]:
        self._validate_source(source_type, source_url)
        command = [
            "ffprobe",
            "-v",
            "error",
            "-protocol_whitelist",
            self._protocol_whitelists[source_type],
            "-read_intervals",
            "%+5",
        ]
        if source_type == "rtsp":
            command.extend(["-rtsp_transport", "tcp"])
        if headers:
            command.extend(["-headers", self._header_value(headers)])
        if select_streams is not None:
            command.extend(["-select_streams", select_streams])
        command.extend(["-show_entries", entries, "-of", "json", source_url])
        return command

    def _build_execution_command(self, source: SourceCredentials) -> list[str]:
        source_url, headers = self._execution_source(source)
        return self.build_command(source.source_type, source_url, headers)

    def _build_decode_execution_command(
        self, source: SourceCredentials
    ) -> list[str]:
        source_url, headers = self._execution_source(source)
        return self.build_decode_command(source.source_type, source_url, headers)

    def _execution_source(
        self, source: SourceCredentials
    ) -> tuple[str, dict[str, str]]:
        try:
            headers = {
                key: decrypt_source_secret(value)
                for key, value in source.source_headers_encrypted.items()
            }
            password = (
                decrypt_source_secret(source.source_password_encrypted)
                if source.source_password_encrypted
                else None
            )
        except ValueError as exc:
            raise ProbeInputError() from exc
        source_url = self._url_with_credentials(
            source.source_url, source.source_username, password
        )
        return source_url, headers

    def _run_with_retries(self, command: list[str]) -> str:
        for attempt in range(PROBE_ATTEMPTS):
            try:
                return self._runner.run(command, PROBE_TIMEOUT_SECONDS)
            except (ProbeTimeout, ProbeExecutionError):
                if attempt == PROBE_ATTEMPTS - 1:
                    raise
        raise AssertionError("unreachable")

    @staticmethod
    def _json_object(output: str) -> Mapping[str, Any]:
        try:
            value = json.loads(output)
        except (TypeError, json.JSONDecodeError) as exc:
            raise ProbeParseError() from exc
        if not isinstance(value, Mapping):
            raise ProbeParseError()
        return value

    @staticmethod
    def _optional_str(value: object) -> str | None:
        if value is None:
            return None
        text = str(value).strip()
        return text or None

    @staticmethod
    def _optional_int(value: object) -> int | None:
        if value in (None, ""):
            return None
        try:
            return int(value)
        except (TypeError, ValueError):
            return None

    @staticmethod
    def _optional_float(value: object) -> float | None:
        if value in (None, ""):
            return None
        try:
            return float(value)
        except (TypeError, ValueError):
            return None

    @classmethod
    def _av_offset_ms(
        cls, video: Mapping[str, Any], audio: Mapping[str, Any]
    ) -> int:
        video_start = cls._optional_float(video.get("start_time"))
        audio_start = cls._optional_float(audio.get("start_time"))
        if video_start is None or audio_start is None:
            return 0
        return round((audio_start - video_start) * 1000)

    @classmethod
    def _gop_seconds(cls, payload: Mapping[str, Any] | None) -> float | None:
        frames = payload.get("frames") if payload is not None else None
        if not isinstance(frames, list):
            return None
        keyframes = [
            timestamp
            for frame in frames
            if isinstance(frame, Mapping)
            and int(frame.get("key_frame", 0)) == 1
            and (
                timestamp := cls._optional_float(
                    frame.get("best_effort_timestamp_time")
                )
            )
            is not None
        ]
        intervals = [
            right - left
            for left, right in zip(keyframes, keyframes[1:], strict=False)
            if right > left
        ]
        return fmean(intervals) if intervals else None

    @classmethod
    def _timestamp_discontinuities(
        cls, payload: Mapping[str, Any] | None
    ) -> int:
        packets = payload.get("packets") if payload is not None else None
        if not isinstance(packets, list):
            return 0
        previous: dict[int, tuple[float | None, float | None]] = {}
        count = 0
        for packet in packets:
            if not isinstance(packet, Mapping):
                continue
            stream_index = cls._optional_int(packet.get("stream_index"))
            if stream_index is None:
                continue
            pts = cls._optional_float(packet.get("pts_time"))
            dts = cls._optional_float(packet.get("dts_time"))
            old_pts, old_dts = previous.get(stream_index, (None, None))
            if (pts is not None and old_pts is not None and pts < old_pts) or (
                dts is not None and old_dts is not None and dts < old_dts
            ):
                count += 1
            previous[stream_index] = (pts, dts)
        return count

    @staticmethod
    def _decode_error_count(output: str) -> int:
        indicators = ("error", "corrupt", "invalid data", "concealing")
        return sum(
            1
            for line in output.splitlines()
            if any(value in line.lower() for value in indicators)
        )

    @staticmethod
    def _validate_source(source_type: str, source_url: str) -> None:
        if source_type not in {"hls", "http_stream", "rtsp", "udp_multicast"}:
            raise ProbeInputError()
        parsed = urlsplit(source_url)
        scheme = parsed.scheme.lower()
        valid = (
            source_type == "hls" and scheme in {"http", "https"} and parsed.path.lower().endswith(".m3u8")
        ) or (
            source_type == "http_stream" and scheme in {"http", "https"}
        ) or (source_type == "rtsp" and scheme == "rtsp") or (
            source_type == "udp_multicast"
            and scheme == "udp"
            and SourceProbe._is_multicast_hostname(parsed.hostname)
        )
        if not valid or not parsed.hostname:
            raise ProbeInputError()

    @staticmethod
    def _is_multicast_hostname(hostname: str | None) -> bool:
        if hostname is None:
            return False
        try:
            return ipaddress.IPv4Address(hostname).is_multicast
        except ipaddress.AddressValueError:
            return False

    @staticmethod
    def _header_value(headers: Mapping[str, str]) -> str:
        values = []
        for key, value in headers.items():
            if not key or "\r" in key or "\n" in key or "\r" in value or "\n" in value:
                raise ProbeInputError()
            values.append(f"{key}: {value}")
        return "\r\n".join(values)

    @staticmethod
    def _url_with_credentials(url: str, username: str | None, password: str | None) -> str:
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
        return urlunsplit((parsed.scheme, f"{userinfo}@{netloc}", parsed.path, parsed.query, parsed.fragment))

    @staticmethod
    def _frame_rate(value: object) -> float:
        numerator, denominator = str(value).split("/", maxsplit=1)
        return int(numerator) / int(denominator)

    @staticmethod
    def _bitrate(payload: Mapping[str, Any], video: Mapping[str, Any]) -> int:
        container = payload.get("format")
        value = container.get("bit_rate") if isinstance(container, dict) else None
        return int(value or video.get("bit_rate") or 0)
