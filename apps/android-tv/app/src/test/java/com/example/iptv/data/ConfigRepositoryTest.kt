package com.example.iptv.data

import com.example.iptv.domain.ConfigState
import com.example.iptv.domain.PublishedConfig
import com.example.iptv.domain.validate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.Json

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
            configJson(8)
                .replace("rtsp://192.168.1.10:8554", "http://outside.example")
                .replace(
                    "http://192.168.1.10:8080/live-hls",
                    "rtsp://outside.example",
                ),
            "W/\"iptv-config-8\"",
        )

        fixture.repository.applyVersion(8)

        assertEquals(7L, (fixture.repository.state.value as ConfigState.Ready).config.version)
        assertEquals(0, cache.replaceCount)
    }

    @Test
    fun `configuration defaults historical channel protocol to HLS`() {
        val decoded = Json { ignoreUnknownKeys = true }
            .decodeFromString<PublishedConfig>(configJson(1))
            .validate()

        assertEquals("hls", decoded.channels.single().preferredProtocol)
        assertEquals(
            "http://192.168.1.10:8080/live-hls/live/cctv1/index.m3u8",
            decoded.channels.single().hlsUrl,
        )
    }

    @Test
    fun `configuration rejects unknown preferred protocol`() {
        val payload = configJson(1).replace(
            "\"hls_url\":",
            "\"preferred_protocol\": \"udp\", \"hls_url\":",
        )

        val result = runCatching {
            Json { ignoreUnknownKeys = true }
                .decodeFromString<PublishedConfig>(payload)
                .validate()
        }

        assertTrue(result.isFailure)
    }

    @Test
    fun `configuration decodes all VOD categories and defaults missing catalog to empty`() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<PublishedConfig>(vodConfigJson()).validate()
        assertEquals(listOf("movie", "tv_series", "variety", "animation", "short_drama"), decoded.vod.map { it.category })
        assertEquals("https://iptv.local/vod-media/movie.mp4", decoded.vod.first().episodes.first().mediaUrl)

        val withoutVod = json.decodeFromString<PublishedConfig>(configJson(1)).validate()
        assertTrue(withoutVod.vod.isEmpty())
    }

    @Test
    fun `configuration rejects invalid VOD catalogs`() {
        val json = Json { ignoreUnknownKeys = true }
        val valid = vodConfigJson()
        val invalid = listOf(
            valid.replace("\"title-2\"", "\"title-1\""),
            valid.replace("\"episode-2\"", "\"episode-1\""),
            valid.replace("https://iptv.local/vod-media/series.mp4", "rtsp://iptv.local/series"),
            valid.replace("\"episode_number\":2", "\"episode_number\":0"),
            valid.replace(
                Regex("\"episodes\":\\[\\{\"id\":\"episode-2\".*?}]", RegexOption.DOT_MATCHES_ALL),
                "\"episodes\":[]",
            ),
        )
        invalid.forEachIndexed { index, payload ->
            val result = runCatching { json.decodeFromString<PublishedConfig>(payload).validate() }
            assertTrue("payload $index should be rejected", result.isFailure)
        }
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
        "rtsp_url": "rtsp://192.168.1.10:8554/live/cctv1",
        "hls_url": "http://192.168.1.10:8080/live-hls/live/cctv1/index.m3u8"
      }],
      "announcements": []
    }
""".trimIndent()

private fun vodConfigJson() = """
    {
      "version": 1,
      "etag": "W/\"iptv-config-1\"",
      "server_time": "2026-08-22T12:00:00Z",
      "channels": [],
      "announcements": [],
      "vod": [
        {"id":"title-1","title":"电影","category":"movie","cover_url":null,"introduction":"","sort_order":1,"episodes":[{"id":"episode-1","episode_number":1,"name":"正片","media_url":"https://iptv.local/vod-media/movie.mp4","duration_ms":180000,"width":1920,"height":1080,"video_codec":"h264","audio_codec":"aac","sort_order":1}]},
        {"id":"title-2","title":"电视剧","category":"tv_series","cover_url":null,"introduction":"","sort_order":2,"episodes":[{"id":"episode-2","episode_number":2,"name":"第二集","media_url":"https://iptv.local/vod-media/series.mp4","duration_ms":180000,"width":1920,"height":1080,"video_codec":"h264","audio_codec":"aac","sort_order":2}]},
        {"id":"title-3","title":"综艺","category":"variety","cover_url":null,"introduction":"","sort_order":3,"episodes":[{"id":"episode-3","episode_number":1,"name":"正片","media_url":"https://iptv.local/vod-media/variety.mp4","duration_ms":180000,"width":1920,"height":1080,"video_codec":"h264","audio_codec":"aac","sort_order":3}]},
        {"id":"title-4","title":"动漫","category":"animation","cover_url":null,"introduction":"","sort_order":4,"episodes":[{"id":"episode-4","episode_number":1,"name":"正片","media_url":"https://iptv.local/vod-media/animation.mp4","duration_ms":180000,"width":1920,"height":1080,"video_codec":"h264","audio_codec":"aac","sort_order":4}]},
        {"id":"title-5","title":"短剧","category":"short_drama","cover_url":null,"introduction":"","sort_order":5,"episodes":[{"id":"episode-5","episode_number":1,"name":"正片","media_url":"https://iptv.local/vod-media/short.mp4","duration_ms":180000,"width":1920,"height":1080,"video_codec":"h264","audio_codec":"aac","sort_order":5}]}
      ]
    }
""".trimIndent()
