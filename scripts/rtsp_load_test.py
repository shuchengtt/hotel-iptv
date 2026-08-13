import argparse
import json
import os
import signal
import subprocess
import sys
import time
from urllib.request import urlopen


PATH_NAME = "loadtest/synthetic-1080p"
STREAM_URL = f"rtsp://mediamtx:8554/{PATH_NAME}"
SESSIONS_URL = "http://mediamtx:9997/v3/rtspsessions/list"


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
            raise RuntimeError("MediaMTX 会话 API 返回格式无效")
        result.extend(item for item in items if isinstance(item, dict))
        if page_count == 0:
            return []
        page += 1
        if page >= page_count:
            unique: dict[str, dict] = {}
            for item in result:
                session_id = item.get("id")
                if isinstance(session_id, str) and session_id:
                    unique[session_id] = item
            return list(unique.values())


def matching_readers(items: list[dict]) -> list[dict]:
    return [
        item
        for item in items
        if str(item.get("path", "")).lstrip("/") == PATH_NAME
        and str(item.get("state", "")).lower() in {"read", "reader", "reading"}
    ]


def publisher_command() -> list[str]:
    return [
        "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-re",
        "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=25",
        "-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000",
        "-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency",
        "-b:v", "4000000", "-maxrate", "4000000", "-bufsize", "8000000",
        "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128000",
        "-f", "rtsp", "-rtsp_transport", "tcp", STREAM_URL,
    ]


def reader_command() -> list[str]:
    return [
        "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
        "-threads", "1", "-probesize", "32768", "-analyzeduration", "0",
        "-rtsp_transport", "tcp", "-i", STREAM_URL,
        "-map", "0:v:0", "-c", "copy", "-f", "null", "-",
    ]


def wait_for_publisher(process: subprocess.Popen, timeout: int) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"合成流发布进程提前退出，退出码 {process.returncode}")
        if any(
            str(item.get("path", "")).lstrip("/") == PATH_NAME
            and str(item.get("state", "")).lower() in {"publish", "publisher", "publishing"}
            for item in sessions()
        ):
            return
        time.sleep(0.5)
    raise TimeoutError("等待合成流发布超时")


def run(
    reader_count: int,
    duration: int,
    startup_timeout: int,
    max_supplemental_readers: int,
) -> int:
    publisher = start(publisher_command())
    readers: list[subprocess.Popen] = []
    observed_ids: set[str] = set()
    peak = 0
    reached_at: float | None = None
    try:
        wait_for_publisher(publisher, startup_timeout)
        for _ in range(reader_count):
            readers.append(start(reader_command()))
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
                    readers[index] = start(reader_command())
            current = matching_readers(sessions())
            peak = max(peak, len(current))
            observed_ids.update(str(item.get("id")) for item in current if item.get("id"))
            if len(current) >= reader_count:
                hold_started = hold_started or time.monotonic()
                if time.monotonic() - hold_started >= duration:
                    reached_at = hold_started
                    break
            else:
                hold_started = None
                now = time.monotonic()
                if (
                    supplemental < max_supplemental_readers
                    and len(current) >= reader_count - max_supplemental_readers
                    and now - last_supplemental_at >= 1.0
                ):
                    readers.append(start(reader_command()))
                    supplemental += 1
                    last_supplemental_at = now
            time.sleep(0.5)
        successful = min(len(observed_ids), reader_count)
        failed = reader_count - successful
        result = {
            "requested_readers": reader_count,
            "peak_reader_sessions": peak,
            "successful_readers": successful,
            "failed_readers": failed,
            "reader_processes_alive": sum(process.poll() is None for process in readers),
            "reader_processes_launched": len(readers),
            "supplemental_readers_launched": supplemental,
            "reader_restart_count": len(exited_codes),
            "reader_exit_codes": sorted(set(exited_codes)),
            "duration_seconds": duration,
            "estimated_bandwidth_bps": peak * 4_000_000,
            "estimated_bandwidth_mbps": peak * 4,
            "acceptance_met": peak >= reader_count and reached_at is not None,
        }
        print(json.dumps(result, ensure_ascii=False))
        return 0 if result["acceptance_met"] else 1
    finally:
        for process in readers:
            stop(process)
        stop(publisher)


def main() -> int:
    parser = argparse.ArgumentParser(description="MediaMTX RTSP-over-TCP 会话压测")
    parser.add_argument("--reader-count", type=int, default=100)
    parser.add_argument("--duration-seconds", type=int, default=30)
    parser.add_argument("--startup-timeout-seconds", type=int, default=90)
    parser.add_argument("--max-supplemental-readers", type=int, default=10)
    args = parser.parse_args()
    if args.reader_count < 1 or args.duration_seconds < 1 or args.startup_timeout_seconds < 5:
        parser.error("参数必须为正数，启动超时至少 5 秒")
    try:
        return run(
            args.reader_count,
            args.duration_seconds,
            args.startup_timeout_seconds,
            args.max_supplemental_readers,
        )
    except Exception as exc:
        print(json.dumps({"acceptance_met": False, "error": str(exc)}, ensure_ascii=False))
        return 1


if __name__ == "__main__":
    sys.exit(main())
