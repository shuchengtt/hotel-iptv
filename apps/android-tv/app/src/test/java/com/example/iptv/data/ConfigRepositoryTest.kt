package com.example.iptv.data

import com.example.iptv.domain.ConfigState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigRepositoryTest {
    @Test
    fun `first online fetch stores and exposes a complete version`() = runTest {
        val fixture = fixture()
        fixture.gateway.next = ConfigFetch.Updated(configJson(1), "W/\"iptv-config-1\"")

        fixture.repository.loadCached()
        fixture.repository.refresh()

        val ready = fixture.repository.state.value as ConfigState.Ready
        assertEquals(1L, ready.config.version)
        assertFalse(ready.stale)
        assertEquals(1, fixture.cache.replaceCount)
        assertEquals(1L, fixture.cache.value?.publicationVersion)
    }

    @Test
    fun `offline startup keeps last complete config marked stale`() = runTest {
        val cache = FakeCache(entity(3))
        val fixture = fixture(cache = cache)
        fixture.gateway.failure = RetryableConnectionException("offline")

        fixture.repository.loadCached()
        assertTrue((fixture.repository.state.value as ConfigState.Ready).stale)
        fixture.repository.refresh()

        val ready = fixture.repository.state.value as ConfigState.Ready
        assertEquals(3L, ready.config.version)
        assertTrue(ready.stale)
    }

    @Test
    fun `push ignores old versions and fetches complete newer version`() = runTest {
        val fixture = fixture(cache = FakeCache(entity(2)))
        fixture.repository.loadCached()

        fixture.repository.applyVersion(2)
        assertEquals(0, fixture.gateway.fetchCount)

        fixture.gateway.next = ConfigFetch.Updated(configJson(4), "W/\"iptv-config-4\"")
        fixture.repository.applyVersion(4)
        assertEquals(1, fixture.gateway.fetchCount)
        assertEquals(4L, (fixture.repository.state.value as ConfigState.Ready).config.version)
    }

    @Test
    fun `malformed update never replaces prior snapshot`() = runTest {
        val cache = FakeCache(entity(5))
        val fixture = fixture(cache = cache)
        fixture.repository.loadCached()
        fixture.gateway.next = ConfigFetch.Updated("{\"version\":6}", null)

        fixture.repository.applyVersion(6)

        val ready = fixture.repository.state.value as ConfigState.Ready
        assertEquals(5L, ready.config.version)
        assertTrue(ready.stale)
        assertEquals(0, cache.replaceCount)
        assertEquals(5L, cache.value?.publicationVersion)
    }

    @Test
    fun `configuration validates RTSP URLs and version consistency`() = runTest {
        val cache = FakeCache(entity(7))
        val fixture = fixture(cache = cache)
        fixture.repository.loadCached()
        fixture.gateway.next = ConfigFetch.Updated(
            configJson(8).replace("rtsp://192.168.1.10:8554", "http://outside.example"),
            "W/\"iptv-config-8\"",
        )

        fixture.repository.applyVersion(8)

        assertEquals(7L, (fixture.repository.state.value as ConfigState.Ready).config.version)
        assertEquals(0, cache.replaceCount)
    }

    private fun fixture(cache: FakeCache = FakeCache()): Fixture {
        val settings = FakeSettings()
        val gateway = FakeGateway()
        val events = FakeEvents()
        return Fixture(
            cache,
            gateway,
            DefaultConfigRepository(
                settings = settings,
                cache = cache,
                gateway = gateway,
                events = events,
                androidVersion = "35",
                appVersion = "1.0",
            ),
        )
    }

    private data class Fixture(
        val cache: FakeCache,
        val gateway: FakeGateway,
        val repository: DefaultConfigRepository,
    )
}

private class FakeSettings : TerminalSettings {
    override val serverUrl = MutableStateFlow<String?>("http://iptv.local")
    override val credentials = MutableStateFlow<TerminalCredentials?>(TerminalCredentials("device", "token"))
}

private class FakeCache(initial: ConfigEntity? = null) : ConfigCache {
    var value: ConfigEntity? = initial
    var replaceCount = 0

    override suspend fun read(): ConfigEntity? = value

    override suspend fun replace(value: ConfigEntity) {
        this.value = value
        replaceCount += 1
    }
}

private class FakeGateway : ConfigGateway {
    var next: ConfigFetch = ConfigFetch.NotModified
    var failure: Exception? = null
    var fetchCount = 0

    override suspend fun fetchConfig(
        serverUrl: String,
        credentials: TerminalCredentials,
        etag: String?,
    ): ConfigFetch {
        fetchCount += 1
        failure?.let { throw it }
        return next
    }

    override suspend fun heartbeat(
        serverUrl: String,
        credentials: TerminalCredentials,
        request: HeartbeatRequest,
    ) = Unit
}

private class FakeEvents : ConfigEventSource {
    val values = MutableSharedFlow<Long>()
    override fun events(serverUrl: String, credentials: TerminalCredentials): Flow<Long> = values
}

private fun entity(version: Long) = ConfigEntity(
    publicationVersion = version,
    etag = "W/\"iptv-config-$version\"",
    payloadJson = configJson(version),
)

private fun configJson(version: Long) = """
    {
      "version": $version,
      "etag": "W/\"iptv-config-$version\"",
      "server_time": "2026-08-13T12:00:00Z",
      "hotel": {
        "name": "演示酒店",
        "welcome_message": "欢迎入住",
        "description": "酒店介绍",
        "phone": "010-00000000",
        "address": "演示地址",
        "logo_url": null,
        "gallery_urls": []
      },
      "channels": [{
        "id": "channel-1",
        "number": 1,
        "name": "CCTV-1 综合",
        "slug": "cctv-1",
        "sort_order": 1,
        "logo_url": null,
        "rtsp_url": "rtsp://192.168.1.10:8554/cctv-1"
      }],
      "announcements": []
    }
""".trimIndent()
