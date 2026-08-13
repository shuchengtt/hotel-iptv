import argparse
import json
import os
import signal
import subprocess
import sys
import time
from urllib.request import urlopen
from uuid import uuid4


SESSIONS_URL = "http://mediamtx:9997/v3/rtspsessions/list"
CLEANUP_TIMEOUT_SECONDS = 15


def new_path_name() -> str:
    return f"loadtest/{uuid4()}"


def stream_url(path_name: str) -> str:
    return f"rtsp://mediamtx:8554/{path_name}"


def start(command: list[str]) -> subprocess.Popen:
    return subprocess.Popen(
        command,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        start_new_session=True,
    )


def stop(process: subprocess.Popen) -> None:
    if process.poll() is not None:
        return
    try:
        os.killpg(process.pid, signal.SIGTERM)
        process.wait(timeout=5)
    except (ProcessLookupError, subprocess.TimeoutExpired):
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        process.wait(timeout=5)


def sessions() -> list[dict]:
    result: list[dict] = []
    page = 0
    while True:
        url = SESSIONS_URL if page == 0 else f"{SESSIONS_URL}?page={page}"
        with urlopen(url, timeout=5) as response:
            payload = json.load(response)
        items = payload.get("items")
        page_count = payload.get("pageCount", 1)
        if not isinstance(items, list) or not isinstance(page_count, int):
            raise RuntimeError("Invalid MediaMTX sessions response")
        result.extend(item for item in items if isinstance(item, dict))
        if page_count == 0:
            return []
        page += 1
        if page >= page_count:
            unique = {
                item["id"]: item
                for item in result
                if isinstance(item.get("id"), str) and item["id"]
            }
            return list(unique.values())


def matching_sessions(items: list[dict], path_name: str) -> list[dict]:
    return [
        item
        for item in items
        if str(item.get("path", "")).lstrip("/") == path_name
    ]


def matching_readers(items: list[dict], path_name: str) -> list[dict]:
    return [
        item
        for item in matching_sessions(items, path_name)
        if str(item.get("state", "")).lower() in {"read", "reader", "reading"}
    ]


def publisher_command(path_name: str) -> list[str]:
    return [
        "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-re",
        "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=25",
        "-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000",
        "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
        "-b:v", "4000000", "-maxrate", "4000000", "-bufsize", "8000000",
        "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128000",
        "-f", "rtsp", "-rtsp_transport", "tcp", stream_url(path_name),
    ]


def reader_command(path_name: str) -> list[str]:
    return [
        "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
        "-threads", "1", "-probesize", "32768", "-analyzeduration", "0",
        "-rtsp_transport", "tcp", "-i", stream_url(path_name),
        "-map", "0:v:0", "-c", "copy", "-f", "null", "-",
    ]


def wait_for_publisher(process: subprocess.Popen, timeout: int, path_name: str) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"Publisher exited with code {process.returncode}")
        if any(
            str(item.get("state", "")).lower() in {"publish", "publisher", "publishing"}
            for item in matching_sessions(sessions(), path_name)
        ):
            return
        time.sleep(0.5)
    raise TimeoutError("Timed out waiting for publisher")


def wait_for_cleanup(path_name: str, timeout: float = CLEANUP_TIMEOUT_SECONDS) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if not matching_sessions(sessions(), path_name):
            return
        time.sleep(0.25)
    raise TimeoutError(f"MediaMTX cleanup timed out for {path_name}")


def run(reader_count: int, duration: int, startup_timeout: int, max_supplemental_readers: int) -> int:
    path_name = new_path_name()
    publisher: subprocess.Popen | None = None
    readers: list[subprocess.Popen] = []
    observed_ids: set[str] = set()
    peak = 0
    reached_at: float | None = None
    result: dict = {"path": path_name, "acceptance_met": False}
    try:
        publisher = start(publisher_command(path_name))
        wait_for_publisher(publisher, startup_timeout, path_name)
        for _ in range(reader_count):
            readers.append(start(reader_command(path_name)))
            time.sleep(0.03)
        deadline = time.monotonic() + startup_timeout
        exited_codes: list[int] = []
        supplemental = 0
        last_supplemental_at = 0.0
        hold_started: float | None = None
        while time.monotonic() < deadline:
            for index, process in enumerate(readers):
                code = process.poll()
                if code is not None:
                    exited_codes.append(code)
                    readers[index] = start(reader_command(path_name))
            current = matching_readers(sessions(), path_name)
            peak = max(peak, len(current))
            observed_ids.update(str(item["id"]) for item in current if item.get("id"))
            if len(current) >= reader_count:
                hold_started = hold_started or time.monotonic()
                if time.monotonic() - hold_started >= duration:
                    reached_at = hold_started
                    break
            else:
                hold_started = None
                now = time.monotonic()
                if supplemental < max_supplemental_readers and len(current) >= reader_count - max_supplemental_readers and now - last_supplemental_at >= 1.0:
                    readers.append(start(reader_command(path_name)))
                    supplemental += 1
                    last_supplemental_at = now
            time.sleep(0.5)
        successful = min(len(observed_ids), reader_count)
        result.update({
            "requested_readers": reader_count,
            "peak_reader_sessions": peak,
            "successful_readers": successful,
            "failed_readers": reader_count - successful,
            "reader_processes_alive": sum(process.poll() is None for process in readers),
            "reader_processes_launched": len(readers),
            "supplemental_readers_launched": supplemental,
            "reader_restart_count": len(exited_codes),
            "reader_exit_codes": sorted(set(exited_codes)),
            "duration_seconds": duration,
            "estimated_bandwidth_bps": peak * 4_000_000,
            "estimated_bandwidth_mbps": peak * 4,
            "acceptance_met": peak >= reader_count and reached_at is not None,
        })
    except Exception as exc:
        result["acceptance_met"] = False
        result["error"] = str(exc)
    finally:
        for process in readers:
            stop(process)
        if publisher is not None:
            stop(publisher)
    try:
        wait_for_cleanup(path_name)
        result["cleanup_confirmed"] = True
    except Exception as exc:
        result["acceptance_met"] = False
        result["cleanup_confirmed"] = False
        result["cleanup_error"] = str(exc)
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result["acceptance_met"] and result["cleanup_confirmed"] else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="MediaMTX RTSP-over-TCP load test")
    parser.add_argument("--reader-count", type=int, default=100)
    parser.add_argument("--duration-seconds", type=int, default=30)
    parser.add_argument("--startup-timeout-seconds", type=int, default=90)
    parser.add_argument("--max-supplemental-readers", type=int, default=10)
    args = parser.parse_args()
    if args.reader_count < 1 or args.duration_seconds < 1 or args.startup_timeout_seconds < 5:
        parser.error("Counts and durations must be positive; startup timeout must be at least 5")
    try:
        return run(args.reader_count, args.duration_seconds, args.startup_timeout_seconds, args.max_supplemental_readers)
    except Exception as exc:
        print(json.dumps({"acceptance_met": False, "error": str(exc)}, ensure_ascii=False))
        return 1


if __name__ == "__main__":
    sys.exit(main())
