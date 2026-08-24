# Live Playback Stability and Channel Switching Design

## Status

Approved section by section in chat on 2026-08-24. This document requires final user review before implementation planning begins.

## 1. Purpose

Improve the hotel IPTV live experience across the modern Android TV client and the Android 4.4 compatibility client without reducing source picture quality.

The approved operating target is balanced rather than ultra-low-latency:

- Channel switch to first decoded video frame: no more than 2 seconds at P95.
- Typical live latency: approximately 4 to 8 seconds.
- Playback stability takes priority over minimum latency.
- Audio and video remain synchronized.
- Video is remuxed without re-encoding by default.

The design covers CCTV1 through CCTV10, local HLS delivery, RTSP fallback, stream validation, playback diagnostics, and 100-session simulated load acceptance.

## 2. Current Findings

The following observations establish the design baseline:

- The server runs one always-on FFmpeg ingest process per enabled channel and publishes to MediaMTX.
- The current FFmpeg pipeline uses stream copy, generated timestamps, corrupt-packet discard, and negative-timestamp normalization.
- MediaMTX exposes local RTSP and HLS outputs, but HLS is not currently configured to remain warm without readers.
- The modern Android app prefers RTSP and creates a new ExoPlayer instance on each channel switch.
- The Android 4.4 app also originally prefers RTSP and uses ExoPlayer 2.18.7.
- Direct external HLS testing made CCTV1 video smooth, but that source carried MP2 audio, for which the tested Android decoder path had no usable decoder.
- The current local MediaMTX HLS output was observed as H.264 video with AAC audio, which is the intended terminal codec contract.
- Some sources use long HLS segments or long GOP intervals. Under video stream copy, clients cannot render a new channel until a suitable keyframe arrives.

These findings indicate that the primary problems are protocol and buffering policy, cold HLS preparation, codec compatibility, source GOP length, and player lifecycle behavior. They do not support globally re-encoding all video as the first response.

## 3. Goals

- Make local HLS the primary live protocol for both Android applications.
- Keep RTSP over TCP as a bounded fallback for channel-level HLS failures.
- Keep enabled channels continuously ingested and their local HLS outputs ready.
- Preserve the source video bitstream, resolution, frame rate, and bitrate whenever it is terminal-compatible.
- Normalize unsupported or unsuitable audio to AAC-LC while preserving video through stream copy.
- Reuse the active Android player during channel changes and prevent stale asynchronous callbacks from replacing the selected channel.
- Detect source conditions that make the 2-second switch target impossible under stream copy.
- Keep the previous published version active when candidate streams fail validation.
- Expose enough diagnostics to distinguish source, server, network, decoder, and buffering failures.
- Verify stable service for 100 concurrent local HLS sessions.

## 4. Non-Goals

- Globally re-encoding every live channel.
- Reducing resolution, frame rate, or video bitrate to hide source or network problems.
- Pre-decoding several channels simultaneously on Android 4.4 devices.
- Direct multicast playback by terminals.
- Replacing ExoPlayer or Media3 with IJKPlayer in the first implementation.
- Recording live programs as part of this change.
- Guaranteeing a sub-2-second switch when the active source GOP is longer than 2 seconds.
- Solving unavailable or unstable upstream sources through application buffering alone.

## 5. Selected Architecture

The live path is:

```text
unicast or multicast source
  -> FFmpeg always-on ingest and compatibility processing
  -> MediaMTX local RTSP and always-ready HLS
  -> Nginx local HTTP delivery
  -> Android TV player
```

Each enabled channel has one selected input source and one server-side ingest process. Terminals never connect to the internet source or join an upstream multicast group directly. Every terminal consumes the same local stream so upstream bandwidth is independent of terminal count.

The public terminal configuration exposes both local HLS and local RTSP URLs plus an explicit preferred protocol. The preferred protocol is `hls`; RTSP remains available only for controlled fallback.

## 6. Stream Compatibility Contract

The normal terminal-facing output contract is:

| Property | Required output |
| --- | --- |
| Video codec | H.264/AVC |
| Audio codec | AAC-LC |
| Audio sample rate | 48 kHz |
| Audio channels | Stereo |
| Audio bitrate | 192 kbps target |
| Video resolution | Same as source |
| Video frame rate | Same as source |
| Video bitrate | Same as source |

The publishing service probes the selected source and chooses one of these processing profiles:

| Detected input | Processing |
| --- | --- |
| H.264 video and valid AAC audio | Copy video and audio. |
| H.264 video and MP2 or AC3 audio | Copy video; transcode audio to AAC-LC. |
| H.264 video and AAC with measurable audio clock drift | Copy video; re-encode audio with bounded asynchronous resampling. |
| Unsupported video codec or profile | Reject candidate publication and report incompatibility. |
| Severe timestamp discontinuity or repeated corruption | Reject candidate publication and keep the previous published stream. |

Audio and video must be handled by the same FFmpeg process. Timestamp generation, corrupt-packet discard, and negative timestamp handling remain available, but the service must not globally discard original timestamps or force a new video clock. Audio resampling is enabled only by a profile selected from probe evidence.

## 7. Publish-Time Probe and Readiness Gate

Before a changed channel can be published, the server collects:

- Video codec, profile, level, pixel format, resolution, frame rate, and bitrate.
- Audio codec, sample rate, channel layout, and bitrate.
- Approximate GOP or keyframe interval.
- PTS/DTS continuity and negative timestamp behavior.
- Corrupt packet or decode error indicators.
- Measured audio/video timestamp difference.

Publication follows the existing versioned, atomic model:

1. Build a candidate snapshot.
2. Resolve the selected source for each changed channel.
3. Probe and classify changed streams.
4. Start candidate FFmpeg processes with the selected processing profile.
5. Wait until local HLS contains readable H.264 video and AAC audio.
6. Promote the version pointer only after every changed enabled channel passes readiness.
7. Stop superseded processes after promotion.

On any failure, candidate processes are stopped and the previous published configuration remains active. One corrupt input packet does not immediately fail a candidate; publication fails only when readiness cannot be established within a bounded timeout or repeated errors exceed the health threshold.

## 8. HLS Preparation and Delivery

MediaMTX keeps HLS remuxing active for every enabled channel even when there are no viewers. A channel change therefore opens an existing playlist and segments rather than triggering first-reader preparation.

Nginx is the stable terminal-facing HLS endpoint. It must:

- Proxy local HLS without response buffering that adds latency.
- Preserve playlist cache controls appropriate for live content.
- Serve segment requests efficiently to 100 local clients.
- Expose access timing and status information for acceptance tests.

The implementation retains MediaMTX fMP4 HLS unless Android 4.4 device testing demonstrates a reproducible incompatibility. A container or segment format change requires evidence from the physical device matrix.

## 9. GOP and Switch-Time Constraint

The player can begin decoding only at an independently decodable frame. Therefore:

- A GOP or keyframe interval of 2 seconds or less supports the approved switch target.
- A 4-to-6-second GOP cannot reliably meet a 2-second P95 target under pure video stream copy.
- The management UI reports measured GOP and warns when the target cannot be guaranteed.

Phase one preserves the source video. For a long-GOP channel, the operational remedies are to select a better source or approve channel-specific video re-encoding with a fixed 2-second GOP. Re-encoding is not enabled silently because it consumes hardware resources and changes picture quality.

## 10. Android Playback Policy

The modern and Android 4.4 clients implement the same policy through platform-appropriate code.

### 10.1 Source Selection

1. Select local HLS when present and declared preferred.
2. Retry the same HLS URL once for a transient open or playlist failure.
3. Fall back once to RTSP over TCP only after repeated HLS failure.
4. Do not alternate protocols indefinitely.
5. Reset fallback state when the user selects a different channel or a newer configuration is activated.

### 10.2 Player Lifecycle and Channel Changes

- Each live activity owns exactly one player instance.
- A channel change replaces the media item or source without releasing and recreating the player object.
- The channel name and number overlay update immediately.
- The previously rendered frame remains visible until the new channel produces its first frame.
- Rapid remote-control input is coalesced so only the final selected channel starts playback.
- Every asynchronous prepare, retry, and fallback operation carries a channel generation token. Results from an older generation are ignored.
- Android 4.4 does not use parallel hidden players or multiple decoder instances.

### 10.3 Buffer Policy

Initial implementation values are:

| Protocol | Minimum buffer | Maximum buffer | Initial playback | Resume after rebuffer |
| --- | ---: | ---: | ---: | ---: |
| Local HLS | 6 s | 12 s | 1.5 s | 3 s |
| RTSP over TCP fallback | 3 s | 8 s | 1 s | 2 s |

The HLS target live offset is approximately 6 seconds. These are controlled defaults, not per-device hidden constants; test results may justify documented adjustments before final acceptance.

### 10.4 Decode and Synchronization

- Use hardware H.264 decode and `SurfaceView` output.
- Allow the existing decoder fallback mechanism when hardware initialization fails, but report the selected decoder.
- Decode AAC to PCM and avoid uncertain MP2 or AC3 passthrough behavior.
- Use the player audio clock for normal synchronization.
- Treat sustained absolute audio/video difference above 100 milliseconds as abnormal.
- Do not use independent video delay or audio delay controls to mask server timestamp defects.

## 11. Diagnostics and Operations

FFmpeg standard error must be captured into a bounded per-channel log rather than discarded. The service records recent state without unbounded disk growth.

The server and management UI expose:

- Input and output codecs.
- Input and output resolution and frame rate.
- Processing profile: full copy, audio transcode, or audio resync.
- GOP or keyframe interval.
- Current ingest state and retry count.
- Recent FFmpeg error summary.
- Local HLS readiness.
- Reader or session count where available.

The Android diagnostic state records:

- Channel and configuration version.
- Selected protocol and sanitized local URL path.
- Request-to-first-frame time.
- Current buffered duration and rebuffer count.
- Video and audio codec and decoder names.
- Dropped video frames and audio underruns.
- Current fallback state and terminal playback error code.

Tokens, credentials, and protected upstream URLs must never appear in diagnostics.

## 12. Channel Data State

Only CCTV1 through CCTV10 are enabled and published for this acceptance scope. Their published channel numbers are normalized to 1 through 10.

All other channel records remain stored but disabled. The implementation must not delete those records. Any existing published version with extra enabled channels must be replaced only through the normal edit-and-publish workflow after the ten intended channels pass readiness.

## 13. Runtime Reliability

Core Docker services receive an automatic restart policy appropriate for the single-machine demonstration. The stream supervisor restores enabled ingest processes after API or FFmpeg failure using bounded backoff.

Windows 11 with Docker Desktop remains the approved demonstration environment. It is not treated as the final production reliability baseline. A hotel production deployment should use a Linux host with direct network-interface control, especially when multicast ingest is required.

No video content is stored by this feature. Diagnostics and short bounded logs are operational metadata, not recording.

## 14. Implementation Phases

### Phase 0: Baseline Gate

- Test the existing local-HLS diagnostic APK in the local MuMu emulator.
- Record all CCTV1 through CCTV10 startup times, rebuffer events, audio presence, codecs, resolution, and visible defects.
- Record the same minimum evidence from the modern Android environment.
- Do not tune final buffer constants until this baseline is captured.

### Phase 1: Server Compatibility and Warm HLS

- Add structured stream probing and processing-profile selection.
- Add audio-only AAC normalization where required.
- Capture bounded FFmpeg diagnostics.
- Enable always-ready HLS for enabled channels.
- Add Nginx local HLS delivery and readiness validation.
- Publish the preferred protocol in terminal configuration.

### Phase 2: Android Playback

- Implement HLS-first source resolution in both clients.
- Reuse the player during channel changes.
- Add rapid-switch coalescing and generation-token protection.
- Apply the approved protocol-specific buffer policies.
- Add bounded HLS retry and RTSP fallback.
- Add playback QoE diagnostics.

### Phase 3: Management and Channel State

- Show codec, quality, GOP, processing profile, readiness, and recent errors.
- Add warnings for long GOP and incompatible codec conditions.
- Normalize and publish only CCTV1 through CCTV10 after readiness succeeds.

### Phase 4: Reliability and Acceptance

- Apply restart policies and verify process recovery.
- Run physical-device playback and switching tests.
- Run 30-minute soak tests.
- Run 100-session HLS load tests and document sustainable host utilization.

## 15. Testing Strategy

### 15.1 Unit Tests

- Probe result parsing and processing-profile selection.
- FFmpeg command generation for copy, audio transcode, and audio resync profiles.
- Publication readiness and rollback decisions.
- Terminal preferred-protocol serialization and backward compatibility.
- Android HLS-first selection, bounded retry, and RTSP fallback.
- Rapid switch coalescing and stale generation rejection.
- Buffer policy values and reset behavior.

### 15.2 Integration Tests

- H.264/AAC input remains full stream copy.
- H.264/MP2 and H.264/AC3 inputs produce copied H.264 plus AAC output.
- Audio drift profile preserves video and converges audio timestamps.
- Warm local HLS remains readable with zero clients before the test.
- Candidate readiness failure preserves the previous published version and running streams.
- Nginx serves playlists and segments to local clients without added proxy buffering.
- Service restart restores published ingest processes.

### 15.3 Device Matrix

- Android 4.4 compatibility APK installed in the local MuMu emulator.
- Modern Android TV APK installed in the same local MuMu emulator.
- CCTV1 through CCTV10, including channel navigation, numeric entry, rapid switching, retry, and fallback.

Android 4.4 runtime behavior on a physical device is not an acceptance gate for this iteration. API 19 compatibility remains enforced by `minSdk 19`, unit tests, lint, APK manifest checks, and v1/v2 signature checks.

### 15.4 Load and Soak Tests

- Simulate 100 concurrent HLS sessions distributed across CCTV1 through CCTV10.
- At 4 Mbps per stream, plan for approximately 400 Mbps payload throughput before protocol overhead.
- Use 1 GbE as the minimum test network; 2.5 GbE is recommended for operating margin.
- Record CPU, memory, disk I/O, network throughput, HTTP errors, FFmpeg restarts, and MediaMTX reader counts.
- Run one 30-minute continuous playback test for each client type and one 2-hour rotating-channel soak on the Android 4.4 physical device.

## 16. Acceptance Criteria

- Only CCTV1 through CCTV10 appear in the active terminal configuration, numbered 1 through 10.
- Every accepted channel has visible video and audible, intelligible sound on both client types.
- Channel switch request to first decoded frame is at most 2 seconds at P95 on sources with GOP no greater than 2 seconds.
- Typical end-to-end live latency remains approximately 4 to 8 seconds.
- A 30-minute stable-source test has no visible sustained freeze and a rebuffer ratio below 0.5 percent.
- Sustained audio/video timestamp difference remains within 100 milliseconds.
- Output video resolution and frame rate equal the input, and the processing profile confirms no video re-encoding.
- MP2 or AC3 input audio is delivered to terminals as AAC-LC.
- A failed changed source cannot replace the last working published version.
- Both Android clients perform one bounded HLS retry and at most one RTSP fallback without retry loops.
- A 100-session HLS test completes without service interruption or stream-process instability.
- During the 100-session test, sustained host CPU and memory utilization remain below 80 percent, network utilization remains below 70 percent of the active link rate, and no ingest process restarts because of resource exhaustion.

## 17. Risks and Decisions Deferred by Evidence

- A source with GOP longer than 2 seconds may fail the switching target even when all application changes are correct. Per-channel re-encoding requires separate approval after source evidence is shown.
- The MuMu emulator cannot prove Android 4.4 vendor-decoder behavior. IJKPlayer or another native decoder is outside this iteration and requires separate physical-device evidence.
- Docker Desktop may not be suitable for reliable multicast ingress or continuous production operation. This does not block the single-machine demonstration, but production deployment requires a separate infrastructure decision.
- The exact HLS segment duration may need adjustment after the physical-device baseline. Any change must preserve stability and be validated against both client types.
