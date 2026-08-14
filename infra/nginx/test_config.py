from pathlib import Path
import re
import unittest


class NginxConfigTest(unittest.TestCase):
    def test_preview_hls_is_proxied_to_internal_mediamtx_listener(self) -> None:
        config = (Path(__file__).with_name("default.conf")).read_text(encoding="utf-8")

        location = re.search(
            r"location /preview-hls/\s*\{(?P<body>.*?)\n\s*\}",
            config,
            re.DOTALL,
        )
        self.assertIsNotNone(location)
        body = location.group("body") if location else ""
        self.assertIn("proxy_pass http://mediamtx:8888/;", body)
        self.assertIn("proxy_http_version 1.1;", body)
        self.assertRegex(body, r"proxy_set_header\s+Host\s+\$http_host;")


if __name__ == "__main__":
    unittest.main()
