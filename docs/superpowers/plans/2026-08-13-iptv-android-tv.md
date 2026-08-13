# IPTV Android TV Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a native Android TV application that auto-registers, opens on the welcome page, operates entirely by remote control, plays local RTSP-over-TCP channels, and remains usable from the last published configuration during server outages.

**Architecture:** A single-activity Compose for TV application uses a repository to combine Room-cached published configuration with REST and WebSocket updates. Media3 ExoPlayer handles RTSP playback with TCP transport; DataStore retains the server URL and terminal identity.

**Tech Stack:** Kotlin, Gradle Kotlin DSL, Android SDK 35 with minSdk 28, Jetpack Compose for TV, Navigation Compose, Media3 ExoPlayer RTSP, Retrofit/OkHttp, Kotlin Serialization, Room, DataStore, JUnit, Turbine, Robolectric, AndroidX Test.

## Global Constraints

- Target Android 9 and later, landscape only, 1920x1080 baseline.
- Every user workflow must work with D-pad, OK, Back, Home, channel up/down and numeric keys where the device sends them.
- First launch asks for the server base URL; emulator default is `http://10.0.2.2:8080`.
- Register automatically after connectivity succeeds; no room binding and no viewer login.
- Start at the welcome page after registration and after boot.
- Consume only complete published versions; never render a partial WebSocket update.
- Cache the most recent complete configuration and retain it across process/device restarts.
- Use RTSP-over-TCP; do not silently fall back to UDP.
- Do not persist viewing history or stream content.
- All visible text is simplified Chinese.

---

## File Map

```text
apps/android-tv/
  settings.gradle.kts
  build.gradle.kts
  gradle.properties
  app/build.gradle.kts
  app/src/main/AndroidManifest.xml
  app/src/main/java/com/example/iptv/IptvApplication.kt
  app/src/main/java/com/example/iptv/MainActivity.kt
  app/src/main/java/com/example/iptv/data/ApiModels.kt
  app/src/main/java/com/example/iptv/data/TerminalApi.kt
  app/src/main/java/com/example/iptv/data/ConfigDatabase.kt
  app/src/main/java/com/example/iptv/data/SettingsStore.kt
  app/src/main/java/com/example/iptv/data/ConfigRepository.kt
  app/src/main/java/com/example/iptv/data/ConfigSocket.kt
  app/src/main/java/com/example/iptv/domain/AppConfig.kt
  app/src/main/java/com/example/iptv/ui/IptvApp.kt
  app/src/main/java/com/example/iptv/ui/SetupScreen.kt
  app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt
  app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt
  app/src/main/java/com/example/iptv/ui/HotelScreen.kt
  app/src/main/java/com/example/iptv/ui/AnnouncementListScreen.kt
  app/src/main/java/com/example/iptv/ui/AnnouncementDetailScreen.kt
  app/src/main/java/com/example/iptv/ui/TvFocus.kt
  app/src/main/java/com/example/iptv/player/PlayerController.kt
  app/src/main/java/com/example/iptv/boot/BootReceiver.kt
  app/src/test/**
  app/src/androidTest/**
```

## Interfaces Consumed and Produced

```kotlin
data class PublishedConfig(
    val version: Long,
    val publishedAt: Instant,
    val rtsp: RtspEndpoint,
    val hotel: HotelContent,
    val channels: List<Channel>,
    val announcements: List<Announcement>,
)

sealed interface ConfigState {
    data object NeedsServerAddress : ConfigState
    data object Loading : ConfigState
    data class Ready(val config: PublishedConfig, val stale: Boolean) : ConfigState
    data class Unavailable(val reason: String) : ConfigState
}

interface ConfigRepository {
    val state: StateFlow<ConfigState>
    suspend fun configureServer(baseUrl: String)
    suspend fun registerAndRefresh()
    suspend fun applyVersion(version: Long)
}
```

REST calls: `POST /api/v1/terminal/register`, `POST /api/v1/terminal/heartbeat`, `GET /api/v1/terminal/config`, and WebSocket `/ws/terminal?device_id={uuid}&token={token}`. The stream URL is assembled from the published RTSP host, port and channel path.

### Task 1: Bootstrap the TV Project and Navigation Shell

**Files:**
- Create: `apps/android-tv/settings.gradle.kts`
- Create: `apps/android-tv/build.gradle.kts`
- Create: `apps/android-tv/gradle.properties`
- Create: `apps/android-tv/app/build.gradle.kts`
- Create: `apps/android-tv/app/src/main/AndroidManifest.xml`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/MainActivity.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt`
- Test: `apps/android-tv/app/src/test/java/com/example/iptv/ui/NavigationTest.kt`

- [x] **Step 1: Write the failing navigation test**

Assert route definitions for setup, welcome, live TV, hotel information, announcement list and announcement detail, with welcome as the configured post-registration start route.

- [x] **Step 2: Confirm failure**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *NavigationTest`

Expected: FAIL because the Android project and routes are absent.

- [x] **Step 3: Implement the project shell**

Configure TV launcher intent, landscape orientation, internet/network-state permissions, Compose navigation and a non-touch application frame. Keep the setup decision outside the visual routes: missing server URL opens setup, otherwise registration begins before welcome.

- [x] **Step 4: Verify bootstrap**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *NavigationTest`

Expected: PASS.

- [x] **Step 5: Commit project shell**

```powershell
git add apps/android-tv
git commit -m "电视端：搭建Android TV工程与页面导航"
```

### Task 2: Implement Server Setup, Terminal Identity and Registration

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/SettingsStore.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/ApiModels.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/SetupScreen.kt`
- Test: `apps/android-tv/app/src/test/java/com/example/iptv/data/RegistrationTest.kt`

- [ ] **Step 1: Write failing setup and registration tests**

Cover URL normalization, HTTP/HTTPS-only validation, emulator default, stable generated terminal UUID, device metadata submission, successful registration and retryable connection errors. Assert that no room number is requested.

- [ ] **Step 2: Confirm failure**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *RegistrationTest`

Expected: FAIL.

- [ ] **Step 3: Implement setup and auto-registration**

Build a D-pad keyboard-compatible URL form with `连接服务器`. Store the accepted URL and generated ID in DataStore, then register with app version, Android version, model and current IP address.

- [ ] **Step 4: Verify registration**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *RegistrationTest`

Expected: PASS.

- [ ] **Step 5: Commit setup and registration**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/data apps/android-tv/app/src/main/java/com/example/iptv/ui/SetupScreen.kt apps/android-tv/app/src/test
git commit -m "电视端：实现服务器配置与自动注册"
```

### Task 3: Implement Published Configuration Cache and Push Refresh

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/domain/AppConfig.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/ConfigDatabase.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/ConfigRepository.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/ConfigSocket.kt`
- Test: `apps/android-tv/app/src/test/java/com/example/iptv/data/ConfigRepositoryTest.kt`

- [ ] **Step 1: Write failing cache consistency tests**

Cover first online fetch, offline startup from cache with `stale=true`, ignoring push versions at or below the active version, fetching the complete payload after a higher version event, transactional replacement, malformed payload rejection and continued use of the prior version.

- [ ] **Step 2: Confirm failure**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *ConfigRepositoryTest`

Expected: FAIL.

- [ ] **Step 3: Implement repository, Room storage and WebSocket**

Persist one serialized, schema-versioned published snapshot in a Room transaction. WebSocket messages contain only `config_published` plus version; the repository then downloads and validates the full config before replacing state. Reconnect with capped exponential backoff and send heartbeat every 30 seconds while online.

- [ ] **Step 4: Verify cache and push behavior**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *ConfigRepositoryTest`

Expected: PASS.

- [ ] **Step 5: Commit configuration delivery**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/domain apps/android-tv/app/src/main/java/com/example/iptv/data apps/android-tv/app/src/test/java/com/example/iptv/data/ConfigRepositoryTest.kt
git commit -m "电视端：实现已发布配置缓存与主动更新"
```

### Task 4: Build Welcome, Hotel and Announcement Experiences

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/HotelScreen.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/AnnouncementListScreen.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/AnnouncementDetailScreen.kt`
- Test: `apps/android-tv/app/src/test/java/com/example/iptv/ui/ContentFilteringTest.kt`
- Test: `apps/android-tv/app/src/androidTest/java/com/example/iptv/ContentNavigationTest.kt`

- [ ] **Step 1: Write failing content and focus tests**

Assert announcements appear only when enabled and `startsAt <= now < endsAt`; welcome renders hotel identity and entry commands; D-pad focus order is deterministic; Back from detail returns to the announcement list.

- [ ] **Step 2: Confirm failure**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *ContentFilteringTest`

Expected: FAIL.

- [ ] **Step 3: Implement content screens**

Use the hotel logo/gallery as primary visual content with readable 10-foot typography. Welcome exposes four stable entries: `电视直播`, `酒店介绍`, `酒店公告`, `刷新配置`. List announcements by newest active start time; details support D-pad scrolling.

- [ ] **Step 4: Verify unit and emulator navigation**

```powershell
apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *ContentFilteringTest
apps/android-tv/gradlew.bat -p apps/android-tv connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.iptv.ContentNavigationTest
```

Expected: PASS on a 1920x1080 TV emulator.

- [ ] **Step 5: Commit content screens**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/ui apps/android-tv/app/src/test apps/android-tv/app/src/androidTest
git commit -m "电视端：实现欢迎页酒店介绍与公告"
```

### Task 5: Implement RTSP-over-TCP Live Playback

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/player/PlayerController.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt`
- Test: `apps/android-tv/app/src/test/java/com/example/iptv/player/PlayerControllerTest.kt`
- Test: `apps/android-tv/app/src/androidTest/java/com/example/iptv/LiveTvNavigationTest.kt`

- [ ] **Step 1: Write failing player-state tests**

Cover RTSP URL assembly, forced TCP transport, channel up/down wrapping, numeric selection with a two-second commit timeout, OK channel-list toggle, Back returning to welcome, retry after a playback error and player release when leaving the screen.

- [ ] **Step 2: Confirm failure**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *PlayerControllerTest`

Expected: FAIL.

- [ ] **Step 3: Implement player and live UI**

Create one ExoPlayer instance per live-screen lifecycle with `RtspMediaSource.Factory().setForceUseRtpTcp(true)`. Show channel number/name briefly after switching, a left channel list on OK, and explicit `正在连接`, `信号中断` and `重试` states without resizing the video surface.

- [ ] **Step 4: Verify controls on emulator**

```powershell
apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *PlayerControllerTest
apps/android-tv/gradlew.bat -p apps/android-tv connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.iptv.LiveTvNavigationTest
```

Expected: PASS; packet inspection during integration later confirms TCP-only RTP transport.

- [ ] **Step 5: Commit live playback**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/player apps/android-tv/app/src/main/java/com/example/iptv/ui/LiveTvScreen.kt apps/android-tv/app/src/test apps/android-tv/app/src/androidTest
git commit -m "电视端：实现RTSP TCP直播与完整遥控操作"
```

### Task 6: Add Global Focus Behavior and Resilient UI States

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/ui/TvFocus.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/*.kt`
- Test: `apps/android-tv/app/src/androidTest/java/com/example/iptv/FocusTraversalTest.kt`

- [ ] **Step 1: Write failing focus and offline tests**

Navigate every screen using only key events; assert a visible focus indicator at each step, no focus trap, safe Back behavior, stale-config status without blocking content, and a recovery route when neither server nor cache is available.

- [ ] **Step 2: Confirm failure**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.iptv.FocusTraversalTest`

Expected: FAIL.

- [ ] **Step 3: Implement shared TV focus styling and states**

Use stable item dimensions, high-contrast focus borders and focus restoration when returning from detail/live screens. Provide `重新连接` and `修改服务器地址` only on the unavailable screen; stale cached content remains directly usable.

- [ ] **Step 4: Verify TV-only operation**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.iptv.FocusTraversalTest`

Expected: PASS without touch or mouse input.

- [ ] **Step 5: Commit focus behavior**

```powershell
git add apps/android-tv/app/src/main/java/com/example/iptv/ui apps/android-tv/app/src/androidTest/java/com/example/iptv/FocusTraversalTest.kt
git commit -m "电视端：完善遥控焦点与离线状态"
```

### Task 7: Implement Boot Auto-start and Release APK

**Files:**
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/boot/BootReceiver.kt`
- Modify: `apps/android-tv/app/src/main/AndroidManifest.xml`
- Modify: `apps/android-tv/app/build.gradle.kts`
- Test: `apps/android-tv/app/src/test/java/com/example/iptv/boot/BootReceiverTest.kt`

- [ ] **Step 1: Write the failing boot test**

Assert the receiver reacts to `BOOT_COMPLETED`, launches `MainActivity` with new-task flags, and does nothing for unrelated broadcasts. Verify manifest receiver export and permission declarations.

- [ ] **Step 2: Confirm failure**

Run: `apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest --tests *BootReceiverTest`

Expected: FAIL.

- [ ] **Step 3: Implement boot startup and release metadata**

Add the boot receiver and ensure startup follows the normal setup/register/cache path. Configure a debug-installable demo APK and a release signing configuration sourced only from environment variables.

- [ ] **Step 4: Run complete Android verification**

```powershell
apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest lintDebug assembleDebug
apps/android-tv/gradlew.bat -p apps/android-tv connectedDebugAndroidTest
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED
```

Expected: unit/lint/instrumentation checks PASS; after the broadcast the app opens and reaches setup or welcome as appropriate; APK exists under `app/build/outputs/apk/debug/`.

- [ ] **Step 5: Commit boot and package support**

```powershell
git add apps/android-tv
git commit -m "电视端：支持开机自启与演示APK构建"
```

## Android TV Plan Completion Gate

Run:

```powershell
apps/android-tv/gradlew.bat -p apps/android-tv testDebugUnitTest lintDebug assembleDebug
apps/android-tv/gradlew.bat -p apps/android-tv connectedDebugAndroidTest
```

Expected: all checks pass on an Android 9 TV emulator; the complete user flow works with remote key events and survives backend loss using the last complete published configuration.
