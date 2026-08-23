package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;
import com.example.iptv.legacy.model.TerminalCredentials;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class CatchupApiTest {
    private MockWebServer server;
    private OkHttpTerminalApi api;
    private TerminalCredentials credentials;

    @Before public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        api = new OkHttpTerminalApi(new OkHttpClient());
        credentials = new TerminalCredentials("device-1", "token-1");
    }

    @After public void tearDown() throws IOException { server.shutdown(); }

    @Test public void rangesUseTerminalAuthAndParseOffsetTimesAsEpochMillis() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"channel_id\":\"channel-1\","
                + "\"window_start\":\"2026-08-21T08:00:00+08:00\","
                + "\"window_end\":\"2026-08-21T20:00:00+08:00\","
                + "\"earliest\":\"2026-08-21T08:10:00+08:00\","
                + "\"latest\":\"2026-08-21T19:55:00+08:00\","
                + "\"ranges\":[{\"start\":\"2026-08-21T08:10:00+08:00\",\"end\":\"2026-08-21T19:55:00+08:00\"}],"
                + "\"gaps\":[{\"start\":\"2026-08-21T08:00:00+08:00\",\"end\":\"2026-08-21T08:10:00+08:00\"},{\"start\":\"2026-08-21T19:55:00+08:00\",\"end\":\"2026-08-21T20:00:00+08:00\"}],"
                + "\"status\":\"available\"}"));

        CatchupRange.Availability value = api.fetchCatchupRanges(rootUrl(), credentials, "channel-1");

        RecordedRequest request = server.takeRequest();
        assertEquals("/api/v1/terminal/channels/channel-1/catchup/ranges", request.getPath());
        assertEquals("Bearer token-1", request.getHeader("Authorization"));
        assertEquals("device-1", request.getHeader("X-Device-Id"));
        assertEquals(1787271000000L, value.getEarliest().longValue());
        assertTrue(value.isSelectableMinute(1787271000000L));
        assertTrue(!value.isSelectableMinute(1787270400000L));
    }

    @Test public void manifestFormatsEpochRequestAndHonorsKeyframeActualStart() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{"
                + "\"requested_start\":\"2026-08-21T00:10:05Z\","
                + "\"actual_start\":\"2026-08-21T00:10:00Z\","
                + "\"latest\":\"2026-08-21T00:40:00Z\","
                + "\"blocks\":[{\"start\":\"2026-08-21T00:10:00Z\",\"duration_seconds\":1800,\"url\":\"/playback/get?path=a.mp4\"}],"
                + "\"next_available_start\":null}"));

        CatchupManifest manifest = api.fetchCatchupManifest(
                rootUrl(), credentials, "channel-1", 1787271005000L);

        RecordedRequest request = server.takeRequest();
        assertEquals("2026-08-21T00:10:05.000Z",
                request.getRequestUrl().queryParameter("start"));
        assertEquals(1787271000000L, manifest.getActualStart());
        assertEquals(1787271005000L, manifest.getRequestedStart());
        assertEquals("/playback/get?path=a.mp4", manifest.getBlocks().get(0).getUrl());
    }

    @Test public void retryableServerFailuresKeepStructuredCodeWithoutTrustingPayload() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503).setBody(
                "{\"detail\":{\"code\":\"RECORDER_UNAVAILABLE\",\"message\":\"录像服务暂不可用\"}}"));
        try {
            api.fetchCatchupRanges(rootUrl(), credentials, "channel-1");
            fail("expected TerminalApiException");
        } catch (TerminalApiException error) {
            assertEquals("NET-01", error.getCode());
            assertTrue(error.isRetryable());
        }
    }

    private String rootUrl() { return server.url("/").toString(); }
}
