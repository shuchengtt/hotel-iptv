package com.example.iptv.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherRepositoryTest {
    @Test
    fun `successful refresh exposes current weather`() = runTest {
        val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "多云", 10.0))
        val repository = DefaultWeatherRepository(FakeWeatherSettings(), gateway)

        repository.refresh()

        assertEquals(
            WeatherState.Ready("南阳", "多云", 10.0, null, false),
            repository.state.value,
        )
    }

    @Test
    fun `network failure keeps previous weather marked stale`() = runTest {
        val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
        val repository = DefaultWeatherRepository(FakeWeatherSettings(), gateway)
        repository.refresh()
        gateway.failure = RetryableConnectionException("offline")

        repository.refresh()

        assertTrue((repository.state.value as WeatherState.Ready).stale)
    }

    @Test
    fun `same server unavailable response keeps previous weather marked stale`() = runTest {
        val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
        val repository = DefaultWeatherRepository(FakeWeatherSettings(), gateway)
        repository.refresh()
        gateway.response = WeatherResponse(available = false)

        repository.refresh()

        assertEquals(
            WeatherState.Ready("南阳", "晴", 12.0, null, stale = true),
            repository.state.value,
        )
    }

    @Test
    fun `server switch followed by unavailable response discards previous weather`() = runTest {
        val settings = FakeWeatherSettings()
        val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
        val repository = DefaultWeatherRepository(settings, gateway)
        repository.refresh()
        settings.serverUrl.value = "http://new-iptv.local"
        gateway.response = WeatherResponse(available = false)

        repository.refresh()

        assertEquals(WeatherState.Unavailable, repository.state.value)
    }

    @Test
    fun `server switch followed by failure discards previous weather`() = runTest {
        val settings = FakeWeatherSettings()
        val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
        val repository = DefaultWeatherRepository(settings, gateway)
        repository.refresh()
        settings.serverUrl.value = "http://new-iptv.local"
        gateway.failure = RetryableConnectionException("offline")

        repository.refresh()

        assertEquals(WeatherState.Unavailable, repository.state.value)
    }

    @Test
    fun `credential switch followed by failure discards previous weather`() = runTest {
        val settings = FakeWeatherSettings()
        val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
        val repository = DefaultWeatherRepository(settings, gateway)
        repository.refresh()
        settings.credentials.value = TerminalCredentials("new-device", "new-token")
        gateway.failure = RetryableConnectionException("offline")

        repository.refresh()

        assertEquals(WeatherState.Unavailable, repository.state.value)
    }

    @Test
    fun `reset clears ready weather before the next registration`() = runTest {
        val repository = DefaultWeatherRepository(
            FakeWeatherSettings(),
            FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0)),
        )
        repository.refresh()

        repository.reset()

        assertEquals(WeatherState.Loading, repository.state.value)
    }

    @Test
    fun `first failure exposes unavailable state`() = runTest {
        val gateway = FakeWeatherGateway(failure = RetryableConnectionException("offline"))
        val repository = DefaultWeatherRepository(FakeWeatherSettings(), gateway)

        repository.refresh()

        assertEquals(WeatherState.Unavailable, repository.state.value)
    }

    @Test
    fun `start refreshes immediately and every ten minutes`() = runTest {
        val gateway = FakeWeatherGateway(WeatherResponse(true, "南阳", "晴", 12.0))
        val repository = DefaultWeatherRepository(FakeWeatherSettings(), gateway)

        repository.start(backgroundScope)
        runCurrent()
        assertEquals(1, gateway.calls)
        advanceTimeBy(599_999L)
        assertEquals(1, gateway.calls)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, gateway.calls)
        repository.stop()
    }
}

private class FakeWeatherSettings : TerminalSettings {
    override val serverUrl = MutableStateFlow<String?>("http://iptv.local")
    override val credentials = MutableStateFlow<TerminalCredentials?>(TerminalCredentials("device", "token"))
}

private class FakeWeatherGateway(
    var response: WeatherResponse? = null,
    var failure: Exception? = null,
) : WeatherGateway {
    var calls = 0

    override suspend fun fetchWeather(
        serverUrl: String,
        credentials: TerminalCredentials,
    ): WeatherResponse {
        calls += 1
        failure?.let { throw it }
        return requireNotNull(response)
    }
}
