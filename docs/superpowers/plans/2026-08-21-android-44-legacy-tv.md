# Android 4.4 Legacy TV Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver a separately installable, full-feature hotel IPTV APK that runs on the Android 4.4.2 (API 19) set-top box and consumes the existing terminal APIs and published configuration.

**Architecture:** Add an isolated Java/View-based `legacy-app` module beside the existing Compose `app`. The legacy client uses API-19-compatible ExoPlayer 2.18.7, OkHttp 3.12.13, `org.json`, `SharedPreferences`, and an atomic private-file cache; no modern app implementation classes are shared into the legacy module.

**Tech Stack:** Android Gradle Plugin 8.7.3, Java 8, Android platform Views, ExoPlayer 2.18.7, OkHttp/MockWebServer 3.12.13, JUnit 4.13.2.

**Spec:** `docs/superpowers/specs/2026-08-21-android-44-legacy-tv-design.md`

## Global Constraints

- Preserve the existing `apps/android-tv/app` module and modern APK behavior.
- `legacy-app` uses `minSdk=19`, `targetSdk=28`, `compileSdk=35`, application ID `com.example.iptv.legacy`.
- Generate v1 and v2 APK signatures.
- Keep Leanback optional and expose both normal and Leanback launcher categories.
- UI language is Simplified Chinese and landscape-only.
- RTSP playback always uses RTP over RTSP/TCP; HLS is fallback only.
- Keep one player instance and one active decoder in `LiveTvActivity`.
- No token may be displayed or logged.
- No external-storage permission, native library, Compose, Room, DataStore, Coil, coroutine, or Media3 dependency may enter `legacy-app`.
- Every production behavior starts with a failing focused test unless it is Android resource/build configuration.
- Stage and commit only files named by the current task; preserve `artifacts/` and unrelated worktree state.

---

### Task 1: Scaffold the API 19 Application Module

**Files:**
- Modify: `apps/android-tv/settings.gradle.kts`
- Create: `apps/android-tv/legacy-app/build.gradle.kts`
- Create: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/LauncherActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/res/values/strings.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/values/styles.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/drawable/focus_tile.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/drawable/unfocused_tile.xml`
- Copy: `apps/android-tv/app/src/main/res/drawable-nodpi/app_icon.png` to `apps/android-tv/legacy-app/src/main/res/drawable-nodpi/app_icon.png`
- Copy: `apps/android-tv/app/src/main/res/drawable-nodpi/tv_banner.png` to `apps/android-tv/legacy-app/src/main/res/drawable-nodpi/tv_banner.png`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/CompatibilityContractTest.java`

**Interfaces:**
- Produces Gradle module `:legacy-app` and launcher component `com.example.iptv.legacy/.LauncherActivity`.
- Produces dependency versions consumed by all later tasks: ExoPlayer `2.18.7`, OkHttp `3.12.13`.

- [ ] **Step 1: Write the failing compatibility contract test**

```java
public final class CompatibilityContractTest {
    @Test public void moduleTargetsAndroid44WithoutRequiredLeanback() throws Exception {
        String gradle = read("build.gradle.kts");
        String manifest = read("src/main/AndroidManifest.xml");
        assertTrue(gradle.contains("minSdk = 19"));
        assertTrue(gradle.contains("targetSdk = 28"));
        assertTrue(gradle.contains("enableV1Signing = true"));
        assertTrue(gradle.contains("enableV2Signing = true"));
        assertTrue(manifest.contains("android.software.leanback\" android:required=\"false"));
        assertTrue(manifest.contains("android.intent.category.LAUNCHER"));
        assertTrue(manifest.contains("android.intent.category.LEANBACK_LAUNCHER"));
    }

    private static String read(String path) throws Exception {
        Path module = Paths.get(System.getProperty("legacy.module.dir"));
        return new String(Files.readAllBytes(module.resolve(path)), StandardCharsets.UTF_8);
    }
}
```

- [ ] **Step 2: Run the test and verify RED**

Run from `apps/android-tv`:

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests com.example.iptv.legacy.CompatibilityContractTest
```

Expected: FAIL because `:legacy-app` and its contract files do not exist.

- [ ] **Step 3: Create the module and minimal launcher**

Use this dependency and Android block in `legacy-app/build.gradle.kts`:

```kotlin
plugins { id("com.android.application") }

android {
    namespace = "com.example.iptv.legacy"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.iptv.legacy"
        minSdk = 19
        targetSdk = 28
        versionCode = 1
        versionName = "1.0.0-legacy-demo"
    }
    signingConfigs.getByName("debug") {
        enableV1Signing = true
        enableV2Signing = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    testOptions.unitTests.all {
        it.systemProperty("legacy.module.dir", projectDir.absolutePath)
    }
}

dependencies {
    implementation("com.google.android.exoplayer:exoplayer-core:2.18.7")
    implementation("com.google.android.exoplayer:exoplayer-rtsp:2.18.7")
    implementation("com.google.android.exoplayer:exoplayer-hls:2.18.7")
    implementation("com.google.android.exoplayer:exoplayer-ui:2.18.7")
    implementation("com.squareup.okhttp3:okhttp:3.12.13")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:3.12.13")
}
```

Make `LauncherActivity` render a black full-screen `TextView` containing `正在启动酒店 IPTV` without AppCompat.

- [ ] **Step 4: Run contract, unit, lint, and assemble checks**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
```

Expected: BUILD SUCCESSFUL and `legacy-app-debug.apk` exists.

- [ ] **Step 5: Commit the module scaffold**

```powershell
git add apps/android-tv/settings.gradle.kts apps/android-tv/legacy-app
git commit -m "安卓兼容版：建立 API 19 应用模块"
```

---

### Task 2: Parse and Validate Published Configuration

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/HotelContent.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/Channel.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/Announcement.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/PublishedConfig.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/WeatherData.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model/TerminalCredentials.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigJsonParser.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigValidationException.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/ConfigJsonParserTest.java`

**Interfaces:**
- Produces `PublishedConfig ConfigJsonParser.parse(String json)`.
- Produces immutable model getters used by repository, presentation, and playback tasks.
- Throws `ConfigValidationException` for malformed payloads, duplicate channel IDs/numbers, invalid version/ETag, or channels without RTSP/HLS URLs.

- [ ] **Step 1: Write failing parser tests**

Cover a valid hotel/channel/announcement payload and these independent failures:

```java
@Test public void rejectsDuplicateChannelNumbers() throws Exception {
    String json = fixtureWithChannels(channel("a", 1), channel("b", 1));
    try {
        new ConfigJsonParser().parse(json);
        fail("expected duplicate channel rejection");
    } catch (ConfigValidationException error) {
        assertEquals("频道号重复", error.getMessage());
    }
}

@Test public void acceptsRtspWithOptionalHlsFallback() throws Exception {
    PublishedConfig value = new ConfigJsonParser().parse(validFixture());
    assertEquals(1651L, value.getVersion());
    assertEquals("rtsp://192.168.81.140:8554/live/cctv1", value.getChannels().get(0).getRtspUrl());
}
```

- [ ] **Step 2: Verify parser tests fail because parser/models are absent**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.data.ConfigJsonParserTest"
```

- [ ] **Step 3: Implement immutable models and `org.json` parser**

Parse exact server fields: `version`, `etag`, `server_time`, `hotel`, `channels`, `announcements`, `welcome_message`, `logo_url`, `gallery_urls`, `sort_order`, `rtsp_url`, `hls_url`, `starts_at`, and `ends_at`. Return unmodifiable defensive list copies. Validate URL schemes with `java.net.URI` and allow only `rtsp`, `http`, and `https` according to field purpose.

- [ ] **Step 4: Run parser tests and the module suite**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest
```

Expected: all tests PASS.

- [ ] **Step 5: Commit domain parsing**

```powershell
git add apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/model apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigJsonParser.java apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/ConfigJsonParserTest.java
git commit -m "安卓兼容版：解析并校验发布配置"
```

---

### Task 3: Persist Settings and Atomic Offline Configuration

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ServerAddress.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/SettingsStore.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/AndroidSettingsStore.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigStore.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/AtomicConfigStore.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/ServerAddressTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/AtomicConfigStoreTest.java`

**Interfaces:**
- Produces `String ServerAddress.normalize(String input)`.
- Produces settings operations for server URL, installation ID, credentials, ETag, and version.
- Produces `String ConfigStore.read()` and `void ConfigStore.replace(String json)`.

- [ ] **Step 1: Write failing URL and cache tests**

```java
@Test public void normalizesServerRoot() {
    assertEquals("http://192.168.81.140:8080", ServerAddress.normalize(" HTTP://192.168.81.140:8080/ "));
}

@Test public void rejectsApiPath() {
    assertInvalid("http://192.168.81.140:8080/api/v1", "请输入服务器根地址，不要附加接口路径");
}

@Test public void failedReplacementKeepsLastValidFile() throws Exception {
    AtomicConfigStore store = new AtomicConfigStore(folder, new FailingMoveStrategy());
    write(folder, "published-config.json", "old");
    try { store.replace("new"); fail("expected write failure"); } catch (IOException expected) { }
    assertEquals("old", read(folder, "published-config.json"));
}
```

- [ ] **Step 2: Verify focused tests fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.data.ServerAddressTest" --tests "com.example.iptv.legacy.data.AtomicConfigStoreTest"
```

- [ ] **Step 3: Implement normalization, private settings, and atomic file replacement**

`AndroidSettingsStore` uses `Context.MODE_PRIVATE`. `AtomicConfigStore` writes UTF-8 to `published-config.tmp`, flushes and closes it, then renames it to `published-config.json`; if replacement fails, it restores the previous file and throws `IOException`.

Changing the server must clear credentials, ETag, version, and cache through a single `clearRegistration()` coordinator call.

- [ ] **Step 4: Run all unit tests**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest
```

- [ ] **Step 5: Commit persistence**

```powershell
git add apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data
git commit -m "安卓兼容版：缓存终端设置和发布配置"
```

---

### Task 4: Implement Terminal HTTP and Configuration Push Clients

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/TerminalApi.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/OkHttpTerminalApi.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/TerminalApiException.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigResponse.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/ConfigPushClient.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data/PushEventParser.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/OkHttpTerminalApiTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data/PushEventParserTest.java`

**Interfaces:**
- Produces `TerminalCredentials register(String serverUrl, String installationId, String appVersion)`.
- Produces `ConfigResponse fetchConfig(String serverUrl, TerminalCredentials credentials, String etag)` with status `UPDATED` or `NOT_MODIFIED`, body, and ETag.
- Produces `void heartbeat(String serverUrl, TerminalCredentials credentials, String androidVersion, String appVersion, String currentChannelId, Long configurationVersion)`.
- Produces `WeatherData fetchWeather(String serverUrl, TerminalCredentials credentials)`.
- All terminal methods are synchronous and throw `TerminalApiException`; callers place them on the repository executor.
- Produces `ConfigPushClient.start(serverUrl, credentials, Listener)` and `stop()`.

- [ ] **Step 1: Write failing MockWebServer contract tests**

```java
@Test public void configRequestCarriesTerminalHeadersAndEtag() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(304));
    api.fetchConfig(server.url("/").toString(), credentials, "v1651");
    RecordedRequest request = server.takeRequest();
    assertEquals("/api/v1/terminal/config", request.getPath());
    assertEquals("Bearer token-1", request.getHeader("Authorization"));
    assertEquals("device-1", request.getHeader("X-Device-Id"));
    assertEquals("v1651", request.getHeader("If-None-Match"));
}

@Test public void parsesPublishedPushVersion() throws Exception {
    assertEquals(Long.valueOf(1652), new PushEventParser().publishedVersion("{\"type\":\"config_published\",\"version\":1652}"));
    assertNull(new PushEventParser().publishedVersion("{\"type\":\"pong\"}"));
}
```

- [ ] **Step 2: Verify API tests fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.data.OkHttpTerminalApiTest" --tests "com.example.iptv.legacy.data.PushEventParserTest"
```

- [ ] **Step 3: Implement exact server contracts**

Use `MediaType.parse("application/json; charset=utf-8")` and `RequestBody.create`. Set 8-second connect and 12-second read timeouts. Map connection failures to `NET-01`, registration rejection to `REG-01`, and invalid configuration/weather payloads to `CFG-01`. WebSocket URL conversion is `http->ws` and `https->wss`; URL-encode device ID and token with UTF-8.

- [ ] **Step 4: Run focused and full tests**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest
```

- [ ] **Step 5: Commit transport clients**

```powershell
git add apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/data apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/data
git commit -m "安卓兼容版：接入终端接口和配置推送"
```

---

### Task 5: Coordinate Registration, Cached Startup, Refresh, and Heartbeat

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/LegacyIptvApplication.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/session/LegacySession.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/session/LegacyRepository.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/session/RefreshDecision.java`
- Modify: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/session/LegacyRepositoryTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/session/RefreshDecisionTest.java`

**Interfaces:**
- Produces session states `NEEDS_SETUP`, `LOADING`, `READY`, and `UNAVAILABLE` with `stale`, config, weather, and error fields.
- Produces `register`, `loadCachedThenRefresh`, `refresh`, `changeServer`, `startBackgroundWork`, and `stopBackgroundWork`.
- Activities observe `LegacySession.Listener` callbacks on the main thread.

- [ ] **Step 1: Write failing repository decision tests**

```java
@Test public void cachedConfigRemainsReadyWhenRefreshFails() throws Exception {
    cache.replace(validConfigJson(1651));
    gateway.failConfigWith(new IOException("offline"));
    repository.loadCachedThenRefresh();
    assertEquals(SessionState.READY, session.snapshot().getState());
    assertTrue(session.snapshot().isStale());
    assertEquals(1651L, session.snapshot().getConfig().getVersion());
}

@Test public void olderPushDoesNotRefresh() {
    assertFalse(RefreshDecision.shouldFetch(1651, 1651));
    assertFalse(RefreshDecision.shouldFetch(1651, 1650));
    assertTrue(RefreshDecision.shouldFetch(1651, 1652));
}
```

- [ ] **Step 2: Verify repository tests fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.session.*"
```

- [ ] **Step 3: Implement repository and process services**

Use one fixed executor with two threads and one `Handler(Looper.getMainLooper())`. Coalesce concurrent refresh requests with an `AtomicBoolean`. Schedule heartbeat every 30 seconds, weather every 10 minutes, and configuration polling every 60 seconds. Push reconnect delays are `1, 2, 4, 8, 16, 30` seconds.

- [ ] **Step 4: Run repository and module tests**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest
```

- [ ] **Step 5: Commit orchestration**

```powershell
git add apps/android-tv/legacy-app/src/main/AndroidManifest.xml apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/LegacyIptvApplication.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/session apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/session
git commit -m "安卓兼容版：恢复配置并维护终端会话"
```

---

### Task 6: Build Launcher and Server Setup Flow

**Files:**
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/LauncherActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/SetupActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/HomeActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/ErrorMessage.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/Failure.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/LauncherRouting.java`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_launcher.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_setup.xml`
- Modify: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ui/ErrorMessageTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/LauncherRoutingTest.java`

**Interfaces:**
- Produces deterministic route `SETUP`, `HOME`, or `STATUS` from session state.
- Produces user-facing error strings without credentials or stack traces.

- [ ] **Step 1: Write failing route and error tests**

```java
@Test public void noServerRoutesToSetup() {
    assertEquals(Route.SETUP, LauncherRouting.route(SessionState.NEEDS_SETUP));
}

@Test public void connectionFailureUsesStableCode() {
    assertEquals("NET-01 无法连接服务器，请检查网络和地址", ErrorMessage.forFailure(Failure.NETWORK));
}
```

- [ ] **Step 2: Verify RED**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.ui.*"
```

- [ ] **Step 3: Implement launcher and setup UI**

The setup screen contains a single-line server `EditText`, `连接服务器` button, progress indicator, and error `TextView`. Default focus starts on the input. DPAD center on the button normalizes and registers. Success opens `HomeActivity` with `CLEAR_TASK | NEW_TASK`; changing server later clears registration and returns here. At this task boundary `HomeActivity` is a buildable status shell that renders `正在加载酒店首页`; Task 7 replaces its content after presentation tests fail.

- [ ] **Step 4: Build and lint the setup flow**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
```

- [ ] **Step 5: Commit setup flow**

```powershell
git add apps/android-tv/legacy-app/src/main/AndroidManifest.xml apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/LauncherActivity.java apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui apps/android-tv/legacy-app/src/main/res/layout apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ui
git commit -m "安卓兼容版：实现服务器设置和启动路由"
```

---

### Task 7: Build Home, Hotel, and Announcement Experiences

**Files:**
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/HomeActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/LiveTvActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/HotelActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/AnnouncementListActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/AnnouncementDetailActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/HomePresenter.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/HomeViewModel.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/AnnouncementFilter.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/IsoTimeParser.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/image/SampledImageLoader.java`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_home.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_hotel.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_announcement_list.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_announcement_detail.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/item_announcement.xml`
- Modify: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ui/HomePresenterTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ui/AnnouncementFilterTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ui/IsoTimeParserTest.java`

**Interfaces:**
- Produces `HomeViewModel HomePresenter.present(config, weather, now)`.
- Produces `List<Announcement> AnnouncementFilter.active(items, nowMillis)`.
- Produces `long IsoTimeParser.parseMillis(String value)` for `Z`, `+08:00`, optional fractional seconds, and equivalent negative offsets without `java.time`.
- Produces cancellable image requests bounded to 8 MiB memory cache and sampled to requested dimensions.

- [ ] **Step 1: Write failing presentation tests**

```java
@Test public void homeUsesHotelCopyAndWeather() {
    HomeViewModel value = presenter.present(config, weather("南阳", "多云", 10.0), fixedTime);
    assertEquals("欢迎入住", value.getWelcomeTitle());
    assertEquals(config.getHotel().getDescription(), value.getDescription());
    assertEquals("南阳 | 多云 10°C | 11:25", value.getStatusLine());
}

@Test public void filtersAnnouncementByInclusiveWindow() {
    assertEquals(Arrays.asList(active), filter.active(Arrays.asList(expired, active, future), noon));
}

@Test public void parsesServerIsoOffsetOnApi19CodePath() throws Exception {
    assertEquals(1787270400000L, IsoTimeParser.parseMillis("2026-08-21T00:00:00+00:00"));
}
```

- [ ] **Step 2: Verify presentation tests fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.ui.HomePresenterTest" --tests "com.example.iptv.legacy.ui.AnnouncementFilterTest"
```

- [ ] **Step 3: Implement pages and lightweight image carousel**

Use two full-screen `ImageView` layers and a 400 ms alpha transition every 10 seconds. Decode images with `BitmapFactory.Options.inJustDecodeBounds`, calculate a power-of-two sample size, reject payloads above 12 MiB, and cancel obsolete requests. Home tiles are fixed-size focusable views with explicit `nextFocusLeft/Right` IDs. Normalize ISO offsets from `+08:00` to `+0800` and parse with `SimpleDateFormat`; do not import `java.time`.

The movie tile opens an `AlertDialog` containing `功能正在开发中`. Hotel and announcement text scroll with DPAD and restore focus after returning. This task creates a buildable `LiveTvActivity` navigation shell containing `正在加载电视节目`; Task 8 replaces it with the tested player implementation.

- [ ] **Step 4: Run tests, lint, and assemble**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
```

- [ ] **Step 5: Commit content UI**

```powershell
git add apps/android-tv/legacy-app/src/main/AndroidManifest.xml apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/image apps/android-tv/legacy-app/src/main/res/layout apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ui
git commit -m "安卓兼容版：实现首页酒店和公告页面"
```

---

### Task 8: Implement API 19 RTSP/HLS Live Playback

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/ChannelNavigator.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/NumericChannelEntry.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/PlaybackPolicy.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player/LegacyPlayerController.java`
- Modify: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/LiveTvActivity.java`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/activity_live_tv.xml`
- Create: `apps/android-tv/legacy-app/src/main/res/layout/item_channel.xml`
- Modify: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/ChannelNavigatorTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/NumericChannelEntryTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player/PlaybackPolicyTest.java`

**Interfaces:**
- Produces channel navigation by index/number with wraparound.
- Produces retry decisions `RETRY_RTSP`, `FALLBACK_HLS`, and `STOP_WITH_ERROR`.
- Produces controller callbacks `onConnecting`, `onPlaying`, and `onFailure(code, detail)`.

- [ ] **Step 1: Write failing navigation and retry tests**

```java
@Test public void wrapsPreviousFromFirstToLast() {
    assertEquals(9, ChannelNavigator.previous(0, 10));
}

@Test public void commitsTwoDigitChannelAfterTimeout() {
    NumericChannelEntry entry = new NumericChannelEntry(2000);
    entry.push(1, 0); entry.push(0, 200);
    assertEquals(Integer.valueOf(10), entry.commitIfDue(2200));
}

@Test public void fallsBackToHlsAfterTwoRtspFailures() {
    assertEquals(Action.FALLBACK_HLS, policy.afterFailure(Protocol.RTSP, 2, true, FailureKind.SOURCE));
}
```

- [ ] **Step 2: Verify player tests fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.player.*"
```

- [ ] **Step 3: Implement one-player controller and TV controls**

Build `DefaultLoadControl` with `1500, 8000, 1500, 2000` millisecond durations. Create RTSP sources with `new RtspMediaSource.Factory().setForceUseRtpTcp(true)`. Create HLS sources with `HlsMediaSource.Factory`. Never hold a second ExoPlayer instance.

Map decoder initialization to `DEC-01`, RTSP/session errors to `PLY-01`, and source timeout/end to `SRC-01`. Retry after 1 and 3 seconds, then use HLS once when available. Keep DPAD and channel selection active while the error overlay is visible.

- [ ] **Step 4: Run tests, lint, and assemble**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
```

- [ ] **Step 5: Commit playback**

```powershell
git add apps/android-tv/legacy-app/src/main/AndroidManifest.xml apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/player apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/ui/LiveTvActivity.java apps/android-tv/legacy-app/src/main/res/layout/activity_live_tv.xml apps/android-tv/legacy-app/src/main/res/layout/item_channel.xml apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/player
git commit -m "安卓兼容版：实现 RTSP TCP 直播和遥控选台"
```

---

### Task 9: Add Boot Startup and Recovery Contracts

**Files:**
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/boot/BootReceiver.java`
- Create: `apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/boot/BootCommand.java`
- Modify: `apps/android-tv/legacy-app/src/main/AndroidManifest.xml`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/boot/BootCommandTest.java`
- Test: `apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ManifestContractTest.java`

**Interfaces:**
- Produces nullable `BootCommand BootCommand.forAction(String action)` only for `BOOT_COMPLETED`; `BootReceiver` converts the command to an explicit launcher intent with the recorded flags.
- Manifest requests `RECEIVE_BOOT_COMPLETED`, `INTERNET`, and `ACCESS_NETWORK_STATE` only.

- [ ] **Step 1: Write failing boot and manifest tests**

```java
@Test public void bootLaunchesLauncherWithRecoveryFlags() {
    BootCommand command = BootCommand.forAction(Intent.ACTION_BOOT_COMPLETED);
    assertEquals(LauncherActivity.class.getName(), command.getTargetClassName());
    assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP, command.getFlags());
}
```

Assert the manifest receiver is exported, handles `BOOT_COMPLETED`, and no external storage permission exists.

- [ ] **Step 2: Verify tests fail**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest --tests "com.example.iptv.legacy.boot.*" --tests "com.example.iptv.legacy.ManifestContractTest"
```

- [ ] **Step 3: Implement boot receiver and recovery-safe launch**

Ignore every action except `BOOT_COMPLETED`. Start `LauncherActivity`, which then restores cached configuration before any network refresh. Do not start a service from the receiver.

- [ ] **Step 4: Run unit and lint checks**

```powershell
.\gradlew.bat :legacy-app:testDebugUnitTest :legacy-app:lintDebug
```

- [ ] **Step 5: Commit boot behavior**

```powershell
git add apps/android-tv/legacy-app/src/main/AndroidManifest.xml apps/android-tv/legacy-app/src/main/java/com/example/iptv/legacy/boot apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/boot apps/android-tv/legacy-app/src/test/java/com/example/iptv/legacy/ManifestContractTest.java
git commit -m "安卓兼容版：支持开机启动和缓存恢复"
```

---

### Task 10: Verify APK Compatibility and Prepare Physical Delivery

**Files:**
- Create: `apps/android-tv/scripts/verify-legacy-apk.ps1`
- Create: `apps/android-tv/scripts/verify-legacy-apk.tests.ps1`
- Create: `docs/android-44-legacy-installation.md`
- Create: `artifacts/android-44-legacy-acceptance.md` (delivery artifact, do not commit)

**Interfaces:**
- Verification script accepts `-ApkPath` and exits nonzero unless min SDK, launcher, Leanback optionality, and v1/v2 signatures match the spec.
- Produces SHA-256 and exact APK path.

- [ ] **Step 1: Write failing verification-script tests**

The test script invokes the verifier with a missing APK and a modern APK. Assert missing APK fails with `APK_NOT_FOUND` and the modern APK fails with `MIN_SDK_EXPECTED_19`.

- [ ] **Step 2: Run script tests and verify RED**

```powershell
powershell -ExecutionPolicy Bypass -File apps/android-tv/scripts/verify-legacy-apk.tests.ps1
```

- [ ] **Step 3: Implement deterministic APK verification**

Locate latest Android SDK build tools, run `aapt dump badging`, and require:

```text
package: name='com.example.iptv.legacy'
sdkVersion:'19'
targetSdkVersion:'28'
launchable-activity: name='com.example.iptv.legacy.LauncherActivity'
leanback-launchable-activity: name='com.example.iptv.legacy.LauncherActivity'
```

Run `apksigner verify --verbose` and require both `Verified using v1 scheme ... true` and `Verified using v2 scheme ... true`. Reject any `lib/` entries from `aapt list` so the first build remains ABI-independent.

- [ ] **Step 4: Run full modern and legacy regression verification**

```powershell
Set-Location apps/android-tv
.\gradlew.bat :app:testDebugUnitTest :legacy-app:testDebugUnitTest :legacy-app:lintDebug :legacy-app:assembleDebug
Set-Location ../..
powershell -ExecutionPolicy Bypass -File apps/android-tv/scripts/verify-legacy-apk.tests.ps1
powershell -ExecutionPolicy Bypass -File apps/android-tv/scripts/verify-legacy-apk.ps1 -ApkPath apps/android-tv/legacy-app/build/outputs/apk/debug/legacy-app-debug.apk
```

Expected: all Gradle tasks and script assertions pass. Record APK size and SHA-256 in `docs/android-44-legacy-installation.md` only if the document clearly labels them as build-specific values; otherwise report them in the final delivery message.

- [ ] **Step 5: Commit verification and installation documentation**

```powershell
git add apps/android-tv/scripts/verify-legacy-apk.ps1 apps/android-tv/scripts/verify-legacy-apk.tests.ps1 docs/android-44-legacy-installation.md
git commit -m "安卓兼容版：验证 APK 并补充安装说明"
```

- [ ] **Step 6: Manually install and execute the API 19 acceptance checklist**

Copy only `legacy-app-debug.apk` to the box, compare its SHA-256 before installation, and complete the spec's ten physical-device checks. For CCTV-1 through CCTV-10, record start result, three-minute stability, audio, decoder/source error code, and remote-control behavior in `artifacts/android-44-legacy-acceptance.md`.

If installation still reports a parsing error, compare the on-box file size/hash first. If installation succeeds but playback reports `DEC-01`, stop before adding libVLC and review the device codec result with the user as a separate architectural decision.
