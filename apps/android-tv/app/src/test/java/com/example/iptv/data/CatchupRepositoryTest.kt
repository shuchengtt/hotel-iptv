package com.example.iptv.data

import java.time.Instant
import com.example.iptv.player.CatchupTimeline
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchupRepositoryTest {
    @Test
    fun `ranges request uses stored credentials encodes channel id and ignores unknown fields`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(rangesJson(extra = ",\"future_field\":true")))
        server.start()
        try {
            val result = HttpTerminalApi().fetchCatchupRanges(
                server.url("/").toString(),
                TerminalCredentials("device-1", "token-1"),
                "news / one",
            )

            val request = server.takeRequest()
            assertEquals("Bearer token-1", request.getHeader("Authorization"))
            assertEquals("device-1", request.getHeader("X-Device-Id"))
            assertTrue(request.path.orEmpty().contains("news%20%2F%20one"))
            assertEquals(Instant.parse("2026-08-24T00:00:00Z"), result.ranges.single().start)
            assertEquals(CatchupAvailability.AVAILABLE, result.status)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `manifest request serializes absolute RFC 3339 start and parses snake case fields`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(manifestJson()))
        server.start()
        try {
            val requested = Instant.parse("2026-08-24T00:00:30Z")
            val result = HttpTerminalApi().fetchCatchupManifest(
                server.url("/").toString(),
                TerminalCredentials("device-1", "token-1"),
                "channel-1",
                requested,
            )

            val request = server.takeRequest()
            assertEquals("2026-08-24T00:00:30Z", request.requestUrl?.queryParameter("start"))
            assertEquals(requested, result.requestedStart)
            assertEquals(Instant.parse("2026-08-24T00:30:00Z"), result.nextAvailableStart)
            assertEquals(30.0, result.blocks.single().durationSeconds, 0.0)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `keyframe aligned manifest preserves requested time and starts at actual block time`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(keyframeAlignedManifestJson()))
        server.start()
        try {
            val result = HttpTerminalApi().fetchCatchupManifest(
                server.url("/").toString(),
                TerminalCredentials("device-1", "token-1"),
                "channel-1",
                Instant.parse("2026-08-24T00:00:30Z"),
            )

            assertEquals(Instant.parse("2026-08-24T00:00:30Z"), result.requestedStart)
            assertEquals(Instant.parse("2026-08-24T00:00:00Z"), result.actualStart)
            assertEquals(result.blocks.single().start, CatchupTimeline.initialPlaybackStart(result))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `malformed intervals are rejected instead of becoming selectable`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                rangesJson().replace("2026-08-24T00:10:00Z", "2026-08-24T00:00:00Z"),
            ),
        )
        server.start()
        try {
            assertThrows(MalformedCatchupResponseException::class.java) {
                kotlinx.coroutines.runBlocking {
                    HttpTerminalApi().fetchCatchupRanges(
                        server.url("/").toString(),
                        TerminalCredentials("device-1", "token-1"),
                        "channel-1",
                    )
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `stable backend error retains code and maps to concise Chinese state`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(409).setBody(
                """{"detail":{"code":"RECORDING_GAP","message":"server diagnostic"}}""",
            ),
        )
        server.start()
        try {
            val error = assertThrows(CatchupApiException::class.java) {
                kotlinx.coroutines.runBlocking {
                    HttpTerminalApi().fetchCatchupRanges(
                        server.url("/").toString(),
                        TerminalCredentials("device-1", "token-1"),
                        "channel-1",
                    )
                }
            }
            assertEquals("RECORDING_GAP", error.error.code)
            assertEquals("该时间段无录像", error.error.uiMessage)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `structured five hundred errors stay retryable and retain diagnostics`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(503).setBody(
                """{"detail":{"code":"RECORDER_UNAVAILABLE","message":"recorder offline"}}""",
            ),
        )
        server.start()
        try {
            val error = assertThrows(RetryableConnectionException::class.java) {
                kotlinx.coroutines.runBlocking {
                    HttpTerminalApi().fetchCatchupRanges(
                        server.url("/").toString(),
                        TerminalCredentials("device-1", "token-1"),
                        "channel-1",
                    )
                }
            }
            assertEquals("RECORDER_UNAVAILABLE", error.diagnosticCode)
            assertEquals("recorder offline", error.diagnosticMessage)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `network failures remain retryable`() = runTest {
        val server = MockWebServer()
        server.start()
        val url = server.url("/").toString()
        server.shutdown()

        assertThrows(RetryableConnectionException::class.java) {
            kotlinx.coroutines.runBlocking {
                HttpTerminalApi().fetchCatchupRanges(url, TerminalCredentials("device-1", "token-1"), "channel-1")
            }
        }
    }

    @Test
    fun `repository obtains endpoint and credentials from settings`() = runTest {
        val settings = FakeCatchupSettings()
        val gateway = FakeCatchupGateway()
        val repository = DefaultCatchupRepository(settings, gateway)

        repository.fetchRanges("channel-1")

        assertEquals("http://iptv.local", gateway.serverUrl)
        assertEquals(TerminalCredentials("device-1", "token-1"), gateway.credentials)
        assertEquals("channel-1", gateway.channelId)
    }

    @Test
    fun `manifest parser keeps the relative playback path from the API wire response`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(manifestJson()))
        server.start()
        try {
            val manifest = HttpTerminalApi().fetchCatchupManifest(
                server.url("/").toString(),
                TerminalCredentials("device-1", "token-1"),
                "channel-1",
                Instant.parse("2026-08-24T00:00:30Z"),
            )

            assertEquals("/playback/get?channel=channel-1&start=2026-08-24T00%3A00%3A30Z", manifest.blocks.single().url)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `repository resolves relative playback paths against the normalized saved server origin`() = runTest {
        val settings = FakeCatchupSettings().apply { serverUrl.value = " HTTPS://IPTV.LOCAL:8443/ " }
        val gateway = FakeCatchupGateway().apply { manifest = manifestFromApiFixture() }
        val repository = DefaultCatchupRepository(settings, gateway)

        val manifest = repository.fetchManifest("channel-1", Instant.parse("2026-08-24T00:00:30Z"))

        assertEquals("https://iptv.local:8443/playback/get?channel=channel-1&start=2026-08-24T00%3A00%3A30Z", manifest.blocks.single().url)
        assertEquals("https://IPTV.LOCAL:8443", gateway.serverUrl)
    }

    @Test
    fun `repository rejects non relative cross origin internal host and malformed playback URLs`() = runTest {
        val settings = FakeCatchupSettings()
        val gateway = FakeCatchupGateway()
        val repository = DefaultCatchupRepository(settings, gateway)
        val requested = Instant.parse("2026-08-24T00:00:30Z")
        val invalidUrls = listOf(
            "https://media.example/playback/get?channel=channel-1",
            "http://127.0.0.1/playback/get?channel=channel-1",
            "//127.0.0.1/playback/get?channel=channel-1",
            "/playback/other?channel=channel-1",
            "/playback/get",
            "/playback/get?channel=%",
        )

        invalidUrls.forEach { url ->
            gateway.manifest = manifestFromApiFixture(url)

            assertThrows(MalformedCatchupResponseException::class.java) {
                kotlinx.coroutines.runBlocking { repository.fetchManifest("channel-1", requested) }
            }
        }
    }

    @Test
    fun `ranges outside the effective window and non complement gaps are rejected`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                rangesJson().replace("\"window_end\":\"2026-08-24T00:10:00Z\"", "\"window_end\":\"2026-08-24T00:05:00Z\""),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                rangesJson().replace("\"gaps\":[]", "\"gaps\":[{\"start\":\"2026-08-24T00:00:00Z\",\"end\":\"2026-08-24T00:01:00Z\"}]"),
            ),
        )
        server.start()
        try {
            repeat(2) {
                assertThrows(MalformedCatchupResponseException::class.java) {
                    kotlinx.coroutines.runBlocking {
                        HttpTerminalApi().fetchCatchupRanges(
                            server.url("/").toString(),
                            TerminalCredentials("device-1", "token-1"),
                            "channel-1",
                        )
                    }
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `manifest rejects mismatched starts gaps and invalid latest boundaries`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                manifestJson().replace("\"actual_start\":\"2026-08-24T00:00:30Z\"", "\"actual_start\":\"2026-08-24T00:00:31Z\""),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"requested_start":"2026-08-24T00:00:30Z","actual_start":"2026-08-24T00:00:30Z","latest":"2026-08-24T00:00:45Z","blocks":[{"start":"2026-08-24T00:00:30Z","duration_seconds":5.0,"url":"/one.mp4"},{"start":"2026-08-24T00:00:40Z","duration_seconds":5.0,"url":"/two.mp4"}],"next_available_start":null}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                manifestJson().replace("\"latest\":\"2026-08-24T00:40:00Z\"", "\"latest\":\"2026-08-24T00:00:59Z\""),
            ),
        )
        server.start()
        try {
            repeat(3) {
                assertThrows(MalformedCatchupResponseException::class.java) {
                    kotlinx.coroutines.runBlocking {
                        HttpTerminalApi().fetchCatchupManifest(
                            server.url("/").toString(),
                            TerminalCredentials("device-1", "token-1"),
                            "channel-1",
                            Instant.parse("2026-08-24T00:00:30Z"),
                        )
                    }
                }
            }
        } finally {
            server.shutdown()
        }
    }
}

private class FakeCatchupSettings : TerminalSettings {
    override val serverUrl = MutableStateFlow<String?>("http://iptv.local")
    override val credentials = MutableStateFlow<TerminalCredentials?>(TerminalCredentials("device-1", "token-1"))
}

private class FakeCatchupGateway : CatchupGateway {
    var serverUrl: String? = null
    var credentials: TerminalCredentials? = null
    var channelId: String? = null
    var manifest: CatchupManifest = manifestFromApiFixture()

    override suspend fun fetchCatchupRanges(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
    ): CatchupRanges {
        this.serverUrl = serverUrl
        this.credentials = credentials
        this.channelId = channelId
        return CatchupRanges.empty(channelId, Instant.parse("2026-08-24T00:00:00Z"), Instant.parse("2026-08-24T12:00:00Z"))
    }

    override suspend fun fetchCatchupManifest(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
        start: Instant,
    ): CatchupManifest {
        this.serverUrl = serverUrl
        this.credentials = credentials
        this.channelId = channelId
        return manifest
    }
}

private fun rangesJson(extra: String = "") = """
    {
      "channel_id":"channel-1",
      "window_start":"2026-08-24T00:00:00Z",
      "window_end":"2026-08-24T00:10:00Z",
      "earliest":"2026-08-24T00:00:00Z",
      "latest":"2026-08-24T00:10:00Z",
      "ranges":[{"start":"2026-08-24T00:00:00Z","end":"2026-08-24T00:10:00Z"}],
      "gaps":[],
      "status":"available"$extra
    }
""".trimIndent()

private fun manifestJson() = """
    {
      "requested_start":"2026-08-24T00:00:30Z",
      "actual_start":"2026-08-24T00:00:30Z",
      "latest":"2026-08-24T00:40:00Z",
      "blocks":[{"start":"2026-08-24T00:00:30Z","duration_seconds":30.0,"url":"/playback/get?channel=channel-1&start=2026-08-24T00%3A00%3A30Z"}],
      "next_available_start":"2026-08-24T00:30:00Z"
    }
""".trimIndent()

private fun manifestFromApiFixture(
    url: String = "/playback/get?channel=channel-1&start=2026-08-24T00%3A00%3A30Z",
): CatchupManifest = catchupFixtureJson
    .decodeFromString<CatchupManifestPayload>(manifestJson().replace(
        "/playback/get?channel=channel-1&start=2026-08-24T00%3A00%3A30Z",
        url,
    ))
    .toDomain()

private val catchupFixtureJson = Json { ignoreUnknownKeys = true }

private fun keyframeAlignedManifestJson() = """
    {
      "requested_start":"2026-08-24T00:00:30Z",
      "actual_start":"2026-08-24T00:00:00Z",
      "latest":"2026-08-24T00:01:00Z",
      "blocks":[{"start":"2026-08-24T00:00:00Z","duration_seconds":60.0,"url":"/playback/channel-1.mp4"}],
      "next_available_start":null
    }
""".trimIndent()
