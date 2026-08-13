# Hotel IPTV Delivery Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver the confirmed single-hotel IPTV prototype as four independently reviewable implementation slices.

**Architecture:** A Docker Compose backend runs Nginx, FastAPI, PostgreSQL and MediaMTX, with FastAPI supervising one stream-copy FFmpeg process per enabled channel. A Vue management console publishes immutable configuration versions, while a native Kotlin Android TV app consumes only published configuration and local RTSP-over-TCP streams.

**Tech Stack:** Python/FastAPI/PostgreSQL/FFmpeg/MediaMTX, Vue 3/TypeScript/Vite/Element Plus, Kotlin/Android Media3, Docker Compose, pytest/Vitest/Playwright/AndroidX Test.

## Global Constraints

- Deployment target is Windows 11 with Docker Desktop.
- Product scope is one hotel, one administrator, simplified Chinese only.
- Android minimum version is Android 9 (API 28), landscape 1920x1080 design baseline.
- Preconfigure CCTV-1, CCTV-2, CCTV-4, CCTV-5, CCTV-5+, CCTV-6, CCTV-8 and CCTV-13 metadata only; do not ship unauthorized live sources.
- Every enabled channel has one always-on upstream pull and one fixed local RTSP path.
- Accept HLS, HTTP/HTTPS continuous live streams and RTSP inputs.
- Use stream copy only: no transcoding, recording, time shift or playback history.
- Local playback is RTSP over TCP with no RTSP application-layer authentication.
- Draft changes do not affect terminals until one atomic publish operation succeeds.
- Publish notifications use WebSocket; terminals retain the last complete published version.
- Capacity target is 100 concurrent RTSP-over-TCP sessions at 1080p H.264 + AAC and approximately 4 Mbps for 30 minutes.
- Use TDD for domain behavior and run the focused test before each implementation commit.

---

## Repository Map

```text
apps/
  api/                 FastAPI application, migrations, FFmpeg orchestration
  admin-web/           Vue management console
  android-tv/          Native Android TV application
infra/
  nginx/               Reverse proxy configuration
  mediamtx/            RTSP server configuration
  postgres/            Database initialization assets
scripts/               Windows PowerShell lifecycle and verification commands
tests/
  e2e/                 Cross-component browser/API tests
  fixtures/            Generated local H.264/AAC source assets
  load/                100-session RTSP load harness and reports
docs/superpowers/
  specs/               Approved product/design specification
  plans/               Implementation plans
compose.yaml            Main development/demo stack
compose.test.yaml       Synthetic source and test overrides
.env.example            Non-secret local defaults
```

## Execution Order

1. [Backend and media plan](2026-08-13-iptv-backend-media.md)
2. [Web administration plan](2026-08-13-iptv-admin-web.md)
3. [Android TV plan](2026-08-13-iptv-android-tv.md)
4. [Integration and performance plan](2026-08-13-iptv-integration-performance.md)

Do not start a later plan until the previous plan's final verification command passes and its public interfaces match the contracts recorded below.

## Shared Contracts

### HTTP

- Management API prefix: `/api/v1/admin`
- Terminal API prefix: `/api/v1/terminal`
- Health endpoint: `/health/ready`
- Uploaded assets: `/assets/{storage_key}`
- WebSocket endpoint: `/ws/terminal?device_id={uuid}&token={token}`

### Media

- MediaMTX internal publisher URL: `rtsp://mediamtx:8554/{path}`
- Exposed terminal URL: `rtsp://{configured-host}:8554/{path}`
- Candidate path: `/_candidate/{publish_job_id}/{channel_slug}`
- Production path: `/live/{channel_slug}`
- Fixed channel slugs: `cctv1`, `cctv2`, `cctv4`, `cctv5`, `cctv5plus`, `cctv6`, `cctv8`, `cctv13`

### Published Configuration

```json
{
  "version": 7,
  "server_time": "2026-08-13T12:00:00+08:00",
  "rtsp": {"host": "10.0.2.2", "port": 8554},
  "hotel": {
    "name": "演示酒店",
    "logo_url": "/assets/logo.png",
    "welcome_message": "欢迎入住",
    "description": "酒店简介",
    "phone": "010-00000000",
    "address": "演示地址",
    "gallery_urls": []
  },
  "channels": [
    {
      "number": 1,
      "name": "CCTV-1 综合",
      "logo_url": "/assets/cctv1.png",
      "rtsp_path": "/live/cctv1"
    }
  ],
  "announcements": [
    {
      "id": "uuid",
      "title": "通知",
      "summary": "摘要",
      "body": "正文",
      "starts_at": "2026-08-13T08:00:00+08:00",
      "ends_at": "2026-08-14T08:00:00+08:00"
    }
  ]
}
```

## Requirement Coverage

| Confirmed requirement | Implementation and verification owner |
|---|---|
| One always-on local pull per enabled channel; stream copy only | Backend Tasks 4-6; Integration Tasks 3, 5 and 8 |
| HLS, HTTP/HTTPS continuous stream and RTSP inputs | Backend Tasks 3-5; Integration Tasks 1-3 |
| Local RTSP-over-TCP playback without RTSP authentication | Backend Tasks 1 and 5; Android Task 5; Integration Tasks 2, 4 and 8 |
| Eight CCTV metadata entries and one source per channel | Backend Task 2; Admin Task 4; Integration Task 1 |
| Draft editing followed by one atomic publish | Backend Tasks 2, 3 and 6; Admin Tasks 2-6; Integration Tasks 2 and 3 |
| Push update within five seconds and last-version cache | Backend Task 7; Android Task 3; Integration Tasks 2 and 3 |
| Welcome, hotel content and scheduled announcements | Admin Tasks 3 and 5; Android Task 4 |
| Full remote control and no-more-than-three-second local switching | Android Tasks 4-6; Integration Task 7 |
| Auto-registration, first-run server URL and boot startup | Android Tasks 2, 3 and 7; Integration Task 7 |
| One administrator with password change | Backend Task 3; Admin Tasks 1 and 7 |
| Windows 11 single-machine operations and restart recovery | Backend Tasks 1 and 8; Integration Task 3 |
| Two 100-session, 30-minute, approximately 4 Mbps scenarios | Integration Tasks 1 and 4-8 |

## Completion Gate

The complete prototype is ready only when all four plans pass, the worktree is clean, Docker Compose starts from a clean machine state, an Android TV emulator completes the primary workflow, and both 100-session load scenarios produce reports meeting the approved acceptance criteria.
