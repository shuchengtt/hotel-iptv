import json
import os
import subprocess
from dataclasses import dataclass
from pathlib import Path
from typing import BinaryIO, Protocol
from uuid import UUID, uuid4


VOD_UPLOAD_CHUNK_BYTES = 1024 * 1024
VOD_MAX_BYTES = 4 * 1024 * 1024 * 1024
VOD_PROBE_TIMEOUT_SECONDS = 30
MP4_CONTENT_TYPES = {"video/mp4", "application/mp4"}


class VodMediaError(RuntimeError):
    pass


@dataclass(frozen=True)
class VodMediaInfo:
    duration_ms: int
    width: int
    height: int
    video_codec: str
    audio_codec: str


@dataclass(frozen=True)
class StoredVodMedia:
    storage_key: str
    size_bytes: int
    info: VodMediaInfo


class VodProbeRunner(Protocol):
    def run(self, path: Path, timeout_seconds: int) -> dict[str, object]: ...


class SubprocessVodProbeRunner:
    def run(self, path: Path, timeout_seconds: int) -> dict[str, object]:
        try:
            completed = subprocess.run(
                [
                    "ffprobe",
                    "-v",
                    "error",
                    "-print_format",
                    "json",
                    "-show_format",
                    "-show_streams",
                    str(path),
                ],
                capture_output=True,
                check=False,
                text=True,
                timeout=timeout_seconds,
            )
        except subprocess.TimeoutExpired as exc:
            raise VodMediaError("视频分析超时") from exc
        except FileNotFoundError as exc:
            raise VodMediaError("服务器未安装 FFprobe") from exc
        if completed.returncode != 0:
            raise VodMediaError("无法识别视频文件，请确认文件完整")
        try:
            value = json.loads(completed.stdout)
        except (TypeError, json.JSONDecodeError) as exc:
            raise VodMediaError("FFprobe 返回了无效结果") from exc
        if not isinstance(value, dict):
            raise VodMediaError("FFprobe 返回了无效结果")
        return value


class VodStorage:
    def __init__(self, vod_dir: Path) -> None:
        self.vod_dir = vod_dir

    def store(
        self, source: BinaryIO, original_filename: str, content_type: str
    ) -> StoredVodMedia:
        return store_vod_upload(
            source, original_filename, content_type, self.vod_dir
        )

    def delete(self, storage_key: str) -> None:
        delete_vod_media(self.vod_dir, storage_key)


def store_vod_upload(
    source: BinaryIO,
    original_filename: str,
    content_type: str,
    vod_dir: Path,
    *,
    runner: VodProbeRunner | None = None,
    max_bytes: int = VOD_MAX_BYTES,
    chunk_size: int = VOD_UPLOAD_CHUNK_BYTES,
) -> StoredVodMedia:
    if Path(original_filename).suffix.lower() != ".mp4":
        raise VodMediaError("仅支持 MP4 文件")
    if content_type.lower() not in MP4_CONTENT_TYPES:
        raise VodMediaError("上传文件的 MIME 类型不是 MP4")
    if max_bytes <= 0 or chunk_size <= 0:
        raise ValueError("上传限制和分块大小必须大于 0")

    temporary_dir = vod_dir / "tmp"
    media_dir = vod_dir / "media"
    temporary_dir.mkdir(parents=True, exist_ok=True)
    media_dir.mkdir(parents=True, exist_ok=True)
    temporary_path = temporary_dir / f"{uuid4()}.part"
    storage_key = f"{uuid4()}.mp4"
    destination = safe_vod_media_path(vod_dir, storage_key)
    size_bytes = 0
    try:
        with temporary_path.open("xb") as output:
            while True:
                chunk = source.read(chunk_size)
                if not chunk:
                    break
                size_bytes += len(chunk)
                if size_bytes > max_bytes:
                    raise VodMediaError("单集视频不能超过 4 GB")
                output.write(chunk)
            output.flush()
            os.fsync(output.fileno())
        if size_bytes == 0:
            raise VodMediaError("视频文件不能为空")
        info = inspect_vod_file(
            temporary_path, runner=runner or SubprocessVodProbeRunner()
        )
        temporary_path.replace(destination)
        return StoredVodMedia(
            storage_key=storage_key,
            size_bytes=size_bytes,
            info=info,
        )
    except subprocess.TimeoutExpired as exc:
        raise VodMediaError("视频分析超时") from exc
    finally:
        temporary_path.unlink(missing_ok=True)


def inspect_vod_file(path: Path, *, runner: VodProbeRunner) -> VodMediaInfo:
    result = runner.run(path, VOD_PROBE_TIMEOUT_SECONDS)
    format_value = result.get("format")
    streams_value = result.get("streams")
    if not isinstance(format_value, dict) or not isinstance(streams_value, list):
        raise VodMediaError("无法识别视频文件")

    format_name = format_value.get("format_name")
    if not isinstance(format_name, str) or "mp4" not in format_name.split(","):
        raise VodMediaError("视频容器必须为 MP4")

    video = next(
        (
            item
            for item in streams_value
            if isinstance(item, dict) and item.get("codec_type") == "video"
        ),
        None,
    )
    if video is None or video.get("codec_name") != "h264":
        raise VodMediaError("视频编码必须为 H.264")
    width = video.get("width")
    height = video.get("height")
    if not isinstance(width, int) or width <= 0 or not isinstance(height, int) or height <= 0:
        raise VodMediaError("视频分辨率无效")

    audio = next(
        (
            item
            for item in streams_value
            if isinstance(item, dict)
            and item.get("codec_type") == "audio"
            and item.get("codec_name") == "aac"
        ),
        None,
    )
    if audio is None:
        raise VodMediaError("音频编码必须为 AAC")

    try:
        duration_ms = round(float(format_value.get("duration", 0)) * 1000)
    except (TypeError, ValueError) as exc:
        raise VodMediaError("视频时长无效") from exc
    if duration_ms <= 0:
        raise VodMediaError("视频时长无效")
    return VodMediaInfo(
        duration_ms=duration_ms,
        width=width,
        height=height,
        video_codec="h264",
        audio_codec="aac",
    )


def safe_vod_media_path(vod_dir: Path, storage_key: str) -> Path:
    if Path(storage_key).name != storage_key or not storage_key.endswith(".mp4"):
        raise VodMediaError("点播文件路径无效")
    try:
        parsed = UUID(storage_key.removesuffix(".mp4"))
    except ValueError as exc:
        raise VodMediaError("点播文件路径无效") from exc
    if f"{parsed}.mp4" != storage_key.lower():
        raise VodMediaError("点播文件路径无效")
    root = (vod_dir / "media").resolve()
    destination = (root / storage_key).resolve()
    if destination.parent != root:
        raise VodMediaError("点播文件路径无效")
    return destination


def delete_vod_media(vod_dir: Path, storage_key: str) -> None:
    safe_vod_media_path(vod_dir, storage_key).unlink(missing_ok=True)
