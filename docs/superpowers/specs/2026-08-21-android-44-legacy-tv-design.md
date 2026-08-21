# Android 4.4 Legacy TV Compatibility Design

## 1. Purpose

Build a separately installable Android TV client for Android 4.4.2 (API 19) while preserving the existing Compose-based Android TV application unchanged. The legacy client consumes the same terminal APIs and published hotel configuration, presents the same product structure, and favors predictable playback and low memory use over animation fidelity.

The target device is the Android 4.4.2 set-top box at `192.168.81.195`. Initial delivery uses manual APK installation. ADB access is optional and must not be required for basic diagnosis.

## 2. Scope

The first legacy release includes:

- First-run server address entry and terminal auto-registration.
- Welcome home page with hotel name, welcome message, current weather, temperature, time, and rotating hotel gallery backgrounds.
- Hotel introduction page.
- Live TV page with RTSP-over-TCP playback, HLS fallback, numeric channel entry, channel up/down, channel list, retry, and back navigation.
- Movie tile that reports `功能正在开发中`.
- Announcement list and detail pages with start/end time filtering.
- Active configuration publication notifications.
- Heartbeats and weather refresh.
- Last-published configuration cache for server outages.
- Boot auto-start.
- Simplified Chinese only.
- Remote-control navigation as the primary interaction model.

The release does not include video-on-demand playback, local recording, timeshift, DRM, touch-first layouts, or multicast reception on the set-top box. The server continues to expose the already published local unicast RTSP URL to terminals.

## 3. Compatibility Baseline

- `minSdk`: 19 (Android 4.4).
- `compileSdk`: 35, matching the existing Android workspace.
- `targetSdk`: 28, avoiding newer runtime behavior contracts that provide no value on this manually deployed API 19 client.
- Separate application ID: `com.example.iptv.legacy`.
- Separate launcher label: `酒店 IPTV 兼容版`.
- Landscape-only activity presentation.
- APK carries both v1 and v2 signatures. V1 is mandatory for older package installers.
- The manifest exposes both normal launcher and Leanback launcher categories, while declaring Leanback as optional so non-certified AOSP TV boxes can install the APK.
- Native code is avoided in the first implementation. This prevents ABI-specific installation failures and keeps the APK architecture-neutral.

## 4. Technical Approach

### 4.1 Module Isolation

Add a new `legacy-app` module under `apps/android-tv`. The existing `app` module remains untouched and continues to produce the modern APK. The legacy module uses Java and Android platform Views instead of Compose, Room, DataStore, Navigation Compose, Coil, coroutines, or Media3.

Java is preferred for this module because it minimizes runtime dependencies and makes API 19 compatibility visible at compile and lint time. Shared concepts are duplicated as small legacy DTOs rather than sharing modern implementation classes whose dependencies require newer Android versions.

### 4.2 Dependencies

- ExoPlayer `2.18.7`: core, RTSP, HLS, and UI modules.
- OkHttp `3.12.13`: HTTP and WebSocket transport compatible with Android 4.4.
- JUnit `4.13.2`: local unit tests.
- Android platform `org.json`: request and response parsing.

ExoPlayer 2.18.7 is intentionally pinned. Its Core, RTSP, HLS, UI, Common, Decoder, and DataSource AAR manifests declare minimum API 16, which covers API 19. The legacy ExoPlayer line is deprecated, so dependency upgrades require an explicit API 19 compatibility review.

LibVLC is not bundled initially. It remains a fallback only if the physical box cannot decode the deployed H.264/AAC streams through ExoPlayer and the platform `MediaCodec` implementation.

## 5. Application Architecture

### 5.1 Process Services

`LegacyIptvApplication` owns process-scoped services:

- `LegacySettings`: server URL, installation ID, device ID, token, ETag, and current configuration version in `SharedPreferences`.
- `LegacyConfigStore`: atomic read/write of the full published configuration JSON in app-private storage.
- `TerminalClient`: registration, configuration, heartbeat, and weather HTTP calls.
- `ConfigPushClient`: WebSocket connection for `config_published` events with bounded reconnect backoff.
- `ImageLoader`: sampled bitmap decoding, bounded memory cache, cancellation, and placeholder behavior.
- `LegacySession`: current immutable configuration and connection state observed by activities.

Network and file operations run on a bounded `ExecutorService`. UI callbacks are posted through the main-thread `Handler`. Every executor and WebSocket has an explicit shutdown path.

### 5.2 Activities

- `LauncherActivity`: decides whether to show setup, load cached content, or refresh registered content.
- `SetupActivity`: server URL entry, validation, registration, progress, and readable error messages.
- `HomeActivity`: welcome page, weather/time, background carousel, and four primary tiles.
- `HotelActivity`: hotel images and long-form introduction.
- `LiveTvActivity`: player surface, channel overlay/list, numeric entry, retry, and playback diagnostics.
- `AnnouncementListActivity`: active announcements sorted by configured order.
- `AnnouncementDetailActivity`: selected announcement detail.

Activities receive only stable IDs through intents. They resolve full configuration data from `LegacySession`, avoiding oversized intent payloads and stale serialized objects.

## 6. Data Flow

### 6.1 First Registration

1. `LauncherActivity` finds no stored server URL and opens `SetupActivity`.
2. The user enters the server root URL.
3. The client normalizes HTTP/HTTPS scheme, host, optional port, and rejects path/query/fragment data.
4. The client persists the normalized URL and generated installation ID.
5. `POST /api/v1/terminal/register` returns the device ID and token.
6. Credentials are persisted before requesting configuration.
7. The client fetches `GET /api/v1/terminal/config`, validates it, atomically caches the raw JSON, and opens `HomeActivity`.

If the server reports an existing registration without a token, the setup screen instructs the operator to delete the terminal in the management UI and retry.

### 6.2 Published Configuration

The client sends the device ID and bearer token on terminal API requests. Configuration refresh uses `If-None-Match`; a `304` response retains the current cache. A successful payload must contain a positive version, non-empty ETag/server time, unique channel IDs/numbers, and at least one valid RTSP or HLS URL for each channel.

The complete JSON is written to a temporary app-private file, flushed, and renamed over the previous cache. If refresh fails, the last valid cache remains active and the UI displays `当前使用最近一次已发布配置`.

`ConfigPushClient` connects to `/ws/terminal`. A newer `config_published` version triggers one coalesced HTTP refresh. Reconnect uses exponential delays capped at 30 seconds. A 60-second polling refresh remains as a fallback because Android 4.4 vendor networking stacks may terminate idle WebSockets.

### 6.3 Heartbeat and Weather

- Heartbeat interval: 30 seconds while the application process is active.
- Heartbeat reports Android version, legacy app version, current channel ID, and configuration version.
- Weather refresh interval: 10 minutes, plus immediate refresh after registration and app foregrounding.
- A failed weather request retains the last successful weather value and marks it stale internally.
- The home clock uses the device clock and updates once per minute.

## 7. User Interface

The compatibility UI preserves the modern application's information hierarchy and dark translucent hotel presentation, but removes blur, Compose animation, and expensive transformations.

### 7.1 Home

- Full-screen hotel gallery bitmap with center-crop sampling.
- Background transition every 10 seconds using a short alpha cross-fade between two `ImageView` instances.
- Hotel name at the top left.
- City, weather, temperature, and time at the top right.
- Welcome message and hotel description in the central readable region.
- Bottom row: `酒店介绍`, `电视节目`, `电影播放`, `公告信息`.
- Focused tile uses a stable amber fill and dark text; unfocused tiles use translucent dark gray and white text.
- Movie selection displays a centered modal message and returns focus to the movie tile.

### 7.2 Content Pages

Hotel and announcement pages use high-contrast text, fixed focus order, bounded image dimensions, and vertical scrolling controlled by DPAD. Announcement filtering parses ISO timestamps and compares them against the current device time. Malformed announcement dates hide the invalid item instead of crashing the page.

### 7.3 Diagnostics Without ADB

Setup and playback errors include a short stable code:

- `NET-01`: server unreachable.
- `REG-01`: terminal registration rejected.
- `CFG-01`: configuration invalid or unavailable.
- `PLY-01`: RTSP session failed.
- `DEC-01`: hardware decoder initialization failed.
- `SRC-01`: source ended or timed out.

The playback error overlay shows the channel number, stream scheme, error code, and retry command without exposing the bearer token.

## 8. Live Playback

`LiveTvActivity` owns exactly one ExoPlayer instance. It releases the player on activity destruction and does not prewarm multiple channels, because the target device has unknown memory and decoder limits.

- RTSP uses `RtspMediaSource.Factory().setForceUseRtpTcp(true)`.
- HTTP `.m3u8` URLs use `HlsMediaSource`.
- RTSP is preferred when both local RTSP and HLS are available.
- Hardware decoding is used through platform `MediaCodec`.
- Initial buffer: 1.5 seconds.
- Maximum buffer: 8 seconds.
- Playback resumes after rebuffering at 2 seconds.
- A playback failure retries the same URL twice with 1-second and 3-second delays.
- If RTSP still fails and a channel supplies HLS, one HLS fallback attempt is made.
- Decoder initialization failure is not retried indefinitely; it produces `DEC-01` and keeps channel navigation usable.

Remote behavior:

- DPAD up/down: next/previous channel.
- Channel up/down keys: next/previous channel.
- Numeric keys: collect up to three digits and commit after 2 seconds or OK.
- DPAD left: open channel list overlay.
- Back: close overlay first, then return home.
- OK while an error is visible: retry current channel.

The old device may still fail to decode 1080p H.264 profiles exposed by the current sources. That result is a physical-device capability finding, not a reason to silently enable software decoding that the CPU cannot sustain.

## 9. Boot and Recovery

`BootReceiver` listens for `BOOT_COMPLETED` and launches `LauncherActivity` with `NEW_TASK | CLEAR_TOP`. If the vendor firmware blocks background activity launch, the launcher icon remains the fallback; the application reports boot-launch capability in its diagnostic screen.

After process death, the launcher restores server settings and cached configuration before network refresh. Registration credentials remain stable until the user explicitly changes the server. Changing the server clears credentials, ETag, cached configuration, and active WebSocket state as one transaction.

## 10. Security and Privacy

- HTTP is allowed because the approved deployment is an isolated hotel LAN.
- HTTPS is accepted, but Android 4.4 TLS and root certificate limitations are reported as connection errors rather than bypassed with a trust-all certificate manager.
- Tokens remain in private `SharedPreferences` and are never rendered or logged.
- Image and configuration downloads are limited by size before allocation.
- URLs are restricted to HTTP, HTTPS, and RTSP schemes.
- No external storage permission is requested.

## 11. Testing and Acceptance

### 11.1 Automated Verification

- Unit tests for server URL normalization.
- Unit tests for registration/config/weather JSON parsing.
- Unit tests for configuration validation and atomic cache selection.
- Unit tests for announcement time filtering.
- Unit tests for numeric channel selection and wraparound navigation.
- Unit tests for playback retry/fallback decisions.
- Unit tests for boot intent generation.
- Gradle `testDebugUnitTest`, `lintDebug`, and `assembleDebug`.
- APK verification with `aapt`: `sdkVersion:'19'`, launcher activity, optional Leanback feature, and ARM-independent package.
- Signature verification with `apksigner`: v1 and v2 both true.

### 11.2 Physical Device Acceptance

Using the Android 4.4.2 box:

1. Manually install the legacy debug APK without a parsing error.
2. Launch from the desktop icon in landscape mode.
3. Register against the local IPTV server.
4. Verify home background rotation, weather, time, hotel copy, and all four tiles.
5. Verify remote focus, back behavior, numeric entry, and channel up/down.
6. Play CCTV-1 through CCTV-10 for at least three minutes each and record any `DEC`, `PLY`, or `SRC` codes.
7. Verify hotel and announcement pages.
8. Disconnect the server and verify cached configuration remains usable.
9. Reconnect, publish a configuration, and verify active or polling refresh.
10. Reboot the box and verify auto-start or document vendor firmware blocking behavior.

## 12. Delivery

The module produces:

- Debug APK: `apps/android-tv/legacy-app/build/outputs/apk/debug/legacy-app-debug.apk`.
- A SHA-256 checksum displayed in the delivery report.
- Installation instructions for manual file transfer.
- A short physical-device acceptance record listing channel playback results and diagnostic codes.

The modern APK remains at its current output path and is not replaced by the legacy artifact.
