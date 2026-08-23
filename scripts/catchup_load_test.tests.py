import importlib.util
import os
import pathlib
import sys
import unittest
from unittest.mock import patch


SCRIPT_PATH = pathlib.Path(__file__).with_name("catchup_load_test.py")
SPEC = importlib.util.spec_from_file_location("catchup_load_test", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
catchup_load_test = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(catchup_load_test)


class FakeResponse:
    def __init__(self, chunks: list[bytes]) -> None:
        self._chunks = iter(chunks)
        self.headers = {"Content-Length": str(sum(len(chunk) for chunk in chunks))}

    def read(self, _: int) -> bytes:
        return next(self._chunks, b"")

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False


class CatchupLoadTestTests(unittest.TestCase):
    def test_resolves_only_relative_playback_urls_on_local_api(self) -> None:
        base = "http://127.0.0.1:8080"
        self.assertEqual(
            catchup_load_test.resolve_playback_url(base, "/playback/get?path=live%2Fone"),
            "http://127.0.0.1:8080/playback/get?path=live%2Fone",
        )
        with self.assertRaises(ValueError):
            catchup_load_test.resolve_playback_url(base, "https://example.com/media.mp4")
        with self.assertRaises(ValueError):
            catchup_load_test.validate_local_api_base("https://example.com")

    def test_consumes_response_bytes_and_records_startup_latency(self) -> None:
        result = catchup_load_test.consume_block(
            "http://127.0.0.1:8080/playback/get?path=live%2Fone",
            headers={"X-Device-Id": "device", "Authorization": "Bearer token"},
            open_url=lambda request, timeout: FakeResponse([b"mp4", b"data"]),
            clock=iter([100.0, 100.05, 100.20]).__next__,
        )
        self.assertEqual(result.bytes_received, 7)
        self.assertEqual(result.expected_bytes, 7)
        self.assertEqual(result.disconnects, 0)
        self.assertAlmostEqual(result.startup_latency_ms, 50.0)
        self.assertAlmostEqual(result.elapsed_seconds, 0.20)

    def test_summarizes_session_metrics(self) -> None:
        metrics = catchup_load_test.summarize_sessions(
            [
                {"bytes_received": 200, "failures": 0, "disconnects": 0, "startup_latency_ms": [40.0], "elapsed_seconds": 2.0},
                {"bytes_received": 100, "failures": 1, "disconnects": 1, "startup_latency_ms": [60.0], "elapsed_seconds": 1.0},
            ],
            requested_sessions=2,
            duration_seconds=30,
            wall_clock_seconds=5.0,
        )
        self.assertEqual(metrics["bytes_received"], 300)
        self.assertEqual(metrics["response_failures"], 1)
        self.assertEqual(metrics["disconnects"], 1)
        self.assertEqual(metrics["successful_sessions"], 1)
        self.assertAlmostEqual(metrics["startup_latency_ms"]["p50"], 50.0)
        self.assertAlmostEqual(metrics["sustained_throughput_bytes_per_second"], 60.0)
        self.assertAlmostEqual(metrics["per_session_throughput_bytes_per_second"], 100.0)

    def test_stops_a_stream_read_when_the_session_deadline_expires(self) -> None:
        timeouts: list[float] = []
        with self.assertRaises(TimeoutError):
            catchup_load_test.consume_block(
                "http://127.0.0.1:8080/playback/get?path=live%2Fone",
                headers={"X-Device-Id": "device", "Authorization": "Bearer token"},
                deadline=1.0,
                max_read_timeout_seconds=5.0,
                open_url=lambda request, timeout: FakeResponse([b"one", b"two"]),
                clock=iter([0.0, 0.0, 0.1, 1.1]).__next__,
                set_read_timeout=lambda response, timeout: timeouts.append(timeout),
            )
        self.assertEqual(timeouts, [1.0])

    def test_reads_terminal_credentials_only_from_environment_and_validates_ids(self) -> None:
        environment = {
            "IPTV_LOAD_DEVICE_ID": "123e4567-e89b-12d3-a456-426614174000",
            "IPTV_LOAD_TERMINAL_TOKEN": "A" * 43,
            "IPTV_API_BASE_URL": "http://127.0.0.1:8080",
        }
        with patch.dict(os.environ, environment, clear=True), patch.object(
            sys,
            "argv",
            ["catchup_load_test.py", "--channel-id", "123e4567-e89b-12d3-a456-426614174001"],
        ):
            args = catchup_load_test.parse_args()
        self.assertEqual(args.api_base_url, environment["IPTV_API_BASE_URL"])
        self.assertEqual(args.device_id, environment["IPTV_LOAD_DEVICE_ID"])
        self.assertEqual(args.terminal_token, environment["IPTV_LOAD_TERMINAL_TOKEN"])
        with self.assertRaises(ValueError):
            catchup_load_test.validate_uuid("123e4567-e89b-12d3-a456-426614174001;whoami")

    def test_rejects_non_origin_api_bases(self) -> None:
        for value in (
            "http://127.0.0.1:8080/api",
            "http://127.0.0.1:8080/?query=1",
            "http://127.0.0.1:8080/#fragment",
            "http://user@127.0.0.1:8080",
            'http://127.0.0.1:8080" --output C:/pwned',
            "http://127.0.0.1:8080\ncontrol",
            "ftp://127.0.0.1:8080",
        ):
            with self.subTest(value=value), self.assertRaises(ValueError):
                catchup_load_test.validate_local_api_base(value)


if __name__ == "__main__":
    unittest.main()
