from pathlib import Path


def test_nginx_preserves_external_host_and_upgrades_websockets() -> None:
    config = Path(__file__).resolve().parents[3] / "infra" / "nginx" / "default.conf"
    text = config.read_text(encoding="utf-8")

    assert "proxy_set_header Host $http_host;" in text
    assert "proxy_set_header Upgrade $http_upgrade;" in text
    assert "proxy_set_header Connection $connection_upgrade;" in text
    assert "map $http_upgrade $connection_upgrade" in text
