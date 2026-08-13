import iptv_api.main as main_module
from fastapi.testclient import TestClient

from iptv_api.main import app


def test_liveness_returns_ok() -> None:
    response = TestClient(app).get("/health/live")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_readiness_returns_ok() -> None:
    original = main_module.check_dependency_readiness

    async def ready() -> dict[str, str]:
        return {"postgres": "up", "mediamtx": "up"}

    main_module.check_dependency_readiness = ready
    try:
        response = TestClient(app).get("/health/ready")
    finally:
        main_module.check_dependency_readiness = original
    assert response.status_code == 200
    assert response.json() == {
        "status": "ready",
        "dependencies": {"postgres": "up", "mediamtx": "up"},
    }


def test_readiness_reports_dependency_failure() -> None:
    original = main_module.check_dependency_readiness

    async def broken() -> dict[str, str]:
        return {"postgres": "up", "mediamtx": "down"}

    main_module.check_dependency_readiness = broken
    try:
        response = TestClient(app).get("/health/ready")
    finally:
        main_module.check_dependency_readiness = original
    assert response.status_code == 503
    assert response.json() == {
        "status": "not_ready",
        "dependencies": {"postgres": "up", "mediamtx": "down"},
    }
