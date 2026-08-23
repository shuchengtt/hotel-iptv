from pathlib import Path
import re
import unittest


class RecorderMediaMtxConfigTest(unittest.TestCase):
    def test_recorder_uses_private_api_playback_and_fmp4_retention(self) -> None:
        config = (Path(__file__).with_name("mediamtx.yml")).read_text(encoding="utf-8")

        self.assertIn("api: true", config)
        self.assertIn("apiAddress: :9997", config)
        self.assertIn("playback: true", config)
        self.assertIn("playbackAddress: :9996", config)
        for server in ("rtsp", "rtmp", "hls", "webrtc", "srt"):
            self.assertIn(f"{server}: false", config)
        self.assertRegex(
            config,
            re.compile(
                r"authInternalUsers:\s*"
                r"- user: any\s*pass:\s*ips: \[\]\s*permissions:\s*"
                r"- action: api\s*path:\s*"
                r"- action: playback\s*path:",
                re.DOTALL,
            ),
        )
        self.assertIn("record: true", config)
        self.assertIn("recordPath: /recordings/%path/%Y-%m-%d_%H-%M-%S-%f", config)
        self.assertIn("recordFormat: fmp4", config)
        self.assertIn("recordPartDuration: 1s", config)
        self.assertIn("recordMaxPartSize: 50M", config)
        self.assertIn("recordSegmentDuration: 1m", config)
        self.assertIn("recordDeleteAfter: 12h", config)
        self.assertRegex(config, re.compile(r"paths:\s*\{\}\s*$", re.MULTILINE))


if __name__ == "__main__":
    unittest.main()
