import os
import re
import shutil
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from datetime import UTC, datetime
from pathlib import Path
from typing import Protocol


SEGMENT_NAME = re.compile(
    r"^(?P<timestamp>\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}-\d{1,6})\.mp4$"
)
CHANNEL_COMPONENT = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
PAUSE_MIN_FREE_BYTES = 50 * 1024**3


class DiskUsage(Protocol):
    total: int
    used: int
    free: int


class RemovalPrimitive(Protocol):
    def unlink(
        self,
        *,
        root: Path,
        channel_parts: tuple[str, ...],
        filename: str,
    ) -> None: ...


class RecordingStorageError(ValueError):
    pass


@dataclass(frozen=True)
class StorageStatus:
    state: str
    total_bytes: int | None
    used_bytes: int | None
    free_bytes: int | None
    pause_threshold_bytes: int | None


@dataclass(frozen=True)
class RecordingSegment:
    path: str
    start: datetime
    size_bytes: int
    allocated_bytes: int = field(repr=False)
    location: Path = field(repr=False, compare=False)


@dataclass(frozen=True)
class ChannelLastWrite:
    path: str
    last_write: datetime


@dataclass(frozen=True)
class CleanupResult:
    deleted_paths: list[str]
    skipped_active_paths: list[str]
    reclaimed_bytes: int


def normalize_utc(value: datetime) -> datetime:
    if value.tzinfo is None or value.utcoffset() is None:
        raise RecordingStorageError("截止时间必须包含时区")
    return value.astimezone(UTC)


def validate_channel_path(channel: str) -> tuple[str, ...]:
    if not isinstance(channel, str) or not channel or "\\" in channel:
        raise RecordingStorageError("频道路径无效")
    if channel.startswith("/") or channel.endswith("/"):
        raise RecordingStorageError("频道路径无效")
    parts = tuple(channel.split("/"))
    if any(part in {"", ".", ".."} or not CHANNEL_COMPONENT.fullmatch(part) for part in parts):
        raise RecordingStorageError("频道路径无效")
    return parts


class DescriptorAnchoredRemoval:
    """POSIX-only removal rooted at descriptors opened without symlink following."""

    def __init__(
        self,
        *,
        open_directory: Callable[..., int] = os.open,
        unlink: Callable[..., None] = os.unlink,
        close: Callable[[int], None] = os.close,
        directory_flags: int | None = None,
    ) -> None:
        if directory_flags is None:
            directory_flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
        self._open_directory = open_directory
        self._unlink = unlink
        self._close = close
        self._directory_flags = directory_flags

    def unlink(
        self,
        *,
        root: Path,
        channel_parts: tuple[str, ...],
        filename: str,
    ) -> None:
        descriptors: list[int] = []
        try:
            descriptor = self._open_directory(
                str(root), self._directory_flags, dir_fd=None
            )
            descriptors.append(descriptor)
            for component in channel_parts:
                descriptor = self._open_directory(
                    component,
                    self._directory_flags,
                    dir_fd=descriptor,
                )
                descriptors.append(descriptor)
            self._unlink(filename, dir_fd=descriptors[-1])
        finally:
            for descriptor in reversed(descriptors):
                try:
                    self._close(descriptor)
                except OSError:
                    pass


class UnsupportedRemoval:
    """Unsupported platforms fail closed instead of deleting by mutable pathname."""

    def unlink(
        self,
        *,
        root: Path,
        channel_parts: tuple[str, ...],
        filename: str,
    ) -> None:
        raise RecordingStorageError("当前平台不支持安全录像删除")


def descriptor_anchored_removal_available() -> bool:
    return (
        os.name == "posix"
        and hasattr(os, "O_DIRECTORY")
        and hasattr(os, "O_NOFOLLOW")
    )


class RecordingStorage:
    def __init__(
        self,
        root: Path,
        *,
        disk_usage: Callable[[Path], DiskUsage] = shutil.disk_usage,
        writable: Callable[[Path], bool] | None = None,
        removal: RemovalPrimitive | None = None,
        allocated_size: Callable[[os.stat_result], int] | None = None,
    ) -> None:
        self.root = Path(root).resolve(strict=False)
        self._disk_usage = disk_usage
        self._writable = writable or (lambda path: os.access(path, os.W_OK))
        self._allocated_size = allocated_size or _allocated_size
        self._removal = removal or (
            DescriptorAnchoredRemoval()
            if descriptor_anchored_removal_available()
            else UnsupportedRemoval()
        )

    def channel_directory(self, channel: str) -> Path:
        directory = self.root.joinpath(*validate_channel_path(channel)).resolve(strict=False)
        self._require_below_root(directory)
        return directory

    def storage_status(self) -> StorageStatus:
        if not self.root.exists() or not self.root.is_dir():
            return StorageStatus("offline", None, None, None, None)
        try:
            writable = self._writable(self.root)
        except OSError:
            writable = False
        if not writable:
            return StorageStatus("error", None, None, None, None)
        try:
            usage = self._disk_usage(self.root)
            total = int(usage.total)
            used = int(usage.used)
            free = int(usage.free)
        except (OSError, TypeError, ValueError, AttributeError):
            return StorageStatus("error", None, None, None, None)
        if min(total, used, free) < 0:
            return StorageStatus("error", None, None, None, None)
        threshold = max(PAUSE_MIN_FREE_BYTES, total // 10)
        state = "normal"
        if free < threshold:
            state = "paused"
        elif free == threshold:
            state = "warning"
        return StorageStatus(state, total, used, free, threshold)

    def segments(self, channel: str) -> list[RecordingSegment]:
        directory = self.channel_directory(channel)
        return self._segments_in_directory(directory)

    def channel_last_writes(self) -> list[ChannelLastWrite]:
        grouped = self._segments_by_channel()
        result: list[ChannelLastWrite] = []
        for channel, segments in grouped.items():
            writes: list[float] = []
            for segment in segments:
                try:
                    writes.append(segment.location.stat().st_mtime)
                except OSError:
                    continue
            if not writes:
                continue
            last_write = datetime.fromtimestamp(max(writes), tz=UTC)
            result.append(ChannelLastWrite(path=channel, last_write=last_write))
        return sorted(result, key=lambda item: item.path)

    def cleanup(
        self,
        *,
        channels: Iterable[str] | None = None,
        cutoff: datetime | None = None,
    ) -> CleanupResult:
        cutoff_utc = normalize_utc(cutoff) if cutoff is not None else None
        grouped = self._segments_by_channel(channels)
        return self._cleanup_segments(
            grouped,
            cutoff=cutoff_utc,
            target_free_bytes=None,
        )

    def emergency_cleanup(self, *, target_free_bytes: int) -> CleanupResult:
        if (
            not isinstance(target_free_bytes, int)
            or isinstance(target_free_bytes, bool)
            or target_free_bytes < 0
        ):
            raise RecordingStorageError("目标可用空间无效")
        status = self.storage_status()
        if status.free_bytes is None:
            return CleanupResult([], [], 0)
        grouped = self._segments_by_channel()
        active_paths = {
            max(segments, key=lambda item: (item.start, item.path)).path
            for segments in grouped.values()
            if segments
        }
        safely_reclaimable = sum(
            segment.allocated_bytes
            for segments in grouped.values()
            for segment in segments
            if segment.path not in active_paths
        )
        if status.free_bytes + safely_reclaimable < target_free_bytes:
            raise RecordingStorageError("目标可用空间无法通过安全清理达到")
        return self._cleanup_segments(
            grouped,
            cutoff=None,
            target_free_bytes=target_free_bytes,
            initial_free_bytes=status.free_bytes,
        )

    def _cleanup_segments(
        self,
        grouped: dict[str, list[RecordingSegment]],
        *,
        cutoff: datetime | None,
        target_free_bytes: int | None,
        initial_free_bytes: int = 0,
    ) -> CleanupResult:
        active_paths = {
            max(segments, key=lambda item: (item.start, item.path)).path
            for segments in grouped.values()
            if segments
        }
        all_segments = sorted(
            (
                (channel, segment)
                for channel, segments in grouped.items()
                for segment in segments
            ),
            key=lambda item: (item[1].start, item[1].path),
        )
        skipped_active_paths = [
            segment.path
            for _, segment in all_segments
            if segment.path in active_paths
        ]
        deleted_paths: list[str] = []
        reclaimed_bytes = 0
        reclaimed_allocation_bytes = 0
        for channel, segment in all_segments:
            if segment.path in active_paths:
                continue
            if cutoff is not None and segment.start >= cutoff:
                continue
            if (
                target_free_bytes is not None
                and initial_free_bytes + reclaimed_allocation_bytes >= target_free_bytes
            ):
                break
            try:
                self._removal.unlink(
                    root=self.root,
                    channel_parts=validate_channel_path(channel),
                    filename=segment.path.rsplit("/", maxsplit=1)[-1],
                )
            except (FileNotFoundError, OSError, RecordingStorageError):
                continue
            deleted_paths.append(segment.path)
            reclaimed_bytes += segment.size_bytes
            reclaimed_allocation_bytes += segment.allocated_bytes
        return CleanupResult(deleted_paths, skipped_active_paths, reclaimed_bytes)

    def _segments_by_channel(
        self, channels: Iterable[str] | None = None
    ) -> dict[str, list[RecordingSegment]]:
        if not self.root.exists() or not self.root.is_dir():
            return {}
        if channels is not None:
            requested = dict.fromkeys(channels)
            return {
                channel: self._segments_in_directory(self.channel_directory(channel))
                for channel in requested
            }
        grouped: dict[str, list[RecordingSegment]] = {}
        try:
            candidates = self.root.rglob("*.mp4")
            for candidate in candidates:
                segment = self._segment_from_path(candidate)
                if segment is None:
                    continue
                parent = Path(segment.path).parent.as_posix()
                if parent == ".":
                    continue
                try:
                    validate_channel_path(parent)
                except RecordingStorageError:
                    continue
                grouped.setdefault(parent, []).append(segment)
        except OSError:
            return grouped
        return grouped

    def _segments_in_directory(self, directory: Path) -> list[RecordingSegment]:
        if not directory.exists() or not directory.is_dir():
            return []
        try:
            segments = [
                segment
                for candidate in directory.glob("*.mp4")
                if (segment := self._segment_from_path(candidate)) is not None
            ]
        except OSError:
            return []
        return sorted(segments, key=lambda item: (item.start, item.path))

    def _segment_from_path(self, candidate: Path) -> RecordingSegment | None:
        match = SEGMENT_NAME.fullmatch(candidate.name)
        if match is None:
            return None
        try:
            location = candidate.resolve(strict=False)
            self._require_below_root(location)
            stat = location.stat()
            if not location.is_file():
                return None
            start = datetime.strptime(match.group("timestamp"), "%Y-%m-%d_%H-%M-%S-%f")
            allocated_bytes = self._allocated_size(stat)
        except (OSError, ValueError, RecordingStorageError):
            return None
        if (
            not isinstance(allocated_bytes, int)
            or isinstance(allocated_bytes, bool)
            or allocated_bytes < 0
        ):
            return None
        try:
            relative = location.relative_to(self.root).as_posix()
        except ValueError:
            return None
        return RecordingSegment(
            path=relative,
            start=start.replace(tzinfo=UTC),
            size_bytes=stat.st_size,
            allocated_bytes=allocated_bytes,
            location=location,
        )

    def _require_below_root(self, candidate: Path) -> None:
        try:
            candidate.relative_to(self.root)
        except ValueError as exc:
            raise RecordingStorageError("录像路径超出根目录") from exc


def _allocated_size(stat: os.stat_result) -> int:
    blocks = getattr(stat, "st_blocks", None)
    if isinstance(blocks, int) and not isinstance(blocks, bool) and blocks >= 0:
        return blocks * 512
    return int(stat.st_size)
