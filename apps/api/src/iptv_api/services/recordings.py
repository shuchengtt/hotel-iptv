import json
import math
from collections.abc import Iterable, Mapping
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from typing import Any
from urllib.parse import quote, urlencode

from iptv_api.config import Settings
from iptv_api.services.mediamtx import HttpRequestTransport, HttpResponse, UrlLibTransport


MAX_RECORDING_RETENTION = timedelta(hours=12)


class RecorderError(RuntimeError):
    pass


class RecorderConnectionError(RecorderError):
    pass


class RecorderResponseError(RecorderError):
    pass


class RecorderSchemaError(RecorderError):
    pass


@dataclass(frozen=True)
class RecordingTimespan:
    start: datetime
    end: datetime

    def __post_init__(self) -> None:
        object.__setattr__(self, "start", _utc(self.start))
        object.__setattr__(self, "end", _utc(self.end))


@dataclass(frozen=True)
class PlaybackBlock:
    start: datetime
    duration_seconds: float
    url: str

    def __post_init__(self) -> None:
        object.__setattr__(self, "start", _utc(self.start))


def _utc(value: datetime) -> datetime:
    if not isinstance(value, datetime) or value.tzinfo is None or value.utcoffset() is None:
        raise RecorderSchemaError("时间必须包含时区")
    return value.astimezone(UTC)


def _rfc3339(value: datetime) -> str:
    return _utc(value).isoformat().replace("+00:00", "Z")


def _path_name(path: str) -> str:
    if not isinstance(path, str):
        raise RecorderSchemaError("录像路径无效")
    name = path.strip().lstrip("/")
    if not name:
        raise RecorderSchemaError("录像路径无效")
    return name


def _encoded_path(path: str) -> str:
    return quote(_path_name(path), safe="")


class _RecorderHttpClient:
    def __init__(
        self, base_url: str, transport: HttpRequestTransport | None = None
    ) -> None:
        self._base_url = base_url.rstrip("/")
        self._transport = transport or UrlLibTransport()

    def _request(
        self, method: str, path: str, body: Mapping[str, Any] | None = None
    ) -> HttpResponse:
        encoded_body = (
            json.dumps(dict(body), separators=(",", ":")).encode("utf-8")
            if body is not None
            else None
        )
        try:
            response = self._transport.request(
                method, f"{self._base_url}{path}", encoded_body
            )
        except RecorderError:
            raise
        except Exception as exc:
            raise RecorderConnectionError() from exc
        if not isinstance(response, HttpResponse) or not isinstance(response.status_code, int):
            raise RecorderSchemaError()
        return response

    @staticmethod
    def _object(response: HttpResponse) -> Mapping[str, Any]:
        if response.status_code != 200:
            raise RecorderResponseError()
        try:
            payload = response.json()
        except Exception as exc:
            raise RecorderSchemaError() from exc
        if not isinstance(payload, dict):
            raise RecorderSchemaError()
        return payload


class RecorderControlClient(_RecorderHttpClient):
    def __init__(
        self,
        base_url: str | None = None,
        transport: HttpRequestTransport | None = None,
    ) -> None:
        configured = (base_url or Settings().recorder_mediamtx_api_url).rstrip("/")
        super().__init__(configured if configured.endswith("/v3") else f"{configured}/v3", transport)

    def list_path_configs(self) -> list[dict[str, Any]]:
        items: list[dict[str, Any]] = []
        page = 0
        while True:
            suffix = "/config/paths/list" if page == 0 else f"/config/paths/list?page={page}"
            payload = self._object(self._request("GET", suffix))
            page_items = payload.get("items")
            page_count = payload.get("pageCount", 1)
            if (
                not isinstance(page_items, list)
                or not all(isinstance(item, dict) for item in page_items)
                or not isinstance(page_count, int)
                or isinstance(page_count, bool)
                or page_count < 0
            ):
                raise RecorderSchemaError()
            items.extend(page_items)
            if page_count == 0 or page + 1 >= page_count:
                return items
            page += 1

    def add_path(self, name: str, config: Mapping[str, Any]) -> None:
        self._write_path("add", name, config)

    def replace_path(self, name: str, config: Mapping[str, Any]) -> None:
        self._write_path("replace", name, config)

    def delete_path(self, name: str) -> bool:
        response = self._request("DELETE", f"/config/paths/delete/{_encoded_path(name)}")
        if response.status_code == 404:
            return False
        if response.status_code != 200:
            raise RecorderResponseError()
        return True

    def _write_path(self, action: str, name: str, config: Mapping[str, Any]) -> None:
        if not isinstance(config, Mapping):
            raise RecorderSchemaError("录像路径配置无效")
        response = self._request(
            "POST", f"/config/paths/{action}/{_encoded_path(name)}", config
        )
        if response.status_code != 200:
            raise RecorderResponseError()


class RecorderPlaybackClient(_RecorderHttpClient):
    def __init__(
        self,
        base_url: str | None = None,
        transport: HttpRequestTransport | None = None,
    ) -> None:
        super().__init__(base_url or Settings().recorder_playback_url, transport)

    def list_timespans(
        self,
        path: str,
        start: datetime | None = None,
        end: datetime | None = None,
    ) -> list[RecordingTimespan]:
        params: list[tuple[str, str]] = [("path", _path_name(path))]
        if start is not None:
            params.append(("start", _rfc3339(start)))
        if end is not None:
            params.append(("end", _rfc3339(end)))
        response = self._request("GET", f"/list?{urlencode(params)}")
        if response.status_code == 404:
            return []
        if response.status_code != 200:
            raise RecorderResponseError()
        try:
            payload = response.json()
        except Exception as exc:
            raise RecorderSchemaError() from exc
        if not isinstance(payload, list):
            raise RecorderSchemaError()
        result: list[RecordingTimespan] = []
        for item in payload:
            if not isinstance(item, dict) or set(item).difference({"start", "duration", "url"}):
                raise RecorderSchemaError()
            timestamp = item.get("start")
            duration = item.get("duration")
            if not isinstance(timestamp, str) or not isinstance(duration, (int, float)) or isinstance(duration, bool):
                raise RecorderSchemaError()
            if not math.isfinite(duration):
                raise RecorderSchemaError()
            try:
                interval_start = _utc(datetime.fromisoformat(timestamp.replace("Z", "+00:00")))
            except (TypeError, ValueError, RecorderSchemaError) as exc:
                raise RecorderSchemaError() from exc
            if duration > 0:
                result.append(
                    RecordingTimespan(
                        interval_start, interval_start + timedelta(seconds=duration)
                    )
                )
        return result


class RecordingManagerClient(_RecorderHttpClient):
    def __init__(
        self,
        base_url: str | None = None,
        transport: HttpRequestTransport | None = None,
    ) -> None:
        super().__init__(base_url or Settings().recording_manager_url, transport)

    def storage(self) -> dict[str, Any]:
        payload = self._object(self._request("GET", "/internal/v1/storage"))
        self._require_storage(payload)
        return dict(payload)

    def channels(self) -> dict[str, Any]:
        payload = self._object(self._request("GET", "/internal/v1/channels"))
        channels = payload.get("channels")
        if (
            set(payload) != {"channels"}
            or not isinstance(channels, list)
            or not all(
                isinstance(item, dict)
                and set(item) == {"path", "last_write"}
                and isinstance(item["path"], str)
                and isinstance(item["last_write"], str)
                for item in channels
            )
        ):
            raise RecorderSchemaError()
        return dict(payload)

    def cleanup(
        self,
        *,
        channel_paths: list[str] | None = None,
        cutoff: datetime | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {}
        if channel_paths is not None:
            if not all(isinstance(item, str) for item in channel_paths):
                raise RecorderSchemaError()
            payload["channel_paths"] = channel_paths
        if cutoff is not None:
            payload["cutoff"] = _rfc3339(cutoff)
        response = self._object(self._request("POST", "/internal/v1/cleanup", payload))
        return self._cleanup_result(response)

    def emergency_cleanup(self, *, target_free_bytes: int) -> dict[str, Any]:
        if (
            not isinstance(target_free_bytes, int)
            or isinstance(target_free_bytes, bool)
            or target_free_bytes <= 0
        ):
            raise RecorderSchemaError("目标可用空间无效")
        response = self._object(
            self._request(
                "POST",
                "/internal/v1/emergency-cleanup",
                {"target_free_bytes": target_free_bytes},
            )
        )
        return self._cleanup_result(response)

    @staticmethod
    def _cleanup_result(response: Mapping[str, Any]) -> dict[str, Any]:
        deleted = response.get("deleted_paths")
        skipped = response.get("skipped_active_paths")
        reclaimed = response.get("reclaimed_bytes")
        if (
            set(response) != {"deleted_paths", "skipped_active_paths", "reclaimed_bytes"}
            or not isinstance(deleted, list)
            or not all(isinstance(item, str) for item in deleted)
            or not isinstance(skipped, list)
            or not all(isinstance(item, str) for item in skipped)
            or not isinstance(reclaimed, int)
            or isinstance(reclaimed, bool)
            or reclaimed < 0
        ):
            raise RecorderSchemaError()
        return dict(response)

    @staticmethod
    def _require_storage(payload: Mapping[str, Any]) -> None:
        required = {
            "state",
            "total_bytes",
            "used_bytes",
            "free_bytes",
            "pause_threshold_bytes",
        }
        if set(payload) != required or not isinstance(payload.get("state"), str):
            raise RecorderSchemaError()
        for name in required - {"state"}:
            value = payload[name]
            if value is not None and (
                not isinstance(value, int) or isinstance(value, bool) or value < 0
            ):
                raise RecorderSchemaError()


def merge_timespans(timespans: Iterable[RecordingTimespan]) -> list[RecordingTimespan]:
    valid = sorted(
        (item for item in timespans if item.end > item.start),
        key=lambda item: (item.start, item.end),
    )
    merged: list[RecordingTimespan] = []
    jitter = timedelta(seconds=1)
    for item in valid:
        if not merged or item.start > merged[-1].end + jitter:
            merged.append(item)
            continue
        previous = merged[-1]
        merged[-1] = RecordingTimespan(previous.start, max(previous.end, item.end))
    return merged


def recording_gaps(
    timespans: Iterable[RecordingTimespan], start: datetime, end: datetime
) -> list[RecordingTimespan]:
    window_start = _utc(start)
    window_end = _utc(end)
    if window_end <= window_start:
        return []
    cursor = window_start
    gaps: list[RecordingTimespan] = []
    for item in merge_timespans(timespans):
        if item.end <= cursor or item.start >= window_end:
            continue
        if item.start > cursor:
            gaps.append(RecordingTimespan(cursor, min(item.start, window_end)))
        cursor = max(cursor, item.end)
        if cursor >= window_end:
            return gaps
    if cursor < window_end:
        gaps.append(RecordingTimespan(cursor, window_end))
    return gaps


def build_playback_blocks(
    path: str,
    start: datetime,
    timespans: Iterable[RecordingTimespan],
    *,
    now: datetime,
    retention: timedelta = timedelta(hours=12),
) -> list[PlaybackBlock]:
    if retention <= timedelta(0):
        raise RecorderSchemaError("录像保留窗口无效")
    window_end = _utc(now)
    window_start = window_end - min(retention, MAX_RECORDING_RETENTION)
    requested = max(_utc(start), window_start)
    if requested >= window_end:
        return []
    intervals = [
        RecordingTimespan(max(item.start, window_start), min(item.end, window_end))
        for item in merge_timespans(timespans)
        if item.end > window_start and item.start < window_end
    ]
    first_index = next(
        (
            index
            for index, item in enumerate(intervals)
            if item.start <= requested < item.end
        ),
        None,
    )
    if first_index is None:
        return []
    blocks: list[PlaybackBlock] = []
    for index, interval in enumerate(intervals[first_index:], start=first_index):
        block_start = requested if index == first_index else interval.start
        while block_start < interval.end:
            duration = min(1800.0, (interval.end - block_start).total_seconds())
            duration_text = format(duration, "g")
            url = f"/playback/get?{urlencode([('path', _path_name(path)), ('start', _rfc3339(block_start)), ('duration', duration_text), ('format', 'mp4')])}"
            blocks.append(PlaybackBlock(block_start, duration, url))
            block_start += timedelta(seconds=duration)
    return blocks
