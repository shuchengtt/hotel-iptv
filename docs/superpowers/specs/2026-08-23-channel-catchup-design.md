# Channel Time-Based Catch-Up Design

## 1. Purpose

Add time-based catch-up playback to the single-hotel IPTV system. Every published and enabled live channel is recorded locally without transcoding, retained for 12 hours, and made available to both Android TV applications through a remote-control-first time selector.

The first release is time-based rather than EPG-based. A guest selects a channel and an absolute minute within the available 12-hour window. The system does not ingest program-guide metadata, label recordings by program, pause live television, or implement chase play.

## 2. Approved Scope

The first release includes:

- Automatic recording of every published and enabled channel.
- A rolling 12-hour retention window.
- Stream-copy recording with no video or audio re-encoding.
- Minute-level time selection and 30-second rewind or fast-forward during playback.
- Equivalent catch-up behavior in the modern Android TV application and the Android 4.4 compatibility application.
- Recording status, disk capacity, per-channel availability, gap display, preview, and manual cleanup in the admin application.
- A target of 20 simultaneous catch-up sessions.
- Recording storage on a configurable additional Windows NTFS disk of at least 500 GB.
- Isolation that keeps live television available when the recording disk or recording services fail.

The first release excludes:

- EPG or program-name-based catch-up.
- Live pause, live rewind, and chase play.
- Recording transcoding or codec repair.
- Cloud, NAS, multi-node, or multi-disk storage.
- Per-channel recording switches; enabled published channels are always recorded.
- More than 12 hours of configurable retention.
- Internet-facing playback authorization; playback remains limited to the hotel LAN deployment.

## 3. Architecture

### 3.1 Recording Isolation

The existing live MediaMTX instance remains unchanged as the critical live-stream router. A second `recorder-mediamtx` service reads the already-local RTSP paths from the live MediaMTX instance over TCP and records them to the additional disk.

```text
External unicast or multicast source
              |
              v
Existing FFmpeg relay, stream copy only
              |
              v
Live MediaMTX -----------------------> RTSP/HLS live clients
              |
              | local RTSP over TCP
              v
Recorder MediaMTX
       |               |
       v               v
fMP4 recording     HTTP playback server
       |               |
       v               v
Additional disk    Nginx /playback/
                           |
                           v
                    Android/admin clients
```

This adds one local RTSP reader per enabled channel, approximately 40 Mbps for ten channels at 4 Mbps each. It does not add Internet bandwidth. Recording and playback failures cannot stop the live MediaMTX container, its FFmpeg publishers, or existing live clients.

### 3.2 Recording Profile

Recording services are placed behind a Docker Compose `recording` profile:

- `recorder-mediamtx`: pulls local RTSP, records fMP4, and serves recorded media through its playback server.
- `recording-manager`: mounts the same recording directory, reports filesystem state, and deletes only finalized recording files.

The main API and Nginx do not mount the additional disk. They therefore remain startable when the disk is absent. Nginx proxies `/playback/` to the internal recorder playback server; it does not read recording files directly.

The recorder control API, playback server, and recording-manager API remain on the private Compose backend network. Only Nginx exposes playback to the hotel LAN.

### 3.3 Recording Format

Recorder MediaMTX uses:

```yaml
record: true
recordFormat: fmp4
recordPartDuration: 1s
recordSegmentDuration: 1m
recordDeleteAfter: 12h
```

One-second parts limit the normal recovery point after a process or power failure. One-minute segments make newly finalized recording available within approximately two minutes and provide fine cleanup boundaries. Playback requests combine finalized source segments into blocks of at most 30 minutes so clients do not open a single 12-hour MP4 response.

MediaMTX natively records supported codecs into fMP4 and exposes `/list` and `/get` playback endpoints. The playback gateway requests standard MP4 output where required for Android 4.4 compatibility. The implementation must verify the pinned MediaMTX 1.17.1 behavior rather than relying on documentation for a different release.

References:

- <https://mediamtx.org/docs/features/record>
- <https://mediamtx.org/docs/features/playback>

## 4. Channel Synchronization

The desired recorder path set is derived from the current published configuration, never from mutable drafts. For each enabled published channel, the API configures a recorder path whose source is the matching path on live MediaMTX and whose source transport is RTSP over TCP.

After a unified publication succeeds, the recorder coordinator reconciles desired paths with Recorder MediaMTX:

- Add or update enabled published channel paths.
- Remove paths for channels that are no longer enabled or published.
- Leave existing recording files untouched when a path is removed.
- Retry reconciliation after recorder downtime.

Recorder reconciliation is non-critical to live publication. If recording services are unavailable, publication and live relay activation still succeed while the admin application reports `录像配置待同步`. Recovery causes the coordinator to reapply the current published state automatically.

The recorder configuration is rebuilt from published data after a recorder restart. Runtime-only recorder state is not treated as durable configuration.

## 5. Recording Availability and Playback Contract

### 5.1 Source of Truth

No database table indexes individual recording segments. Recorder MediaMTX `/list` output and finalized files are the recording source of truth. This avoids stale database rows after a crash, retention deletion, disk removal, or manual cleanup.

All service-side timestamps use UTC. API responses include RFC 3339 timestamps. Admin and Android clients display them in `Asia/Shanghai` local time.

### 5.2 Terminal Endpoints

Add these terminal-facing endpoints:

- `GET /api/v1/terminal/channels/{channel_id}/catchup/ranges`
  - Returns the effective 12-hour query window, earliest and latest playable instants, merged playable intervals, recording gaps, and service status.
- `GET /api/v1/terminal/channels/{channel_id}/catchup/manifest?start={rfc3339}`
  - Validates the published channel and requested minute.
  - Rejects future times and times older than the retention window.
  - Returns ordered playback blocks beginning at the requested instant, each no longer than 30 minutes.
  - Includes absolute start, duration, URL, the latest playable instant, and the next interval after a gap.

The API maps stable channel IDs to recorder paths. Clients cannot provide raw filesystem paths or arbitrary recorder path names. A request inside a gap returns a stable `该时间段无录像` error instead of silently changing the selected time.

Media bytes use same-origin URLs below `/playback/` and flow from Nginx directly to Recorder MediaMTX. Python API workers never proxy recording content.

### 5.3 Playback Blocks

The API groups consecutive one-minute recordings into playback blocks of at most 30 minutes. A block URL calls Recorder MediaMTX `/get` with an encoded path, start, duration, and compatible output format.

The clients maintain an absolute playback clock. A 30-second seek computes a new absolute instant and opens the block covering that instant. This avoids depending on HTTP Range support for a dynamically assembled MP4. At the end of a block, the client advances to the next consecutive block. At a real recording gap, playback stops and offers the next available interval.

The implementation may use native fMP4 on the modern client after compatibility testing. The Android 4.4 client defaults to standard MP4 output. Both variants must meet the same user-visible behavior.

## 6. Storage and Recovery

### 6.1 Host Storage

The Windows host configures the recording directory through:

```env
IPTV_RECORDINGS_PATH=E:\iptv-recordings
```

The target is a new NTFS disk of at least 500 GB. At 10 channels and 4 Mbps per channel, expected recording volume is approximately:

- 18 GB per channel per 10 hours, or 21.6 GB per channel per 12 hours.
- 216 GB for 10 channels per 12 hours, excluding filesystem and bitrate overhead.

The current C and D drives are not accepted as the planned recording target because their available space is insufficient or leaves inadequate operating headroom.

### 6.2 Host Watcher

A Windows recording watcher runs separately from Docker media services and checks the configured path every 30 seconds.

- If the path exists and is writable, it starts or reconciles the recording profile.
- If the path disappears, it stops only recording-profile services.
- If the path returns, it restarts the recording profile and recording resumes automatically.
- The normal project startup script launches the watcher.
- A helper can register the watcher as a Windows scheduled task for restart-after-boot behavior.

The watcher uses literal resolved paths and must verify that the target is the configured recording root before performing cleanup or service operations.

### 6.3 Capacity Protection

Normal retention is enforced by Recorder MediaMTX at 12 hours. The recording manager adds a free-space guard:

- Warning and pause threshold: the greater of 50 GB or 10 percent of total disk capacity.
- When below the threshold, stop accepting new recording writes and mark recording as paused.
- Delete the oldest finalized segments until a safe recovery margin is reached.
- Never delete the open segment for any channel.
- Resume recorder paths automatically after free space recovers.

Status values are `正常`, `空间预警`, `暂停录像`, `磁盘离线`, and `服务异常`.

## 7. Recording Manager and Admin API

The internal recording manager provides bounded filesystem operations to the main API. It exposes no host port and accepts requests only on the private backend network.

The public admin API adds:

- `GET /api/v1/admin/recordings/overview`
  - Overall status, configured retention, total/used/free bytes, estimated remaining recording time, service state, and active alert.
- `GET /api/v1/admin/recordings/channels`
  - Channel recording state, earliest and latest playable time, accumulated playable duration, gap count, last write time, and pending-sync state.
- `POST /api/v1/admin/recordings/cleanup`
  - Deletes finalized recordings for selected channels and/or before a validated cutoff.
  - Requires the existing authenticated admin session and CSRF protection.
  - Records the requested scope, result, and reclaimed bytes in the existing audit log.

Cleanup is an immediate operational action rather than a draft configuration change. It requires explicit UI confirmation and is not part of unified publication. Recording path membership continues to follow unified publication.

The API degrades recording endpoints independently: a recording service failure returns structured recording-state errors without changing the readiness of unrelated hotel, channel, announcement, VOD, terminal, or live-stream endpoints.

## 8. Admin Web Experience

Add a `录像管理` navigation item. The page contains an unframed summary area and a channel table rather than nested cards.

The summary shows:

- Overall recording status.
- Disk total, used, and available space.
- 12-hour retention.
- Estimated remaining writable time.
- Current service or storage alert.

The channel table shows:

- Channel number and name.
- Recording state.
- Earliest and latest playable time.
- Total playable duration in the current window.
- Number of recording gaps.
- Last successful write time.
- Actions for preview and cleanup.

Preview opens a centered dialog with a date/hour/minute selector and plays only finalized recording. Missing ranges are disabled. Errors distinguish service unavailable, disk offline, no recording, expired time, source interruption, and media playback failure.

Manual cleanup supports a selected channel or a cutoff time. The confirmation dialog states the exact scope and that deletion cannot be undone. The UI refreshes capacity and availability after completion.

## 9. Android TV Experience

### 9.1 Entering Catch-Up

On the live TV screen, `OK` or the menu key opens an action layer with `频道列表`, `回看`, and `返回首页`. Selecting `回看` opens the time selector for the current channel.

The selector displays the most recent 12 hours. Because that window can cross midnight, it exposes `昨天` and `今天` as applicable. Hour and minute controls use stable DPAD focus. Unavailable intervals are disabled and visually distinct without relying on color alone.

### 9.2 Playback Controls

During catch-up playback:

- Display a persistent `回看` indicator, channel name, and current absolute local time.
- `OK` pauses or resumes recorded playback.
- Left and right seek by 30 seconds; long press repeats the operation.
- Up and down change channel while preserving the same absolute time when that channel has recording.
- Back exits catch-up and restores current live playback.
- Reaching the latest finalized recording displays `已到最新可回放位置` and returns to live.
- Reaching a gap displays the interruption and offers to jump to the next available interval.

The time selector is minute-based. Since recording is stream copy, the actual decode start is aligned to source keyframes and may differ by several seconds.

### 9.3 Client Implementations

The modern Kotlin application uses a dedicated Media3 catch-up controller and recorded-media buffering rather than the bounded low-latency live controller.

The API 19 Java application uses ExoPlayer 2.18.7 with the same absolute-time state machine and standard MP4 playback URLs. It reduces animation where required but retains all controls and error states.

Both clients release the live player before opening catch-up and release catch-up media before restoring live playback. Channel changes and repeated seeks cannot leave multiple active players allocated.

## 10. Failure Handling

- Upstream or local relay interruption creates a visible recording gap.
- Recorder failure does not fail live publication or live playback.
- Recording disk absence does not prevent the main Compose services from starting.
- A failed recorder reconciliation is retried and shown as pending in the admin application.
- Invalid channel IDs, raw path names, path traversal, future times, and expired times are rejected.
- Cleanup is restricted to the configured resolved recording root and finalized files.
- The newest open segment is excluded from manual and emergency cleanup.
- Windows clock synchronization is required; detected clock drift produces an admin warning.
- Nginx directory listing remains disabled and Recorder MediaMTX control ports remain unexposed.
- Playback URLs are unauthenticated only within the approved hotel LAN model.

## 11. Deployment

Deployment changes include:

- A Recorder MediaMTX configuration with playback enabled and playback permission on the private backend network.
- A Compose recording profile containing Recorder MediaMTX and the recording manager.
- Nginx `/playback/` proxy configuration without publishing recorder ports.
- API settings for recorder control, playback, manager URLs, retention, and public playback base path.
- `IPTV_RECORDINGS_PATH` in the deployment environment template.
- A Windows recording watcher and optional scheduled-task registration helper.
- No database migration for per-segment metadata.
- Rebuilt modern and API 19 debug APK artifacts.

Deployment preserves existing live, VOD, hotel, announcement, terminal, asset, PostgreSQL, and published configuration data. Recording services can be deployed or restarted separately from the main live stack.

## 12. Verification and Acceptance

### 12.1 Automated Verification

- Recorder MediaMTX configuration tests for RTSP/TCP sources, fMP4 recording, one-minute segments, 12-hour deletion, private control access, and playback permission.
- API unit tests for path mapping, UTC range normalization, interval merging, gap detection, time validation, block generation, structured service errors, and reconciliation retries.
- Recording manager tests for resolved-root enforcement, capacity states, finalized-file detection, cleanup ordering, current-file exclusion, and reclaimed-byte reporting.
- Admin component tests for summary states, channel rows, time selection, preview errors, cleanup confirmation, and refresh behavior.
- Nginx tests that `/playback/` proxies only to the internal recorder and exposes no directory listing or control API.
- Modern Android tests for time selection, absolute-time seeking, block transitions, gap handling, channel switching, latest-position behavior, and player release.
- Android 4.4 tests for the equivalent state machine and standard MP4 URLs.
- Regression tests for live TV, VOD, unified publication, terminal registration, hotel introduction, and announcements.

### 12.2 Runtime Acceptance

1. Publish enabled channels and confirm each begins producing finalized recording within two minutes.
2. Disable and publish a channel; confirm new recording stops while retained recording remains playable.
3. Select any available minute and start within five seconds of the requested absolute time, subject to source keyframes.
4. Start catch-up within three seconds on the modern client and five seconds on the Android 4.4 device under normal LAN conditions.
5. Verify pause, resume, repeated 30-second seek, channel switching at the same time, block transitions, and return to live.
6. Interrupt a source and confirm the resulting gap is represented consistently in API, admin, and Android UI.
7. Confirm recordings older than 12 hours are removed.
8. Disconnect and reconnect the recording disk; live remains available and recording resumes automatically.
9. Exercise low-space protection and confirm only finalized oldest segments are removed.
10. Run 20 simultaneous catch-up sessions for 30 minutes without service crashes or persistent playback errors.
11. Run the combined load of 100 live RTSP sessions, 10 local recorder RTSP readers, and 20 catch-up sessions.
12. Complete the full remote-control workflow on both the modern emulator/device and the Android 4.4 physical set-top box.

The feature is accepted only when recording and playback failures are isolated from live television, the 12-hour availability reported to users matches finalized local media, and both Android variants complete the approved time-based catch-up workflow.
