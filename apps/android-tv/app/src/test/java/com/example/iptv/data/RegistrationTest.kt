package com.example.iptv.data

import com.example.iptv.player.DiagnosticChannel
import com.example.iptv.player.DiagnosticDevice
import com.example.iptv.player.DiagnosticMetrics
import com.example.iptv.player.DiagnosticVideo
import com.example.iptv.player.PlaybackDiagnostic
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.ExperimentalSerializationApi

@OptIn(ExperimentalSerializationApi::class)
class RegistrationTest {
    @Test
    fun `server address accepts only root http and https URLs`() {
        assertEquals("http://10.0.2.2:8080", ServerAddress.normalize(" http://10.0.2.2:8080/ "))
        assertEquals("https://iptv.local", ServerAddress.normalize("HTTPS://iptv.local"))
        assertThrows(IllegalArgumentException::class.java) { ServerAddress.normalize("rtsp://iptv.local") }
        assertThrows(IllegalArgumentException::class.java) { ServerAddress.normalize("http://iptv.local/api") }
        assertThrows(IllegalArgumentException::class.java) { ServerAddress.normalize("iptv.local") }
        assertEquals("http://10.0.2.2:8080", SettingsStore.EMULATOR_DEFAULT_URL)
    }

    @Test
    fun `registration sends backend contract and reads one time credentials`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"device_id":"device-1","token":"secret","already_registered":false}""",
            ),
        )
        server.start()
        try {
            val result = HttpTerminalApi().register(server.url("/").toString(), "install-1", "1.0")
            val request = server.takeRequest()
            assertEquals("/api/v1/terminal/register", request.path)
            assertTrue(request.body.readUtf8().contains("\"installation_id\":\"install-1\""))
            assertEquals("device-1", result.deviceId)
            assertEquals("secret", result.token)
            assertFalse(result.alreadyRegistered)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `network and server failures are retryable`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(503))
        server.start()
        try {
            assertThrows(RetryableConnectionException::class.java) {
                kotlinx.coroutines.runBlocking {
                    HttpTerminalApi().register(server.url("/").toString(), "install-1", "1.0")
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `registration payload never asks for room or viewer identity`() {
        val descriptor = RegisterRequest.serializer().descriptor
        val fields = (0 until descriptor.elementsCount).map(descriptor::getElementName).toSet()
        assertEquals(setOf("installation_id", "app_version"), fields)
        assertFalse(fields.any { it.contains("room") || it.contains("user") })
    }

    @Test
    fun `playback diagnostic uses credentials and omits source query data`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))
        server.start()
        try {
            HttpTerminalApi().reportPlaybackDiagnostic(
                serverUrl = server.url("/").toString(),
                credentials = TerminalCredentials("device-1", "terminal-secret"),
                diagnostic = PlaybackDiagnostic(
                    sessionId = "11111111-1111-1111-1111-111111111111",
                    event = "first_frame",
                    capturedAt = "2026-08-24T08:15:30Z",
                    channel = DiagnosticChannel("22222222-2222-2222-2222-222222222222", 1, "CCTV-1"),
                    device = DiagnosticDevice("Example", "MuMu", "x86", "board", "x86_64", 32),
                    video = DiagnosticVideo(null, "unknown", "video/avc", 1920, 1080, 25f),
                    metrics = DiagnosticMetrics(850, 0, 0, 0, 0, 4096, 6_000),
                    protocol = "hls",
                    mediaPath = PlaybackDiagnostic.sanitizeMediaPath(
                        "http://hotel/live-hls/live/cctv1/index.m3u8?token=must-not-leak",
                    ),
                    fallbackState = "primary",
                    generation = 7,
                    audioCodec = "audio/mp4a-latm",
                    audioDecoder = "c2.android.aac.decoder",
                ),
            )

            val request = server.takeRequest()
            val body = request.body.readUtf8()
            assertEquals("/api/v1/terminal/playback-diagnostics", request.path)
            assertEquals("Bearer terminal-secret", request.getHeader("Authorization"))
            assertEquals("device-1", request.getHeader("X-Device-Id"))
            assertTrue(body.contains("\"media_path\":\"/live-hls/live/cctv1/index.m3u8\""))
            assertFalse(body.contains("must-not-leak"))
            assertFalse(body.contains("terminal-secret"))
        } finally {
            server.shutdown()
        }
    }
}
