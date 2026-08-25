import importlib.util
import os
from pathlib import Path

import pytest


def workspace_root() -> Path:
    configured = os.getenv("WORKSPACE_ROOT")
    if configured:
        root = Path(configured)
    else:
        root = next(
            (
                parent
                for parent in Path(__file__).resolve().parents
                if (parent / "compose.yaml").is_file()
            ),
            None,
        )
    if root is None or not (root / "compose.yaml").is_file():
        pytest.skip("workspace files are not packaged in the API image")
    return root


def test_windows_lifecycle_scripts_preserve_volumes_and_probe_services() -> None:
    root = workspace_root()
    dev = (root / "scripts/dev.ps1").read_text(encoding="utf-8")
    stop = (root / "scripts/stop.ps1").read_text(encoding="utf-8")
    status = (root / "scripts/status.ps1").read_text(encoding="utf-8")
    assert "docker info" in dev
    assert ".env.example" in dev and "alembic upgrade head" in dev
    assert " stop recorder-mediamtx recording-manager" in stop
    assert " stop mediamtx api nginx" not in stop
    assert " down" not in stop
    assert "8080" in status and "8554" in status
    assert "live-hls/live/cctv" in status and "HLS warm" in status
    assert "Read-Host" in dev and "-AsSecureString" in dev
    assert "ADMIN_BOOTSTRAP_PASSWORD" in dev and "finally" in dev


def test_startup_guide_documents_hls_acceptance_commands() -> None:
    guide = (workspace_root() / "docs/STARTUP_GUIDE.md").read_text(encoding="utf-8")
    assert "verify-live-playback.ps1" in guide
    assert "load-test-hls.ps1" in guide
    assert "本地 HLS" in guide
    assert "RTSP/TCP" in guide


def test_api_image_tolerates_slow_dependency_downloads() -> None:
    root = workspace_root()
    dockerfile = (root / "apps/api/Dockerfile").read_text(encoding="utf-8")
    assert "--timeout 120" in dockerfile and "--retries 5" in dockerfile


def test_api_has_external_egress_without_exposing_postgres() -> None:
    root = workspace_root()
    compose = (root / "compose.yaml").read_text(encoding="utf-8")
    api_service = compose.split("  api:", 1)[1].split("\n  rtsp-load-test:", 1)[0]
    postgres_service = compose.split("  postgres:", 1)[1].split("\n  mediamtx:", 1)[0]
    network_definitions = compose.split("\nnetworks:", 1)[1].split("\nvolumes:", 1)[0]

    assert "      - backend" in api_service
    assert "      - egress" in api_service
    assert "      - egress" not in postgres_service
    assert "  egress:" in network_definitions


def test_live_hls_is_kept_warm_for_immediate_terminal_playback() -> None:
    root = workspace_root()
    config = (root / "infra/mediamtx/mediamtx.yml").read_text(encoding="utf-8")
    assert "hlsAlwaysRemux: true" in config
    assert "hlsVariant: fmp4" in config


def test_only_core_compose_services_restart_unless_stopped() -> None:
    compose = (workspace_root() / "compose.yaml").read_text(encoding="utf-8")

    def service(name: str, next_name: str | None) -> str:
        value = compose.split(f"  {name}:", 1)[1]
        return value.split(
            f"\n  {next_name}:" if next_name else "\nnetworks:", 1
        )[0]

    service_order = [
        ("postgres", "mediamtx"),
        ("mediamtx", "api"),
        ("api", "rtsp-load-test"),
        ("rtsp-load-test", "admin-web"),
        ("admin-web", "migrate"),
        ("migrate", "nginx"),
        ("nginx", None),
    ]
    expected = {"postgres", "mediamtx", "api", "admin-web", "nginx"}
    for name, next_name in service_order:
        body = service(name, next_name)
        if name in expected:
            assert "restart: unless-stopped" in body
        else:
            assert "restart:" not in body


def test_rtsp_load_test_uses_real_processes_and_mediamtx_api() -> None:
    root = workspace_root()
    compose = (root / "compose.yaml").read_text(encoding="utf-8")
    launcher = (root / "scripts/load-test-rtsp.ps1").read_text(encoding="utf-8")
    worker = (root / "scripts/rtsp_load_test.py").read_text(encoding="utf-8")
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


def test_recording_profile_is_isolated_from_base_services() -> None:
    root = workspace_root()
    base_compose = (root / "compose.yaml").read_text(encoding="utf-8")
    recording_compose = (root / "compose.recording.yaml").read_text(encoding="utf-8")

    recorder_service = recording_compose.split("  recorder-mediamtx:", 1)[1]
    assert 'image: bluenviron/mediamtx:1.17.1' in recorder_service
    assert 'profiles: ["recording"]' in recorder_service
    assert "./infra/recorder-mediamtx/mediamtx.yml:/mediamtx.yml:ro" in recorder_service
    assert "${IPTV_RECORDINGS_PATH:?IPTV_RECORDINGS_PATH is required}:/recordings" in recorder_service
    assert "restart: unless-stopped" in recorder_service
    assert "      - backend" in recorder_service
    assert "ports:" not in recorder_service
    assert "9996" not in recorder_service
    assert "9997" not in recorder_service

    assert "IPTV_RECORDINGS_PATH" not in base_compose
    assert "recorder-mediamtx" not in base_compose
    for service_name, next_service_name in (
        ("mediamtx", "api"),
        ("api", "rtsp-load-test"),
        ("nginx", None),
    ):
        service = base_compose.split(f"  {service_name}:", 1)[1]
        if next_service_name:
            service = service.split(f"\n  {next_service_name}:", 1)[0]
        else:
            service = service.split("\nnetworks:", 1)[0]
        assert "/recordings" not in service


def test_bootstrap_password_is_not_committed_and_placeholders_are_rejected() -> None:
    root = workspace_root()
    env_example = (root / ".env.example").read_text(encoding="utf-8")
    assert "ADMIN_BOOTSTRAP_PASSWORD=\n" in env_example.replace("\r\n", "\n")

    migration_path = root / "apps/api/alembic/versions/0001_initial.py"
    spec = importlib.util.spec_from_file_location("initial_migration", migration_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    for password in ("", "replace-before-first-migration"):
        with pytest.raises(RuntimeError):
            module._require_bootstrap_password(password)


def test_rtsp_load_test_uses_unique_paths_and_waits_for_cleanup() -> None:
    root = workspace_root()
    worker_path = root / "scripts/rtsp_load_test.py"
    spec = importlib.util.spec_from_file_location("rtsp_load_test", worker_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)

    first = module.new_path_name()
    second = module.new_path_name()
    assert first.startswith("loadtest/") and first != second
    sessions = [
        {"id": "ours", "path": first, "state": "read"},
        {"id": "external", "path": "loadtest/external", "state": "read"},
    ]
    assert [item["id"] for item in module.matching_sessions(sessions, first)] == ["ours"]


def test_rtsp_load_test_confirms_cleanup_after_startup_failure(monkeypatch) -> None:
    root = workspace_root()
    worker_path = root / "scripts/rtsp_load_test.py"
    spec = importlib.util.spec_from_file_location("rtsp_load_test_failure", worker_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)

    class FakeProcess:
        pass

    process = FakeProcess()
    stopped = []
    cleanup_paths = []
    monkeypatch.setattr(module, "new_path_name", lambda: "loadtest/failure-case")
    monkeypatch.setattr(module, "start", lambda _: process)
    monkeypatch.setattr(
        module,
        "wait_for_publisher",
        lambda *_: (_ for _ in ()).throw(RuntimeError("publisher failed")),
    )
    monkeypatch.setattr(module, "stop", lambda item: stopped.append(item))
    monkeypatch.setattr(
        module, "wait_for_cleanup", lambda path: cleanup_paths.append(path)
    )

    exit_code = module.run(1, 1, 5, 0)

    assert exit_code == 1
    assert stopped == [process]
    assert cleanup_paths == ["loadtest/failure-case"]
