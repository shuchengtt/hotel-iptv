from dataclasses import dataclass
from typing import Literal


ProcessingProfile = Literal["copy", "audio_transcode", "audio_resync"]

MAX_DECODE_ERRORS = 1
MAX_TIMESTAMP_DISCONTINUITIES = 1
MAX_AV_OFFSET_MS = 100


@dataclass(frozen=True)
class StreamCharacteristics:
    video_codec: str
    video_profile: str | None
    video_level: int | None
    pixel_format: str | None
    width: int
    height: int
    frame_rate: float
    video_bitrate_bps: int
    audio_codec: str
    audio_sample_rate: int
    audio_channels: int
    audio_bitrate_bps: int
    gop_seconds: float | None
    av_offset_ms: int
    timestamp_discontinuities: int
    decode_errors: int


class UnsupportedStreamError(ValueError):
    pass


def select_processing_profile(
    characteristics: StreamCharacteristics,
) -> ProcessingProfile:
    video_codec = characteristics.video_codec.lower()
    audio_codec = characteristics.audio_codec.lower()
    if video_codec != "h264":
        raise UnsupportedStreamError("一期仅支持 H.264 视频原码转封装")
    if audio_codec not in {"aac", "mp2", "ac3"}:
        raise UnsupportedStreamError("音频编码不受支持")
    if not (
        0 < characteristics.width <= 1920
        and 0 < characteristics.height <= 1080
    ):
        raise UnsupportedStreamError("一期仅支持最高 1920x1080 分辨率")
    if characteristics.decode_errors > MAX_DECODE_ERRORS:
        raise UnsupportedStreamError("解码样本出现重复错误")
    if (
        characteristics.timestamp_discontinuities
        > MAX_TIMESTAMP_DISCONTINUITIES
    ):
        raise UnsupportedStreamError("媒体时间戳出现重复倒退")
    if audio_codec in {"mp2", "ac3"}:
        return "audio_transcode"
    if abs(characteristics.av_offset_ms) > MAX_AV_OFFSET_MS:
        return "audio_resync"
    return "copy"
