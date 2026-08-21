package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class PushEventParserTest {
    @Test
    public void parsesPublishedPushVersion() {
        PushEventParser parser = new PushEventParser();

        assertEquals(Long.valueOf(1652), parser.publishedVersion(
                "{\"type\":\"config_published\",\"version\":1652}"));
        assertNull(parser.publishedVersion("{\"type\":\"pong\"}"));
        assertNull(parser.publishedVersion("{\"type\":\"config_published\",\"version\":0}"));
        assertNull(parser.publishedVersion("not-json"));
    }

    @Test
    public void buildsEncodedWebSocketUrl() throws Exception {
        String url = ConfigPushClient.buildWebSocketUrl(
                "HTTPS://IPTV.HOTEL.LOCAL:8443/",
                new TerminalCredentials("device 1", "a+b&c")
        );

        assertEquals(
                "wss://iptv.hotel.local:8443/ws/terminal?device_id=device+1&token=a%2Bb%26c",
                url
        );
    }
}
