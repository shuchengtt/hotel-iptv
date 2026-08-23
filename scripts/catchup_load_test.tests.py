import importlib.util
import pathlib
import unittest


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
        )
        self.assertEqual(metrics["bytes_received"], 300)
        self.assertEqual(metrics["response_failures"], 1)
        self.assertEqual(metrics["disconnects"], 1)
        self.assertEqual(metrics["successful_sessions"], 1)
        self.assertAlmostEqual(metrics["startup_latency_ms"]["p50"], 50.0)
        self.assertAlmostEqual(metrics["sustained_throughput_bytes_per_second"], 100.0)


if __name__ == "__main__":
    unittest.main()
