# Task 7 Report: Recording Management Web Experience

## Scope Correction

The original Task 7 frontend file list assumed that the admin recording
channels response exposed playable ranges and gaps, and that an
admin-authenticated preview manifest existed. The implementation extended the
scope minimally to add those ranges/gaps to the existing authenticated channel
response and add:

`GET /api/v1/admin/recordings/channels/{channel_id}/manifest?start=...`

The route requires an admin session but no CSRF token. It delegates to the
shared terminal catch-up manifest builder, preserving current-published channel
resolution, UTC validation, gap/future/expired errors, block construction, and
same-origin `/playback/get` URLs. The terminal bearer-token and `X-Device-Id`
authentication path remains unchanged.

## TDD Evidence

The initial focused frontend suite failed because the recording API methods and
Vue components did not exist. The isolated backend red suite failed because
the existing channel payload lacked `ranges` and `gaps`, and the admin manifest
route returned `404`. A later mapper regression confirmed that unknown backend
error codes were not being normalized before the strict allowlist was added.

## Delivered Behavior

- Added the `/recordings` admin route and `录像管理` navigation item.
- Added camelCase contracts and mappings for recording overview, channel
  status/ranges/gaps, manifests, cleanup results, and documented preview
  errors.
- Added a quiet summary band and one operational channel table with status,
  capacity progress, deterministic ordering, tooltips, icon actions, and
  responsive table overflow handling.
- Added Shanghai-local date/hour/minute selection with minute-level playback
  availability and support for a recording interval crossing midnight.
- Added a stable centered native-video preview dialog that selects the first
  manifest MP4 block and distinguishes disk, recorder, no-recording, expired,
  gap, and media-load failures.
- Added exact channel-name/cutoff cleanup confirmation, reclaimed-space
  feedback, post-cleanup refresh, and visible-only polling.

## Verification

```powershell
$env:DATABASE_URL = 'postgresql+asyncpg://iptv:iptv-local-password@localhost:55432/iptv_test'
pytest tests/test_admin_recordings.py tests/test_terminal_catchup.py -q
# 29 passed in 20.87s

Push-Location apps/admin-web
pnpm test
# 85 passed
pnpm exec vue-tsc --noEmit
pnpm exec vite build
# built in 24.87s
Pop-Location
```

`git diff --check` completed without whitespace errors. Vite emitted only its
existing third-party pure-annotation and bundle-size warnings.

## Review Fix Round 1

This follow-up preserves the scope correction above and addresses all recorded
P2 findings with red-first regressions.

- Cleanup now enters a single `cleaning` state before confirmation, disables
  and loads the command while in flight, snapshots the exact selected channels
  and cutoff, reports API failures with actionable operator feedback, and
  always resets the state. A successful cleanup whose refresh fails is reported
  separately so the operator can manually verify the result.
- Recording capacity states are now a closed backend response contract. Unknown
  manager values normalize to `error` with `服务异常` and a service warning. The
  frontend API mapper independently fails closed for malformed or future values.
- The channel list is now a native named HTML table with scoped headers. The
  date, hour, and minute controls have explicit accessible names, while the
  responsive overflow behavior and page layout remain unchanged.

### Review Verification

```powershell
$env:DATABASE_URL = 'postgresql+asyncpg://iptv:iptv-local-password@localhost:55432/iptv_test'
pytest tests/test_admin_recordings.py -q
# 21 passed in 15.72s

Push-Location apps/admin-web
pnpm exec vitest run src/views/RecordingsView.spec.ts src/components/RecordingTimePicker.spec.ts src/api/admin.spec.ts
# 23 passed
pnpm test
# 90 passed
pnpm exec vue-tsc --noEmit
pnpm exec vite build
# built in 19.46s
Pop-Location
```

`git diff --check` completed without whitespace errors. Vite emitted only the
existing third-party pure-annotation and bundle-size warnings.
