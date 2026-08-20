# Android TV 首页优化 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 构建酒店图片轮播首页，并通过本地服务端集中提供按酒店地址解析的实时天气、温度与城市信息。

**Architecture:** FastAPI 进程使用 Open-Meteo 获取并缓存地址坐标和当前天气，通过受终端鉴权保护的本地接口提供给机顶盒。Android 使用独立 Weather Repository 周期刷新天气，Compose 首页负责本地时间、背景轮播、四入口导航和电影开发中弹窗。

**Tech Stack:** Python 3.12、FastAPI、stdlib `urllib.request`、pytest、Kotlin、Jetpack Compose for TV、OkHttp、kotlinx.serialization、Coil、JUnit、Compose UI Test、Gradle 8。

## Global Constraints

- 机顶盒天气请求只访问本地 IPTV 服务端；第三方天气请求不得出现在 APK 中。
- 地址坐标成功缓存 24 小时，天气成功缓存 20 分钟，第三方超时 5 秒。
- Android 天气刷新间隔为 10 分钟，背景图片轮播间隔为 8 秒。
- 首页酒店介绍读取已发布 `description`，最多显示三行并省略溢出内容。
- 底部入口固定为酒店介绍、电视直播、电影播放、公告信息。
- 电影播放仅显示“功能正在开发中”，不发起网络请求。
- 时间使用机顶盒本地时区，显示格式固定为 `HH:mm` 并按分钟刷新。
- 首页必须同时支持电视遥控器和 MuMu 鼠标点击。
- 不修改 PC 后台酒店字段，不增加 Redis、天气数据库表或二维码区域。
- 保留工作区中与本计划无关的未提交频道预览修改。

---

## File Structure

### New files

- `apps/api/src/iptv_api/services/weather.py`: 城市提取、Open-Meteo 客户端、天气代码映射与进程内缓存。
- `apps/api/tests/test_weather.py`: 天气核心逻辑和缓存测试。
- `apps/android-tv/app/src/main/java/com/example/iptv/data/WeatherRepository.kt`: Android 天气状态、网关接口与周期刷新。
- `apps/android-tv/app/src/test/java/com/example/iptv/data/WeatherRepositoryTest.kt`: Android 天气状态回退测试。
- `apps/android-tv/app/src/test/java/com/example/iptv/ui/HomePresentationTest.kt`: 时间、温度和轮播纯函数测试。
- `apps/android-tv/app/src/androidTest/java/com/example/iptv/HomeScreenTest.kt`: 首页入口、焦点和电影弹窗测试。

### Modified files

- `apps/api/src/iptv_api/routes/terminal.py`: 新增终端天气接口和 WeatherService 依赖。
- `apps/api/tests/test_terminals.py`: 新增终端鉴权、已发布地址和不可用响应测试。
- `apps/android-tv/app/src/main/java/com/example/iptv/data/ApiModels.kt`: 新增天气响应 DTO。
- `apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt`: 实现本地天气请求。
- `apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt`: 创建 Weather Repository。
- `apps/android-tv/app/src/main/java/com/example/iptv/MainActivity.kt`: 启停天气刷新并向 UI 暴露状态。
- `apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt`: 调整首页导航和天气状态传递。
- `apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt`: 重构完整首页。
- `apps/android-tv/app/src/main/java/com/example/iptv/ui/TvFocus.kt`: 提供暖黄色聚焦容器样式。
- `apps/android-tv/app/src/androidTest/java/com/example/iptv/FocusTraversalTest.kt`: 更新四入口焦点顺序。
- `apps/android-tv/app/build.gradle.kts`: 加入 Compose Material 图标依赖。

---

### Task 1: 服务端天气核心与缓存

**Files:**
- Create: `apps/api/src/iptv_api/services/weather.py`
- Create: `apps/api/tests/test_weather.py`

**Interfaces:**
- Produces: `city_search_term(address: str) -> str`
- Produces: `weather_condition(code: int) -> str`
- Produces: `GeoLocation(city: str, latitude: float, longitude: float)`
- Produces: `WeatherSnapshot(city: str, condition: str, temperature_c: float, observed_at: str, stale: bool = False)`
- Produces: `WeatherProvider.geocode(query: str) -> GeoLocation | None`
- Produces: `WeatherProvider.current(location: GeoLocation) -> WeatherSnapshot`
- Produces: `WeatherService.current(address: str) -> WeatherSnapshot | None`

- [ ] **Step 1: Write failing address and weather-code tests**

```python
def test_city_search_term_extracts_prefecture_and_municipality() -> None:
    assert city_search_term("河南省南阳市卧龙区中州路") == "南阳"
    assert city_search_term("北京市朝阳区建国路") == "北京"
    assert city_search_term("演示酒店一层") == "演示酒店一层"


@pytest.mark.parametrize(
    ("code", "expected"),
    [(0, "晴"), (2, "多云"), (61, "小雨"), (95, "雷阵雨"), (999, "未知天气")],
)
def test_weather_condition_uses_simplified_chinese(code: int, expected: str) -> None:
    assert weather_condition(code) == expected
```

- [ ] **Step 2: Run focused tests and verify RED**

Run: `docker compose exec api pytest tests/test_weather.py -q`

Expected: collection fails because `iptv_api.services.weather` does not exist.

- [ ] **Step 3: Implement extraction, DTOs and weather-code mapping**

Use explicit municipality handling for 北京、上海、天津、重庆. Strip province or autonomous-region prefixes before matching `市|自治州|地区|盟`; fall back to the normalized full address.

```python
@dataclass(frozen=True)
class GeoLocation:
    city: str
    latitude: float
    longitude: float


@dataclass(frozen=True)
class WeatherSnapshot:
    city: str
    condition: str
    temperature_c: float
    observed_at: str
    stale: bool = False
```

- [ ] **Step 4: Write failing provider and cache tests**

Create `FakeWeatherProvider` with `geocode_calls`, `current_calls`, `failure` and deterministic return values. Create `MutableClock` with `advance(timedelta)` and cover:

```python
async def test_service_reuses_location_and_weather_inside_ttl() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)
    first = await service.current("河南省南阳市")
    clock.advance(timedelta(minutes=19))
    second = await service.current("河南省南阳市")
    assert second == first
    assert provider.geocode_calls == 1
    assert provider.current_calls == 1


async def test_service_refreshes_weather_after_20_minutes_without_regeocoding() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)
    await service.current("河南省南阳市")
    clock.advance(timedelta(minutes=21))
    await service.current("河南省南阳市")
    assert provider.geocode_calls == 1
    assert provider.current_calls == 2


async def test_service_returns_stale_snapshot_when_provider_fails() -> None:
    clock = MutableClock(datetime(2026, 8, 14, tzinfo=UTC))
    provider = FakeWeatherProvider()
    service = WeatherService(provider, now=clock.now)
    await service.current("河南省南阳市")
    clock.advance(timedelta(minutes=21))
    provider.failure = OSError("offline")
    assert (await service.current("河南省南阳市")).stale is True


async def test_service_returns_none_for_blank_or_unresolvable_address() -> None:
    provider = FakeWeatherProvider(location=None)
    service = WeatherService(provider)
    assert await service.current("") is None
    assert await service.current("未知地址") is None
```

- [ ] **Step 5: Run cache tests and verify RED**

Run: `docker compose exec api pytest tests/test_weather.py -q`

Expected: mapping tests pass; cache tests fail because `WeatherService` and `OpenMeteoWeatherProvider` are missing.

- [ ] **Step 6: Implement provider and cache**

`OpenMeteoWeatherProvider` calls the following URLs with encoded query parameters:

```text
https://geocoding-api.open-meteo.com/v1/search?name=<query>&count=1&language=zh&countryCode=CN
https://api.open-meteo.com/v1/forecast?latitude=<lat>&longitude=<lon>&current=temperature_2m,weather_code&timezone=auto
```

Use `urllib.request.urlopen(request, timeout=5)` inside `asyncio.to_thread`. Inject the provider and UTC clock into `WeatherService`. Keep expired successful weather entries so provider failures return `dataclasses.replace(snapshot, stale=True)`.

- [ ] **Step 7: Run tests and commit**

Run: `docker compose exec api pytest tests/test_weather.py -q`

Expected: all weather tests pass.

```powershell
git add -- apps/api/src/iptv_api/services/weather.py apps/api/tests/test_weather.py
git commit -m "后端：增加酒店天气查询与缓存"
```

---

### Task 2: 终端天气 API

**Files:**
- Modify: `apps/api/src/iptv_api/routes/terminal.py`
- Modify: `apps/api/tests/test_terminals.py`

**Interfaces:**
- Consumes: `WeatherService.current(address: str) -> WeatherSnapshot | None`
- Produces: authenticated `GET /api/v1/terminal/weather`
- Produces: `get_weather_service() -> WeatherService` FastAPI dependency override point

- [ ] **Step 1: Write failing route tests**

Add a fake service and dependency override. Reuse the existing terminal registration helper to obtain `Authorization` and `X-Device-Id` headers.

```python
async def test_terminal_weather_uses_published_hotel_address(
    terminal_api, db_session, published_version
) -> None:
    published_version.public_payload["hotel"]["address"] = "河南省南阳市卧龙区"
    await db_session.commit()
    service = FakeWeatherService(
        WeatherSnapshot("南阳", "多云", 10.0, "2026-08-14T03:20:00Z")
    )
    app.dependency_overrides[get_weather_service] = lambda: service
    headers = await register_terminal_headers(terminal_api)

    response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)

    assert response.status_code == 200
    assert response.json()["city"] == "南阳"
    assert response.json()["temperatureC"] == 10.0
    assert service.addresses == ["河南省南阳市卧龙区"]
```

Add these explicit credential and unavailable-result tests:

```python
async def test_terminal_weather_requires_credentials(terminal_api) -> None:
    response = await terminal_api.get("/api/v1/terminal/weather")
    assert response.status_code == 401


async def test_terminal_weather_returns_unavailable_body(terminal_api) -> None:
    app.dependency_overrides[get_weather_service] = lambda: FakeWeatherService(None)
    headers = await register_terminal_headers(terminal_api)
    response = await terminal_api.get("/api/v1/terminal/weather", headers=headers)
    assert response.status_code == 200
    assert response.json() == UNAVAILABLE_WEATHER_BODY
```

`UNAVAILABLE_WEATHER_BODY` is the exact object:

```json
{"available": false, "city": null, "weatherText": null, "temperatureC": null, "observedAt": null, "stale": false}
```

- [ ] **Step 2: Run route tests and verify RED**

Run: `docker compose exec api pytest tests/test_terminals.py -q -k weather`

Expected: FAIL with route 404 or missing `get_weather_service`.

- [ ] **Step 3: Implement the endpoint**

Create one process-level `WeatherService(OpenMeteoWeatherProvider())` behind `get_weather_service`. Read only `(await current_published_version(db)).public_payload.hotel.address`; do not read draft content. Keep `Depends(require_terminal)` and return HTTP 200 for unavailable weather without exposing third-party exception text.

```python
@router.get("/weather")
async def weather(
    _: Annotated[Terminal, Depends(require_terminal)],
    db: Annotated[AsyncSession, Depends(get_db_session)],
    service: Annotated[WeatherService, Depends(get_weather_service)],
) -> dict[str, object]:
    version = await current_published_version(db)
    address = published_hotel_address(version)
    snapshot = await service.current(address)
    return weather_payload(snapshot)
```

- [ ] **Step 4: Run focused and full API tests**

Run:

```powershell
docker compose exec api pytest tests/test_terminals.py -q -k weather
docker compose exec api pytest -q
```

Expected: all tests pass.

- [ ] **Step 5: Commit**

```powershell
git add -- apps/api/src/iptv_api/routes/terminal.py apps/api/tests/test_terminals.py
git commit -m "后端：提供终端天气接口"
```

---

### Task 3: Android 天气客户端与 Repository

**Files:**
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/data/ApiModels.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt`
- Create: `apps/android-tv/app/src/main/java/com/example/iptv/data/WeatherRepository.kt`
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/data/WeatherRepositoryTest.kt`

**Interfaces:**
- Produces: `WeatherResponse`
- Produces: `WeatherGateway.fetchWeather(serverUrl, credentials) -> WeatherResponse`
- Produces: `WeatherState.Loading`, `WeatherState.Unavailable`, `WeatherState.Ready`
- Produces: `DefaultWeatherRepository.state`, `refresh()`, `start(scope)`, `stop()`

- [ ] **Step 1: Write failing Repository tests**

Use `FakeWeatherGateway` and `kotlinx.coroutines.test` to cover these concrete expectations:

```kotlin
@Test
fun `successful refresh exposes current weather`() = runTest {
    val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "多云", 10.0))
    val repository = DefaultWeatherRepository(FakeSettings(), gateway)
    repository.refresh()
    assertEquals(
        WeatherState.Ready("南阳", "多云", 10.0, null, false),
        repository.state.value,
    )
}

@Test
fun `network failure keeps previous weather marked stale`() = runTest {
    val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
    val repository = DefaultWeatherRepository(FakeSettings(), gateway)
    repository.refresh()
    gateway.failure = RetryableConnectionException("offline")
    repository.refresh()
    assertTrue((repository.state.value as WeatherState.Ready).stale)
}
```

Add the first-failure and schedule tests with these assertions:

```kotlin
@Test
fun `first failure exposes unavailable state`() = runTest {
    val gateway = FakeWeatherGateway(failure = RetryableConnectionException("offline"))
    val repository = DefaultWeatherRepository(FakeSettings(), gateway)
    repository.refresh()
    assertEquals(WeatherState.Unavailable, repository.state.value)
}

@Test
fun `start refreshes immediately and every ten minutes`() = runTest {
    val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
    val repository = DefaultWeatherRepository(FakeSettings(), gateway)
    repository.start(backgroundScope)
    runCurrent()
    assertEquals(1, gateway.calls)
    advanceTimeBy(599_999L)
    assertEquals(1, gateway.calls)
    advanceTimeBy(1L)
    runCurrent()
    assertEquals(2, gateway.calls)
}
```

- [ ] **Step 2: Run focused test and verify RED**

Run:

```powershell
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
apps\android-tv\gradlew.bat -p apps\android-tv :app:testDebugUnitTest --tests com.example.iptv.data.WeatherRepositoryTest
```

Expected: compilation fails because weather types do not exist.

- [ ] **Step 3: Add DTO and authenticated HTTP call**

```kotlin
@Serializable
data class WeatherResponse(
    val available: Boolean,
    val city: String? = null,
    @SerialName("weatherText") val condition: String? = null,
    val temperatureC: Double? = null,
    val observedAt: String? = null,
    val stale: Boolean = false,
)
```

`HttpTerminalApi.fetchWeather` calls `/api/v1/terminal/weather` through `authorizedRequest`, decodes `WeatherResponse`, converts IO failures to `RetryableConnectionException`, and rejects a response marked available when `city`, `weatherText`, or `temperatureC` is absent.

- [ ] **Step 4: Implement Repository state and scheduling**

```kotlin
sealed interface WeatherState {
    data object Loading : WeatherState
    data object Unavailable : WeatherState
    data class Ready(
        val city: String,
        val condition: String,
        val temperatureC: Double,
        val observedAt: String?,
        val stale: Boolean,
    ) : WeatherState
}
```

Keep a prior `Ready` value only when an unavailable response or exception belongs to the same `WeatherSource`, and set `stale=true`. A server/source change must not reuse that value. `stop()` cancels the one refresh job, while `reset()` synchronously clears the source-bound state back to `Loading`.

- [ ] **Step 5: Run tests and commit**

Run the focused test, then `apps\android-tv\gradlew.bat -p apps\android-tv :app:testDebugUnitTest`.

Expected: all Android unit tests pass.

```powershell
git add -- apps/android-tv/app/src/main/java/com/example/iptv/data/ApiModels.kt apps/android-tv/app/src/main/java/com/example/iptv/data/TerminalApi.kt apps/android-tv/app/src/main/java/com/example/iptv/data/WeatherRepository.kt apps/android-tv/app/src/test/java/com/example/iptv/data/WeatherRepositoryTest.kt
git commit -m "安卓：增加首页天气数据层"
```

---

### Task 4: 天气生命周期接线

**Files:**
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/MainActivity.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt`

**Interfaces:**
- Consumes: `DefaultWeatherRepository`
- Produces: `IptvApplication.weatherRepository`
- Produces: `IptvApp` parameter `weatherState: StateFlow<WeatherState>`

- [ ] **Step 1: Add compile-time call sites before implementation**

Wire `weatherState = model.iptvApplication.weatherRepository.state` into `IptvApp`. Pass the state through `PublishedNavigation` into `WelcomeScreen`.

- [ ] **Step 2: Run compilation and verify RED**

Run: `apps\android-tv\gradlew.bat -p apps\android-tv :app:compileDebugKotlin`

Expected: unresolved `weatherRepository` and `weatherState` errors.

- [ ] **Step 3: Initialize and manage the Repository**

Create `weatherRepository = DefaultWeatherRepository(settings, api)` beside the existing config repository. After successful registration, start both repositories with `viewModelScope`. In `changeServer`, synchronously call `weatherRepository.stop()` and then `weatherRepository.reset()` before clearing the saved server; in `onCleared`, stop both repositories.

```kotlin
iptvApplication.repository.start(viewModelScope)
iptvApplication.weatherRepository.start(viewModelScope)
```

- [ ] **Step 4: Compile, run unit tests and commit**

Run:

```powershell
apps\android-tv\gradlew.bat -p apps\android-tv :app:compileDebugKotlin :app:testDebugUnitTest
```

Expected: build and tests pass.

```powershell
git add -- apps/android-tv/app/src/main/java/com/example/iptv/IptvApplication.kt apps/android-tv/app/src/main/java/com/example/iptv/MainActivity.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt
git commit -m "安卓：接入天气刷新生命周期"
```

---

### Task 5: 首页轮播、时间与展示逻辑

**Files:**
- Create: `apps/android-tv/app/src/test/java/com/example/iptv/ui/HomePresentationTest.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt`

**Interfaces:**
- Produces: `nextCarouselIndex(current: Int, imageCount: Int) -> Int`
- Produces: `formatTemperature(value: Double) -> String`
- Produces: `formatHomeTime(value: LocalTime) -> String`
- Produces: authenticated 8-second `HomeBackgroundCarousel`

- [ ] **Step 1: Write failing pure-function tests**

```kotlin
@Test
fun `carousel wraps and single image stays fixed`() {
    assertEquals(1, nextCarouselIndex(0, 3))
    assertEquals(0, nextCarouselIndex(2, 3))
    assertEquals(0, nextCarouselIndex(0, 1))
    assertEquals(0, nextCarouselIndex(0, 0))
}

@Test
fun `temperature rounds for television display`() {
    assertEquals("10℃", formatTemperature(9.6))
    assertEquals("-3℃", formatTemperature(-2.6))
}

@Test
fun `time uses fixed hour minute format`() {
    assertEquals("09:05", formatHomeTime(LocalTime.of(9, 5)))
}
```

- [ ] **Step 2: Run tests and verify RED**

Run: `apps\android-tv\gradlew.bat -p apps\android-tv :app:testDebugUnitTest --tests com.example.iptv.ui.HomePresentationTest`

Expected: unresolved helper functions.

- [ ] **Step 3: Implement helpers and background carousel**

Use `Crossfade` with a 900 ms tween and authenticated Coil `ImageRequest`. Advance only when `galleryUrls.size > 1`:

```kotlin
LaunchedEffect(galleryUrls) {
    while (galleryUrls.size > 1) {
        delay(8_000L)
        index = nextCarouselIndex(index, galleryUrls.size)
    }
}
```

Use `onSuccess` to remember the last successfully rendered URL. On error, keep the prior background. Use solid `#101418` fallback and fixed translucent overlay bands, not decorative gradients.

- [ ] **Step 4: Implement minute-aligned local time**

Use `produceState(LocalTime.now())` and delay to the next minute boundary before subsequent `60_000L` updates. Do not use `server_time` for display.

- [ ] **Step 5: Run tests and commit**

```powershell
apps\android-tv\gradlew.bat -p apps\android-tv :app:testDebugUnitTest --tests com.example.iptv.ui.HomePresentationTest
git add -- apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt apps/android-tv/app/src/test/java/com/example/iptv/ui/HomePresentationTest.kt
git commit -m "安卓：增加首页背景轮播和实时时间"
```

---

### Task 6: 首页视觉、导航与 MuMu 验收

**Files:**
- Modify: `apps/android-tv/app/build.gradle.kts`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt`
- Modify: `apps/android-tv/app/src/main/java/com/example/iptv/ui/TvFocus.kt`
- Create: `apps/android-tv/app/src/androidTest/java/com/example/iptv/HomeScreenTest.kt`
- Modify: `apps/android-tv/app/src/androidTest/java/com/example/iptv/FocusTraversalTest.kt`

**Interfaces:**
- Consumes: `WeatherState`
- Produces: four-entry TV home screen and development dialog

- [ ] **Step 1: Add failing Compose UI tests**

Render `WelcomeScreen` with deterministic hotel, weather and clock values. Assert:

```kotlin
compose.onNodeWithText("酒店介绍").assertIsDisplayed().assertIsFocused()
compose.onNodeWithText("电视直播").assertIsDisplayed().performClick()
compose.onNodeWithText("电影播放").performClick()
compose.onNodeWithText("功能正在开发中").assertIsDisplayed()
compose.onNodeWithText("公告信息").assertIsDisplayed()
compose.onNodeWithText("南阳 | 多云 10℃ | 11:25").assertIsDisplayed()
```

Add a long `description` fixture. Give the description node `testTag("home-description")` and assert the captured `TextLayoutResult.lineCount` equals 3.

- [ ] **Step 2: Run instrumentation tests and verify RED**

Run with MuMu connected at `127.0.0.1:16384`:

```powershell
& 'C:\Program Files\Netease\MuMu\nx_device\15.0\shell\adb.exe' connect 127.0.0.1:16384
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
apps\android-tv\gradlew.bat -p apps\android-tv :app:connectedDebugAndroidTest
```

Expected: new home tests fail against the old labels and layout.

- [ ] **Step 3: Add icons and implement approved layout**

Add BOM-managed dependencies:

```kotlin
implementation("androidx.compose.material:material")
implementation("androidx.compose.material:material-icons-extended")
```

Use `Icons.Outlined.Home`, `LiveTv`, `Movie`, and `Campaign`. Build stable 16:9 regions with constrained widths and heights:

- top bar with `WELCOME | <hotel>` and weather/time;
- right-side translucent welcome panel;
- bottom row of four equal-width tiles;
- `description` with `maxLines = 3` and `TextOverflow.Ellipsis`;
- warm yellow `#FFB000` focused tile and dark translucent unfocused tile.

Use a Compose `Dialog` for “功能正在开发中”. Give its confirm button initial focus and close it on confirm or back. Remove the separate hotel navigation action from the home entry. Rename `酒店公告` to `公告信息` on the home tile while retaining the existing announcement list.

- [ ] **Step 4: Update D-pad and mouse interaction tests**

The focus order is:

```text
酒店介绍 -> 电视直播 -> 电影播放 -> 公告信息
```

Use `performClick()` for every tile to prove pointer semantics, and key-input assertions for right/left traversal and dialog dismissal.

- [ ] **Step 5: Run complete automated verification**

```powershell
docker compose exec api pytest -q
pnpm --dir apps/admin-web test
pnpm --dir apps/admin-web build
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
apps\android-tv\gradlew.bat -p apps\android-tv :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:assembleDebug
```

Expected: API, PC regression suite, Android unit/instrumentation tests and APK build all pass.

- [ ] **Step 6: Install and verify in MuMu**

```powershell
$adb='C:\Program Files\Netease\MuMu\nx_device\15.0\shell\adb.exe'
& $adb connect 127.0.0.1:16384
& $adb -s 127.0.0.1:16384 install -r apps/android-tv/app/build/outputs/apk/debug/app-debug.apk
& $adb -s 127.0.0.1:16384 shell am force-stop com.example.iptv.demo
& $adb -s 127.0.0.1:16384 shell monkey -p com.example.iptv.demo 1
```

Capture screenshots at initial load and after at least one 8-second background transition. Verify the city/weather/temperature/time line, three-line description, all four tiles, remote focus, mouse clicks, live navigation, announcement navigation, and movie dialog. Parse `adb logcat` for uncaught exceptions and failed weather requests.

- [ ] **Step 7: Commit final UI and test changes**

```powershell
git add -- apps/android-tv/app/build.gradle.kts apps/android-tv/app/src/main/java/com/example/iptv/ui/WelcomeScreen.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/IptvApp.kt apps/android-tv/app/src/main/java/com/example/iptv/ui/TvFocus.kt apps/android-tv/app/src/androidTest/java/com/example/iptv/HomeScreenTest.kt apps/android-tv/app/src/androidTest/java/com/example/iptv/FocusTraversalTest.kt
git commit -m "安卓：重构酒店电视欢迎首页"
```

---

## Final Verification Checklist

- [ ] `GET /api/v1/terminal/weather` only accepts valid terminal credentials.
- [ ] Weather uses the latest published hotel address, never draft content.
- [ ] One external weather refresh serves all connected terminals through the 20-minute cache.
- [ ] Weather failures preserve stale data and never block home navigation.
- [ ] Background images come from all published `gallery_urls` and rotate every 8 seconds.
- [ ] Hotel description is at most three lines.
- [ ] Local time updates at minute boundaries.
- [ ] Four tiles use approved labels and behavior.
- [ ] Movie dialog closes with confirm and back.
- [ ] D-pad and mouse interaction both pass in MuMu.
- [ ] New Debug APK is available at `apps/android-tv/app/build/outputs/apk/debug/app-debug.apk`.
- [ ] Pre-existing unrelated working-tree changes remain unstaged and unchanged.
