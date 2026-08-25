#!/usr/bin/env python3
"""Concurrent HLS load client used by the local IPTV acceptance scripts."""

import argparse
import concurrent.futures
import json
import re
import signal
import statistics
import threading
import time
import uuid
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import List, Optional
from urllib.error import HTTPError, URLError
from urllib.parse import urljoin, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


@dataclass
class Playlist:
    variants: List[str]
    renditions: List[str]
    segments: List[str]


@dataclass
class SessionAssignment:
    session_id: str
    url: str


@dataclass
class SessionResult:
    session_id: str
    url: str
    completed_segments: int = 0
    media_bytes: int = 0
    startup_ms: Optional[float] = None
    http_errors: int = 0
    reconnects: int = 0
    cancelled: bool = False
    success: bool = False
    error: str = ""


class OriginError(RuntimeError):
    pass


def _origin(url):
    parsed = urlsplit(url)
    default_port = 443 if parsed.scheme.lower() == "https" else 80
    return parsed.scheme.lower(), (parsed.hostname or "").lower(), parsed.port or default_port


class SameOriginRedirectHandler(HTTPRedirectHandler):
    def __init__(self, origin):
        super().__init__()
        self.origin = origin

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        target = urljoin(req.full_url, newurl)
        if _origin(target) != self.origin:
            raise OriginError("redirect left the configured HLS origin")
        return super().redirect_request(req, fp, code, msg, headers, target)


def _unique(items):
    return list(dict.fromkeys(items))


def parse_playlist(url, text):
    variants = []
    renditions = []
    segments = []
    next_uri_is_variant = False
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if line.startswith("#EXT-X-STREAM-INF"):
            next_uri_is_variant = True
            continue
        if line.startswith("#EXT-X-MEDIA:"):
            match = re.search(r'(?:^|[:,])URI=(?:"([^"]+)"|([^,]+))', line)
            if match:
                renditions.append(urljoin(url, match.group(1) or match.group(2)))
            continue
        if line.startswith("#EXT-X-MAP:"):
            match = re.search(r'(?:^|[:,])URI=(?:"([^"]+)"|([^,]+))', line)
            if match:
                segments.append(urljoin(url, match.group(1) or match.group(2)))
            continue
        if line.startswith("#"):
            continue
        resolved = urljoin(url, line)
        if next_uri_is_variant:
            variants.append(resolved)
            next_uri_is_variant = False
        else:
            segments.append(resolved)
    return Playlist(_unique(variants), _unique(renditions), _unique(segments))


def _fetch(url, opener, timeout_seconds=10):
    request = Request(url, headers={"User-Agent": "iptv-hls-load-test/1.0"})
    with opener.open(request, timeout=timeout_seconds) as response:
        return response.geturl(), response.read(), response.headers.get_content_charset()


def _wait(cancel_event, seconds):
    if cancel_event is None:
        time.sleep(seconds)
        return False
    return cancel_event.wait(seconds)


def run_session(
    assignment,
    duration_seconds,
    refresh_seconds=1.0,
    max_retries=3,
    stall_timeout_seconds=15.0,
    cancel_event=None,
):
    result = SessionResult(assignment.session_id, assignment.url)
    started = time.monotonic()
    deadline = started + max(0.0, duration_seconds)
    opener = build_opener(SameOriginRedirectHandler(_origin(assignment.url)))
    playlist_urls = [assignment.url]
    seen_segments = set()
    consecutive_errors = 0
    terminal_failure = False
    last_media_progress = None

    while time.monotonic() < deadline and not (cancel_event and cancel_event.is_set()):
        try:
            discovered_playlists = None
            for playlist_url in list(playlist_urls):
                if _origin(playlist_url) != _origin(assignment.url):
                    raise OriginError("media playlist left the configured HLS origin")
                effective_url, payload, charset = _fetch(playlist_url, opener)
                if _origin(effective_url) != _origin(assignment.url):
                    raise OriginError("response left the configured HLS origin")
                playlist = parse_playlist(
                    effective_url,
                    payload.decode(charset or "utf-8", errors="replace"),
                )
                if playlist.variants:
                    discovered_playlists = _unique(
                        [playlist.variants[0], *playlist.renditions]
                    )
                    break

                for segment_url in playlist.segments:
                    if segment_url in seen_segments:
                        continue
                    if _origin(segment_url) != _origin(assignment.url):
                        raise OriginError("media segment left the configured HLS origin")
                    _, segment, _ = _fetch(segment_url, opener)
                    seen_segments.add(segment_url)
                    result.completed_segments += 1
                    result.media_bytes += len(segment)
                    last_media_progress = time.monotonic()
                    if result.startup_ms is None:
                        result.startup_ms = round((time.monotonic() - started) * 1000, 2)
            if discovered_playlists is not None:
                playlist_urls = discovered_playlists
                continue
            consecutive_errors = 0
            if (
                last_media_progress is not None
                and time.monotonic() - last_media_progress >= stall_timeout_seconds
            ):
                result.error = "HLS playlist stopped advancing"
                terminal_failure = True
                break
        except (HTTPError, URLError, TimeoutError, OSError, OriginError) as exc:
            result.http_errors += 1
            consecutive_errors += 1
            result.error = str(exc)
            if consecutive_errors > max_retries:
                terminal_failure = True
                break
            result.reconnects += 1

        remaining = deadline - time.monotonic()
        if remaining <= 0 or _wait(cancel_event, min(refresh_seconds, remaining)):
            break

    result.cancelled = bool(cancel_event and cancel_event.is_set())
    result.success = (
        result.media_bytes > 0
        and not terminal_failure
        and not result.cancelled
    )
    if result.success:
        result.error = ""
    return result


def build_assignments(urls, session_count):
    if not urls:
        raise ValueError("at least one HLS URL is required")
    return [
        SessionAssignment(f"session-{index + 1:03d}-{uuid.uuid4().hex[:8]}", urls[index % len(urls)])
        for index in range(session_count)
    ]


def _percentile(values, percentile):
    if not values:
        return None
    ordered = sorted(values)
    rank = max(0, min(len(ordered) - 1, int((len(ordered) - 1) * percentile + 0.999999)))
    return round(ordered[rank], 2)


def build_report(results, elapsed_seconds, requested_sessions, requested_duration_seconds):
    startup = [item.startup_ms for item in results if item.startup_ms is not None]
    total_bytes = sum(item.media_bytes for item in results)
    return {
        "requested_sessions": requested_sessions,
        "requested_duration_seconds": requested_duration_seconds,
        "elapsed_seconds": round(elapsed_seconds, 2),
        "successful_sessions": sum(item.success for item in results),
        "failed_sessions": sum(not item.success for item in results),
        "cancelled_sessions": sum(item.cancelled for item in results),
        "startup_ms_p50": round(statistics.median(startup), 2) if startup else None,
        "startup_ms_p95": _percentile(startup, 0.95),
        "media_bytes": total_bytes,
        "completed_segments": sum(item.completed_segments for item in results),
        "http_errors": sum(item.http_errors for item in results),
        "reconnects": sum(item.reconnects for item in results),
        "throughput_mbps": round((total_bytes * 8) / max(elapsed_seconds, 0.001) / 1_000_000, 3),
        "sessions": [asdict(item) for item in results],
    }


def main():
    parser = argparse.ArgumentParser(description="Open concurrent real HLS media sessions.")
    parser.add_argument("--url", action="append", required=True, dest="urls")
    parser.add_argument("--sessions", type=int, default=100)
    parser.add_argument("--duration-seconds", type=float, default=1800)
    parser.add_argument("--refresh-seconds", type=float, default=1.0)
    parser.add_argument("--max-retries", type=int, default=3)
    parser.add_argument("--stall-timeout-seconds", type=float, default=15.0)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.sessions < 1 or args.duration_seconds <= 0:
        parser.error("sessions and duration must be positive")

    cancel_event = threading.Event()

    def stop(*_):
        cancel_event.set()

    signal.signal(signal.SIGINT, stop)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, stop)

    assignments = build_assignments(args.urls, args.sessions)
    started = time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.sessions) as executor:
        futures = [
            executor.submit(
                run_session,
                assignment,
                args.duration_seconds,
                args.refresh_seconds,
                args.max_retries,
                args.stall_timeout_seconds,
                cancel_event,
            )
            for assignment in assignments
        ]
        results = [future.result() for future in futures]
    report = build_report(results, time.monotonic() - started, args.sessions, args.duration_seconds)
    rendered = json.dumps(report, ensure_ascii=True, indent=2)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered + "\n", encoding="utf-8")
    print(rendered)
    return 0 if report["failed_sessions"] == 0 and report["media_bytes"] > 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
