import json
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest

from iptv_api.services.mediamtx import HttpResponse
from iptv_api.services.recordings import (
    PlaybackBlock,
    RecorderConnectionError,
    RecorderControlClient,
    RecorderPlaybackClient,
    RecorderSchemaError,
    RecordingManagerClient,
    RecordingTimespan,
    build_playback_blocks,
    merge_timespans,
    recording_gaps,
)


def utc(value: str) -> datetime:
    return datetime.fromisoformat(value.replace("Z", "+00:00")).astimezone(UTC)


@dataclass
class FakeRequestTransport:
    responses: dict[tuple[str, str], HttpResponse]
    requests: list[tuple[str, str, object | None]] = field(default_factory=list)

    def request(self, method: str, url: str, body: bytes | None = None) -> HttpResponse:
        payload = json.loads(body) if body is not None else None
        self.requests.append((method, url, payload))
        return self.responses[(method, url)]


def test_recorder_control_uses_v117_config_paths_and_encodes_names() -> None:
    base_url = "http://recorder-mediamtx:9997/v3"
    name = "live/cctv1"
    payload = {
        "source": "rtsp://mediamtx:8554/live/cctv1",
        "sourceProtocol": "tcp",
    }
    transport = FakeRequestTransport(
        {
            ("GET", f"{base_url}/config/paths/list"): HttpResponse(
                200, b'{"itemCount":1,"pageCount":1,"items":[{"name":"live/cctv1"}]}'
            ),
            ("POST", f"{base_url}/config/paths/add/live%2Fcctv1"): HttpResponse(200, b"{}"),
            ("POST", f"{base_url}/config/paths/replace/live%2Fcctv1"): HttpResponse(200, b"{}"),
            ("DELETE", f"{base_url}/config/paths/delete/live%2Fcctv1"): HttpResponse(200, b"{}"),
        }
    )
    client = RecorderControlClient(base_url=f"{base_url}/", transport=transport)

    assert client.list_path_configs() == [{"name": "live/cctv1"}]
    client.add_path(name, payload)
    client.replace_path(name, payload)
    assert client.delete_path(name) is True
    assert transport.requests == [
        ("GET", f"{base_url}/config/paths/list", None),
        ("POST", f"{base_url}/config/paths/add/live%2Fcctv1", payload),
        ("POST", f"{base_url}/config/paths/replace/live%2Fcctv1", payload),
        ("DELETE", f"{base_url}/config/paths/delete/live%2Fcctv1", None),
    ]


def test_recorder_control_collects_config_pages_and_treats_missing_delete_as_absent() -> None:
    base_url = "http://recorder-mediamtx:9997/v3"
    transport = FakeRequestTransport(
        {
            ("GET", f"{base_url}/config/paths/list"): HttpResponse(
                200, b'{"itemCount":2,"pageCount":2,"items":[{"name":"one"}]}'
            ),
            ("GET", f"{base_url}/config/paths/list?page=1"): HttpResponse(
                200, b'{"itemCount":2,"pageCount":2,"items":[{"name":"two"}]}'
            ),
            ("DELETE", f"{base_url}/config/paths/delete/missing"): HttpResponse(404, b"{}"),
        }
    )
    client = RecorderControlClient(base_url=base_url, transport=transport)

    assert client.list_path_configs() == [{"name": "one"}, {"name": "two"}]
    assert client.delete_path("missing") is False


def test_recorder_clients_reject_bad_schemas_and_wrap_transport_errors() -> None:
    class FailingTransport:
        def request(self, method: str, url: str, body: bytes | None = None) -> HttpResponse:
            raise OSError("offline")

    with pytest.raises(RecorderConnectionError):
        RecorderControlClient(transport=FailingTransport()).list_path_configs()

    malformed = FakeRequestTransport(
        {
            ("GET", "http://recorder-mediamtx:9996/list?path=live%2Fcctv1"): HttpResponse(
                200, b'{"items":[]}'
            )
        }
    )
    with pytest.raises(RecorderSchemaError):
        RecorderPlaybackClient(transport=malformed).list_timespans("live/cctv1")


def test_recorder_playback_normalizes_offset_timespans_and_missing_paths() -> None:
    base_url = "http://recorder-mediamtx:9996"
    transport = FakeRequestTransport(
        {
            (
                "GET",
                f"{base_url}/list?path=live%2Fcctv1&start=2026-08-24T00%3A00%3A00Z&end=2026-08-24T01%3A00%3A00Z",
            ): HttpResponse(
                200,
                b'[{"start":"2026-08-24T08:00:00+08:00","duration":60.5}]',
            ),
            ("GET", f"{base_url}/list?path=missing"): HttpResponse(404, b"{}"),
        }
    )
    client = RecorderPlaybackClient(base_url=base_url, transport=transport)

    assert client.list_timespans(
        "live/cctv1", utc("2026-08-24T00:00:00Z"), utc("2026-08-24T01:00:00Z")
    ) == [RecordingTimespan(utc("2026-08-24T00:00:00Z"), utc("2026-08-24T00:01:00.500000Z"))]
    assert client.list_timespans("missing") == []


def test_recording_manager_uses_internal_routes_and_strict_payloads() -> None:
    base_url = "http://recording-manager:8010"
    transport = FakeRequestTransport(
        {
            ("GET", f"{base_url}/internal/v1/storage"): HttpResponse(
                200,
                b'{"state":"normal","total_bytes":100,"used_bytes":20,"free_bytes":80,"pause_threshold_bytes":50}',
            ),
            ("GET", f"{base_url}/internal/v1/channels"): HttpResponse(
                200, b'{"channels":[{"path":"live/cctv1","last_write":"2026-08-24T00:00:00Z"}]}'
            ),
            ("POST", f"{base_url}/internal/v1/cleanup"): HttpResponse(
                200, b'{"deleted_paths":["live/cctv1/old.mp4"],"skipped_active_paths":[],"reclaimed_bytes":123}'
            ),
            ("POST", f"{base_url}/internal/v1/emergency-cleanup"): HttpResponse(
                200, b'{"deleted_paths":["live/cctv1/old.mp4"],"skipped_active_paths":[],"reclaimed_bytes":123}'
            ),
        }
    )
    client = RecordingManagerClient(base_url=base_url, transport=transport)

    assert client.storage()["free_bytes"] == 80
    assert client.channels()["channels"][0]["path"] == "live/cctv1"
    assert client.cleanup(
        channel_paths=["live/cctv1"], cutoff=utc("2026-08-24T08:00:00+08:00")
    )["reclaimed_bytes"] == 123
    assert transport.requests[-1] == (
        "POST",
        f"{base_url}/internal/v1/cleanup",
        {"channel_paths": ["live/cctv1"], "cutoff": "2026-08-24T00:00:00Z"},
    )
    assert client.emergency_cleanup(target_free_bytes=50)["reclaimed_bytes"] == 123
    assert transport.requests[-1] == (
        "POST",
        f"{base_url}/internal/v1/emergency-cleanup",
        {"target_free_bytes": 50},
    )
    for invalid_target in (0, -1, True, 1.5):
        with pytest.raises(RecorderSchemaError):
            client.emergency_cleanup(target_free_bytes=invalid_target)


def test_merge_timespans_discards_invalid_values_and_tolerates_one_second_jitter() -> None:
    merged = merge_timespans(
        [
            RecordingTimespan(utc("2026-08-24T00:00:00Z"), utc("2026-08-24T00:01:00Z")),
            RecordingTimespan(utc("2026-08-24T00:01:01Z"), utc("2026-08-24T00:02:00Z")),
            RecordingTimespan(utc("2026-08-24T00:02:00Z"), utc("2026-08-24T00:02:00Z")),
        ]
    )

    assert merged == [
        RecordingTimespan(utc("2026-08-24T00:00:00Z"), utc("2026-08-24T00:02:00Z"))
    ]


def test_recording_gaps_clamps_to_query_window_without_bridging_a_real_gap() -> None:
    gaps = recording_gaps(
        [
            RecordingTimespan(utc("2026-08-23T23:59:00Z"), utc("2026-08-24T00:10:00Z")),
            RecordingTimespan(utc("2026-08-24T00:15:00Z"), utc("2026-08-24T00:25:00Z")),
        ],
        utc("2026-08-24T00:00:00Z"),
        utc("2026-08-24T00:20:00Z"),
    )

    assert gaps == [
        RecordingTimespan(utc("2026-08-24T00:10:00Z"), utc("2026-08-24T00:15:00Z"))
    ]


def test_build_playback_blocks_clamps_retention_and_splits_only_continuous_intervals() -> None:
    now = utc("2026-08-24T12:00:00Z")
    blocks = build_playback_blocks(
        "live/cctv1",
        utc("2026-08-23T23:55:00Z"),
        [
            RecordingTimespan(utc("2026-08-23T23:00:00Z"), utc("2026-08-24T00:45:00Z")),
            RecordingTimespan(utc("2026-08-24T00:50:00Z"), utc("2026-08-24T01:25:00Z")),
        ],
        now=now,
    )

    assert blocks == [
        PlaybackBlock(
            utc("2026-08-24T00:00:00Z"),
            1800,
            "/playback/get?path=live%2Fcctv1&start=2026-08-24T00%3A00%3A00Z&duration=1800&format=mp4",
        ),
        PlaybackBlock(
            utc("2026-08-24T00:30:00Z"),
            900,
            "/playback/get?path=live%2Fcctv1&start=2026-08-24T00%3A30%3A00Z&duration=900&format=mp4",
        ),
        PlaybackBlock(
            utc("2026-08-24T00:50:00Z"),
            1800,
            "/playback/get?path=live%2Fcctv1&start=2026-08-24T00%3A50%3A00Z&duration=1800&format=mp4",
        ),
        PlaybackBlock(
            utc("2026-08-24T01:20:00Z"),
            300,
            "/playback/get?path=live%2Fcctv1&start=2026-08-24T01%3A20%3A00Z&duration=300&format=mp4",
        ),
    ]
    assert all(block.duration_seconds <= 1800 for block in blocks)
    assert all(block.url.startswith("/playback/get?") for block in blocks)


def test_build_playback_blocks_returns_nothing_when_request_starts_in_a_gap() -> None:
    blocks = build_playback_blocks(
        "live/cctv1",
        utc("2026-08-24T00:12:00Z"),
        [
            RecordingTimespan(utc("2026-08-24T00:00:00Z"), utc("2026-08-24T00:10:00Z")),
            RecordingTimespan(utc("2026-08-24T00:15:00Z"), utc("2026-08-24T00:20:00Z")),
        ],
        now=utc("2026-08-24T01:00:00Z"),
    )

    assert blocks == []


def test_build_playback_blocks_never_expands_retention_beyond_twelve_hours() -> None:
    now = utc("2026-08-24T12:00:00Z")
    blocks = build_playback_blocks(
        "live/cctv1",
        utc("2026-08-23T23:00:00Z"),
        [
            RecordingTimespan(
                utc("2026-08-23T22:00:00Z"), utc("2026-08-24T01:00:00Z")
            )
        ],
        now=now,
        retention=timedelta(hours=24),
    )

    assert blocks[0].start == utc("2026-08-24T00:00:00Z")


def test_build_playback_blocks_rejects_caller_controlled_playback_base_path() -> None:
    with pytest.raises(TypeError):
        build_playback_blocks(
            "live/cctv1",
            utc("2026-08-24T00:00:00Z"),
            [
                RecordingTimespan(
                    utc("2026-08-24T00:00:00Z"), utc("2026-08-24T00:01:00Z")
                )
            ],
            now=utc("2026-08-24T01:00:00Z"),
            playback_base_path="http://recorder-mediamtx:9996/get",
        )


@pytest.mark.parametrize(
    ("path", "body", "method", "http_method"),
    [
        (
            "/internal/v1/channels",
            b'{"channels":[],"unexpected":true}',
            "channels",
            "GET",
        ),
        (
            "/internal/v1/channels",
            b'{"channels":[{"path":"live/cctv1","last_write":"2026-08-24T00:00:00Z","unexpected":true}]}',
            "channels",
            "GET",
        ),
        (
            "/internal/v1/cleanup",
            b'{"deleted_paths":[],"skipped_active_paths":[],"reclaimed_bytes":0,"unexpected":true}',
            "cleanup",
            "POST",
        ),
    ],
)
def test_recording_manager_rejects_extra_response_fields(
    path: str, body: bytes, method: str, http_method: str
) -> None:
    base_url = "http://recording-manager:8010"
    transport = FakeRequestTransport(
        {(http_method, f"{base_url}{path}"): HttpResponse(200, body)}
    )
    client = RecordingManagerClient(base_url=base_url, transport=transport)

    with pytest.raises(RecorderSchemaError):
        if method == "channels":
            client.channels()
        else:
            client.cleanup()
