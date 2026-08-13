# IPTV Backend and Media Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the Dockerized FastAPI, PostgreSQL, FFmpeg and MediaMTX foundation that manages drafts, atomic publication, terminal configuration and one always-on upstream pull per enabled channel.

**Architecture:** FastAPI owns business state and supervises FFmpeg child processes; PostgreSQL stores editable drafts and immutable published snapshots. MediaMTX receives candidate and production RTSP publishers, serves RTSP-over-TCP readers, and exposes its control API only to the Compose network.

**Tech Stack:** Python 3.12, FastAPI, SQLAlchemy 2 async, Alembic, PostgreSQL 16, Pydantic Settings, pwdlib/Argon2, cryptography/Fernet, httpx, pytest, FFmpeg/FFprobe, MediaMTX, Docker Compose.

## Global Constraints

- Run the service stack on Windows 11 through Docker Desktop.
- Expose only the Nginx HTTP entry point and MediaMTX `8554/TCP` to the host.
- Keep PostgreSQL and MediaMTX Control API private to the Compose network.
- Use H.264/H.265 video and AAC audio compatibility checks; the 1080p H.264 + AAC 4 Mbps profile is the acceptance baseline.
- Use `-c copy`; never insert video/audio encoders or recording outputs.
- Keep exactly one production FFmpeg process per enabled channel.
- Draft writes never alter production streams.
- Failed publication leaves the previous published snapshot and production streams active.
- All user-facing messages and seeded labels are simplified Chinese.

---

## File Map

```text
apps/api/
  Dockerfile
  pyproject.toml
  alembic.ini
  alembic/env.py
  alembic/versions/0001_initial.py
  src/iptv_api/main.py
  src/iptv_api/config.py
  src/iptv_api/db.py
  src/iptv_api/models.py
  src/iptv_api/schemas.py
  src/iptv_api/security.py
  src/iptv_api/dependencies.py
  src/iptv_api/routes/admin_auth.py
  src/iptv_api/routes/admin_content.py
  src/iptv_api/routes/admin_publish.py
  src/iptv_api/routes/admin_runtime.py
  src/iptv_api/routes/terminal.py
  src/iptv_api/services/assets.py
  src/iptv_api/services/audit.py
  src/iptv_api/services/probe.py
  src/iptv_api/services/mediamtx.py
  src/iptv_api/services/streams.py
  src/iptv_api/services/publish.py
  src/iptv_api/services/terminal_config.py
  src/iptv_api/services/ws_hub.py
  tests/conftest.py
  tests/test_auth.py
  tests/test_drafts.py
  tests/test_probe.py
  tests/test_streams.py
  tests/test_publish.py
  tests/test_terminals.py
  tests/test_health.py
infra/mediamtx/mediamtx.yml
infra/nginx/default.conf
compose.yaml
.env.example
scripts/dev.ps1
scripts/stop.ps1
scripts/status.ps1
```

## Interfaces Produced

```python
@dataclass(frozen=True)
class ProbeResult:
    video_codec: str
    audio_codec: str
    width: int
    height: int
    frame_rate: float
    bitrate_bps: int
    compatible: bool

@dataclass(frozen=True)
class StreamSpec:
    channel_id: UUID
    slug: str
    source_type: Literal["hls", "http_stream", "rtsp"]
    source_url: str
    source_headers: dict[str, str]
    source_username: str | None
    source_password: str | None
    output_path: str

class StreamManager:
    async def start_candidate(self, job_id: UUID, spec: StreamSpec) -> str:
        raise NotImplementedError
    async def wait_ready(self, path: str, timeout_seconds: int) -> None:
        raise NotImplementedError
    async def activate(self, spec: StreamSpec) -> None:
        raise NotImplementedError
    async def restore(self, specs: list[StreamSpec]) -> None:
        raise NotImplementedError
    async def stop(self, channel_id: UUID) -> None:
        raise NotImplementedError

class PublishService:
    async def publish(self, actor_id: UUID) -> PublishedVersionRead:
        raise NotImplementedError

class TerminalConfigService:
    async def current(self, request_host: str) -> TerminalConfigRead:
        raise NotImplementedError
```

The method bodies are implemented in the tasks below; the signatures are stable contracts for the Web and Android plans.

### Task 1: Bootstrap API and Compose Health

**Files:**
- Create: `apps/api/pyproject.toml`
- Create: `apps/api/Dockerfile`
- Create: `apps/api/src/iptv_api/config.py`
- Create: `apps/api/src/iptv_api/main.py`
- Create: `apps/api/tests/test_health.py`
- Create: `compose.yaml`
- Create: `.env.example`
- Create: `infra/nginx/default.conf`
- Create: `infra/mediamtx/mediamtx.yml`

**Interfaces:**
- Produces: `GET /health/live`, `GET /health/ready`, `Settings`, Compose services `nginx`, `api`, `postgres`, `mediamtx`.

- [ ] **Step 1: Write a failing health test**

```python
from fastapi.testclient import TestClient
from iptv_api.main import app


def test_liveness_returns_ok() -> None:
    response = TestClient(app).get("/health/live")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}
```

- [ ] **Step 2: Run the focused test and verify the missing application failure**

Run: `docker run --rm -v ${PWD}/apps/api:/app -w /app python:3.12-slim sh -lc "pip install -e .[test] && pytest tests/test_health.py -q"`

Expected: FAIL because `iptv_api.main` does not exist.

- [ ] **Step 3: Add the package, settings and liveness endpoint**

```python
from fastapi import FastAPI

app = FastAPI(title="酒店 IPTV API", version="1.0.0")


@app.get("/health/live")
async def health_live() -> dict[str, str]:
    return {"status": "ok"}
```

Define `Settings` with `database_url`, `secret_key`, `source_encryption_key`, `public_rtsp_host`, `public_rtsp_port=8554`, `mediamtx_api_url`, and `assets_dir`.

- [ ] **Step 4: Add Docker images and private/public networking**

Configure PostgreSQL 16 with a health check, MediaMTX with RTSP TCP and Control API enabled on the internal network, FastAPI with FFmpeg/FFprobe installed, Nginx on host port `8080`, and MediaMTX on host port `8554/TCP`. Set MediaMTX recording and non-RTSP playback protocols to disabled.

- [ ] **Step 5: Run unit and Compose health checks**

Run: `docker compose config`

Expected: exit code 0 with no undefined variables.

Run: `docker compose up -d --build postgres mediamtx api nginx`

Expected: all four containers reach healthy/running state.

Run: `Invoke-WebRequest http://localhost:8080/health/live | Select-Object StatusCode`

Expected: `StatusCode` is `200`.

- [ ] **Step 6: Commit the bootstrap**

```powershell
git add .env.example compose.yaml apps/api infra/nginx infra/mediamtx
git commit -m "基础：搭建IPTV后端与媒体容器"
```

### Task 2: Persistence, Migrations and Seed Data

**Files:**
- Create: `apps/api/src/iptv_api/db.py`
- Create: `apps/api/src/iptv_api/models.py`
- Create: `apps/api/src/iptv_api/schemas.py`
- Create: `apps/api/alembic.ini`
- Create: `apps/api/alembic/env.py`
- Create: `apps/api/alembic/versions/0001_initial.py`
- Create: `apps/api/tests/conftest.py`
- Create: `apps/api/tests/test_drafts.py`

**Interfaces:**
- Produces: SQLAlchemy models `Admin`, `DraftChannel`, `DraftHotel`, `DraftAnnouncement`, `Asset`, `PublishedVersion`, `Terminal`, `StreamRuntime`, `AuditLog`.
- Produces: `build_published_snapshot(session) -> PublishedSnapshot`.

- [ ] **Step 1: Write failing model and seed tests**

```python
async def test_seed_contains_eight_expected_channels(db_session) -> None:
    channels = (await db_session.scalars(select(DraftChannel).order_by(DraftChannel.number))).all()
    assert [item.number for item in channels] == [1, 2, 4, 5, 6, 7, 8, 13]
    assert channels[4].name == "CCTV-5+ 体育赛事"
```

- [ ] **Step 2: Run the migration test and verify it fails**

Run: `docker compose run --rm api pytest tests/test_drafts.py -q`

Expected: FAIL because the database models and migration are absent.

- [ ] **Step 3: Define normalized draft/runtime tables and immutable snapshot storage**

Use UUID primary keys for mutable entities, UTC-aware timestamps, unique channel number and slug constraints, JSONB for encrypted request headers and published snapshot payload, and a monotonically increasing integer `PublishedVersion.version`. Define `source_type` as `hls`, `http_stream`, or `rtsp`; `http_stream` accepts both HTTP and HTTPS URLs, while the other values enforce their matching schemes.

Define announcement validation as `starts_at < ends_at`. Define `StreamRuntime.state` as `disabled`, `starting`, `running`, `reconnecting`, or `error`.

- [ ] **Step 4: Add migration and initial rows**

The migration creates all tables, one hotel draft row, one administrator from environment-provided bootstrap credentials, and the eight channel metadata rows. Seed source URLs as empty and channels as disabled so the repository never ships unauthorized streams.

- [ ] **Step 5: Run migrations and persistence tests**

Run: `docker compose run --rm api alembic upgrade head`

Expected: migration completes once and a second invocation is idempotent.

Run: `docker compose run --rm api pytest tests/test_drafts.py -q`

Expected: PASS.

- [ ] **Step 6: Commit persistence**

```powershell
git add apps/api/alembic.ini apps/api/alembic apps/api/src/iptv_api/db.py apps/api/src/iptv_api/models.py apps/api/src/iptv_api/schemas.py apps/api/tests
git commit -m "后端：建立草稿发布与终端数据模型"
```

### Task 3: Administrator Authentication, Draft CRUD and Assets

**Files:**
- Create: `apps/api/src/iptv_api/security.py`
- Create: `apps/api/src/iptv_api/dependencies.py`
- Create: `apps/api/src/iptv_api/routes/admin_auth.py`
- Create: `apps/api/src/iptv_api/routes/admin_content.py`
- Create: `apps/api/src/iptv_api/services/assets.py`
- Create: `apps/api/src/iptv_api/services/audit.py`
- Create: `apps/api/tests/test_auth.py`
- Modify: `apps/api/tests/test_drafts.py`
- Modify: `apps/api/src/iptv_api/main.py`

**Interfaces:**
- Produces: `/api/v1/admin/auth/login`, `/session`, `/logout`, `/password`.
- Produces: draft channel, hotel, announcement and asset CRUD under `/api/v1/admin`.
- Produces: `encrypt_source_secret(value: str) -> str` and `decrypt_source_secret(value: str) -> str`.

- [ ] **Step 1: Write failing login lockout and draft isolation tests**

```python
def test_fifth_failed_login_locks_account(client) -> None:
    for _ in range(5):
        client.post("/api/v1/admin/auth/login", json={"username": "admin", "password": "错误密码"})
    response = client.post("/api/v1/admin/auth/login", json={"username": "admin", "password": "正确密码"})
    assert response.status_code == 423


def test_draft_update_does_not_change_published_snapshot(admin_client, published_version) -> None:
    admin_client.patch("/api/v1/admin/draft/hotel", json={"welcome_message": "新欢迎语"})
    assert published_version.payload["hotel"]["welcome_message"] != "新欢迎语"
```

- [ ] **Step 2: Run focused tests and verify failures**

Run: `docker compose run --rm api pytest tests/test_auth.py tests/test_drafts.py -q`

Expected: FAIL because routes and security services do not exist.

- [ ] **Step 3: Implement administrator sessions and password change**

Use Argon2 password hashing, signed HTTP-only session cookies, five-failure lockout for 15 minutes, and audit rows for login success/failure and password changes. Return a CSRF token from successful login/session responses and require it in a request header on mutating management routes.

- [ ] **Step 4: Implement validated draft CRUD**

Require positive unique channel numbers, unique lowercase slugs matching `^[a-z0-9-]+$`, non-empty hotel name/welcome message, and announcement `starts_at < ends_at`. Encrypt source password and sensitive headers before persistence and return masked values in management responses.

- [ ] **Step 5: Implement image upload safeguards**

Accept JPEG, PNG and WebP only; cap each file at 8 MiB; decode the image to verify content; cap dimensions at 4096x4096; generate a UUID storage key; serve only recorded keys from the assets directory.

- [ ] **Step 6: Run authentication and CRUD tests**

Run: `docker compose run --rm api pytest tests/test_auth.py tests/test_drafts.py -q`

Expected: PASS.

- [ ] **Step 7: Commit management APIs**

```powershell
git add apps/api/src/iptv_api apps/api/tests
git commit -m "后端：实现管理员认证与内容草稿管理"
```

### Task 4: Source Probe and MediaMTX Client

**Files:**
- Create: `apps/api/src/iptv_api/services/probe.py`
- Create: `apps/api/src/iptv_api/services/mediamtx.py`
- Create: `apps/api/tests/test_probe.py`
- Modify: `apps/api/src/iptv_api/routes/admin_content.py`

**Interfaces:**
- Produces: `SourceProbe.probe(source: SourceCredentials) -> ProbeResult`.
- Produces: `MediaMtxClient.path_ready(path: str) -> bool`, `list_paths()`, `list_sessions()`.
- Produces: `POST /api/v1/admin/draft/channels/{id}/probe`.

- [ ] **Step 1: Write failing FFprobe parsing tests**

```python
def test_probe_accepts_h264_aac_1080p(probe, ffprobe_h264_aac_payload) -> None:
    result = probe.parse(ffprobe_h264_aac_payload)
    assert result.compatible is True
    assert result.video_codec == "h264"
    assert result.audio_codec == "aac"
    assert (result.width, result.height) == (1920, 1080)


def test_probe_rejects_vp9_opus(probe, ffprobe_vp9_opus_payload) -> None:
    assert probe.parse(ffprobe_vp9_opus_payload).compatible is False


@pytest.mark.parametrize(
    ("source_type", "url", "requires_rtsp_tcp"),
    [
        ("hls", "https://fixture/live/index.m3u8", False),
        ("http_stream", "http://fixture/live/channel.ts", False),
        ("http_stream", "https://fixture/live/channel.ts", False),
        ("rtsp", "rtsp://fixture/source/cctv1", True),
    ],
)
def test_probe_builds_supported_input_commands(source_probe, source_type, url, requires_rtsp_tcp) -> None:
    command = source_probe.build_command(source_type, url)
    assert ("-rtsp_transport" in command) is requires_rtsp_tcp
```

- [ ] **Step 2: Run probe tests and verify failures**

Run: `docker compose run --rm api pytest tests/test_probe.py -q`

Expected: FAIL because `SourceProbe` is absent.

- [ ] **Step 3: Implement bounded FFprobe execution**

Invoke FFprobe with a 15-second timeout, JSON output, explicit protocol allow-list and decrypted credentials. For RTSP inputs pass TCP transport. Terminate the process group on timeout and return a structured Chinese error without exposing credentials.

- [ ] **Step 4: Implement MediaMTX Control API adapter**

Use internal URL `http://mediamtx:9997/v3`. Convert 404/not-ready responses into `False`; preserve connection and schema errors as typed service failures for health reporting.

- [ ] **Step 5: Expose source probe route and run tests**

Run: `docker compose run --rm api pytest tests/test_probe.py -q`

Expected: PASS for codec compatibility plus HLS, HTTP/HTTPS continuous stream and RTSP-over-TCP command construction.

- [ ] **Step 6: Commit source inspection**

```powershell
git add apps/api/src/iptv_api/services/probe.py apps/api/src/iptv_api/services/mediamtx.py apps/api/src/iptv_api/routes/admin_content.py apps/api/tests/test_probe.py
git commit -m "媒体：增加直播源检测与MediaMTX状态查询"
```

### Task 5: FFmpeg Stream Supervisor

**Files:**
- Create: `apps/api/src/iptv_api/services/streams.py`
- Create: `apps/api/tests/test_streams.py`
- Modify: `apps/api/src/iptv_api/main.py`

**Interfaces:**
- Produces: the `StreamSpec` and `StreamManager` contracts declared above.
- Consumes: `MediaMtxClient.path_ready(path)` and encrypted source credentials.

- [ ] **Step 1: Write failing command and retry-state tests**

```python
def test_command_uses_copy_and_tcp(stream_manager, stream_spec) -> None:
    command = stream_manager.build_command(stream_spec, "/live/cctv1")
    assert command[command.index("-c") + 1] == "copy"
    assert "-rtsp_transport" in command
    assert command[-1] == "rtsp://mediamtx:8554/live/cctv1"
    assert "libx264" not in command


@pytest.mark.parametrize("source_type", ["hls", "http_stream", "rtsp"])
def test_command_supports_each_input_type(stream_manager, stream_spec, source_type) -> None:
    command = stream_manager.build_command(replace(stream_spec, source_type=source_type), "/live/cctv1")
    assert "-c" in command and command[command.index("-c") + 1] == "copy"


def test_retry_schedule_is_bounded() -> None:
    assert retry_delay(0) == 1
    assert retry_delay(1) == 2
    assert retry_delay(2) == 5
    assert retry_delay(3) == 10
    assert retry_delay(4) == 30
    assert retry_delay(20) == 30
```

- [ ] **Step 2: Run stream tests and verify failures**

Run: `docker compose run --rm api pytest tests/test_streams.py -q`

Expected: FAIL because the supervisor is absent.

- [ ] **Step 3: Implement exact FFmpeg process creation**

Build argument arrays without shell interpolation. Use source-specific input flags, `-map 0:v:0`, optional `-map 0:a:0?`, `-c copy`, `-f rtsp`, output `-rtsp_transport tcp`, and the MediaMTX URL. Redact source credentials from stored/logged command representations.

- [ ] **Step 4: Implement per-channel lifecycle and backoff**

Use one asyncio task and one child process per production channel. Persist `starting`, `running`, `reconnecting`, `error` and retry counts. A failed channel task must not cancel siblings. On application shutdown, terminate children gracefully, then kill after a five-second timeout.

- [ ] **Step 5: Restore published streams on startup**

On FastAPI lifespan startup, read the current published snapshot, decrypt its private source section, and start enabled channels only after MediaMTX health succeeds.

- [ ] **Step 6: Run stream tests**

Run: `docker compose run --rm api pytest tests/test_streams.py -q`

Expected: PASS, including child-exit/retry tests using a fake process factory.

- [ ] **Step 7: Commit orchestration**

```powershell
git add apps/api/src/iptv_api/services/streams.py apps/api/src/iptv_api/main.py apps/api/tests/test_streams.py
git commit -m "媒体：实现常驻拉流与断流重连管理"
```

### Task 6: Atomic Publish and Rollback

**Files:**
- Create: `apps/api/src/iptv_api/services/publish.py`
- Create: `apps/api/src/iptv_api/routes/admin_publish.py`
- Create: `apps/api/tests/test_publish.py`
- Modify: `apps/api/src/iptv_api/main.py`

**Interfaces:**
- Produces: `PublishService.publish(actor_id) -> PublishedVersionRead`.
- Produces: `POST /api/v1/admin/publish`, `GET /api/v1/admin/publish/current`, `GET /api/v1/admin/publish/jobs/{id}`.
- Consumes: `SourceProbe`, `StreamManager`, `WsHub`.

- [ ] **Step 1: Write failing success and rollback tests**

```python
async def test_publish_switches_version_only_after_candidate_ready(publish_service, stream_manager) -> None:
    version = await publish_service.publish(ACTOR_ID)
    assert version.version == 2
    stream_manager.wait_ready.assert_awaited()
    stream_manager.activate.assert_awaited()


async def test_failed_candidate_keeps_old_version(publish_service, repository, stream_manager) -> None:
    stream_manager.wait_ready.side_effect = TimeoutError("候选流未就绪")
    with pytest.raises(PublishRejected):
        await publish_service.publish(ACTOR_ID)
    assert (await repository.current_version()).version == 1
```

- [ ] **Step 2: Run publish tests and verify failures**

Run: `docker compose run --rm api pytest tests/test_publish.py -q`

Expected: FAIL because publication orchestration is absent.

- [ ] **Step 3: Implement the publication mutex and snapshot builder**

Use a PostgreSQL advisory lock so multiple API workers cannot publish concurrently. Build a public terminal payload and an encrypted private source payload, assign the next integer version, and persist it as a non-current candidate.

- [ ] **Step 4: Implement candidate validation and cutover**

Probe all enabled draft sources. Start changed sources at `/_candidate/{job_id}/{slug}` and wait up to 20 seconds for each MediaMTX path. If every candidate is ready, replace changed production publishers, verify `/live/{slug}`, atomically mark the candidate current, then stop removed channels.

- [ ] **Step 5: Implement rollback and notifications**

On any failure, stop candidate publishers, restore the previous production specs, leave the old version current, write a Chinese failure audit row, and send no WebSocket version event. On success, broadcast `{"type":"config_published","version":N}` within the same publish request lifecycle.

- [ ] **Step 6: Run publish tests**

Run: `docker compose run --rm api pytest tests/test_publish.py -q`

Expected: PASS for successful, timeout, partial-failure and duplicate-click cases.

- [ ] **Step 7: Commit publication**

```powershell
git add apps/api/src/iptv_api/services/publish.py apps/api/src/iptv_api/routes/admin_publish.py apps/api/src/iptv_api/main.py apps/api/tests/test_publish.py
git commit -m "后端：实现统一发布与拉流回滚事务"
```

### Task 7: Terminal Registration, Configuration and WebSocket

**Files:**
- Create: `apps/api/src/iptv_api/services/terminal_config.py`
- Create: `apps/api/src/iptv_api/services/ws_hub.py`
- Create: `apps/api/src/iptv_api/routes/terminal.py`
- Create: `apps/api/tests/test_terminals.py`
- Modify: `apps/api/src/iptv_api/main.py`

**Interfaces:**
- Produces: `POST /api/v1/terminal/register`.
- Produces: `GET /api/v1/terminal/config`, `POST /api/v1/terminal/heartbeat`, `GET /api/v1/terminal/version`.
- Produces: `/ws/terminal?device_id={uuid}&token={token}`.

- [ ] **Step 1: Write failing registration and configuration privacy tests**

```python
def test_registration_returns_stable_credentials(client) -> None:
    response = client.post("/api/v1/terminal/register", json={"installation_id": "install-1", "app_version": "1.0.0"})
    assert response.status_code == 201
    assert UUID(response.json()["device_id"])
    assert response.json()["token"]


def test_terminal_config_never_contains_upstream_source(terminal_client) -> None:
    payload = terminal_client.get("/api/v1/terminal/config").json()
    serialized = json.dumps(payload)
    assert "source_url" not in serialized
    assert "source_password" not in serialized


def test_publish_event_contains_only_type_and_version(terminal_ws, publish_version) -> None:
    assert terminal_ws.receive_json() == {
        "type": "config_published",
        "version": publish_version.version,
    }
```

- [ ] **Step 2: Run terminal tests and verify failures**

Run: `docker compose run --rm api pytest tests/test_terminals.py -q`

Expected: FAIL because terminal routes are absent.

- [ ] **Step 3: Implement idempotent auto-registration and scoped terminal tokens**

Hash stored terminal tokens, return a new token only on first registration, and bind it to `device_id`. Reject a token presented for another device. Do not use terminal tokens for RTSP.

- [ ] **Step 4: Implement public configuration projection**

Return only the current published public snapshot, server time, asset URLs, enabled announcement schedules, and RTSP host/port/path. Use configured public RTSP host when set; otherwise derive the host from the terminal's configured API request host.

- [ ] **Step 5: Implement heartbeat and WebSocket hub**

Persist IP, Android version, app version, channel, configuration version and `last_seen_at`. Mark terminals offline in queries when `last_seen_at` is older than 90 seconds. Authenticate WebSocket connections and support version broadcasts plus ping/pong cleanup.

- [ ] **Step 6: Run terminal tests**

Run: `docker compose run --rm api pytest tests/test_terminals.py -q`

Expected: PASS, including WebSocket broadcast and reconnect tests.

- [ ] **Step 7: Commit terminal services**

```powershell
git add apps/api/src/iptv_api/services/terminal_config.py apps/api/src/iptv_api/services/ws_hub.py apps/api/src/iptv_api/routes/terminal.py apps/api/src/iptv_api/main.py apps/api/tests/test_terminals.py
git commit -m "后端：实现终端注册配置心跳与主动推送"
```

### Task 8: Runtime APIs, Logs and Windows Lifecycle Scripts

**Files:**
- Create: `apps/api/src/iptv_api/routes/admin_runtime.py`
- Modify: `apps/api/src/iptv_api/main.py`
- Modify: `apps/api/tests/test_health.py`
- Create: `scripts/dev.ps1`
- Create: `scripts/stop.ps1`
- Create: `scripts/status.ps1`
- Modify: `compose.yaml`

**Interfaces:**
- Produces: `/api/v1/admin/runtime/summary`, `/streams`, `/terminals`, `/logs`.
- Produces: one-command stack lifecycle on Windows.

- [ ] **Step 1: Write failing readiness and runtime summary tests**

```python
def test_readiness_reports_dependency_failure(client, broken_mediamtx) -> None:
    response = client.get("/health/ready")
    assert response.status_code == 503
    assert response.json()["dependencies"]["mediamtx"] == "down"
```

- [ ] **Step 2: Run health tests and verify failures**

Run: `docker compose run --rm api pytest tests/test_health.py -q`

Expected: FAIL because dependency readiness is not implemented.

- [ ] **Step 3: Implement aggregate runtime and paginated logs**

Read MediaMTX paths/sessions, stream runtime rows and terminal heartbeats. Return channel counts, RTSP sessions, aggregate bitrate and recent errors. Paginate logs by cursor and filter by level, channel, terminal and time.

- [ ] **Step 4: Implement lifecycle scripts**

`dev.ps1` validates Docker availability, creates `.env` from `.env.example` only when absent, builds and starts Compose, runs migrations, and prints `http://localhost:8080`. `status.ps1` prints container health plus HTTP and RTSP port probes. `stop.ps1` runs `docker compose stop` without deleting volumes.

- [ ] **Step 5: Run complete backend verification**

Run: `docker compose run --rm api pytest -q`

Expected: all backend tests PASS.

Run: `powershell -ExecutionPolicy Bypass -File scripts/status.ps1`

Expected: PostgreSQL, API, MediaMTX and Nginx report healthy; HTTP 8080 and TCP 8554 are reachable.

- [ ] **Step 6: Commit runtime operations**

```powershell
git add apps/api/src/iptv_api/routes/admin_runtime.py apps/api/src/iptv_api/main.py apps/api/tests/test_health.py scripts compose.yaml
git commit -m "运维：补充运行监控与Windows启停脚本"
```

## Backend Plan Completion Gate

Run:

```powershell
docker compose config
docker compose run --rm api pytest -q
powershell -ExecutionPolicy Bypass -File scripts/status.ps1
git status --short
```

Expected: Compose validates, all tests pass, services are healthy, and only intentional changes are present.
