from collections import namedtuple
from datetime import UTC, datetime

import pytest


DiskUsage = namedtuple("DiskUsage", "total used free")


def write_segment(root, channel, timestamp, size=1):
    directory = root.joinpath(*channel.split("/"))
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{timestamp:%Y-%m-%d_%H-%M-%S-%f}.mp4"
    path.write_bytes(b"x" * size)
    return path


class TestRemoval:
    def unlink(self, *, root, channel_parts, filename) -> None:
        root.joinpath(*channel_parts, filename).unlink()


def test_storage_status_uses_injected_disk_usage_and_pause_threshold(tmp_path) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    storage = RecordingStorage(
        tmp_path,
        disk_usage=lambda _: DiskUsage(600 * 1024**3, 510 * 1024**3, 90 * 1024**3),
    )

    status = storage.storage_status()

    assert status.state == "normal"
    assert status.total_bytes == 600 * 1024**3
    assert status.used_bytes == 510 * 1024**3
    assert status.free_bytes == 90 * 1024**3
    assert status.pause_threshold_bytes == 60 * 1024**3


def test_storage_status_pauses_below_the_configured_free_space_threshold(tmp_path) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    storage = RecordingStorage(
        tmp_path,
        disk_usage=lambda _: DiskUsage(400 * 1024**3, 351 * 1024**3, 49 * 1024**3),
    )

    assert storage.storage_status().state == "paused"


@pytest.mark.parametrize("channel", ["../outside", "news/../../outside", "/absolute"])
def test_channel_paths_cannot_escape_the_resolved_recording_root(tmp_path, channel) -> None:
    from iptv_api.services.recording_storage import RecordingStorage, RecordingStorageError

    storage = RecordingStorage(tmp_path)

    with pytest.raises(RecordingStorageError, match="频道路径"):
        storage.channel_directory(channel)


def test_segments_are_ordered_by_utc_timestamp_not_client_filename(tmp_path) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    newest = write_segment(tmp_path, "news", datetime(2026, 8, 24, 10, 2, 0, 1), 2)
    oldest = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9, 59, 0, 1), 3)
    (newest.parent / "client-name.mp4").write_bytes(b"ignored")

    segments = RecordingStorage(tmp_path).segments("news")

    assert [item.path for item in segments] == ["news/" + oldest.name, "news/" + newest.name]
    assert segments[0].start == datetime(2026, 8, 24, 9, 59, 0, 1, tzinfo=UTC)


def test_cleanup_keeps_each_channel_newest_segment_and_applies_filters(tmp_path) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    first = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 4)
    active_news = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 5)
    other = write_segment(tmp_path, "sports", datetime(2026, 8, 24, 8), 6)
    active_sports = write_segment(tmp_path, "sports", datetime(2026, 8, 24, 9), 7)

    result = RecordingStorage(tmp_path, removal=TestRemoval()).cleanup(
        channels=["news"], cutoff=datetime(2026, 8, 24, 8, 30, tzinfo=UTC)
    )

    assert result.deleted_paths == ["news/" + first.name]
    assert result.skipped_active_paths == ["news/" + active_news.name]
    assert result.reclaimed_bytes == 4
    assert not first.exists()
    assert active_news.exists() and other.exists() and active_sports.exists()


def test_emergency_cleanup_removes_oldest_finalized_segments_until_margin(tmp_path) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    oldest = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 5)
    middle = write_segment(tmp_path, "sports", datetime(2026, 8, 24, 8, 1), 7)
    active_news = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 11)
    active_sports = write_segment(tmp_path, "sports", datetime(2026, 8, 24, 9), 13)
    storage = RecordingStorage(
        tmp_path,
        disk_usage=lambda _: DiskUsage(100, 90, 10),
        removal=TestRemoval(),
        allocated_size=lambda stat: stat.st_size,
    )

    result = storage.emergency_cleanup(target_free_bytes=20)

    assert result.deleted_paths == ["news/" + oldest.name, "sports/" + middle.name]
    assert result.skipped_active_paths == [
        "news/" + active_news.name,
        "sports/" + active_sports.name,
    ]
    assert result.reclaimed_bytes == 12
    assert active_news.exists() and active_sports.exists()


def test_emergency_cleanup_rejects_unattainable_target_without_deleting_history(
    tmp_path,
) -> None:
    from iptv_api.services.recording_storage import (
        RecordingStorage,
        RecordingStorageError,
    )

    oldest = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 5)
    retained = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8, 1), 7)
    active = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 11)
    storage = RecordingStorage(
        tmp_path,
        disk_usage=lambda _: DiskUsage(100, 90, 10),
        removal=TestRemoval(),
        allocated_size=lambda stat: stat.st_size,
    )

    with pytest.raises(RecordingStorageError, match="无法通过安全清理达到"):
        storage.emergency_cleanup(target_free_bytes=30)

    assert oldest.exists()
    assert retained.exists()
    assert active.exists()


def test_emergency_cleanup_rejects_unattainable_sparse_finalized_file_without_deleting(
    tmp_path, monkeypatch
) -> None:
    from types import SimpleNamespace

    from iptv_api.services.recording_storage import (
        RecordingStorage,
        RecordingStorageError,
    )

    sparse_finalized = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8))
    with sparse_finalized.open("r+b") as handle:
        handle.truncate(64 * 1024**2)
    active = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 1)
    original_stat = type(sparse_finalized).stat

    def sparse_stat(path, *, follow_symlinks=True):
        result = original_stat(path, follow_symlinks=follow_symlinks)
        if path == sparse_finalized:
            return SimpleNamespace(
                st_mode=result.st_mode,
                st_size=result.st_size,
                st_blocks=0,
            )
        return result

    monkeypatch.setattr(type(sparse_finalized), "stat", sparse_stat)
    storage = RecordingStorage(
        tmp_path,
        disk_usage=lambda _: DiskUsage(100, 90, 10),
        removal=TestRemoval(),
    )

    with pytest.raises(RecordingStorageError, match="无法通过安全清理达到"):
        storage.emergency_cleanup(target_free_bytes=11)

    assert sparse_finalized.exists()
    assert active.exists()


def test_missing_unwritable_malformed_and_disappearing_files_return_stable_results(
    tmp_path, monkeypatch
) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    missing = RecordingStorage(tmp_path / "missing")
    assert missing.storage_status().state == "offline"
    assert missing.channel_last_writes() == []

    unwritable = RecordingStorage(tmp_path, writable=lambda _: False)
    assert unwritable.storage_status().state == "error"

    malformed = tmp_path / "news"
    malformed.mkdir()
    (malformed / "not-a-timestamp.mp4").write_bytes(b"bad")
    segment = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 3)
    active = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 4)
    original_unlink = type(segment).unlink

    def disappears(path, *args, **kwargs):
        if path == segment:
            raise FileNotFoundError
        return original_unlink(path, *args, **kwargs)

    monkeypatch.setattr(type(segment), "unlink", disappears)
    result = RecordingStorage(tmp_path, removal=TestRemoval()).cleanup(channels=["news"])

    assert result.deleted_paths == []
    assert result.skipped_active_paths == ["news/" + active.name]
    assert result.reclaimed_bytes == 0


def test_channel_last_writes_are_normalized_to_utc_and_never_return_absolute_paths(tmp_path) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    path = write_segment(tmp_path, "news/world", datetime(2026, 8, 24, 8), 3)
    path.touch()

    channels = RecordingStorage(tmp_path).channel_last_writes()

    assert [item.path for item in channels] == ["news/world"]
    assert channels[0].last_write.tzinfo is UTC


def test_descriptor_removal_uses_no_follow_components_and_parent_relative_unlink(
    tmp_path,
) -> None:
    from iptv_api.services.recording_storage import DescriptorAnchoredRemoval

    calls: list[tuple[object, ...]] = []
    descriptors = iter([10, 11, 12])

    def open_directory(name, flags, *, dir_fd=None):
        calls.append(("open", name, flags, dir_fd))
        return next(descriptors)

    def unlink(filename, *, dir_fd):
        calls.append(("unlink", filename, dir_fd))

    def close(descriptor):
        calls.append(("close", descriptor))

    removal = DescriptorAnchoredRemoval(
        open_directory=open_directory,
        unlink=unlink,
        close=close,
        directory_flags=0xBEEF,
    )

    removal.unlink(
        root=tmp_path,
        channel_parts=("news", "world"),
        filename="2026-08-24_08-00-00-000000.mp4",
    )

    assert calls == [
        ("open", str(tmp_path), 0xBEEF, None),
        ("open", "news", 0xBEEF, 10),
        ("open", "world", 0xBEEF, 11),
        ("unlink", "2026-08-24_08-00-00-000000.mp4", 12),
        ("close", 12),
        ("close", 11),
        ("close", 10),
    ]


def test_cleanup_delegates_deletion_to_the_anchored_removal_primitive(tmp_path) -> None:
    from iptv_api.services.recording_storage import RecordingStorage

    class AnchoredRemoval:
        def __init__(self) -> None:
            self.calls: list[tuple[object, ...]] = []

        def unlink(self, *, root, channel_parts, filename) -> None:
            self.calls.append((root, channel_parts, filename))

    old = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 3)
    active = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 4)
    removal = AnchoredRemoval()

    result = RecordingStorage(tmp_path, removal=removal).cleanup(channels=["news"])

    assert result.deleted_paths == ["news/" + old.name]
    assert result.skipped_active_paths == ["news/" + active.name]
    assert removal.calls == [(tmp_path.resolve(), ("news",), old.name)]


def test_default_unsupported_removal_refuses_cleanup_and_leaves_file_intact(
    tmp_path, monkeypatch
) -> None:
    import iptv_api.services.recording_storage as storage_module
    from iptv_api.services.recording_storage import RecordingStorage

    old = write_segment(tmp_path, "news", datetime(2026, 8, 24, 8), 3)
    active = write_segment(tmp_path, "news", datetime(2026, 8, 24, 9), 4)
    monkeypatch.setattr(
        storage_module,
        "descriptor_anchored_removal_available",
        lambda: False,
        raising=False,
    )

    result = RecordingStorage(tmp_path).cleanup(channels=["news"])

    assert result.deleted_paths == []
    assert result.reclaimed_bytes == 0
    assert result.skipped_active_paths == ["news/" + active.name]
    assert old.exists()
