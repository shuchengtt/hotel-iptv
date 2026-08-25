import pytest

from iptv_api.services.stream_profile import (
    StreamCharacteristics,
    UnsupportedStreamError,
    select_processing_profile,
)


def characteristics(
    *,
    video: str = "h264",
    audio: str = "aac",
    width: int = 1920,
    height: int = 1080,
    av_offset_ms: int = 20,
    timestamp_discontinuities: int = 0,
    decode_errors: int = 0,
) -> StreamCharacteristics:
    return StreamCharacteristics(
        video_codec=video,
        video_profile="High",
        video_level=41,
        pixel_format="yuv420p",
        width=width,
        height=height,
        frame_rate=25.0,
        video_bitrate_bps=4_000_000,
        audio_codec=audio,
        audio_sample_rate=48_000,
        audio_channels=2,
        audio_bitrate_bps=192_000,
        gop_seconds=2.0,
        av_offset_ms=av_offset_ms,
        timestamp_discontinuities=timestamp_discontinuities,
        decode_errors=decode_errors,
    )


def test_h264_aac_selects_full_copy() -> None:
    value = characteristics(video="h264", audio="aac", av_offset_ms=20)

    assert select_processing_profile(value) == "copy"


@pytest.mark.parametrize("audio", ["mp2", "ac3"])
def test_h264_legacy_audio_selects_audio_transcode(audio: str) -> None:
    value = characteristics(video="h264", audio=audio, av_offset_ms=20)

    assert select_processing_profile(value) == "audio_transcode"


def test_h264_aac_with_sustained_drift_selects_audio_resync() -> None:
    value = characteristics(video="h264", audio="aac", av_offset_ms=140)

    assert select_processing_profile(value) == "audio_resync"


@pytest.mark.parametrize("video", ["hevc", "h265", "vp9", "mpeg2video"])
def test_non_h264_video_is_rejected(video: str) -> None:
    with pytest.raises(UnsupportedStreamError):
        select_processing_profile(characteristics(video=video, audio="aac"))


@pytest.mark.parametrize("audio", ["", "flac", "opus"])
def test_missing_or_unsupported_audio_is_rejected(audio: str) -> None:
    with pytest.raises(UnsupportedStreamError):
        select_processing_profile(characteristics(audio=audio))


def test_resolution_above_full_hd_is_rejected() -> None:
    with pytest.raises(UnsupportedStreamError):
        select_processing_profile(characteristics(width=3840, height=2160))


def test_single_decode_error_is_reported_but_does_not_reject() -> None:
    value = characteristics(decode_errors=1)

    assert select_processing_profile(value) == "copy"


def test_repeated_decode_errors_are_rejected() -> None:
    with pytest.raises(UnsupportedStreamError):
        select_processing_profile(characteristics(decode_errors=2))


def test_single_timestamp_discontinuity_is_tolerated() -> None:
    value = characteristics(timestamp_discontinuities=1)

    assert select_processing_profile(value) == "copy"


def test_repeated_timestamp_discontinuities_are_rejected() -> None:
    with pytest.raises(UnsupportedStreamError):
        select_processing_profile(characteristics(timestamp_discontinuities=2))
