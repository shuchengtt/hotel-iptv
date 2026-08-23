import argparse
import concurrent.futures
import ipaddress
import json
import math
import os
import statistics
import sys
import time
from uuid import UUID
from dataclasses import asdict, dataclass
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any, Callable
from urllib.error import HTTPError
from urllib.parse import urlencode, urljoin, urlsplit
from urllib.request import Request, urlopen


DEFAULT_DURATION_SECONDS = 30 * 60
MAX_SESSIONS = 20
MAX_DURATION_SECONDS = 30 * 60
READ_CHUNK_BYTES = 64 * 1024


@dataclass(frozen=True)
class BlockResult:
    bytes_received: int
    expected_bytes: int | None
    startup_latency_ms: float
    elapsed_seconds: float
    disconnects: int


def validate_local_api_base(api_base_url: str) -> str:
    if not isinstance(api_base_url, str):
        raise ValueError("API base URL must include an http(s) local host")
    parsed = urlsplit(api_base_url)
    if (
        any(ord(character) < 32 or character in {'"', "'"} for character in api_base_url)
        or parsed.scheme not in {"http", "https"}
        or not parsed.hostname
        or parsed.username is not None
        or parsed.password is not None
        or parsed.path not in {"", "/"}
        or parsed.query
        or parsed.fragment
    ):
        raise ValueError("API base URL must include an http(s) local host")
    try:
        parsed.port
    except ValueError as exc:
        raise ValueError("API base URL has an invalid port") from exc
    hostname = parsed.hostname.lower()
    if hostname == "localhost":
        return api_base_url.rstrip("/")
    try:
        address = ipaddress.ip_address(hostname)
    except ValueError as exc:
        raise ValueError("API base URL must use localhost, loopback, or a private LAN address") from exc
    if not (address.is_loopback or address.is_private or address.is_link_local):
        raise ValueError("API base URL must use localhost, loopback, or a private LAN address")
    return api_base_url.rstrip("/")


def validate_uuid(value: str) -> str:
    try:
        return str(UUID(value))
    except (AttributeError, TypeError, ValueError) as exc:
        raise ValueError("identifier must be a UUID") from exc


def validate_terminal_token(value: str | None) -> str:
    if not isinstance(value, str) or not value or len(value) > 512:
        raise ValueError("IPTV_LOAD_TERMINAL_TOKEN must be non-empty and at most 512 characters")
    return value


def resolve_playback_url(api_base_url: str, playback_url: object) -> str:
    base = validate_local_api_base(api_base_url)
    if not isinstance(playback_url, str) or not playback_url.startswith("/playback/get?"):
        raise ValueError("manifest playback URL must be a relative /playback/get URL")
    parsed = urlsplit(playback_url)
    if parsed.scheme or parsed.netloc:
        raise ValueError("manifest playback URL must not contain a host")
    return urljoin(f"{base}/", playback_url.lstrip("/"))


def consume_block(
    url: str,
    *,
    headers: dict[str, str],
    timeout: int = 120,
    deadline: float | None = None,
    max_read_timeout_seconds: float = 5.0,
    open_url: Callable[..., Any] = urlopen,
    clock: Callable[[], float] = time.monotonic,
    set_read_timeout: Callable[[Any, float], None] | None = None,
) -> BlockResult:
    started = clock()
    request = Request(url, headers=headers)
    bytes_received = 0
    first_byte_at: float | None = None
    expected_bytes: int | None = None
    with open_url(request, timeout=timeout) as response:
        content_length = response.headers.get("Content-Length")
        if content_length and content_length.isdigit():
            expected_bytes = int(content_length)
        while True:
            if deadline is not None:
                remaining = deadline - clock()
                if remaining <= 0:
                    raise TimeoutError("session deadline expired during playback read")
                configure_timeout = set_read_timeout or set_response_read_timeout
                configure_timeout(response, min(max_read_timeout_seconds, remaining))
            chunk = response.read(READ_CHUNK_BYTES)
            if not chunk:
                break
            if first_byte_at is None:
                first_byte_at = clock()
            bytes_received += len(chunk)
    finished = clock()
    if first_byte_at is None:
        raise RuntimeError("playback response contained no media bytes")
    disconnects = int(expected_bytes is not None and bytes_received < expected_bytes)
    return BlockResult(
        bytes_received=bytes_received,
        expected_bytes=expected_bytes,
        startup_latency_ms=(first_byte_at - started) * 1000,
        elapsed_seconds=finished - started,
        disconnects=disconnects,
    )


def set_response_read_timeout(response: Any, timeout: float) -> None:
    socket = getattr(getattr(getattr(response, "fp", None), "raw", None), "_sock", None)
    if socket is not None and hasattr(socket, "settimeout"):
        socket.settimeout(timeout)


def fetch_json(url: str, *, headers: dict[str, str], timeout: int) -> dict[str, Any]:
    request = Request(url, headers=headers)
    with urlopen(request, timeout=timeout) as response:
        payload = json.load(response)
    if not isinstance(payload, dict):
        raise RuntimeError("API response must be a JSON object")
    return payload


def manifest_url(api_base_url: str, channel_id: str, start: datetime) -> str:
    timestamp = start.astimezone(UTC).isoformat().replace("+00:00", "Z")
    query = urlencode({"start": timestamp})
    return f"{validate_local_api_base(api_base_url)}/api/v1/terminal/channels/{channel_id}/catchup/manifest?{query}"


def run_session(
    *,
    api_base_url: str,
    channel_id: str,
    headers: dict[str, str],
    duration_seconds: int,
    start_offset_seconds: int,
    request_timeout_seconds: int,
    clock: Callable[[], float] = time.monotonic,
) -> dict[str, Any]:
    started = clock()
    deadline = started + duration_seconds
    totals = {"bytes_received": 0, "failures": 0, "disconnects": 0, "startup_latency_ms": []}
    attempts = 0
    error: str | None = None
    while clock() < deadline:
        attempts += 1
        try:
            remaining = deadline - clock()
            if remaining <= 0:
                break
            payload = fetch_json(
                manifest_url(
                    api_base_url,
                    channel_id,
                    datetime.now(UTC) - timedelta(seconds=start_offset_seconds),
                ),
                headers=headers,
                timeout=max(1, min(request_timeout_seconds, math.ceil(remaining))),
            )
            blocks = payload.get("blocks")
            if not isinstance(blocks, list) or not blocks:
                raise RuntimeError("manifest did not return playback blocks")
            for block in blocks:
                if clock() >= deadline:
                    break
                if not isinstance(block, dict):
                    raise RuntimeError("manifest block must be an object")
                result = consume_block(
                    resolve_playback_url(api_base_url, block.get("url")),
                    headers=headers,
                    timeout=max(1, min(request_timeout_seconds, math.ceil(deadline - clock()))),
                    deadline=deadline,
                    max_read_timeout_seconds=min(5.0, request_timeout_seconds),
                    clock=clock,
                )
                totals["bytes_received"] += result.bytes_received
                totals["disconnects"] += result.disconnects
                totals["startup_latency_ms"].append(result.startup_latency_ms)
        except (HTTPError, OSError, RuntimeError, ValueError) as exc:
            totals["failures"] += 1
            error = str(exc)
            break
    elapsed = max(0.0, clock() - started)
    return {
        "bytes_received": totals["bytes_received"],
        "failures": totals["failures"],
        "disconnects": totals["disconnects"],
        "startup_latency_ms": totals["startup_latency_ms"],
        "elapsed_seconds": elapsed,
        "attempts": attempts,
        "error": error,
    }


def percentile(values: list[float], fraction: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    if len(ordered) == 1:
        return ordered[0]
    position = (len(ordered) - 1) * fraction
    lower = math.floor(position)
    upper = math.ceil(position)
    if lower == upper:
        return ordered[lower]
    return ordered[lower] + (ordered[upper] - ordered[lower]) * (position - lower)


def summarize_sessions(
    sessions: list[dict[str, Any]], *, requested_sessions: int, duration_seconds: int,
    wall_clock_seconds: float,
) -> dict[str, Any]:
    bytes_received = sum(int(item["bytes_received"]) for item in sessions)
    failures = sum(int(item["failures"]) for item in sessions)
    disconnects = sum(int(item["disconnects"]) for item in sessions)
    elapsed = sum(float(item["elapsed_seconds"]) for item in sessions)
    startup = [
        float(value)
        for item in sessions
        for value in item.get("startup_latency_ms", [])
        if isinstance(value, (int, float))
    ]
    successful = sum(
        1 for item in sessions if item["bytes_received"] > 0 and item["failures"] == 0
    )
    return {
        "requested_sessions": requested_sessions,
        "completed_sessions": len(sessions),
        "successful_sessions": successful,
        "duration_seconds": duration_seconds,
        "bytes_received": bytes_received,
        "response_failures": failures,
        "disconnects": disconnects,
        "overall_wall_clock_seconds": wall_clock_seconds,
        "sustained_throughput_bytes_per_second": bytes_received / wall_clock_seconds if wall_clock_seconds else 0.0,
        "per_session_throughput_bytes_per_second": bytes_received / elapsed if elapsed else 0.0,
        "startup_latency_ms": {
            "count": len(startup),
            "min": min(startup) if startup else None,
            "p50": percentile(startup, 0.5),
            "p95": percentile(startup, 0.95),
            "max": max(startup) if startup else None,
            "mean": statistics.fmean(startup) if startup else None,
        },
    }


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Bounded local catch-up MP4 streaming load client")
    parser.add_argument("--api-base-url", default=os.environ.get("IPTV_API_BASE_URL"))
    parser.add_argument("--device-id", default=os.environ.get("IPTV_LOAD_DEVICE_ID"))
    parser.add_argument("--terminal-token", default=os.environ.get("IPTV_LOAD_TERMINAL_TOKEN"))
    parser.add_argument("--channel-id", required=True)
    parser.add_argument("--sessions", type=int, default=MAX_SESSIONS)
    parser.add_argument("--duration-seconds", type=int, default=DEFAULT_DURATION_SECONDS)
    parser.add_argument("--start-offset-seconds", type=int, default=120)
    parser.add_argument("--request-timeout-seconds", type=int, default=120)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if not 1 <= args.sessions <= MAX_SESSIONS:
        parser.error(f"--sessions must be between 1 and {MAX_SESSIONS}")
    if not 1 <= args.duration_seconds <= MAX_DURATION_SECONDS:
        parser.error(f"--duration-seconds must be between 1 and {MAX_DURATION_SECONDS}")
    if not 61 <= args.start_offset_seconds <= 12 * 60 * 60:
        parser.error("--start-offset-seconds must be between 61 and 43200")
    if not 5 <= args.request_timeout_seconds <= 60 * 60:
        parser.error("--request-timeout-seconds must be between 5 and 3600")
    try:
        args.api_base_url = validate_local_api_base(args.api_base_url)
        args.device_id = validate_uuid(args.device_id)
        args.channel_id = validate_uuid(args.channel_id)
        args.terminal_token = validate_terminal_token(args.terminal_token)
    except ValueError as exc:
        parser.error(str(exc))
    return args


def main() -> int:
    args = parse_args()
    headers = {
        "Authorization": f"Bearer {args.terminal_token}",
        "X-Device-Id": args.device_id,
    }
    wall_clock_started = time.monotonic()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.sessions) as executor:
        futures = [
            executor.submit(
                run_session,
                api_base_url=args.api_base_url,
                channel_id=args.channel_id,
                headers=headers,
                duration_seconds=args.duration_seconds,
                start_offset_seconds=args.start_offset_seconds,
                request_timeout_seconds=args.request_timeout_seconds,
            )
            for _ in range(args.sessions)
        ]
        session_results = [future.result() for future in futures]
    summary = summarize_sessions(
        session_results,
        requested_sessions=args.sessions,
        duration_seconds=args.duration_seconds,
        wall_clock_seconds=max(0.0, time.monotonic() - wall_clock_started),
    )
    summary["acceptance_met"] = (
        summary["successful_sessions"] == args.sessions
        and summary["response_failures"] == 0
        and summary["disconnects"] == 0
        and summary["bytes_received"] > 0
    )
    summary["sessions"] = session_results
    rendered = json.dumps(summary, ensure_ascii=False, indent=2)
    print(rendered)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered + "\n", encoding="utf-8")
    return 0 if summary["acceptance_met"] else 1


if __name__ == "__main__":
    sys.exit(main())
