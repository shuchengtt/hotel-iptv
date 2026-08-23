# Channel Time-Based Catch-Up Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Record every enabled published channel locally for 12 hours and deliver minute-selectable catch-up playback, recording administration, and 20-session replay capacity to both Android TV variants without allowing recording failures to affect live television.

**Architecture:** Keep the existing live MediaMTX critical path unchanged. A profile-scoped Recorder MediaMTX pulls the local RTSP/TCP paths, writes one-minute fMP4 segments to an additional Windows disk, and serves recorded blocks through Nginx. A profile-scoped recording manager owns disk inspection and finalized-file cleanup. The main FastAPI service coordinates recorder paths from the current published snapshot, exposes terminal/admin metadata APIs, and never proxies media bytes or mounts the recording disk.

**Tech Stack:** MediaMTX 1.17.1, Docker Compose, FastAPI, Python 3.12, Nginx, Vue 3, Element Plus, Vitest, Kotlin/Compose/Media3, Java/Android Views/ExoPlayer 2.18.7, PowerShell, FFmpeg load tools.

**Spec:** `docs/superpowers/specs/2026-08-23-channel-catchup-design.md`

## Global Constraints

- Retention is fixed at 12 hours for this release.
- Every enabled channel in the current published snapshot is recorded; drafts never change recorder paths.
- Recording is stream copy only. Do not add codec transcoding or a second upstream Internet pull.
- Recorder sources use the live MediaMTX Docker-network address and RTSP over TCP.
- Recorder MediaMTX and recording manager are optional profile services. Their absence must not fail main API/Nginx readiness or live publication.
- The main API and Nginx must not bind-mount `IPTV_RECORDINGS_PATH`.
- Nginx must resolve the optional recorder upstream at request time so it starts when the recording profile is absent.
- Playback bytes flow directly from Recorder MediaMTX through Nginx. Python APIs return metadata and URLs only.
- API timestamps are UTC RFC 3339; all UI displays use `Asia/Shanghai`.
- Modern Android remains `minSdk 28`. Legacy remains `minSdk 19`, Java 8, ExoPlayer 2.18.7, and v1/v2 signed.
- UI text remains Simplified Chinese and TV interaction remains landscape and DPAD operable.
- Preserve the existing uncommitted `apps/android-tv/app/build.gradle.kts` change and do not stage `artifacts/` wholesale.

---

### Task 1: Add Isolated Recorder MediaMTX Infrastructure

**Files:**
- Create: `infra/recorder-mediamtx/mediamtx.yml`
- Create: `infra/recorder-mediamtx/test_config.py`
- Create: `compose.recording.yaml`
- Modify: `infra/nginx/default.conf`
- Modify: `infra/nginx/test_config.py`
- Modify: `apps/api/tests/test_operations.py`

**Interfaces:**
- Produces profile service `recorder-mediamtx` on the private backend network.
- Produces internal Control API `http://recorder-mediamtx:9997/v3` and playback server `http://recorder-mediamtx:9996`.
- Produces same-origin hotel-LAN playback path `/playback/` without publishing recorder ports.

- [ ] **Step 1: Write failing configuration tests**

Assert the recorder configuration enables the API and playback server, disables unnecessary output servers, records fMP4 under `/recordings/%path/`, uses `1s` parts, `1m` segments, `12h` deletion, and grants the private anonymous user `api` and `playback` actions.

Extend Compose tests to require:

- `profiles: [recording]` on the recorder.
- `compose.recording.yaml` requires `IPTV_RECORDINGS_PATH` and mounts it only into recording-profile services.
- The base `compose.yaml` renders and starts without reading the recording override or requiring the disk variable.
- No published `9996` or `9997` host port.
- No recording mount on `mediamtx`, `api`, or `nginx`.

Extend Nginx tests to require Docker DNS resolution through `resolver 127.0.0.11` and a variable-based `proxy_pass` under `/playback/`. A literal startup-resolved `proxy_pass http://recorder-mediamtx:9996` is forbidden because it would stop Nginx when the optional service is absent.

- [ ] **Step 2: Run focused tests and verify failure**

```powershell
python infra/recorder-mediamtx/test_config.py
python infra/nginx/test_config.py
Push-Location apps/api; pytest tests/test_operations.py -q; Pop-Location
```

Expected: recorder files/services and `/playback/` assertions fail.

- [ ] **Step 3: Add the pinned recorder configuration**

Use a dedicated config with no static recording paths. Dynamic paths are added by the coordinator later. Set:

```yaml
api: true
apiAddress: :9997
playback: true
playbackAddress: :9996
rtsp: false
rtmp: false
hls: false
webrtc: false
srt: false
pathDefaults:
  record: true
  recordPath: /recordings/%path/%Y-%m-%d_%H-%M-%S-%f
  recordFormat: fmp4
  recordPartDuration: 1s
  recordMaxPartSize: 50M
  recordSegmentDuration: 1m
  recordDeleteAfter: 12h
paths: {}
```

Keep API and playback authorization internal to the backend network. Do not expose an RTSP server on the recorder; it acts as an RTSP client of live MediaMTX.

- [ ] **Step 4: Add Compose and Nginx wiring**

Add `recorder-mediamtx` in `compose.recording.yaml` with `profiles: [recording]`, the pinned `1.17.1` image, configuration mount, required recording mount, backend network, and restart policy. Do not place the service or its required path interpolation in base `compose.yaml`, and do not add it to the hard `depends_on` graph for API or Nginx.

Use Nginx runtime DNS:

```nginx
resolver 127.0.0.11 valid=10s ipv6=off;
location /playback/ {
    set $recorder_playback recorder-mediamtx:9996;
    proxy_pass http://$recorder_playback/;
    proxy_http_version 1.1;
    proxy_buffering off;
}
```

Preserve query strings and allow long streamed responses. Do not expose directory indexes or recorder control endpoints.

- [ ] **Step 5: Verify static configuration**

```powershell
python infra/recorder-mediamtx/test_config.py
python infra/nginx/test_config.py
Push-Location apps/api; pytest tests/test_operations.py -q; Pop-Location
$env:IPTV_RECORDINGS_PATH = 'C:\temp\iptv-recording-config-test'
docker compose -f compose.yaml -f compose.recording.yaml --profile recording config --quiet
Remove-Item Env:IPTV_RECORDINGS_PATH
```

Expected: all focused tests pass and Compose renders without starting services.

- [ ] **Step 6: Commit recorder infrastructure**

```powershell
git add compose.recording.yaml infra/recorder-mediamtx infra/nginx/default.conf infra/nginx/test_config.py apps/api/tests/test_operations.py
git commit -m "媒体：增加隔离的频道录像服务"
```

### Task 2: Implement the Recording Storage Manager

**Files:**
- Create: `apps/api/src/iptv_api/services/recording_storage.py`
- Create: `apps/api/src/iptv_api/recording_manager.py`
- Create: `apps/api/tests/test_recording_storage.py`
- Create: `apps/api/tests/test_recording_manager.py`
- Modify: `apps/api/src/iptv_api/config.py`
- Modify: `compose.recording.yaml`

**Interfaces:**
- Produces internal `GET /internal/v1/storage`.
- Produces internal `GET /internal/v1/channels` for filesystem-derived last-write data.
- Produces internal `POST /internal/v1/cleanup` with optional channel paths and cutoff.
- Produces `RecordingStorage` operations restricted to one resolved root.

- [ ] **Step 1: Write failing storage service tests**

Use temporary directories matching `%path/YYYY-MM-DD_HH-MM-SS-microseconds.mp4`. Verify:

- Total/used/free space is returned through an injected disk-usage provider.
- Paths outside the configured root and traversal components are rejected.
- Files are ordered by parsed UTC start time, not client names.
- The newest segment in every channel directory is always excluded from deletion.
- Cleanup filters by channel and cutoff and reports deleted files, skipped active files, and reclaimed bytes.
- Emergency cleanup removes globally oldest finalized files until a target free-space margin is reached.
- Missing root, unwritable root, malformed files, and concurrent disappearance produce stable states instead of uncaught errors.

- [ ] **Step 2: Run tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_recording_storage.py tests/test_recording_manager.py -q
Pop-Location
```

Expected: imports fail for the new storage manager.

- [ ] **Step 3: Implement bounded filesystem operations**

Use `Path.resolve(strict=False)` and require every candidate path to remain below the configured root. Never accept an absolute file path from a request. Channel scopes are validated MediaMTX path names and mapped to root-relative directories.

Treat the newest `.mp4` file under each channel as active even if metadata is stale. This intentionally leaves at most one segment per channel during a full manual clear and prevents deleting an open MediaMTX segment.

Define capacity states `normal`, `warning`, `paused`, `offline`, and `error`. Calculate the pause threshold as `max(50 * 1024**3, total_bytes // 10)`.

- [ ] **Step 4: Expose the private FastAPI application**

Create a separate FastAPI app object in `iptv_api.recording_manager`; do not include these internal routes in the main API. Requests use strict Pydantic models and return only normalized paths, sizes, timestamps, and status.

Add a `recording-manager` profile service using the API image with:

```yaml
command: ["uvicorn", "iptv_api.recording_manager:app", "--host", "0.0.0.0", "--port", "8010"]
```

Mount the recording path read-write only on this service and Recorder MediaMTX. Expose no host port.

- [ ] **Step 5: Run tests and render Compose**

```powershell
Push-Location apps/api
pytest tests/test_recording_storage.py tests/test_recording_manager.py -q
Pop-Location
$env:IPTV_RECORDINGS_PATH = 'C:\temp\iptv-recording-config-test'
docker compose -f compose.yaml -f compose.recording.yaml --profile recording config --quiet
Remove-Item Env:IPTV_RECORDINGS_PATH
```

- [ ] **Step 6: Commit the storage manager**

```powershell
git add compose.recording.yaml apps/api/src/iptv_api/config.py apps/api/src/iptv_api/recording_manager.py apps/api/src/iptv_api/services/recording_storage.py apps/api/tests/test_recording_storage.py apps/api/tests/test_recording_manager.py
git commit -m "后端：实现录像磁盘状态与安全清理"
```

### Task 3: Add Recorder Control, Playback, and Manager Clients

**Files:**
- Modify: `apps/api/src/iptv_api/services/mediamtx.py`
- Create: `apps/api/src/iptv_api/services/recordings.py`
- Create: `apps/api/tests/test_recordings.py`
- Modify: `apps/api/tests/test_probe.py`
- Modify: `apps/api/src/iptv_api/config.py`

**Interfaces:**
- Produces `RecorderControlClient.list_path_configs/add_path/replace_path/delete_path` against MediaMTX 1.17.1 `/v3/config/paths/*`.
- Produces `RecorderPlaybackClient.list_timespans(path, start, end)` against `/list`.
- Produces `RecordingManagerClient.storage/channels/cleanup`.
- Produces pure `merge_timespans`, `recording_gaps`, and `build_playback_blocks` functions.

- [ ] **Step 1: Write failing client and interval tests**

Cover URL encoding for path names containing `/`, exact HTTP methods, JSON body schema, pagination, 404 handling, transport failures, malformed schemas, RFC 3339 offset normalization, overlapping/adjacent interval merging, one-second jitter tolerance, gap generation, 12-hour clamping, and 30-minute playback block splitting.

Verify generated playback URLs include encoded `path`, `start`, `duration`, and `format=mp4`, and are rooted at `/playback/get` rather than an internal hostname.

- [ ] **Step 2: Run focused tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_recordings.py tests/test_probe.py -q
Pop-Location
```

- [ ] **Step 3: Generalize the HTTP transport safely**

Extend the existing urllib transport with a bounded `request(method, url, body=None)` interface while preserving current `MediaMtxClient` behavior and tests. Send JSON using fixed method values, `Content-Type: application/json`, and five-second timeouts. Never shell or concatenate untrusted paths.

Use the verified MediaMTX 1.17.1 endpoints:

- `GET /v3/config/paths/list`
- `POST /v3/config/paths/add/{name}`
- `POST /v3/config/paths/replace/{name}`
- `DELETE /v3/config/paths/delete/{name}`

- [ ] **Step 4: Implement interval and playback block logic**

Represent all intervals as immutable UTC-aware values. Discard non-positive durations. Merge overlap and jitter no greater than one second. Split only inside continuous intervals; never bridge a real gap. Start the first block at the requested instant and cap every block at 1,800 seconds.

- [ ] **Step 5: Run tests**

```powershell
Push-Location apps/api
pytest tests/test_recordings.py tests/test_probe.py -q
Pop-Location
```

- [ ] **Step 6: Commit clients and domain logic**

```powershell
git add apps/api/src/iptv_api/config.py apps/api/src/iptv_api/services/mediamtx.py apps/api/src/iptv_api/services/recordings.py apps/api/tests/test_recordings.py apps/api/tests/test_probe.py
git commit -m "后端：增加录像服务客户端与时间区间逻辑"
```

### Task 4: Reconcile Published Channels into Recorder MediaMTX

**Files:**
- Create: `apps/api/src/iptv_api/services/recording_coordinator.py`
- Create: `apps/api/tests/test_recording_coordinator.py`
- Modify: `apps/api/src/iptv_api/main.py`
- Modify: `apps/api/src/iptv_api/services/publish.py`
- Modify: `apps/api/src/iptv_api/routes/admin_publish.py`
- Modify: `apps/api/tests/test_publish.py`
- Modify: `apps/api/tests/test_health.py`

**Interfaces:**
- Produces `RecordingSpec(channel_id, path, source_url)` from current published channels.
- Produces `RecordingCoordinator.start/request_reconcile/shutdown/status`.
- Consumes recorder control and recording-manager capacity clients.

- [ ] **Step 1: Write failing coordinator tests**

Verify the coordinator:

- Loads only channels from `CurrentPublishedVersion.public_payload.channels`.
- Uses source `rtsp://mediamtx:8554/{media_path}` and `rtspTransport: tcp`.
- Adds missing paths, replaces changed paths, and deletes stale recorder paths.
- Sets `sourceOnDemand: false` and recording enabled under normal capacity.
- Sets `record: false` when storage state is paused and restores it after recovery.
- Retries recorder/manager failures without raising into live startup.
- Coalesces repeated publish notifications.
- Cancels and joins its background task on API shutdown.

- [ ] **Step 2: Write failing publication isolation tests**

Assert a committed live publication still returns success when `request_reconcile` or the recorder is unavailable. The audit result remains `发布成功`; recording status records the pending sync separately. Assert the normal live rollback behavior is unchanged for actual stream activation failures.

- [ ] **Step 3: Run focused tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_recording_coordinator.py tests/test_publish.py tests/test_health.py -q
Pop-Location
```

- [ ] **Step 4: Implement startup and periodic reconciliation**

Create clients and coordinator in the main lifespan, but do not call recorder readiness as a main startup prerequisite. Start a 30-second reconciliation loop after live stream restoration. Store status on `app.state.recording_coordinator`.

After the publication transaction commits, call `request_reconcile()` without awaiting recorder network work. A recorder outage must not modify the publication response, current-version pointer, stream manager, or WebSocket broadcast.

- [ ] **Step 5: Implement capacity pause and recovery**

When the manager reports below the pause threshold, request emergency finalized-file cleanup, then patch desired recorder paths with `record: false` if the safe margin is still unavailable. Restore `record: true` when capacity is normal. Keep source path membership synchronized even while paused.

- [ ] **Step 6: Run focused and regression tests**

```powershell
Push-Location apps/api
pytest tests/test_recording_coordinator.py tests/test_publish.py tests/test_health.py tests/test_streams.py -q
Pop-Location
```

- [ ] **Step 7: Commit coordination**

```powershell
git add apps/api/src/iptv_api/main.py apps/api/src/iptv_api/routes/admin_publish.py apps/api/src/iptv_api/services/publish.py apps/api/src/iptv_api/services/recording_coordinator.py apps/api/tests/test_recording_coordinator.py apps/api/tests/test_publish.py apps/api/tests/test_health.py
git commit -m "后端：按已发布频道协调本地录像"
```

### Task 5: Expose Terminal Catch-Up Range and Manifest APIs

**Files:**
- Create: `apps/api/src/iptv_api/routes/terminal_catchup.py`
- Create: `apps/api/tests/test_terminal_catchup.py`
- Modify: `apps/api/src/iptv_api/main.py`
- Modify: `apps/api/src/iptv_api/routes/terminal.py`

**Interfaces:**
- Produces `GET /api/v1/terminal/channels/{channel_id}/catchup/ranges`.
- Produces `GET /api/v1/terminal/channels/{channel_id}/catchup/manifest?start=...`.
- Requires the existing terminal bearer token and `X-Device-Id` contract.

- [ ] **Step 1: Write failing route tests**

Cover authentication, current-published-channel lookup, disabled/removed channel rejection, UTC query window, merged ranges, gaps, empty recording state, recorder unavailable, future/expired start rejection, start-inside-gap rejection, 30-minute block URLs, next interval after a gap, and no leakage of internal recorder hostnames.

Use stable error codes in response bodies:

- `RECORDER_UNAVAILABLE`
- `NO_RECORDING`
- `TIME_EXPIRED`
- `TIME_IN_FUTURE`
- `RECORDING_GAP`

- [ ] **Step 2: Run tests and verify 404 failures**

```powershell
Push-Location apps/api
pytest tests/test_terminal_catchup.py -q
Pop-Location
```

- [ ] **Step 3: Implement strict response models**

Return snake_case JSON with UTC RFC 3339 values. A ranges response contains `channel_id`, `window_start`, `window_end`, `earliest`, `latest`, `ranges`, `gaps`, and `status`. A manifest contains `requested_start`, `actual_start`, `latest`, `blocks`, and `next_available_start`.

Do not accept a raw MediaMTX path. Resolve `channel_id` through the current published payload and pass only its normalized `media_path` to the playback client.

- [ ] **Step 4: Register routes and run terminal regressions**

```powershell
Push-Location apps/api
pytest tests/test_terminal_catchup.py tests/test_terminals.py -q
Pop-Location
```

- [ ] **Step 5: Commit terminal APIs**

```powershell
git add apps/api/src/iptv_api/main.py apps/api/src/iptv_api/routes/terminal.py apps/api/src/iptv_api/routes/terminal_catchup.py apps/api/tests/test_terminal_catchup.py
git commit -m "后端：提供终端频道回看接口"
```

### Task 6: Add Recording Administration APIs

**Files:**
- Create: `apps/api/src/iptv_api/routes/admin_recordings.py`
- Create: `apps/api/tests/test_admin_recordings.py`
- Modify: `apps/api/src/iptv_api/main.py`
- Modify: `apps/api/src/iptv_api/services/audit.py`

**Interfaces:**
- Produces `GET /api/v1/admin/recordings/overview`.
- Produces `GET /api/v1/admin/recordings/channels`.
- Produces CSRF-protected `POST /api/v1/admin/recordings/cleanup`.

- [ ] **Step 1: Write failing admin API tests**

Cover authenticated overview, anonymous rejection, all five capacity states, estimated writable time, published-channel ordering, recorder pending-sync status, merged ranges, gap counts, last write timestamps, service-unavailable degradation, cleanup CSRF, channel/cutoff validation, active-file skipping, reclaimed bytes, and audit details.

- [ ] **Step 2: Run tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_admin_recordings.py -q
Pop-Location
```

- [ ] **Step 3: Implement overview and per-channel aggregation**

Combine coordinator state, manager capacity, current published channels, recorder time spans, and last-write data. Do not mark main API readiness down when these dependencies fail. Return a recording-specific `service_error` and preserve successful HTTP responses where partial data remains meaningful.

- [ ] **Step 4: Implement immediate cleanup**

Accept channel IDs and/or an aware cutoff timestamp. Map IDs to current recorder paths server-side. Require explicit non-empty scope. Forward only normalized paths to the manager and record `recording.cleanup` in `AuditLog` with selected channels, cutoff, deleted count, skipped count, and reclaimed bytes.

- [ ] **Step 5: Run tests**

```powershell
Push-Location apps/api
pytest tests/test_admin_recordings.py tests/test_auth.py tests/test_runtime.py -q
Pop-Location
```

- [ ] **Step 6: Commit admin APIs**

```powershell
git add apps/api/src/iptv_api/main.py apps/api/src/iptv_api/routes/admin_recordings.py apps/api/src/iptv_api/services/audit.py apps/api/tests/test_admin_recordings.py
git commit -m "后端：增加录像状态与清理接口"
```

### Task 7: Build the Recording Management Web Experience

**Files:**
- Modify: `apps/admin-web/src/types/contracts.ts`
- Modify: `apps/admin-web/src/api/admin.ts`
- Modify: `apps/admin-web/src/api/admin.spec.ts`
- Create: `apps/admin-web/src/components/RecordingTimePicker.vue`
- Create: `apps/admin-web/src/components/RecordingPreviewDialog.vue`
- Create: `apps/admin-web/src/components/RecordingPreviewDialog.spec.ts`
- Create: `apps/admin-web/src/views/RecordingsView.vue`
- Create: `apps/admin-web/src/views/RecordingsView.spec.ts`
- Modify: `apps/admin-web/src/router/index.ts`
- Modify: `apps/admin-web/src/layouts/AdminLayout.vue`
- Modify: `apps/admin-web/src/styles/index.css`

**Interfaces:**
- Produces `/recordings` route and `录像管理` navigation item.
- Consumes the three admin recording endpoints.

- [ ] **Step 1: Write failing API mapping tests**

Add camelCase contracts for overview, per-channel status, playable ranges, gaps, and cleanup results. Assert snake_case response mapping, UTC string preservation, cleanup payload serialization, and error-detail mapping.

- [ ] **Step 2: Write failing component tests**

Cover normal/offline/paused/error summaries, capacity formatting, deterministic channel ordering, unavailable range display, one-minute selection, yesterday/today crossing, preview URL loading, distinct preview errors, cleanup scope confirmation, cleanup refresh, and visible-loading polling pause.

- [ ] **Step 3: Run focused tests and verify failure**

```powershell
Push-Location apps/admin-web
pnpm test -- src/api/admin.spec.ts src/views/RecordingsView.spec.ts src/components/RecordingPreviewDialog.spec.ts
Pop-Location
```

- [ ] **Step 4: Implement API and page structure**

Use an unframed summary band followed by one channel table. Do not nest cards. Add status icons and text, a capacity progress bar, and actions with Element Plus icons and tooltips. The preview dialog is centered and keeps stable dimensions while loading or failing.

Time controls use date/hour/minute selectors; unavailable minutes are disabled. Native `<video>` playback receives the first API-generated standard MP4 block URL. Preview errors distinguish disk offline, recorder unavailable, no recording, expired time, source gap, and media load failure.

- [ ] **Step 5: Implement cleanup confirmation**

Display exact channel names and cutoff before submitting. Cleanup executes immediately with CSRF through the existing HTTP client. On completion, report reclaimed size and refresh overview, channels, and preview ranges.

- [ ] **Step 6: Run frontend verification**

```powershell
Push-Location apps/admin-web
pnpm test
pnpm build
Pop-Location
```

- [ ] **Step 7: Commit the admin UI**

```powershell
git add apps/admin-web/src/api apps/admin-web/src/types/contracts.ts apps/admin-web/src/components/RecordingTimePicker.vue apps/admin-web/src/components/RecordingPreviewDialog.vue apps/admin-web/src/components/RecordingPreviewDialog.spec.ts apps/admin-web/src/views/RecordingsView.vue apps/admin-web/src/views/RecordingsView.spec.ts apps/admin-web/src/router/index.ts apps/admin-web/src/layouts/AdminLayout.vue apps/admin-web/src/styles/index.css
git commit -m "管理端：增加频道录像管理页面"
```

### Task 8: Add Windows Recording-Disk Watch and Recovery

**Files:**
- Modify: `.env.example`
- Create: `scripts/recording-watch.ps1`
- Create: `scripts/recording-watch.tests.ps1`
- Create: `scripts/register-recording-watch-task.ps1`
- Modify: `scripts/dev.ps1`
- Modify: `scripts/stop.ps1`
- Modify: `scripts/status.ps1`

**Interfaces:**
- Consumes `IPTV_RECORDINGS_PATH` from `.env` or the current process.
- Produces one workspace-scoped watcher process and PID metadata under `.runtime/`.
- Starts/stops only `recorder-mediamtx` and `recording-manager` based on disk availability.

- [ ] **Step 1: Write failing PowerShell tests**

Dot-source the watcher in test mode and inject command delegates. Verify literal-path resolution, NTFS directory writability checks, 30-second default polling, start-on-available, stop-on-missing, no repeated Compose calls when state is unchanged, recovery after reappearance, PID ownership checks, and refusal to operate on an empty/root/unresolved path.

- [ ] **Step 2: Run tests and verify failure**

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
```

- [ ] **Step 3: Implement the watcher**

Read `.env` without executing it. Resolve the configured path and require a non-root directory. Probe writability using a uniquely named temporary file inside that directory and remove only that exact file with `Remove-Item -LiteralPath`.

When available, run:

```powershell
docker compose -f compose.yaml -f compose.recording.yaml --profile recording up -d recorder-mediamtx recording-manager
```

When unavailable after being active, stop only those two services. Never run `docker compose down`, delete volumes, or stop main MediaMTX/API/Nginx.

- [ ] **Step 4: Integrate process lifecycle**

`dev.ps1` starts the watcher with `Start-Process -WindowStyle Hidden` and records its PID. `stop.ps1` verifies that the PID command line belongs to this workspace before stopping it. `status.ps1` reports watcher, disk, recorder, manager, and live service state independently.

The registration helper creates a Windows scheduled task for the current workspace only after validating the absolute script path. It must be explicit and idempotent; normal development startup does not silently create a scheduled task.

- [ ] **Step 5: Run script tests and startup dry checks**

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/status.ps1
```

- [ ] **Step 6: Commit watcher scripts**

```powershell
git add .env.example scripts/dev.ps1 scripts/stop.ps1 scripts/status.ps1 scripts/recording-watch.ps1 scripts/recording-watch.tests.ps1 scripts/register-recording-watch-task.ps1
git commit -m "运维：增加录像磁盘监控与自动恢复"
```

### Task 9: Add Modern Android Catch-Up Data and State Logic

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/CatchupModels.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/CatchupRepository.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/CatchupTimeline.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/data/CatchupRepositoryTest.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/player/CatchupTimelineTest.kt`

**Interfaces:**
- Produces typed range, gap, block, manifest, and error models.
- Produces authenticated `fetchCatchupRanges` and `fetchCatchupManifest` calls.
- Produces pure absolute-time seek and channel-preservation state logic.

- [ ] **Step 1: Write failing network tests**

Verify bearer/device headers, encoded channel ID and RFC 3339 start, snake_case parsing, unknown-field tolerance, malformed range rejection, stable API error-code mapping, and retryable network failures.

- [ ] **Step 2: Write failing timeline tests**

Cover 12-hour bounds, yesterday/today labels in `Asia/Shanghai`, disabled missing minutes, initial minute selection, plus/minus 30 seconds, repeated seek clamping, next block transition, gap stop/next available, latest-position behavior, and same-time channel switching.

- [ ] **Step 3: Run tests and verify failure**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest --tests "*Catchup*"
Pop-Location
```

- [ ] **Step 4: Implement strict client models and repository**

Keep API timestamps as `Instant` in domain state and convert only for display. Repository methods obtain the saved normalized server URL and terminal credentials through existing stores; callers do not construct URLs or headers.

Map backend error codes to concise Chinese UI states while preserving a diagnostic code for logging.

- [ ] **Step 5: Run modern data tests**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest --tests "*Catchup*"
Pop-Location
```

- [ ] **Step 6: Commit modern data logic**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/data/CatchupModels.kt apps/android-tv/app/src/main/java/com/example/iptv/data/CatchupRepository.kt apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt apps/android-tv/app/src/main/java/com/example/iptv/player/CatchupTimeline.kt apps/android-tv/app/src/test/java/com/example/iptv/data/CatchupRepositoryTest.kt apps/android-tv/app/src/test/java/com/example/iptv/player/CatchupTimelineTest.kt
git commit -m "电视端：增加现代版回看数据与时间逻辑"
```

### Task 10: Build Modern Android Catch-Up Playback and DPAD UI

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/CatchupPlayerController.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/CatchupScreen.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/player/CatchupPlayerControllerTest.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/ui/CatchupNavigationTest.kt`
- Create: `apps/android-tv/app/src/androidTest/java/com/example/iptv/CatchupFocusTest.kt`

**Interfaces:**
- Produces a dedicated recorded-media Media3 controller.
- Adds live action overlay entries `频道列表`, `回看`, and `返回首页`.
- Adds a catch-up route scoped by channel ID.

- [ ] **Step 1: Write failing controller tests**

Use a fake playback engine and repository. Verify live player release before catch-up allocation, first block load, play/pause, absolute 30-second seek through a fresh manifest, block advance, gap state, latest state, channel switch, stale request cancellation, retry, and single-player ownership.

- [ ] **Step 2: Write failing navigation/focus tests**

Cover opening the live action layer with OK/menu, entering catch-up, deterministic date/hour/minute focus, disabled minute focus avoidance, playback key handling, back-to-live, persistent catch-up/time labels, and text fitting at 1280x720 and 1920x1080.

- [ ] **Step 3: Run focused tests and verify failure**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest --tests "*Catchup*"
Pop-Location
```

- [ ] **Step 4: Implement the dedicated controller**

Use recorded-media buffering, not `PlayerController` live low-latency settings. Use standard MP4 block URLs initially. Left/right compute a new absolute time and replace the media item after fetching a manifest. Ignore callbacks from superseded requests. On release, detach PlayerView and release the only player instance.

- [ ] **Step 5: Implement the TV UI**

Use stable-size controls and visible focus borders. Show `回看`, channel name, and absolute local playback time over video. Keep status and errors out of the video surface when not needed. Back always releases catch-up and navigates to a newly allocated live screen.

- [ ] **Step 6: Run modern Android verification**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
Pop-Location
```

- [ ] **Step 7: Commit modern catch-up UI**

Stage exact paths and inspect the cached diff so the pre-existing `apps/android-tv/app/build.gradle.kts` worktree change is not included unless this task genuinely requires and owns specific new lines.

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/player/CatchupPlayerController.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/CatchupScreen.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt apps/android-tv/app/src/test/java/com/example/iptv/player/CatchupPlayerControllerTest.kt apps/android-tv/app/src/test/java/com/example/iptv/ui/CatchupNavigationTest.kt apps/android-tv/app/src/androidTest/java/com/example/iptv/CatchupFocusTest.kt
git diff --cached --check
git commit -m "电视端：实现现代版频道回看交互"
```

### Task 11: Implement Android 4.4 Catch-Up Compatibility

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/CatchupRange.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/CatchupManifest.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/TerminalApi.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/OkHttpTerminalApi.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/LegacyCatchupTimeline.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/LegacyCatchupPlayerController.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/CatchupActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_catchup.xml`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/LiveTvActivity.java`
- Modify: `apps/android-tv/legacy-app/src/main/res/layout/activity_live_tv.xml`
- Modify: `apps/android-tv/legacy-app/src/main/res/values/strings.xml`
- Modify: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Create: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/CatchupApiTest.java`
- Create: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/LegacyCatchupTimelineTest.java`
- Create: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/LegacyCatchupPlayerControllerTest.java`

**Interfaces:**
- Produces the same range/manifest semantics using API 19-compatible Java.
- Produces one landscape `CatchupActivity` with DPAD time selection and ExoPlayer 2.18.7 standard MP4 playback.

- [ ] **Step 1: Write failing parsing and timeline tests**

Cover authenticated requests, ISO offset parsing without `java.time`, 12-hour labels, unavailable minutes, 30-second seek, gap handling, block transition, latest behavior, and same-time channel changes. Do not add a new API requiring Android desugaring.

- [ ] **Step 2: Write failing controller tests**

Verify standard MP4 URLs, recorded-media load control, pause/resume, request replacement, stale callback rejection, error mapping, player release, and no overlap with `LegacyPlayerController`.

- [ ] **Step 3: Run focused legacy tests and verify failure**

```powershell
Push-Location apps/android-tv
./gradlew.bat :legacy-app:testDebugUnitTest --tests "*Catchup*"
Pop-Location
```

- [ ] **Step 4: Implement API 19-compatible network and time code**

Use existing OkHttp and `org.json` patterns. Reuse `IsoTimeParser` or extend it with tests. Keep timestamps as epoch milliseconds internally. Never use APIs introduced after Android 4.4 without an existing compatibility layer.

- [ ] **Step 5: Implement the legacy activity and live action layer**

Add stable Views for yesterday/today, hour, minute, playback status, absolute time, and action controls. Use DPAD focus drawables already present. Launch catch-up with stable channel ID; finish returns to a fresh live controller. Keep diagnostic errors concise and ensure the PlayerView uses SurfaceView.

- [ ] **Step 6: Run legacy verification and APK checks**

```powershell
Push-Location apps/android-tv
./gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
Pop-Location
powershell -NoProfile -ExecutionPolicy Bypass -File apps/android-tv/scripts/verify-legacy-apk.ps1
```

- [ ] **Step 7: Commit legacy support**

```powershell
git add apps/android-tv/legacy-app
git diff --cached --check
git commit -m "电视端：实现安卓4.4频道回看"
```

### Task 12: Add Runtime Verification, Load Test, and Delivery Checks

**Files:**
- Create: `scripts/verify-catchup.ps1`
- Create: `scripts/catchup_load_test.py`
- Create: `scripts/load-test-catchup.ps1`
- Modify: `scripts/status.ps1`
- Modify: `README.md`
- Create: `artifacts/channel-catchup-acceptance.md` only during the final runtime acceptance step

**Interfaces:**
- Produces repeatable recording smoke verification.
- Produces 20-session catch-up and combined live/recording/replay load checks.
- Documents storage setup, startup, status, cleanup, and limitations.

- [ ] **Step 1: Write the smoke verifier before running services**

The verifier must check:

- Main services are healthy with the recording profile absent.
- Recorder/manager become healthy after the configured disk is available.
- Current published channels appear in recorder path configuration with RTSP/TCP local sources.
- A finalized segment appears within two minutes.
- `/catchup/ranges`, `/catchup/manifest`, and `/playback/get` return valid data/media.
- Disabling a test channel stops new recording without deleting retained media.
- Main `/health/ready` remains ready while recording services are stopped.

- [ ] **Step 2: Implement the catch-up load client**

Use real HTTP streaming clients that request API-generated standard MP4 blocks and continuously consume response bytes. Record startup latency, response failures, bytes, disconnects, and sustained throughput. Default to 20 sessions for 30 minutes; expose bounded command-line overrides for shorter development runs.

- [ ] **Step 3: Implement the combined wrapper**

Start the existing 100-session RTSP test and 20-session catch-up test concurrently while 10 recorder paths remain active. Capture MediaMTX path/session counts, Docker CPU/memory, disk write/read rates where available, API/Nginx errors, and final exit status. The wrapper must stop only processes it started.

- [ ] **Step 4: Run all automated suites**

```powershell
Push-Location apps/api
pytest -q
Pop-Location
Push-Location apps/admin-web
pnpm test
pnpm build
Pop-Location
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
Pop-Location
python infra/mediamtx/test_config.py
python infra/recorder-mediamtx/test_config.py
python infra/nginx/test_config.py
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/recording-watch.tests.ps1
```

- [ ] **Step 5: Run runtime acceptance with the new disk attached**

Configure the actual additional-disk path in `.env`, start the project, and run:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-catchup.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/load-test-catchup.ps1 -CatchupSessions 20 -DurationMinutes 30 -LiveSessions 100
```

Disconnect/reconnect testing must be coordinated so no unrelated disk or process is touched. Verify live TV remains available throughout. Confirm automatic restart, one-minute finalization, 12-hour cleanup using an accelerated isolated test configuration where practical, low-space behavior with an injected threshold, and admin status accuracy.

- [ ] **Step 6: Verify both TV clients**

Install the modern debug APK on the emulator/current Android TV target and the legacy debug APK on the Android 4.4 set-top box. Complete time selection, start, pause, repeated 30-second seek, channel change at the same absolute time, gap handling, latest-position return, and back-to-live. Capture only acceptance evidence requested by the project; do not stage unrelated existing artifacts.

- [ ] **Step 7: Record acceptance and commit verification tooling**

Document actual disk model/capacity, measured recording bandwidth, modern/legacy startup latency, 20-session results, combined load results, and any source-GOP start offsets. Stage exact files only.

```powershell
git add README.md scripts/status.ps1 scripts/verify-catchup.ps1 scripts/catchup_load_test.py scripts/load-test-catchup.ps1 artifacts/channel-catchup-acceptance.md
git diff --cached --check
git commit -m "测试：验证频道回看与组合并发"
```

## Final Verification Gate

Before merging or declaring completion:

- [ ] Review every commit and confirm no pre-existing Android Gradle or unrelated artifact changes were staged.
- [ ] Confirm main startup and `/health/ready` succeed with no recording disk and no recording-profile containers.
- [ ] Confirm recording restoration does not restart live MediaMTX, API, Nginx, or FFmpeg live workers.
- [ ] Confirm all media requests use the local server and no terminal fetches recording from the Internet.
- [ ] Confirm Recorder MediaMTX path sources point only to `rtsp://mediamtx:8554/...` over TCP.
- [ ] Confirm old recording deletion and manual cleanup never remove the newest segment in any channel.
- [ ] Confirm API, admin, modern Android, legacy Android, infrastructure, watcher, and load tests pass from clean processes.
- [ ] Confirm actual 20-session catch-up and combined 100-live/10-recorder/20-catch-up evidence is recorded.
- [ ] Use superpowers:verification-before-completion before claiming the enhancement complete.
