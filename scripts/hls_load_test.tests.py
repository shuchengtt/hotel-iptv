import importlib.util
import pathlib
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


SCRIPT = pathlib.Path(__file__).with_name("hls_load_test.py")
SPEC = importlib.util.spec_from_file_location("hls_load_test", SCRIPT)
hls = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(hls)


class FixtureHandler(BaseHTTPRequestHandler):
    playlist_requests = 0
    flaky_requests = 0

    def do_GET(self):
        if self.path == "/master.m3u8":
            self.reply(
                b'#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",'
                b'URI="audio/live.m3u8"\n'
                b'#EXT-X-STREAM-INF:BANDWIDTH=4000000,AUDIO="audio"\nmedia/live.m3u8\n'
            )
        elif self.path == "/media/live.m3u8":
            type(self).playlist_requests += 1
            port = self.server.server_address[1]
            body = (
                "#EXTM3U\n#EXT-X-TARGETDURATION:1\n"
                "#EXTINF:1,\n../parts/one.ts\n"
                f"#EXTINF:1,\nhttp://127.0.0.1:{port}/parts/two.ts\n"
                "#EXTINF:1,\n../parts/one.ts\n"
            )
            if type(self).playlist_requests > 1:
                body += "#EXTINF:1,\n../parts/three.ts\n"
            self.reply(body.encode())
        elif self.path == "/audio/live.m3u8":
            self.reply(
                b"#EXTM3U\n#EXTINF:1,\n../parts/audio-one.mp4\n"
                b"#EXTINF:1,\n../parts/audio-two.mp4\n"
            )
        elif self.path == "/flaky.m3u8":
            type(self).flaky_requests += 1
            if type(self).flaky_requests == 1:
                self.send_response(503)
                self.end_headers()
            else:
                self.reply(b"#EXTM3U\n#EXTINF:1,\nparts/one.ts\n")
        elif self.path == "/frozen.m3u8":
            self.reply(b"#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\nparts/one.ts\n")
        elif self.path.startswith("/parts/"):
            self.reply((self.path * 20).encode(), "video/mp2t")
        elif self.path == "/external.m3u8":
            self.send_response(302)
            self.send_header("Location", "http://example.com/foreign.m3u8")
            self.end_headers()
        else:
            self.send_response(404)
            self.end_headers()

    def reply(self, body, content_type="application/vnd.apple.mpegurl"):
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *_):
        pass


class HlsLoadTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), FixtureHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def setUp(self):
        FixtureHandler.playlist_requests = 0
        FixtureHandler.flaky_requests = 0

    def test_parses_master_and_media_urls_with_deduplication(self):
        master = hls.parse_playlist(
            self.base + "/master.m3u8",
            (
                '#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",'
                'URI="audio/live.m3u8"\n'
                "#EXT-X-STREAM-INF:BANDWIDTH=1\nmedia/live.m3u8\n"
            ),
        )
        media = hls.parse_playlist(
            self.base + "/media/live.m3u8",
            (
                '#EXTM3U\n#EXT-X-MAP:URI="../parts/init.mp4"\n'
                "#EXTINF:1,\n../parts/one.ts\n#EXTINF:1,\n../parts/one.ts\n"
            ),
        )
        self.assertEqual([self.base + "/media/live.m3u8"], master.variants)
        self.assertEqual([self.base + "/audio/live.m3u8"], master.renditions)
        self.assertEqual(
            [self.base + "/parts/init.mp4", self.base + "/parts/one.ts"],
            media.segments,
        )

    def test_consumes_refreshing_playlist_and_counts_each_part_once(self):
        result = hls.run_session(
            hls.SessionAssignment("session-1", self.base + "/master.m3u8"),
            duration_seconds=0.25,
            refresh_seconds=0.02,
        )
        self.assertGreaterEqual(FixtureHandler.playlist_requests, 2)
        self.assertEqual(5, result.completed_segments)
        self.assertGreater(result.media_bytes, 0)
        self.assertIsNotNone(result.startup_ms)
        self.assertEqual(0, result.http_errors)

    def test_retries_http_failure_with_a_bound_and_supports_cancellation(self):
        cancel = threading.Event()
        timer = threading.Timer(0.08, cancel.set)
        timer.start()
        result = hls.run_session(
            hls.SessionAssignment("session-2", self.base + "/flaky.m3u8"),
            duration_seconds=2,
            refresh_seconds=0.02,
            max_retries=2,
            cancel_event=cancel,
        )
        timer.cancel()
        self.assertEqual(1, result.http_errors)
        self.assertEqual(1, result.reconnects)
        self.assertTrue(result.cancelled)

    def test_rejects_redirect_outside_configured_origin(self):
        result = hls.run_session(
            hls.SessionAssignment("session-3", self.base + "/external.m3u8"),
            duration_seconds=0.05,
            max_retries=0,
        )
        self.assertFalse(result.success)
        self.assertIn("origin", result.error.lower())

    def test_fails_when_live_playlist_stops_advancing(self):
        result = hls.run_session(
            hls.SessionAssignment("session-frozen", self.base + "/frozen.m3u8"),
            duration_seconds=0.3,
            refresh_seconds=0.01,
            stall_timeout_seconds=0.05,
        )
        self.assertFalse(result.success)
        self.assertGreater(result.media_bytes, 0)
        self.assertIn("stopped advancing", result.error)

    def test_builds_100_unique_evenly_distributed_session_assignments(self):
        urls = [f"{self.base}/channel-{number}.m3u8" for number in range(1, 11)]
        assignments = hls.build_assignments(urls, 100)
        self.assertEqual(100, len({item.session_id for item in assignments}))
        counts = {url: sum(item.url == url for item in assignments) for url in urls}
        self.assertEqual({10}, set(counts.values()))


if __name__ == "__main__":
    unittest.main()
