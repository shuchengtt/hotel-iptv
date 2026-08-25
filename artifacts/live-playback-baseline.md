# Live Playback Pre-Change Baseline

Captured on 2026-08-24 before the live playback stability changes.

## Runtime identity

| Item | Value |
| --- | --- |
| Git commit | `489b3bc46a8fb9b05e0ce499c0184a2cca5d95da` |
| Server | `http://192.168.81.140:8080` |
| Published configuration | Version 21, ID `5a280cb2-1f4e-49a1-8382-27ae9daef1e9` |
| Core services | PostgreSQL, API, MediaMTX, Nginx, and admin web healthy in Docker Compose |
| Emulator | MuMu, device `SM-S9110`, Android 12, ABI `x86_64`, serial `emulator-5556` |
| Emulator route | `10.0.2.0/24 dev wlan0`, emulator address `10.0.2.15`; server reached through host LAN address |
| Compatibility APK | `hotel-iptv-android44-local-hls-diagnostic.apk`, version `1.0.1-legacy-diagnostic-local-hls-diagnostic`, SHA-256 `74154554DD82DE2F1412A4740D8052007A550D00FDF13BEB9E4EF5488574544A` |
| Modern APK | `app-debug.apk`, version `1.0.0-demo-debug`, SHA-256 `E41C4E94B649E84C412A61C80D181B971A412C7627282ACDA6AB641336FB21E8` |

## Compatibility client: local HLS

Each channel played for at least three minutes. Startup and playback metrics are from the terminal playback-diagnostic audit events. Audio status is based on the Android AudioTrack runtime state, not container metadata. Reused decoder sessions are identified from the active `OMX.qcom.video.decoder.avc` hardware decoder.

| Channel | Protocol | First frame | Rebuffers | Rebuffer time | Audio | Decoder | Resolution | Dropped frames | Visible defect |
| --- | --- | ---: | ---: | ---: | --- | --- | --- | ---: | --- |
| CCTV-1 | local HLS | 269 ms | 1 | 186449 ms | present | hardware H.264 | 1280x720 | 0 | Frame remained frozen for most of the sample after the initial frame. |
| CCTV-2 | local HLS | 102 ms | 0 | 0 ms | present | hardware H.264, reused | 1280x720 | 0 | No sustained freeze observed. |
| CCTV-3 | local HLS | 28342 ms | 0 | 0 ms | present | hardware H.264, reused | 1280x720 | 0 | Connecting screen remained for about 28 seconds; stable after first frame. |
| CCTV-4 | local HLS | 23892 ms | 2 | 97470 ms | missing during final outage | hardware H.264, reused | 1280x720 | 0 | Long freezes and audio loss; ingest restarted during playback. |
| CCTV-5 | local HLS | 13623 ms | 1 | 167374 ms | missing | hardware H.264 | 1920x1080 | 0 | Two screenshots five seconds apart were byte-identical; MediaMTX reported excessive reordered frames. |
| CCTV-6 | local HLS | 28633 ms | 0 | 0 ms | present | hardware H.264, reused | 1280x720 | 0 | Connecting screen remained for about 29 seconds; stable after first frame. |
| CCTV-7 | local HLS | 22434 ms | 1 | 18916 ms | present | hardware H.264, reused | 1280x720 | 0 | One player error and an approximately 19-second freeze near the end. |
| CCTV-8 | local HLS | 27447 ms | 0 | 0 ms | present | hardware H.264, reused | 1280x720 | 0 | Connecting screen remained for about 27 seconds; stable after first frame. |
| CCTV-9 | local HLS | 24836 ms | 0 | 0 ms | present | hardware H.264, reused | 1280x720 | 0 | Connecting screen remained for about 25 seconds; stable after first frame. |
| CCTV-10 | local HLS | 20346 ms | 0 | 0 ms | present | hardware H.264, reused | 1280x720 | 0 | Connecting screen remained for about 20 seconds; stable after first frame. |

## Local HLS codec sample

FFprobe read the local MediaMTX HLS output for every channel. The first parallel cold probe required up to 30 seconds; a 50-second bounded retry read all ten outputs.

| Channel | Video | Audio | Output format note |
| --- | --- | --- | --- |
| CCTV-1 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Video preserved |
| CCTV-2 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Video preserved |
| CCTV-3 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Video preserved |
| CCTV-4 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Segment duration changed to 13-17 seconds |
| CCTV-5 | H.264 Main, 1920x1080, 50 fps | AAC-LC, 48 kHz, stereo | HLS muxer reported `too many reordered frames (12)` |
| CCTV-6 | H.264 High, 1280x720, 25 fps | AAC-LC, 48 kHz, stereo | Video preserved |
| CCTV-7 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Video preserved |
| CCTV-8 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Video preserved |
| CCTV-9 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Video preserved |
| CCTV-10 | H.264 High, 1280x720, 25 fps | AAC-LC, 44.1 kHz, stereo | Video preserved |

## Modern client

The current modern APK was freshly installed. The setup field accepted `http://192.168.81.140:8080`, but the connection action could not be activated with MuMu TV directional input or normal touchscreen input. This reproduces the existing setup focus/input defect and prevented entry to live TV. The current source code would prefer local RTSP, but playback was not reached, so protocol and media values are not inferred.

| Channel | Protocol | First frame | Audio | Resolution | Freeze result |
| --- | --- | --- | --- | --- | --- |
| CCTV-1 | not reached | playback failed: setup action inaccessible | not reached | not reached | not reached |
| CCTV-5 | not reached | playback failed: setup action inaccessible | not reached | not reached | not reached |
| CCTV-6 | not reached | playback failed: setup action inaccessible | not reached | not reached | not reached |
| CCTV-10 | not reached | playback failed: setup action inaccessible | not reached | not reached | not reached |

## Decision

Local HLS is technically decodable in MuMu and preserves source video resolution, but the pre-change implementation is not operationally usable across all ten channels. Cold HLS creation produces 13-29 second startup delays on most channels, CCTV-1/CCTV-4/CCTV-5 have severe sustained buffering, CCTV-4 loses ingest during playback, and CCTV-5 has invalid/reordered timestamp behavior at the HLS muxer. The modern client also has a setup navigation blocker on a clean install.

The implementation must therefore gate publication on decodable local HLS, keep HLS warm, classify timestamp/GOP health, retain RTSP/TCP as a bounded fallback, reuse the player during normal switching, and make the clean-install setup action reachable in MuMu.
