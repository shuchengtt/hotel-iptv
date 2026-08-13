# IPTV Integration and Performance Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prove the complete single-machine prototype with reproducible local media sources, cross-client workflows, failure recovery, and two 100-session RTSP-over-TCP load scenarios.

**Architecture:** A test-only Compose profile generates eight deterministic H.264/AAC RTSP inputs. Automated API/browser tests and an Android TV emulator exercise the real stack, while lightweight FFmpeg readers create RTSP/TCP load and PowerShell collectors produce machine-readable and Markdown reports.

**Tech Stack:** Docker Compose, FFmpeg/FFprobe, MediaMTX, pytest, Playwright, Android Debug Bridge, PowerShell 7, Docker stats, Windows performance counters.

## Global Constraints

- Use only generated or explicitly licensed local media for repeatable tests; public CCTV links are not capacity-test dependencies.
- Generate 1920x1080, H.264 + AAC streams at approximately 4 Mbps with fixed two-second keyframes.
- Test exactly eight production channel paths.
- Run 100 independent RTSP sessions with TCP transport; Android emulators are functional clients, not load generators.
- Execute both scenarios for 30 minutes: even distribution across eight channels and all sessions on one channel.
- Preserve logs, JSON/CSV metrics and Markdown summaries under a timestamped `artifacts/` directory excluded from Git.
- Capacity success requires all 100 sessions to establish and keep receiving data, one upstream FFmpeg process per enabled channel, no service crash, and no sustained large-scale disconnect.
- State clearly that this single-PC result does not validate hotel switches, cabling, VLANs or final set-top-box hardware.

---

## File Map

```text
compose.test.yaml
tests/fixtures/media/README.md
tests/fixtures/media/generate-source.ps1
tests/fixtures/media/mediamtx-test.yml
tests/e2e/requirements.txt
tests/e2e/test_publish_delivery.py
tests/e2e/test_failure_recovery.py
tests/load/start-clients.ps1
tests/load/stop-clients.ps1
tests/load/collect-metrics.ps1
tests/load/assert-results.ps1
tests/load/run-scenario.ps1
tests/load/report-template.md
scripts/verify-demo.ps1
.gitignore
```

## Metrics Contract

Each load run creates `summary.json` with this schema:

```json
{
  "scenario": "balanced|single-channel",
  "started_at": "ISO-8601",
  "duration_seconds": 1800,
  "requested_sessions": 100,
  "established_sessions": 100,
  "completed_sessions": 100,
  "unexpected_disconnects": 0,
  "reconnects": 0,
  "media_bytes_received": 150000000000,
  "average_mbps": 400.0,
  "peak_host_cpu_percent": 0.0,
  "peak_host_memory_mb": 0,
  "peak_container_cpu_percent": {},
  "peak_container_memory_mb": {},
  "upstream_processes_by_channel": {},
  "service_restarts": {},
  "passed": true,
  "failures": []
}
```

The assertion script fails unless `established_sessions == 100`, `completed_sessions == 100`, every enabled channel has exactly one upstream process, no target service restarted unexpectedly, and sampled aggregate throughput remains nonzero after warm-up. It reports disconnect timing rather than hiding retries.

### Task 1: Create Eight Deterministic Local Test Sources

**Files:**
- Create: `compose.test.yaml`
- Create: `tests/fixtures/media/README.md`
- Create: `tests/fixtures/media/generate-source.ps1`
- Create: `tests/fixtures/media/mediamtx-test.yml`
- Modify: `.gitignore`

- [ ] **Step 1: Write the failing fixture smoke command**

The check starts the test profile and probes `rtsp://localhost:18554/source/{slug}` for `cctv1`, `cctv2`, `cctv4`, `cctv5`, `cctv5plus`, `cctv6`, `cctv8` and `cctv13`, requiring 1920x1080 H.264 video, AAC audio, average video bitrate between 3.6 and 4.4 Mbps, and a keyframe interval of two seconds.

- [ ] **Step 2: Confirm the fixtures are absent**

Run: `powershell -ExecutionPolicy Bypass -File tests/fixtures/media/generate-source.ps1 -VerifyOnly`

Expected: FAIL because no generator or test service exists.

- [ ] **Step 3: Implement source generation**

Use FFmpeg `testsrc2` plus a sine wave to create eight short local seed clips once, each with a distinct channel number and color. Loop them as named RTSP publishers with stream copy in the test Compose profile so emulator playback proves the selected path without continuous encoding. Do not commit generated video binaries.

- [ ] **Step 4: Verify all source properties**

Run: `powershell -ExecutionPolicy Bypass -File tests/fixtures/media/generate-source.ps1 -VerifyOnly`

Expected: all eight `ffprobe` checks PASS and the script reports eight active publishers.

- [ ] **Step 5: Commit deterministic fixtures**

```powershell
git add compose.test.yaml tests/fixtures/media .gitignore
git commit -m "测试：增加八路本地直播测试源"
```

### Task 2: Add End-to-End Publish and Terminal Delivery Test

**Files:**
- Create: `tests/e2e/requirements.txt`
- Create: `tests/e2e/test_publish_delivery.py`
- Create: `scripts/verify-demo.ps1`

- [ ] **Step 1: Write the failing end-to-end test**

The test logs in, saves hotel/channel/announcement drafts, confirms terminal config stays at version 1, opens the terminal WebSocket, publishes, receives version 2 within five seconds, downloads complete version 2 and probes all eight local RTSP paths over TCP.

- [ ] **Step 2: Confirm failure before orchestration exists**

Run: `python -m pytest tests/e2e/test_publish_delivery.py -q`

Expected: FAIL until the real stack and fixture configuration are wired.

- [ ] **Step 3: Implement the demo verification entry point**

`verify-demo.ps1` starts base plus test Compose files, waits for health, applies migrations, seeds the administrator, runs the test and always captures container logs. It must not remove persistent volumes.

- [ ] **Step 4: Verify publication delivery**

Run: `powershell -ExecutionPolicy Bypass -File scripts/verify-demo.ps1 -Test PublishDelivery`

Expected: PASS with measured WebSocket delivery at or below five seconds and eight successful TCP probes.

- [ ] **Step 5: Commit E2E publication test**

```powershell
git add tests/e2e/requirements.txt tests/e2e/test_publish_delivery.py scripts/verify-demo.ps1
git commit -m "测试：验证统一发布与终端主动更新"
```

### Task 3: Verify Rollback, Reconnect, Cache and Restart Recovery

**Files:**
- Create: `tests/e2e/test_failure_recovery.py`
- Modify: `scripts/verify-demo.ps1`

- [ ] **Step 1: Write failing recovery tests**

Cover four cases: invalid replacement source causes publish failure while the old version remains playable; one killed upstream restarts without affecting other channels; API outage leaves Android's prior config usable; Compose restart restores PostgreSQL data, assets, published version and eight always-on streams.

- [ ] **Step 2: Confirm failure**

Run: `python -m pytest tests/e2e/test_failure_recovery.py -q`

Expected: FAIL before fault injection and recovery assertions are implemented.

- [ ] **Step 3: Implement bounded fault injection**

Address containers and test publisher processes by Compose labels and exact names. Capture before/after version IDs, process counts and RTSP probe results. Restore the affected fixture after each case and fail cleanup visibly if restoration does not succeed.

- [ ] **Step 4: Verify recovery suite**

Run: `powershell -ExecutionPolicy Bypass -File scripts/verify-demo.ps1 -Test FailureRecovery`

Expected: PASS; no unrelated service or channel is interrupted.

- [ ] **Step 5: Commit recovery verification**

```powershell
git add tests/e2e/test_failure_recovery.py scripts/verify-demo.ps1
git commit -m "测试：验证断流回滚离线缓存与重启恢复"
```

### Task 4: Build the 100-session RTSP-over-TCP Load Harness

**Files:**
- Create: `tests/load/start-clients.ps1`
- Create: `tests/load/stop-clients.ps1`
- Create: `tests/load/run-scenario.ps1`
- Test: `tests/load/assert-results.ps1`

- [ ] **Step 1: Write failing harness self-tests**

Run a 10-client, 60-second balanced smoke scenario and assert ten uniquely tracked process IDs, explicit `-rtsp_transport tcp`, process cleanup, per-client logs and a nonzero received-byte count.

- [ ] **Step 2: Confirm failure**

Run: `powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario balanced -Sessions 10 -DurationSeconds 60 -SelfTest`

Expected: FAIL because the load harness does not exist.

- [ ] **Step 3: Implement client orchestration**

Launch one FFmpeg reader process per session with `-rtsp_transport tcp`, `-map 0`, `-c copy` and a null muxer so each process receives media without decoding it. Assign channel paths deterministically. Track process IDs in the run directory; cleanup may stop only those exact IDs after verifying their command lines contain the current run directory and target RTSP URL.

- [ ] **Step 4: Verify both smoke distributions**

```powershell
powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario balanced -Sessions 10 -DurationSeconds 60 -SelfTest
powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario single-channel -Sessions 10 -DurationSeconds 60 -SelfTest
```

Expected: PASS with all clients established and cleaned up.

- [ ] **Step 5: Commit load harness**

```powershell
git add tests/load/start-clients.ps1 tests/load/stop-clients.ps1 tests/load/run-scenario.ps1 tests/load/assert-results.ps1
git commit -m "压测：实现RTSP TCP并发会话工具"
```

### Task 5: Collect Host, Container, Network and Upstream Metrics

**Files:**
- Create: `tests/load/collect-metrics.ps1`
- Modify: `tests/load/run-scenario.ps1`
- Modify: `tests/load/assert-results.ps1`

- [ ] **Step 1: Extend the self-test with failing metrics assertions**

Require timestamped samples for host CPU/memory/network, container CPU/memory/restart counts, MediaMTX reader counts, API-reported FFmpeg PIDs and per-channel upstream process counts.

- [ ] **Step 2: Confirm failure**

Run: `powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario balanced -Sessions 10 -DurationSeconds 60 -SelfTest`

Expected: FAIL because required metric fields are missing.

- [ ] **Step 3: Implement metrics collection**

Sample every five seconds using `Get-Counter`, `docker stats --no-stream`, `docker inspect`, MediaMTX Control API and the authenticated backend runtime API. Serialize raw samples to CSV/JSON and redact credentials from command lines and URLs.

- [ ] **Step 4: Verify metric completeness**

Run: `powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario balanced -Sessions 10 -DurationSeconds 60 -SelfTest`

Expected: PASS with 12 or more samples per metric family and one upstream process for each enabled channel.

- [ ] **Step 5: Commit collectors**

```powershell
git add tests/load/collect-metrics.ps1 tests/load/run-scenario.ps1 tests/load/assert-results.ps1
git commit -m "压测：采集主机容器网络与拉流指标"
```

### Task 6: Generate Auditable Performance Reports

**Files:**
- Create: `tests/load/report-template.md`
- Modify: `tests/load/assert-results.ps1`
- Modify: `tests/load/run-scenario.ps1`

- [ ] **Step 1: Write failing report assertions**

Require `summary.json` and `report.md` to include environment identity, exact commands, duration, session outcomes, disconnect/reconnect events, throughput, CPU/memory peaks, service restart counts, upstream process counts, acceptance result and the single-machine limitation statement.

- [ ] **Step 2: Confirm failure**

Run: `powershell -ExecutionPolicy Bypass -File tests/load/assert-results.ps1 -RunDirectory artifacts/self-test`

Expected: FAIL when any required report field or evidence file is absent.

- [ ] **Step 3: Implement result aggregation and report rendering**

Compute metrics from raw evidence rather than console text. Mark unmet criteria individually and return a nonzero process exit code. Report measured throughput alongside the approximate 400 Mbps design expectation without treating exact equality as a pass condition.

- [ ] **Step 4: Verify report generation**

Run a 10-session smoke scenario, then validate its output with `assert-results.ps1`.

Expected: PASS and both report files are readable without the test environment.

- [ ] **Step 5: Commit reporting**

```powershell
git add tests/load/report-template.md tests/load/assert-results.ps1 tests/load/run-scenario.ps1
git commit -m "压测：生成可审计的容量测试报告"
```

### Task 7: Run Functional Emulator Acceptance

**Files:**
- Modify: `scripts/verify-demo.ps1`
- Create: `tests/e2e/android-emulator-checklist.md`

- [ ] **Step 1: Add automated preconditions and a fixed checklist**

Check that an Android 9+ TV emulator is connected, install the debug APK, clear app data, inject the server URL, and record screenshots/logcat for welcome, live TV, channel switch, hotel information, announcement list/detail, server outage cache and reconnect.

- [ ] **Step 2: Run the check before wiring and confirm failure**

Run: `powershell -ExecutionPolicy Bypass -File scripts/verify-demo.ps1 -Test AndroidAcceptance`

Expected: FAIL until emulator automation and evidence capture are connected.

- [ ] **Step 3: Implement the emulator workflow**

Use `adb shell input keyevent` only for navigation after initial text injection. Measure channel switch from key event to Media3 rendered-first-frame log and require it to be no more than three seconds on the local fixture.

- [ ] **Step 4: Run Android acceptance**

Run: `powershell -ExecutionPolicy Bypass -File scripts/verify-demo.ps1 -Test AndroidAcceptance`

Expected: PASS with screenshots, logcat, TCP transport evidence and measured channel-switch times stored in the run directory.

- [ ] **Step 5: Commit emulator acceptance**

```powershell
git add scripts/verify-demo.ps1 tests/e2e/android-emulator-checklist.md
git commit -m "测试：增加Android TV整机流程验收"
```

### Task 8: Execute the Two Full 100-session Scenarios

**Files:**
- No source changes expected.
- Generate ignored evidence: `artifacts/load/<timestamp>-balanced/`
- Generate ignored evidence: `artifacts/load/<timestamp>-single-channel/`

- [ ] **Step 1: Record the clean baseline**

Run `docker compose ps`, backend health checks, eight RTSP probes, `git status --short`, host CPU model, memory, Windows version and Docker Desktop version. Stop unrelated heavy workloads before the timed run.

- [ ] **Step 2: Run balanced distribution for 30 minutes**

```powershell
powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario balanced -Sessions 100 -DurationSeconds 1800
```

Expected: exit code 0 and a passing report.

- [ ] **Step 3: Return to baseline**

Verify zero load-client processes remain, wait five minutes, confirm eight healthy upstreams and capture a fresh resource sample.

- [ ] **Step 4: Run one-channel concentration for 30 minutes**

```powershell
powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario single-channel -Sessions 100 -DurationSeconds 1800
```

Expected: exit code 0 and a passing report.

- [ ] **Step 5: Review evidence and record conclusion**

Run `assert-results.ps1` against both directories, compare throughput and resource peaks, and document any failed criterion without weakening the approved thresholds. Keep reports as delivery artifacts but do not commit generated runtime evidence.

## Integration and Performance Completion Gate

Run:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/verify-demo.ps1 -Test All
powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario balanced -Sessions 100 -DurationSeconds 1800
powershell -ExecutionPolicy Bypass -File tests/load/run-scenario.ps1 -Scenario single-channel -Sessions 100 -DurationSeconds 1800
```

Expected: functional checks pass; both load reports pass the explicit metrics contract; Android evidence shows real video/audio, full remote navigation, no-more-than-three-second local channel switching, cache use and reconnection.
