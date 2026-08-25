from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]


class MediaMtxConfigTest(unittest.TestCase):
    def test_internal_anonymous_permissions_and_api_exposure(self) -> None:
        config = (Path(__file__).with_name("mediamtx.yml")).read_text(encoding="utf-8")
        compose = (ROOT / "compose.yaml").read_text(encoding="utf-8")

        self.assertRegex(
            config,
            re.compile(
                r"authInternalUsers:\s*"
                r"- user: any\s*pass:\s*ips: \[\]\s*permissions:\s*"
                r"- action: publish\s*path:\s*"
                r"- action: read\s*path:\s*"
                r"- action: api\s*path:",
                re.DOTALL,
            ),
        )
        self.assertIn("metrics: false", config)
        self.assertIn("pprof: false", config)
        self.assertIn("playback: false", config)
        self.assertIn("rtmp: true", config)
        self.assertIn("hls: true", config)
        self.assertIn("hlsAddress: :8888", config)
        self.assertIn("hlsVariant: fmp4", config)
        self.assertIn("hlsAlwaysRemux: true", config)
        self.assertIn("writeQueueSize: 1024", config)
        self.assertRegex(config, re.compile(r"paths:\s*all_others:\s*$", re.MULTILINE))
        self.assertNotRegex(compose, r'"?9997:9997')
        self.assertNotRegex(compose, r'"?1935:1935')
        self.assertNotIn('"8888:8888/tcp"', compose)


if __name__ == "__main__":
    unittest.main()
