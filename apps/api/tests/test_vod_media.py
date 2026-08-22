import io
import subprocess
from pathlib import Path
from uuid import UUID

import pytest


class TrackingStream(io.BytesIO):
    def __init__(self, value: bytes) -> None:
        super().__init__(value)
        self.read_sizes: list[int] = []

    def read(self, size: int = -1) -> bytes:
        self.read_sizes.append(size)
        return super().read(size)


class FakeProbeRunner:
    def __init__(
        self,
        *,
        video_codec: str = "h264",
        audio_codec: str = "aac",
        format_name: str = "mov,mp4,m4a,3gp,3g2,mj2",
        duration: str = "12.5",
        error: Exception | None = None,
    ) -> None:
        self.video_codec = video_codec
        self.audio_codec = audio_codec
        self.format_name = format_name
        self.duration = duration
        self.error = error
        self.paths: list[Path] = []

    def run(self, path: Path, timeout_seconds: int) -> dict[str, object]:
        self.paths.append(path)
        if self.error is not None:
            raise self.error
        return {
            "format": {"format_name": self.format_name, "duration": self.duration},
            "streams": [
                {
                    "codec_type": "video",
                    "codec_name": self.video_codec,
                    "width": 1920,
                    "height": 1080,
                },
                {"codec_type": "audio", "codec_name": self.audio_codec},
            ],
        }


def test_store_vod_upload_copies_in_chunks_and_finalizes_mp4(tmp_path) -> None:
    from iptv_api.services.vod_media import store_vod_upload

    stream = TrackingStream(b"0123456789")
    result = store_vod_upload(
        stream,
        "demo.mp4",
        "video/mp4",
        tmp_path,
        runner=FakeProbeRunner(),
        max_bytes=10,
        chunk_size=4,
    )

    assert result.size_bytes == 10
    assert result.info.duration_ms == 12_500
    assert result.info.video_codec == "h264"
    assert result.info.audio_codec == "aac"
    assert result.info.width == 1920
    assert result.info.height == 1080
    assert result.storage_key.endswith(".mp4")
    UUID(result.storage_key.removesuffix(".mp4"))
    assert (tmp_path / "media" / result.storage_key).read_bytes() == b"0123456789"
    assert all(size == 4 for size in stream.read_sizes)
    assert list((tmp_path / "tmp").glob("*")) == []


def test_store_vod_upload_rejects_file_over_limit_and_removes_temp(tmp_path) -> None:
    from iptv_api.services.vod_media import VodMediaError, store_vod_upload

    with pytest.raises(VodMediaError, match="4 GB"):
        store_vod_upload(
            io.BytesIO(b"12345"),
            "large.mp4",
            "video/mp4",
            tmp_path,
            runner=FakeProbeRunner(),
            max_bytes=4,
            chunk_size=2,
        )

    assert list(tmp_path.rglob("*.part")) == []
    assert list((tmp_path / "media").glob("*")) == []


@pytest.mark.parametrize(
    ("filename", "content_type"),
    [("demo.mov", "video/mp4"), ("demo.mp4", "video/quicktime")],
)
def test_store_vod_upload_requires_mp4_extension_and_mime(
    tmp_path, filename, content_type
) -> None:
    from iptv_api.services.vod_media import VodMediaError, store_vod_upload

    with pytest.raises(VodMediaError, match="MP4"):
        store_vod_upload(
            io.BytesIO(b"media"),
            filename,
            content_type,
            tmp_path,
            runner=FakeProbeRunner(),
        )


@pytest.mark.parametrize(
    ("runner", "message"),
    [
        (FakeProbeRunner(format_name="matroska,webm"), "MP4"),
        (FakeProbeRunner(video_codec="hevc"), "H.264"),
        (FakeProbeRunner(audio_codec="mp3"), "AAC"),
    ],
)
def test_store_vod_upload_rejects_incompatible_media(tmp_path, runner, message) -> None:
    from iptv_api.services.vod_media import VodMediaError, store_vod_upload

    with pytest.raises(VodMediaError, match=message):
        store_vod_upload(
            io.BytesIO(b"media"),
            "bad.mp4",
            "video/mp4",
            tmp_path,
            runner=runner,
        )

    assert list((tmp_path / "tmp").glob("*")) == []
    assert list((tmp_path / "media").glob("*")) == []


def test_store_vod_upload_reports_probe_timeout_and_cleans_up(tmp_path) -> None:
    from iptv_api.services.vod_media import VodMediaError, store_vod_upload

    runner = FakeProbeRunner(
        error=subprocess.TimeoutExpired(cmd=["ffprobe"], timeout=30)
    )

    with pytest.raises(VodMediaError, match="超时"):
        store_vod_upload(
            io.BytesIO(b"media"),
            "timeout.mp4",
            "video/mp4",
            tmp_path,
            runner=runner,
        )

    assert list(tmp_path.rglob("*.*")) == []


@pytest.mark.parametrize(
    "storage_key",
    ["../video.mp4", "video.mp4", "00000000-0000-0000-0000-000000000000/clip.mp4"],
)
def test_safe_vod_media_path_rejects_non_uuid_storage_keys(tmp_path, storage_key) -> None:
    from iptv_api.services.vod_media import VodMediaError, safe_vod_media_path

    with pytest.raises(VodMediaError, match="路径"):
        safe_vod_media_path(tmp_path, storage_key)

