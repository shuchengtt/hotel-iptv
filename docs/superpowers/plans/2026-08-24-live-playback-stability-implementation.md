# Live Playback Stability and Channel Switching Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver HLS-first, stable, synchronized live playback for CCTV1 through CCTV10 on both Android clients while preserving source video quality and validating 100 concurrent local sessions.

**Architecture:** Keep one always-on FFmpeg ingest per enabled channel, copy compatible H.264 video, normalize MP2/AC3 or drifting audio to AAC-LC, and publish RTMP into MediaMTX. Keep MediaMTX HLS warm, serve it through Nginx, publish HLS as the preferred terminal protocol, and retain RTSP/TCP as one bounded fallback. Both Android clients reuse their normal HLS player across channel changes, coalesce rapid navigation, reject stale callbacks, and report playback quality metrics.

**Tech Stack:** Python 3.12, FastAPI, SQLAlchemy, Alembic, FFmpeg/FFprobe, MediaMTX 1.17.1, Nginx, Docker Compose, Vue 3, Element Plus, Vitest, Kotlin/Compose/Media3 1.5.1, Java/Android Views/ExoPlayer 2.18.7, PowerShell.

**Spec:** `docs/superpowers/specs/2026-08-24-live-playback-stability-design.md`

## Global Constraints

- Channel switch request to first decoded video frame is at most 2 seconds at P95 when source GOP is no greater than 2 seconds.
- Typical live latency is 4 to 8 seconds; stability is more important than minimum latency.
- Local HLS is primary. RTSP over TCP is one bounded fallback after one HLS retry.
- Output video must be H.264 and must retain source resolution, frame rate, and bitrate through stream copy.
- Output audio must be AAC-LC, 48 kHz, stereo, with a 192 kbps target when audio transcoding is required.
- H.264/AAC copies both tracks. H.264/MP2 and H.264/AC3 copy video and transcode audio only.
- Audio resampling is selected only for measured drift; do not globally rewrite the video clock.
- Sustained audio/video timestamp difference must remain within 100 milliseconds.
- Live HLS defaults: 6-second minimum buffer, 12-second maximum buffer, 1.5-second initial playback, 3-second resume threshold, and approximately 6-second live offset.
- RTSP fallback defaults: 3-second minimum buffer, 8-second maximum buffer, 1-second initial playback, and 2-second resume threshold.
- No live video content is stored by this feature.
- Only CCTV1 through CCTV10 are enabled and published, numbered 1 through 10. All other channel records remain stored and disabled.
- Modern Android remains on Media3. Android 4.4 remains `minSdk 19`, Java 8, ExoPlayer 2.18.7, and v1/v2 APK signing.
- Do not add IJKPlayer or another native playback engine in this iteration; the local emulator cannot establish a physical Android 4.4 decoder requirement.
- UI and terminal-visible error text remain Simplified Chinese.
- Preserve the current unrelated `apps/android-tv/app/build.gradle.kts` worktree change.
- Preserve and explicitly reconcile the uncommitted legacy HLS diagnostic build changes; never discard them through reset, checkout, or broad cleanup.
- Never stage `artifacts/` wholesale. Every commit stages only the paths owned by its task.

---

### Task 1: Capture the Pre-Change Playback Baseline

**Files:**
- Create during execution: `artifacts/live-playback-baseline.md`
- Reuse without modifying: `artifacts/hotel-iptv-android44-local-hls-diagnostic.apk`
- Reuse without modifying: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/PlaybackMetricsTracker.java`

**Interfaces:**
- Produces one baseline table for CCTV1 through CCTV10 with device, source protocol, first-frame time, rebuffer count/time, audio presence, decoder, resolution, dropped frames, and visible defects.
- Produces a decision record stating whether local HLS is usable in the MuMu emulator before player tuning.

- [ ] **Step 1: Record the runtime identity before testing**

Write the current commit, APK SHA-256, server address, MuMu device model/Android version, emulator network route, and published configuration version into the baseline file. Use:

```powershell
git rev-parse HEAD
Get-FileHash artifacts/hotel-iptv-android44-local-hls-diagnostic.apk -Algorithm SHA256
docker compose ps
```

- [ ] **Step 2: Run a fixed channel sample in MuMu**

Install and play CCTV1 through CCTV10 for three minutes each with the local-HLS diagnostic APK on the connected MuMu emulator. For each channel, capture the first `first_frame` diagnostic and the final `sample` diagnostic from the existing terminal playback-diagnostic audit endpoint. Mark audio as `present`, `missing`, or `distorted`; do not infer audio from container metadata alone.

- [ ] **Step 3: Run the same minimum sample on the modern client**

Use the current modern APK and record protocol, first visible frame by stopwatch, audio presence, resolution, and any freeze for CCTV1, CCTV5, CCTV6, and CCTV10. This is a baseline only; do not compare its missing modern telemetry to the richer legacy telemetry as if they were equivalent.

- [ ] **Step 4: Verify the baseline is complete**

The Markdown table must contain ten legacy rows and four modern rows, with a numeric first-frame value or an explicit `playback failed` result. It must include the observed local-HLS video/audio codecs from FFprobe and must not contain empty cells.

- [ ] **Step 5: Commit only the baseline evidence**

```powershell
git add artifacts/live-playback-baseline.md
git diff --cached --check
git commit -m "测试：记录直播播放优化基线"
```

### Task 2: Classify Source Codec, Timing, and GOP Profiles

**Files:**
- Create: `apps/api/src/iptv_api/services/stream_profile.py`
- Create: `apps/api/tests/test_stream_profile.py`
- Modify: `apps/api/src/iptv_api/services/probe.py`
- Modify: `apps/api/tests/test_probe.py`

**Interfaces:**
- Produces `ProcessingProfile = Literal["copy", "audio_transcode", "audio_resync"]`.
- Produces immutable `StreamCharacteristics` with video/audio codec data, GOP seconds, A/V start offset, timestamp discontinuity count, and decode error count.
- Produces `select_processing_profile(characteristics) -> ProcessingProfile` or raises `UnsupportedStreamError`.
- Extends `ProbeResult` with `characteristics` and `processing_profile` while retaining existing API fields.

- [ ] **Step 1: Write failing profile-selection tests**

Add these exact behavioral cases:

```python
def test_h264_aac_selects_full_copy() -> None:
    value = characteristics(video="h264", audio="aac", av_offset_ms=20)
    assert select_processing_profile(value) == "copy"

@pytest.mark.parametrize("audio", ["mp2", "ac3"])
def test_h264_legacy_audio_selects_audio_transcode(audio: str) -> None:
    value = characteristics(video="h264", audio=audio, av_offset_ms=20)
    assert select_processing_profile(value) == "audio_transcode"

def test_h264_aac_with_sustained_drift_selects_audio_resync() -> None:
    value = characteristics(video="h264", audio="aac", av_offset_ms=140)
    assert select_processing_profile(value) == "audio_resync"

@pytest.mark.parametrize("video", ["hevc", "h265", "vp9", "mpeg2video"])
def test_non_h264_video_is_rejected(video: str) -> None:
    with pytest.raises(UnsupportedStreamError):
        select_processing_profile(characteristics(video=video, audio="aac"))
```

Also reject missing audio, unsupported audio, resolution above 1920x1080 for this release, repeated corruption, and timestamp discontinuity beyond the defined probe threshold.

- [ ] **Step 2: Run the focused tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_stream_profile.py tests/test_probe.py -q
Pop-Location
```

Expected: imports and enriched `ProbeResult` assertions fail.

- [ ] **Step 3: Add the immutable profile model**

Use these public signatures:

```python
ProcessingProfile = Literal["copy", "audio_transcode", "audio_resync"]

@dataclass(frozen=True)
class StreamCharacteristics:
    video_codec: str
    video_profile: str | None
    video_level: int | None
    pixel_format: str | None
    width: int
    height: int
    frame_rate: float
    video_bitrate_bps: int
    audio_codec: str
    audio_sample_rate: int
    audio_channels: int
    audio_bitrate_bps: int
    gop_seconds: float | None
    av_offset_ms: int
    timestamp_discontinuities: int
    decode_errors: int
```

`select_processing_profile` accepts H.264 only. AAC with absolute offset at most 100 ms selects `copy`; MP2/AC3 selects `audio_transcode`; AAC above 100 ms selects `audio_resync`. Any decode error observed in a strict five-second sample is reported, but only repeated errors above the probe threshold reject publication.

- [ ] **Step 4: Enrich FFprobe sampling and parsing**

Request stream fields `profile`, `level`, `pix_fmt`, `sample_rate`, `channels`, `start_time`, and per-track bitrate. Add a bounded frame sample with `key_frame,best_effort_timestamp_time` to estimate GOP from consecutive video keyframes. Add a bounded packet timestamp sample to count backward DTS/PTS transitions. Keep all source credential handling and protocol whitelists unchanged.

The public draft probe response remains backward compatible and adds snake_case fields for the enriched data; existing clients that ignore unknown fields continue to work.

- [ ] **Step 5: Run focused tests**

```powershell
Push-Location apps/api
pytest tests/test_stream_profile.py tests/test_probe.py -q
Pop-Location
```

- [ ] **Step 6: Commit source classification**

```powershell
git add apps/api/src/iptv_api/services/stream_profile.py apps/api/src/iptv_api/services/probe.py apps/api/tests/test_stream_profile.py apps/api/tests/test_probe.py
git diff --cached --check
git commit -m "媒体：增加直播源编码与时序分类"
```

### Task 3: Persist Stream Health and Bounded FFmpeg Diagnostics

**Files:**
- Create: `apps/api/alembic/versions/0010_live_stream_health.py`
- Create: `apps/api/src/iptv_api/services/bounded_log.py`
- Create: `apps/api/tests/test_bounded_log.py`
- Modify: `apps/api/src/iptv_api/models.py`
- Modify: `apps/api/src/iptv_api/services/streams.py`
- Modify: `apps/api/tests/test_streams.py`
- Modify: `apps/api/tests/test_database_safety.py`

**Interfaces:**
- Extends `StreamRuntime` with processing profile, input/output media characteristics, GOP, A/V offset, HLS readiness, and a bounded recent error excerpt.
- Produces `BoundedLineBuffer(max_bytes=16384, max_lines=100)` with `append(line)` and `text()`.
- Extends `RuntimeStore.update(...)` with keyword-only `health: StreamHealthUpdate | None`.
- Extends `StreamSpec` with `processing_profile: ProcessingProfile = "copy"` for historical snapshot compatibility.

- [ ] **Step 1: Write failing migration and bounded-log tests**

Require migration columns:

```text
processing_profile, input_video_codec, input_audio_codec,
output_video_codec, output_audio_codec, width, height, frame_rate,
bitrate_bps, gop_seconds, av_offset_ms, hls_ready, recent_log
```

Verify the line buffer keeps only the newest complete lines, redacts URL credentials, `Authorization` headers, query-token values, and never exceeds 16 KiB after UTF-8 encoding.

- [ ] **Step 2: Run tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_bounded_log.py tests/test_database_safety.py tests/test_streams.py -q
Pop-Location
```

- [ ] **Step 3: Add the runtime schema**

Use nullable media fields for legacy rows, `processing_profile` default `copy`, `hls_ready` default false, and a check constraint allowing only `copy`, `audio_transcode`, or `audio_resync`. Do not add source credentials or full upstream URLs to this table.

- [ ] **Step 4: Capture FFmpeg stderr without blocking supervision**

Start FFmpeg with `stderr=asyncio.subprocess.PIPE` and one owned drain task per worker. Every line passes through the redacting bounded buffer. On process exit, persist the newest safe excerpt and return code. On stop or replacement, cancel and join the drain task before dropping the worker reference. Keep stdout on `DEVNULL`.

Extend fake processes with a finite async stderr stream so tests prove that heavy stderr does not block process exit, replacement, shutdown, or sibling channels.

- [ ] **Step 5: Run tests**

```powershell
Push-Location apps/api
pytest tests/test_bounded_log.py tests/test_streams.py tests/test_database_safety.py -q
Pop-Location
```

- [ ] **Step 6: Commit runtime health persistence**

```powershell
git add apps/api/alembic/versions/0010_live_stream_health.py apps/api/src/iptv_api/models.py apps/api/src/iptv_api/services/bounded_log.py apps/api/src/iptv_api/services/streams.py apps/api/tests/test_bounded_log.py apps/api/tests/test_streams.py apps/api/tests/test_database_safety.py
git commit -m "后端：持久化直播流健康与FFmpeg诊断"
```

### Task 4: Generate Video-Copy and Audio-Normalization Commands

**Files:**
- Modify: `apps/api/src/iptv_api/services/streams.py`
- Modify: `apps/api/src/iptv_api/services/publish.py`
- Modify: `apps/api/tests/test_streams.py`
- Modify: `apps/api/tests/test_publish.py`

**Interfaces:**
- `StreamSpec.processing_profile` controls FFmpeg output arguments.
- `PublishService._probe_all(...) -> dict[UUID, ProbeResult]` returns results for every changed enabled channel.
- Published private channel snapshots add `processing_profile` and `probe_characteristics`; readers default missing fields to `copy`.

- [ ] **Step 1: Write failing command tests**

Require exact profile behavior:

```python
copy_command = manager.build_command(replace(spec, processing_profile="copy"), path)
assert _value(copy_command, "-c:v") == "copy"
assert _value(copy_command, "-c:a") == "copy"

audio_command = manager.build_command(
    replace(spec, processing_profile="audio_transcode"), path
)
assert _value(audio_command, "-c:v") == "copy"
assert _value(audio_command, "-c:a") == "aac"
assert _value(audio_command, "-ar") == "48000"
assert _value(audio_command, "-ac") == "2"
assert _value(audio_command, "-b:a") == "192k"

resync_command = manager.build_command(
    replace(spec, processing_profile="audio_resync"), path
)
assert _value(resync_command, "-c:v") == "copy"
assert _value(resync_command, "-af") == "aresample=async=1:first_pts=0"
```

Assert no command contains `libx264`, `scale`, `-r`, or a video bitrate override.

- [ ] **Step 2: Write failing publication-profile tests**

Verify changed H.264/MP2 produces `audio_transcode`, H.264/AAC produces `copy`, a historical snapshot without profile starts as `copy`, incompatible video fails before candidate activation, and failed profile validation leaves the previous version pointer and production stream active.

- [ ] **Step 3: Run tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_streams.py tests/test_publish.py -q
Pop-Location
```

- [ ] **Step 4: Implement profile-specific stream commands**

Replace the combined `-c copy` with explicit `-c:v` and `-c:a`. Keep `-map 0:v:0`, optional first audio, `+genpts+discardcorrupt`, and `-avoid_negative_ts make_zero`. Add audio resampling only to `audio_resync`; do not add it to normal AAC or MP2/AC3 normalization.

- [ ] **Step 5: Store the selected profile in the candidate snapshot**

Probe changed channels before building their executable candidate specs. Merge only non-secret probe metadata into each matching private channel entry. `_stream_specs` and `load_current_stream_specs` read the saved profile so API restarts reproduce the same command without probing the Internet again.

- [ ] **Step 6: Run focused regressions and commit**

```powershell
Push-Location apps/api
pytest tests/test_stream_profile.py tests/test_probe.py tests/test_streams.py tests/test_publish.py -q
Pop-Location
git add apps/api/src/iptv_api/services/streams.py apps/api/src/iptv_api/services/publish.py apps/api/tests/test_streams.py apps/api/tests/test_publish.py
git commit -m "媒体：保持视频原码并按需规范化音频"
```

### Task 5: Require Warm, Decodable Local HLS Before Publication

**Files:**
- Create: `apps/api/src/iptv_api/services/hls_readiness.py`
- Create: `apps/api/tests/test_hls_readiness.py`
- Modify: `apps/api/src/iptv_api/services/publish.py`
- Modify: `apps/api/src/iptv_api/services/streams.py`
- Modify: `apps/api/tests/test_publish.py`

**Interfaces:**
- Produces `HlsReadinessProbe.wait(path: str, timeout_seconds: float) -> HlsCharacteristics`.
- Probes internal URL `http://mediamtx:8888/{path}/index.m3u8` after normalizing the leading slash.
- A ready result requires H.264 video, AAC audio, positive dimensions, and at least one readable media sample.

- [ ] **Step 1: Write failing readiness tests**

Cover delayed playlist availability, empty playlist, HLS with video only, MP2 output, malformed media, timeout, cancellation, and success with H.264/AAC. Verify the URL path is encoded by segment and cannot redirect probing outside `mediamtx:8888`.

- [ ] **Step 2: Run tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_hls_readiness.py tests/test_publish.py -q
Pop-Location
```

- [ ] **Step 3: Implement bounded readiness polling**

Use an injected runner and monotonic clock. Poll at 250 ms, cap the whole operation with the existing publication readiness timeout, and terminate the FFprobe process group on timeout. Return sanitized characteristics only.

- [ ] **Step 4: Replace path-only candidate acceptance**

Keep MediaMTX `path_ready` as the first gate, then require local HLS readiness for candidate and production paths before moving the current-version pointer. Persist `hls_ready=true` and output H.264/AAC metadata only after this gate passes. On failure, stop candidates, restore old production workers, and retain the previous published version.

- [ ] **Step 5: Run publication regression tests**

```powershell
Push-Location apps/api
pytest tests/test_hls_readiness.py tests/test_publish.py tests/test_streams.py -q
Pop-Location
```

- [ ] **Step 6: Commit the HLS readiness gate**

```powershell
git add apps/api/src/iptv_api/services/hls_readiness.py apps/api/src/iptv_api/services/publish.py apps/api/src/iptv_api/services/streams.py apps/api/tests/test_hls_readiness.py apps/api/tests/test_publish.py
git commit -m "发布：以本地HLS音视频就绪作为生效条件"
```

### Task 6: Keep HLS Warm and Publish the Preferred Playback Contract

**Files:**
- Modify: `infra/mediamtx/mediamtx.yml`
- Modify: `infra/mediamtx/test_config.py`
- Modify: `infra/nginx/default.conf`
- Modify: `infra/nginx/test_config.py`
- Modify: `compose.yaml`
- Modify: `.env.example`
- Modify: `apps/api/src/iptv_api/config.py`
- Modify: `apps/api/src/iptv_api/services/terminal_config.py`
- Modify: `apps/api/tests/test_terminals.py`
- Modify: `apps/api/tests/test_operations.py`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/domain/AppConfig.kt`
- Modify: `apps/android-tv/app/src/test/java/com/example/iptv/data/ConfigRepositoryTest.kt`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/Channel.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigJsonParser.java`
- Modify: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/ConfigJsonParserTest.java`

**Interfaces:**
- Produces same-origin HLS URL `http://<server>:8080/live-hls/<media_path>/index.m3u8`.
- Adds terminal channel field `preferred_protocol: "hls"`; both clients default a missing field to HLS for historical cached configurations.
- Core Compose services restart with `unless-stopped`; tools and one-shot migrations do not.

- [ ] **Step 1: Write failing infrastructure and contract tests**

Require `hlsAlwaysRemux: true`, Nginx `proxy_buffering off` under `/live-hls/`, no cache of `.m3u8`, efficient immutable handling for media parts, and terminal HLS URLs routed through Nginx rather than host port 8888. Require `restart: unless-stopped` on `postgres`, `mediamtx`, `api`, `admin-web`, and `nginx` only.

Add terminal payload assertions:

```python
assert channel["preferred_protocol"] == "hls"
assert channel["hls_url"] == "http://hotel-host:8080/live-hls/live/cctv1/index.m3u8"
assert channel["rtsp_url"] == "rtsp://hotel-host:8554/live/cctv1"
```

- [ ] **Step 2: Run focused tests and verify failure**

```powershell
python infra/mediamtx/test_config.py
python infra/nginx/test_config.py
Push-Location apps/api; pytest tests/test_terminals.py tests/test_operations.py -q; Pop-Location
Push-Location apps/android-tv; ./gradlew.bat :app:testDebugUnitTest :legacy-app:testDebugUnitTest; Pop-Location
```

- [ ] **Step 3: Configure warm HLS and Nginx delivery**

Set `hlsAlwaysRemux: true`, set `PUBLIC_HLS_PORT=8080` in the API environment/example configuration, and stop publishing MediaMTX port 8888 directly to the LAN after Nginx verification succeeds. Add:

```nginx
location /live-hls/ {
    rewrite ^/live-hls/(.*)$ /$1 break;
    proxy_pass http://mediamtx:8888;
    proxy_http_version 1.1;
    proxy_buffering off;
    proxy_request_buffering off;
    proxy_read_timeout 30s;
}
```

Apply playlist no-cache headers without marking live media parts as permanently immutable. Keep `/preview-hls/` backward compatible for the management preview.

- [ ] **Step 4: Publish and parse the preferred protocol**

Add `preferredProtocol` to modern `Channel` and legacy `Channel`, accepting only `hls` or `rtsp`. Historical cached payloads without the field resolve to `hls`. Do not remove RTSP URLs from the contract.

- [ ] **Step 5: Run tests and render Compose**

```powershell
python infra/mediamtx/test_config.py
python infra/nginx/test_config.py
Push-Location apps/api; pytest tests/test_terminals.py tests/test_operations.py -q; Pop-Location
Push-Location apps/android-tv; ./gradlew.bat :app:testDebugUnitTest :legacy-app:testDebugUnitTest; Pop-Location
docker compose config --quiet
```

- [ ] **Step 6: Commit infrastructure and terminal contract**

Stage only the listed files. Inspect the cached diff before committing because `apps/android-tv/app/build.gradle.kts` is already modified and is not owned by this task.

```powershell
git add .env.example infra/mediamtx/mediamtx.yml infra/mediamtx/test_config.py infra/nginx/default.conf infra/nginx/test_config.py compose.yaml apps/api/src/iptv_api/config.py apps/api/src/iptv_api/services/terminal_config.py apps/api/tests/test_terminals.py apps/api/tests/test_operations.py apps/android-tv/app/src/main/java/com/example/iptv/domain/AppConfig.kt apps/android-tv/app/src/test/java/com/example/iptv/data/ConfigRepositoryTest.kt apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/Channel.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigJsonParser.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/ConfigJsonParserTest.java
git diff --cached --check
git commit -m "媒体：启用常驻HLS并发布首选播放协议"
```

### Task 7: Implement Modern Android HLS-First Switching and Fallback

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/LivePlaybackPolicy.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/player/LivePlaybackPolicyTest.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt`
- Modify: `apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt`

**Interfaces:**
- Produces `PlaybackTarget(protocol: LiveProtocol, url: String)` and `LivePlaybackPolicy.initial(channel)`.
- Produces actions `RetryHls`, `FallbackRtsp`, and `Stop` with no protocol loop.
- `PlaybackEngine.replace(target, generation, listener)` keeps one engine for normal HLS channel changes.
- `PlayerController` exposes one stable `activePlayer` during normal navigation.

- [ ] **Step 1: Write failing source and fallback policy tests**

Verify HLS is selected when both URLs exist, RTSP is selected when HLS is absent, one HLS failure retries HLS, a second HLS failure falls back once to RTSP/TCP, RTSP failure stops, decoder failure stops immediately, and selecting another channel resets fallback counters.

- [ ] **Step 2: Write failing lifecycle and rapid-switch tests**

Replace the current test that expects engine recreation. Require:

```kotlin
assertEquals(1, factory.createCount)
controller.channelUp()
controller.channelUp()
advanceTimeBy(PlayerController.SWITCH_COALESCE_MILLIS + 1)
assertEquals("c3", factory.engine.targets.single().channelId)
assertFalse(factory.engine.released)
```

Also verify OSD state changes immediately, only the final target prepares after rapid input, callbacks with an old generation cannot set `PLAYING` or trigger fallback, manual retry restarts HLS, and `release()` releases exactly once.

- [ ] **Step 3: Run tests and verify failure**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest --tests "*LivePlaybackPolicyTest" --tests "*PlayerControllerTest"
Pop-Location
```

- [ ] **Step 4: Implement the controller state machine**

Create the engine once in `PlayerController` initialization. Use a 120 ms coalescing window for channel up/down/list selection; numeric selection still commits after two seconds. Increment a generation for every selected channel and retry. Listener callbacks carry that immutable generation and are ignored unless it equals the active generation.

Use HLS load control values `6000, 12000, 1500, 3000` and target live offset 6000 ms. Normal channel changes retain the same Media3 player and call `setMediaSource`, `prepare`, and `play`. If the bounded fallback changes to RTSP, rebuild the engine once with RTSP values `3000, 8000, 1000, 2000`; subsequent RTSP callbacks remain generation-bound. A later user-selected channel returns to HLS and may rebuild once. Never keep both engines allocated.

- [ ] **Step 5: Preserve the last rendered frame in the UI**

Set `PlayerView.keepContentOnPlayerReset = true`, retain `SurfaceView`, and stop rebinding PlayerView during normal HLS changes. Keep the connecting overlay separate from the video surface.

- [ ] **Step 6: Run modern Android tests and commit**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
Pop-Location
git add apps/android-tv/app/src/main/java/com/example/iptv/player/LivePlaybackPolicy.kt apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt apps/android-tv/app/src/test/java/com/example/iptv/player/LivePlaybackPolicyTest.kt apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt
git diff --cached --check
git commit -m "电视端：优化现代版HLS切台与故障降级"
```

### Task 8: Add Modern Android Playback Quality Diagnostics

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/PlaybackDiagnostic.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/PlaybackMetricsTracker.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/player/PlaybackMetricsTrackerTest.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt`
- Modify: `apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt`
- Modify: `apps/android-tv/app/src/test/java/com/example/iptv/data/RegistrationTest.kt`
- Modify: `apps/api/src/iptv_api/routes/terminal.py`
- Modify: `apps/api/tests/test_terminals.py`

**Interfaces:**
- Produces modern diagnostics matching the existing backend `PlaybackDiagnosticRequest` schema.
- Adds selected `protocol`, sanitized `path`, audio codec/decoder, fallback state, and generation to the diagnostic details without sending tokens or query strings.
- `HttpTerminalApi.reportPlaybackDiagnostic(...)` sends authenticated best-effort events.

- [ ] **Step 1: Port failing metrics tests from the legacy client**

Test startup time from request to rendered first frame, buffering only after initial readiness, accumulated rebuffer time, dropped frames, audio underruns, received bytes, buffered duration, and reset between channel generations.

- [ ] **Step 2: Write failing serialization and stale-event tests**

Verify the endpoint is `/api/v1/terminal/playback-diagnostics`, headers use saved credentials, URL query data is absent, first-frame includes the active protocol/path, and a diagnostic from an obsolete generation is neither displayed nor uploaded. Extend the backend request model with optional `protocol`, `media_path`, `fallback_state`, `generation`, `audio_codec`, and `audio_decoder` fields so existing Android 4.4 diagnostic payloads remain valid.

- [ ] **Step 3: Run focused tests and verify failure**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest --tests "*PlaybackMetricsTrackerTest" --tests "*PlayerControllerTest" --tests "*RegistrationTest"
Pop-Location
Push-Location apps/api; pytest tests/test_terminals.py -q; Pop-Location
```

- [ ] **Step 4: Collect Media3 analytics**

Use `AnalyticsListener` for decoder initialization, input formats, first frame, dropped video frames, and audio underruns. Use player state transitions for buffering start/end. Emit `start`, `first_frame`, `buffering_start`, `buffering_end`, `dropped_frames`, `audio_underrun`, `player_error`, a 30-second `sample`, and `stop`.

Use a conflated or capacity-one background queue so diagnostics can never block playback or accumulate without bound.

- [ ] **Step 5: Run tests and commit**

```powershell
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
Pop-Location
Push-Location apps/api; pytest tests/test_terminals.py -q; Pop-Location
git add apps/api/src/iptv_api/routes/terminal.py apps/api/tests/test_terminals.py apps/android-tv/app/src/main/java/com/example/iptv/player/PlaybackDiagnostic.kt apps/android-tv/app/src/main/java/com/example/iptv/player/PlaybackMetricsTracker.kt apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt apps/android-tv/app/src/test/java/com/example/iptv/player/PlaybackMetricsTrackerTest.kt apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt apps/android-tv/app/src/test/java/com/example/iptv/data/RegistrationTest.kt
git commit -m "电视端：增加现代版直播质量诊断"
```

### Task 9: Promote HLS-First Playback in the Android 4.4 Client

**Files:**
- Reconcile and modify: `apps/android-tv/legacy-app/build.gradle.kts`
- Reconcile and modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/PlaybackSourceResolver.java`
- Reconcile and modify: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/PlaybackSourceResolverTest.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/PlaybackPolicy.java`
- Modify: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/PlaybackPolicyTest.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/LegacyPlayerController.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/LiveTvActivity.java`
- Modify: `apps/android-tv/legacy-app/src/main/res/layout/activity_live_tv.xml`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/ChannelSwitchScheduler.java`
- Create: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/ChannelSwitchSchedulerTest.java`
- Modify: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/CompatibilityContractTest.java`

**Interfaces:**
- Production `PlaybackSourceResolver.resolve(Channel)` follows `preferredProtocol`, defaulting to HLS.
- Diagnostic URL overrides remain isolated to diagnostic build types and cannot affect debug/release production behavior.
- `PlaybackPolicy` actions become `RETRY_HLS`, `FALLBACK_RTSP`, and `STOP_WITH_ERROR`.
- `ChannelSwitchScheduler` commits only the final selection after 120 ms.
- `LegacyPlayerController.Callback.onPlayerChanged(ExoPlayer player)` lets the activity rebind PlayerView only when bounded protocol fallback replaces the engine.

- [ ] **Step 1: Preserve and classify the current diagnostic worktree changes**

Inspect the uncommitted legacy Gradle, controller, resolver, and resolver test diffs. Keep `hlsDiagnostic` and `localHlsDiagnostic` builds only as explicit diagnostic variants. Set normal debug and release to the published preferred protocol. Do not commit a hard-coded external HLS URL into normal builds.

- [ ] **Step 2: Rewrite failing source-policy tests**

Require published HLS first, one HLS retry at one second, one RTSP fallback after the second HLS failure, no fallback loop, decoder failure stop, and reset on channel selection. Preserve tests proving the external diagnostic URL applies only to CCTV1 in the diagnostic build path.

- [ ] **Step 3: Write failing lifecycle and scheduler tests**

Verify one ExoPlayer remains allocated across normal HLS channel changes, previous retry runnables cannot prepare after a new generation, three channel changes inside 120 ms prepare only the final channel, a protocol replacement emits exactly one `onPlayerChanged` callback, `PlayerView` keeps content on reset, and release cancels scheduler and diagnostic sampling.

- [ ] **Step 4: Run focused tests and verify failure**

```powershell
Push-Location apps/android-tv
./gradlew.bat :legacy-app:testDebugUnitTest --tests "*PlaybackSourceResolverTest" --tests "*PlaybackPolicyTest" --tests "*ChannelSwitchSchedulerTest" --tests "*CompatibilityContractTest"
Pop-Location
```

- [ ] **Step 5: Implement HLS-first playback with bounded fallback**

Keep the existing single ExoPlayer for normal HLS switching. Configure HLS values `6000, 12000, 1500, 3000`. When switching protocol to RTSP fallback, release and replace the player once using `3000, 8000, 1000, 2000`; attach the replacement to PlayerView before prepare and ensure the old player is fully released. A new user channel selection returns to HLS. No two players exist concurrently.

Continue hardware H.264 decode and SurfaceView output. Keep AAC decoding through the player; do not enable MP2/AC3 passthrough.

- [ ] **Step 6: Run legacy build, APK checks, and commit**

```powershell
Push-Location apps/android-tv
./gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
Pop-Location
powershell -NoProfile -ExecutionPolicy Bypass -File apps/android-tv/scripts/verify-legacy-apk.ps1
git add apps/android-tv/legacy-app/build.gradle.kts apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/PlaybackSourceResolver.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/PlaybackPolicy.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/LegacyPlayerController.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/ChannelSwitchScheduler.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/LiveTvActivity.java apps/android-tv/legacy-app/src/main/res/layout/activity_live_tv.xml apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/PlaybackSourceResolverTest.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/PlaybackPolicyTest.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/ChannelSwitchSchedulerTest.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/CompatibilityContractTest.java
git diff --cached --check
git commit -m "电视端：优化安卓4.4版HLS切台与降级"
```

### Task 10: Expose Stream Quality and Failure Evidence in the Admin UI

**Files:**
- Modify: `apps/api/src/iptv_api/routes/admin_runtime.py`
- Modify: `apps/api/src/iptv_api/routes/admin_content.py`
- Modify: `apps/api/tests/test_runtime.py`
- Modify: `apps/api/tests/test_probe.py`
- Modify: `apps/admin-web/src/types/contracts.ts`
- Modify: `apps/admin-web/src/api/admin.ts`
- Modify: `apps/admin-web/src/api/admin.spec.ts`
- Modify: `apps/admin-web/src/views/ChannelsView.vue`
- Modify: `apps/admin-web/src/views/ChannelsView.spec.ts`
- Modify: `apps/admin-web/src/views/DashboardView.vue`
- Modify: `apps/admin-web/src/views/DashboardView.spec.ts`

**Interfaces:**
- Draft probe response and runtime stream response include input/output codecs, dimensions, frame rate, bitrate, GOP seconds, A/V offset, processing profile, HLS readiness, and bounded recent log.
- Admin UI renders `copy`, `audio_transcode`, and `audio_resync` as `原码转封装`, `仅音频转 AAC`, and `音频同步修正`.

- [ ] **Step 1: Write failing API response tests**

Require runtime JSON keys:

```text
processing_profile, input_video_codec, input_audio_codec,
output_video_codec, output_audio_codec, width, height, frame_rate,
bitrate_bps, gop_seconds, av_offset_ms, hls_ready, recent_log
```

Verify recent logs are already redacted, disabled channels are not invented in the current published runtime list, and missing legacy metadata returns null rather than false values.

- [ ] **Step 2: Write failing frontend tests**

Verify the channel row displays actual output resolution and processing profile, a GOP above 2 seconds shows `切台可能超过 2 秒`, absolute A/V offset above 100 ms shows a synchronization warning, incompatible probes prevent a success message, and the dashboard exposes the recent FFmpeg excerpt in a non-nested detail drawer.

- [ ] **Step 3: Run focused tests and verify failure**

```powershell
Push-Location apps/api; pytest tests/test_runtime.py tests/test_probe.py -q; Pop-Location
Push-Location apps/admin-web; pnpm test -- src/api/admin.spec.ts src/views/ChannelsView.spec.ts src/views/DashboardView.spec.ts; Pop-Location
```

- [ ] **Step 4: Extend API mapping and UI presentation**

Keep the channel list dense. Add a compact quality line below the name/path and warning icons with tooltips. Do not add another page or card layer. Probe results in the edit drawer show input codec, resolution, frame rate, GOP, selected processing profile, and publishability.

- [ ] **Step 5: Run frontend and API verification**

```powershell
Push-Location apps/api; pytest tests/test_runtime.py tests/test_probe.py -q; Pop-Location
Push-Location apps/admin-web; pnpm test; pnpm build; Pop-Location
```

- [ ] **Step 6: Commit management diagnostics**

```powershell
git add apps/api/src/iptv_api/routes/admin_runtime.py apps/api/src/iptv_api/routes/admin_content.py apps/api/tests/test_runtime.py apps/api/tests/test_probe.py apps/admin-web/src/types/contracts.ts apps/admin-web/src/api/admin.ts apps/admin-web/src/api/admin.spec.ts apps/admin-web/src/views/ChannelsView.vue apps/admin-web/src/views/ChannelsView.spec.ts apps/admin-web/src/views/DashboardView.vue apps/admin-web/src/views/DashboardView.spec.ts
git commit -m "管理端：展示直播编码质量与故障证据"
```

### Task 11: Normalize the CCTV1-CCTV10 Draft Scope Safely

**Files:**
- Create: `apps/api/alembic/versions/0011_normalize_cctv_live_scope.py`
- Modify: `apps/api/tests/test_database_safety.py`
- Modify: `apps/api/tests/test_publish.py`

**Interfaces:**
- Migration updates draft rows only; it does not move `CurrentPublishedVersion`.
- CCTV1 through CCTV10 are enabled with numbers and sort order 1 through 10.
- Every other channel remains stored and becomes disabled.
- `cctv5plus` uses number 55 when present so it cannot collide with CCTV6.

- [ ] **Step 1: Write failing data-migration tests**

Seed shuffled CCTV rows, CCTV5+, CCTV11, and a satellite channel. Upgrade through `0011` and assert exact enabled slugs `cctv1` through `cctv10`, exact numbers 1 through 10, disabled extra rows still exist with unchanged IDs/source data, and the current published pointer is unchanged.

- [ ] **Step 2: Run migration tests and verify failure**

```powershell
Push-Location apps/api
pytest tests/test_database_safety.py tests/test_publish.py -q
Pop-Location
```

- [ ] **Step 3: Implement collision-safe normalization**

Move target and conflicting numbers to temporary values above 10000 first, flush, then assign final numbers. Match stable normalized slugs; do not match display-name substrings. Disable non-target rows without deleting or clearing source fields.

- [ ] **Step 4: Verify migration and publication behavior**

```powershell
Push-Location apps/api
pytest tests/test_database_safety.py tests/test_publish.py -q
Pop-Location
```

Confirm tests prove that clients still see the old published set until an administrator executes unified publication and that a failed readiness gate retains that old set.

- [ ] **Step 5: Commit channel normalization**

```powershell
git add apps/api/alembic/versions/0011_normalize_cctv_live_scope.py apps/api/tests/test_database_safety.py apps/api/tests/test_publish.py
git commit -m "数据：规范CCTV1至CCTV10直播范围"
```

### Task 12: Add HLS Load, Soak, and Device Acceptance Verification

**Files:**
- Create: `scripts/hls_load_test.py`
- Create: `scripts/hls_load_test.tests.py`
- Create: `scripts/load-test-hls.ps1`
- Create: `scripts/load-test-hls.tests.ps1`
- Create: `scripts/verify-live-playback.ps1`
- Create during runtime acceptance: `artifacts/live-playback-acceptance.md`
- Modify: `scripts/status.ps1`
- Modify: `docs/STARTUP_GUIDE.md`

**Interfaces:**
- `hls_load_test.py` opens and continuously consumes real HLS playlists and media parts for 100 sessions.
- `load-test-hls.ps1` captures process exit, Docker CPU/memory, network throughput, HTTP failures, stream restarts, and reader counts.
- `verify-live-playback.ps1` validates ten warm HLS paths, H.264/AAC output, and the active terminal channel contract.

- [ ] **Step 1: Write failing load-client tests**

Use a local fixture HTTP server. Verify master/media playlist resolution, relative and absolute part URLs, deduplication of consumed parts, live playlist refresh, bounded retries, HTTP failure accounting, byte totals, startup latency, graceful cancellation, and 100 independent session identities. Reject redirects outside the configured server origin.

- [ ] **Step 2: Run script tests and verify failure**

```powershell
python scripts/hls_load_test.tests.py
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/load-test-hls.tests.ps1
```

- [ ] **Step 3: Implement the HLS load client and wrapper**

Default to 100 sessions for 30 minutes, distributed evenly across the ten published HLS URLs. Consume bytes rather than polling playlists only. Report session startup P50/P95, completed media bytes, HTTP errors, reconnects, and effective Mbps.

The PowerShell wrapper records `docker stats --no-stream`, MediaMTX readers, API runtime states, and Windows adapter throughput at 30-second intervals. It stops only processes it starts and never stops project services after a failed test.

- [ ] **Step 4: Implement the smoke verifier**

Require:

- Exactly ten published channels, slugs CCTV1 through CCTV10, numbers 1 through 10.
- All ten local HLS playlists readable before any test client starts.
- FFprobe output H.264 video and AAC audio for all ten.
- No output resize or frame-rate override relative to saved probe metadata.
- Runtime state running, HLS ready, and no resource-exhaustion restart.

- [ ] **Step 5: Run all automated suites**

```powershell
Push-Location apps/api; pytest -q; Pop-Location
Push-Location apps/admin-web; pnpm test; pnpm build; Pop-Location
Push-Location apps/android-tv
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
Pop-Location
python infra/mediamtx/test_config.py
python infra/nginx/test_config.py
python scripts/hls_load_test.tests.py
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/load-test-hls.tests.ps1
docker compose config --quiet
```

- [ ] **Step 6: Start the project, migrate, and publish once**

Start core services and run migrations. Use the existing administrator edit-and-publish action once; the publication readiness gate verifies all ten candidate HLS outputs before it advances the current-version pointer. Run the smoke verifier only after publication reports success. Do not directly modify the current-version pointer.

```powershell
docker compose up -d --build postgres mediamtx api admin-web nginx
docker compose run --rm migrate
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-live-playback.ps1
```

- [ ] **Step 7: Run concurrency and recovery acceptance**

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/load-test-hls.ps1 -Sessions 100 -DurationMinutes 30
```

Pass only when there is no service interruption, no resource-exhaustion ingest restart, sustained CPU and memory remain below 80 percent, and network utilization remains below 70 percent of the active link rate. Restart API and MediaMTX one at a time after the load run and confirm published workers and warm HLS paths recover automatically.

- [ ] **Step 8: Run MuMu acceptance**

Install both the Android 4.4 compatibility APK and the modern APK in MuMu, then:

- Switch through CCTV1 to CCTV10 and record request-to-first-frame values.
- Run one 30-minute continuous playback test per client type.
- Run one two-hour rotating-channel soak with the compatibility APK.
- Verify visible video and audible sound on all ten channels.
- Verify no sustained freeze, rebuffer ratio below 0.5 percent, A/V offset within 100 ms, and output resolution/frame rate equal input.

Record actual values, emulator identity, Android version, app versions, failing channel evidence, and load results in `artifacts/live-playback-acceptance.md`. Every acceptance row must contain a measured value or an explicit failed result; no empty result fields are permitted. State explicitly that physical Android 4.4 runtime behavior was not tested.

- [ ] **Step 9: Commit verification tooling and evidence**

```powershell
git add scripts/hls_load_test.py scripts/hls_load_test.tests.py scripts/load-test-hls.ps1 scripts/load-test-hls.tests.ps1 scripts/verify-live-playback.ps1 scripts/status.ps1 docs/STARTUP_GUIDE.md artifacts/live-playback-acceptance.md
git diff --cached --check
git commit -m "测试：验证直播切台稳定性与百路HLS并发"
```

## Final Verification Gate

- [ ] Review every task commit and confirm no unrelated worktree or artifact changes were staged.
- [ ] Confirm FFmpeg commands contain `-c:v copy` for every enabled channel and no video encoder, scaling, frame-rate, or bitrate override.
- [ ] Confirm MP2/AC3 input channels produce AAC-LC 48 kHz stereo output and H.264 remains copied.
- [ ] Confirm MediaMTX keeps ten HLS paths warm with zero terminal readers.
- [ ] Confirm terminal configuration uses Nginx local HLS first and retains local RTSP/TCP fallback.
- [ ] Confirm HLS failure performs one HLS retry and at most one RTSP fallback on both Android clients.
- [ ] Confirm rapid channel input cannot let stale callbacks or delayed retries replace the final selected channel.
- [ ] Confirm only CCTV1 through CCTV10 are enabled and published, while all other records remain stored and disabled.
- [ ] Confirm failed candidate readiness leaves the prior version and production streams active.
- [ ] Confirm modern and Android 4.4 APKs pass unit tests, lint, assembly, launcher, landscape, and signature checks.
- [ ] Confirm MuMu P95 switch time, 30-minute stability, two-hour compatibility-APK soak, A/V synchronization, and original video quality evidence is recorded.
- [ ] Confirm the 100-session HLS run meets CPU, memory, network, HTTP error, and process-stability thresholds.
- [ ] Use `superpowers:verification-before-completion` before claiming implementation complete.
