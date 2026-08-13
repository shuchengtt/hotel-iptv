from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]


def test_windows_lifecycle_scripts_preserve_volumes_and_probe_services() -> None:
    dev = (ROOT / "scripts/dev.ps1").read_text(encoding="utf-8")
    stop = (ROOT / "scripts/stop.ps1").read_text(encoding="utf-8")
    status = (ROOT / "scripts/status.ps1").read_text(encoding="utf-8")
    assert "docker info" in dev
    assert ".env.example" in dev and "alembic upgrade head" in dev
    assert "docker compose stop" in stop
    assert " down" not in stop
    assert "8080" in status and "8554" in status


def test_api_image_tolerates_slow_dependency_downloads() -> None:
    dockerfile = (ROOT / "apps/api/Dockerfile").read_text(encoding="utf-8")
    assert "--timeout 120" in dockerfile and "--retries 5" in dockerfile


def test_rtsp_load_test_uses_real_processes_and_mediamtx_api() -> None:
    compose = (ROOT / "compose.yaml").read_text(encoding="utf-8")
    launcher = (ROOT / "scripts/load-test-rtsp.ps1").read_text(encoding="utf-8")
    worker = (ROOT / "scripts/rtsp_load_test.py").read_text(encoding="utf-8")
    assert "ReaderCount" in launcher and "DurationSeconds" in launcher
    assert "rtsp-load-test" in launcher and "--no-deps" in launcher
    assert "-rtsp_transport" in worker and "tcp" in worker
    assert "testsrc2" in worker and "1920x1080" in worker
    assert "libx264" in worker and "4000000" in worker
    assert "/v3/rtspsessions/list" in worker
    assert "subprocess.Popen" in worker
    assert "peak" in worker.lower()
    assert "MaxSupplementalReaders" in launcher
    assert "hold_started" in worker and "supplemental" in worker
    assert "rtsp-load-test:" in compose
    assert "disable: true" in compose
