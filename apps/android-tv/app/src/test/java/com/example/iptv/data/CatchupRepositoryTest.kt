package com.example.iptv.data

import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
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
}

private class FakeCatchupSettings : TerminalSettings {
    override val serverUrl = MutableStateFlow<String?>("http://iptv.local")
    override val credentials = MutableStateFlow<TerminalCredentials?>(TerminalCredentials("device-1", "token-1"))
}

private class FakeCatchupGateway : CatchupGateway {
    var serverUrl: String? = null
    var credentials: TerminalCredentials? = null
    var channelId: String? = null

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
    ): CatchupManifest = error("not used")
}

private fun rangesJson(extra: String = "") = """
    {
      "channel_id":"channel-1",
      "window_start":"2026-08-23T12:00:00Z",
      "window_end":"2026-08-24T00:00:00Z",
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
      "latest":"2026-08-24T00:10:00Z",
      "blocks":[{"start":"2026-08-24T00:00:30Z","duration_seconds":30.0,"url":"/playback/channel-1.mp4"}],
      "next_available_start":"2026-08-24T00:30:00Z"
    }
""".trimIndent()
