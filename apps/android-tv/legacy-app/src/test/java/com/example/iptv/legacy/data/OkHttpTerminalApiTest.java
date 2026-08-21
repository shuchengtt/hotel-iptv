package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.WeatherData;
import com.example.iptv.legacy.player.PlaybackDiagnostic;
import com.example.iptv.legacy.player.PlaybackMetrics;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class OkHttpTerminalApiTest {
    private MockWebServer server;
    private OkHttpTerminalApi api;
    private TerminalCredentials credentials;

    @Before
    public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        api = new OkHttpTerminalApi(new OkHttpClient());
        credentials = new TerminalCredentials("device-1", "token-1");
    }

    @After
    public void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    public void registrationUsesBackendContract() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(201).setBody(
                "{\"device_id\":\"device-1\",\"token\":\"secret\"," +
                        "\"already_registered\":false}"
        ));

        TerminalCredentials result = api.register(rootUrl(), "install-1", "1.0.0-legacy");

        RecordedRequest request = server.takeRequest();
        JSONObject body = new JSONObject(request.getBody().readUtf8());
        assertEquals("/api/v1/terminal/register", request.getPath());
        assertEquals("POST", request.getMethod());
        assertEquals("install-1", body.getString("installation_id"));
        assertEquals("1.0.0-legacy", body.getString("app_version"));
        assertEquals("device-1", result.getDeviceId());
        assertEquals("secret", result.getToken());
    }

    @Test
    public void configRequestCarriesTerminalHeadersAndEtag() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(304));

        ConfigResponse result = api.fetchConfig(rootUrl(), credentials, "v1651");

        RecordedRequest request = server.takeRequest();
        assertEquals("/api/v1/terminal/config", request.getPath());
        assertEquals("Bearer token-1", request.getHeader("Authorization"));
        assertEquals("device-1", request.getHeader("X-Device-Id"));
        assertEquals("v1651", request.getHeader("If-None-Match"));
        assertEquals(ConfigResponse.Status.NOT_MODIFIED, result.getStatus());
        assertNull(result.getBody());
    }

    @Test
    public void configResponsePreservesBodyAndHeaderEtag() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setHeader("ETag", "W/\"iptv-config-1652\"")
                .setBody("{\"version\":1652}"));

        ConfigResponse result = api.fetchConfig(rootUrl(), credentials, null);

        assertEquals(ConfigResponse.Status.UPDATED, result.getStatus());
        assertEquals("{\"version\":1652}", result.getBody());
        assertEquals("W/\"iptv-config-1652\"", result.getEtag());
    }

    @Test
    public void heartbeatSendsRuntimeFieldsAndNullableChannel() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"status\":\"ok\"}"));

        api.heartbeat(rootUrl(), credentials, "4.4.2", "1.0.0-legacy", null, 1651L);

        RecordedRequest request = server.takeRequest();
        JSONObject body = new JSONObject(request.getBody().readUtf8());
        assertEquals("/api/v1/terminal/heartbeat", request.getPath());
        assertEquals("4.4.2", body.getString("android_version"));
        assertTrue(body.isNull("current_channel_id"));
        assertEquals(1651L, body.getLong("configuration_version"));
    }

    @Test
    public void playbackDiagnosticUsesAuthenticatedBackendContract() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(202).setBody(
                "{\"status\":\"accepted\",\"log_id\":\"log-1\"}"));
        PlaybackDiagnostic diagnostic = PlaybackDiagnostic.fixture(
                "session-1",
                "sample",
                "2026-08-21T08:15:30Z",
                "channel-1",
                1,
                "CCTV-1",
                new PlaybackMetrics(1600L, 1, 750L, 8, 1, 2000000L, 900L));

        api.reportPlaybackDiagnostic(rootUrl(), credentials, diagnostic);

        RecordedRequest request = server.takeRequest();
        JSONObject body = new JSONObject(request.getBody().readUtf8());
        assertEquals("/api/v1/terminal/playback-diagnostics", request.getPath());
        assertEquals("POST", request.getMethod());
        assertEquals("Bearer token-1", request.getHeader("Authorization"));
        assertEquals("device-1", request.getHeader("X-Device-Id"));
        assertEquals("session-1", body.getString("session_id"));
        assertEquals("sample", body.getString("event"));
        assertEquals(1, body.getJSONObject("channel").getInt("number"));
        assertEquals(8, body.getJSONObject("metrics").getInt("dropped_frames"));
    }

    @Test
    public void weatherParsesAvailableAndUnavailablePayloads() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"available\":true,\"city\":\"南阳\",\"weatherText\":\"多云\"," +
                        "\"temperatureC\":26.5,\"observedAt\":\"2026-08-21T10:00:00Z\"," +
                        "\"stale\":false}"
        ));
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"available\":false,\"city\":null,\"weatherText\":null," +
                        "\"temperatureC\":null,\"observedAt\":null,\"stale\":false}"
        ));

        WeatherData available = api.fetchWeather(rootUrl(), credentials);
        WeatherData unavailable = api.fetchWeather(rootUrl(), credentials);

        assertTrue(available.isAvailable());
        assertEquals("南阳", available.getCity());
        assertEquals(Double.valueOf(26.5), available.getTemperatureC());
        assertFalse(unavailable.isAvailable());
        assertNull(unavailable.getTemperatureC());
    }

    @Test
    public void mapsServerAndPayloadFailuresToStableCodes() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503));
        assertErrorCode("NET-01", new ApiCall() {
            @Override public void run() throws Exception {
                api.register(rootUrl(), "install-1", "1.0");
            }
        });

        server.enqueue(new MockResponse().setResponseCode(401));
        assertErrorCode("AUTH-01", new ApiCall() {
            @Override public void run() throws Exception {
                api.fetchConfig(rootUrl(), credentials, null);
            }
        });

        server.enqueue(new MockResponse().setResponseCode(404));
        assertErrorCode("TERM-01", new ApiCall() {
            @Override public void run() throws Exception {
                api.fetchConfig(rootUrl(), credentials, null);
            }
        });

        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"available\":true}"));
        assertErrorCode("CFG-01", new ApiCall() {
            @Override public void run() throws Exception {
                api.fetchWeather(rootUrl(), credentials);
            }
        });
    }

    private String rootUrl() {
        return server.url("/").toString();
    }

    private static void assertErrorCode(String expected, ApiCall call) throws Exception {
        try {
            call.run();
            fail("expected TerminalApiException");
        } catch (TerminalApiException error) {
            assertEquals(expected, error.getCode());
        }
    }

    private interface ApiCall {
        void run() throws Exception;
    }
}
