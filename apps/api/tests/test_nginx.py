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
