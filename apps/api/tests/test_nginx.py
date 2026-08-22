import os
from pathlib import Path

import pytest


def test_nginx_preserves_external_host_and_upgrades_websockets() -> None:
    workspace = os.getenv("WORKSPACE_ROOT")
    configured = os.getenv("NGINX_CONFIG_PATH")
    if configured:
        config = Path(configured)
    elif workspace:
        config = Path(workspace) / "infra" / "nginx" / "default.conf"
    else:
        candidates = [
            parent / "infra" / "nginx" / "default.conf"
            for parent in Path(__file__).resolve().parents
        ]
        config = next((path for path in candidates if path.is_file()), None)
        if config is None:
            pytest.skip("Nginx config is not packaged in the API image")
    text = config.read_text(encoding="utf-8")

    assert "proxy_set_header Host $http_host;" in text
    assert "proxy_set_header Upgrade $http_upgrade;" in text
    assert "proxy_set_header Connection $connection_upgrade;" in text
    assert "map $http_upgrade $connection_upgrade" in text


def test_nginx_streams_vod_uploads_and_serves_static_ranges() -> None:
    configured = os.getenv("WORKSPACE_ROOT")
    if not configured:
        pytest.skip("Workspace root is not available")
    workspace = Path(configured)
    config = workspace / "infra" / "nginx" / "default.conf"
    if not config.is_file():
        pytest.skip("Nginx config is not available")
    text = config.read_text(encoding="utf-8")

    assert "location /api/v1/admin/draft/vod/" in text
    assert "client_max_body_size 5g;" in text
    assert "proxy_request_buffering off;" in text
    assert "proxy_read_timeout 3600s;" in text
    assert "location /vod-media/" in text
    assert "alias /data/vod/media/;" in text
    assert "autoindex off;" in text
    assert "add_header Accept-Ranges bytes always;" in text


def test_compose_mounts_shared_vod_volume_read_only_in_nginx() -> None:
    configured = os.getenv("WORKSPACE_ROOT")
    if not configured:
        pytest.skip("Workspace root is not available")
    workspace = Path(configured)
    compose = workspace / "compose.yaml"
    if not compose.is_file():
        pytest.skip("Compose file is not available")
    text = compose.read_text(encoding="utf-8")

    assert "VOD_DIR: /data/vod" in text
    assert "- vod_data:/data/vod\n" in text
    assert "- vod_data:/data/vod:ro\n" in text
    assert "  vod_data:\n" in text
