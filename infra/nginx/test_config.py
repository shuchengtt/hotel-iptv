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

    def test_playback_uses_runtime_recorder_dns_without_control_api_exposure(self) -> None:
        config = (Path(__file__).with_name("default.conf")).read_text(encoding="utf-8")

        location = re.search(
            r"location /playback/\s*\{(?P<body>.*?)\n\s*\}",
            config,
            re.DOTALL,
        )
        self.assertIsNotNone(location)
        body = location.group("body") if location else ""
        self.assertRegex(
            config,
            r"resolver\s+127\.0\.0\.11\s+valid=10s\s+ipv6=off;",
        )
        self.assertIn("set $recorder_playback recorder-mediamtx:9996;", body)
        self.assertIn("rewrite ^/playback/(.*)$ /$1 break;", body)
        self.assertIn(
            "proxy_pass http://$recorder_playback$uri$is_args$args;", body
        )
        self.assertNotIn("proxy_pass http://$recorder_playback/;", body)
        self.assertNotIn("proxy_pass http://recorder-mediamtx:9996", config)
        self.assertIn("proxy_http_version 1.1;", body)
        self.assertIn("proxy_buffering off;", body)
        self.assertIn("proxy_read_timeout 3600s;", body)
        self.assertIn("proxy_send_timeout 3600s;", body)
        self.assertIn("autoindex off;", body)
        self.assertRegex(config, r"location = /playback/v3\s*\{\s*return 404;\s*\}")
        self.assertRegex(config, r"location \^~ /playback/v3/\s*\{\s*return 404;\s*\}")


if __name__ == "__main__":
    unittest.main()
