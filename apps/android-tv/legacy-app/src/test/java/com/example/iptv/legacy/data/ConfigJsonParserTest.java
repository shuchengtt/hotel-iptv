package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.PublishedConfig;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

public class ConfigJsonParserTest {
    @Test
    public void parsesPublishedConfiguration() throws Exception {
        PublishedConfig value = new ConfigJsonParser().parse(fixtureWithChannels(
                channel("channel-1", 1, "rtsp://192.168.81.140:8554/live/cctv1",
                        "http://192.168.81.140:8888/live/cctv1/index.m3u8")
        ));

        assertEquals(1651L, value.getVersion());
        assertEquals("W/\"iptv-config-1651\"", value.getEtag());
        assertEquals("2026-08-21T08:30:00+00:00", value.getServerTime());
        assertEquals("轻语测试酒店", value.getHotel().getName());
        assertEquals("欢迎入住", value.getHotel().getWelcomeMessage());
        assertEquals("http://192.168.81.140:8000/api/v1/terminal/assets/lobby.jpg",
                value.getHotel().getGalleryUrls().get(0));
        assertEquals("rtsp://192.168.81.140:8554/live/cctv1",
                value.getChannels().get(0).getRtspUrl());
        assertEquals("hls", value.getChannels().get(0).getPreferredProtocol());
        assertEquals("今晚进行网络维护", value.getAnnouncements().get(0).getSummary());
        assertEquals(0, value.getVod().size());
    }

    @Test
    public void parsesAndValidatesVodCatalog() throws Exception {
        String base = fixtureWithChannels();
        String valid = base.substring(0, base.length() - 1) + ",\"vod\":[" + vodTitle(
                "title-1", "episode-1", "movie", 1, "https://host/movie.mp4") + "]}";
        PublishedConfig value = new ConfigJsonParser().parse(valid);
        assertEquals("movie", value.getVod().get(0).getCategory());
        assertEquals("https://host/movie.mp4",
                value.getVod().get(0).getEpisodes().get(0).getMediaUrl());
        assertUnmodifiable(value.getVod());
        assertUnmodifiable(value.getVod().get(0).getEpisodes());

        assertInvalid(valid.replace("https://host/movie.mp4", "rtsp://host/movie"),
                "点播媒体地址无效");
        assertInvalid(valid.replace("\"episode_number\":1", "\"episode_number\":0"),
                "点播集数必须大于 0");
        assertInvalid(valid.replace("\"category\":\"movie\"", "\"category\":\"other\""),
                "点播节目分类无效");
    }

    @Test
    public void acceptsHlsWithoutRtsp() throws Exception {
        PublishedConfig value = new ConfigJsonParser().parse(fixtureWithChannels(
                channel("hls-only", 2, null,
                        "https://192.168.81.140/live/cctv2/index.m3u8")
        ));

        assertNull(value.getChannels().get(0).getRtspUrl());
        assertEquals("https://192.168.81.140/live/cctv2/index.m3u8",
                value.getChannels().get(0).getHlsUrl());
    }

    @Test
    public void parsesExplicitPreferredProtocolAndRejectsUnknownValue() throws Exception {
        PublishedConfig value = new ConfigJsonParser().parse(fixtureWithChannels(
                channel("rtsp-first", 6, "rtsp://host/live", "http://host/live.m3u8",
                        "rtsp")
        ));

        assertEquals("rtsp", value.getChannels().get(0).getPreferredProtocol());
        assertInvalid(
                fixtureWithChannels(channel("bad", 7, "rtsp://host/live",
                        "http://host/live.m3u8", "udp")),
                "频道 7 的首选播放协议无效"
        );
    }

    @Test
    public void rejectsDuplicateChannelIds() throws Exception {
        assertInvalid(
                fixtureWithChannels(
                        channel("same", 1, "rtsp://host/one", null),
                        channel("same", 2, "rtsp://host/two", null)),
                "频道 ID 重复"
        );
    }

    @Test
    public void rejectsDuplicateChannelNumbers() throws Exception {
        assertInvalid(
                fixtureWithChannels(
                        channel("a", 1, "rtsp://host/one", null),
                        channel("b", 1, "rtsp://host/two", null)),
                "频道号重复"
        );
    }

    @Test
    public void rejectsInvalidVersionAndEtag() throws Exception {
        assertInvalid(fixtureWithChannels().replace("\"version\": 1651", "\"version\": 0"),
                "配置版本无效");
        assertInvalid(fixtureWithChannels().replace("W/\\\"iptv-config-1651\\\"", ""),
                "配置 ETag 为空");
    }

    @Test
    public void rejectsChannelsWithoutPlayableLocalUrl() throws Exception {
        assertInvalid(fixtureWithChannels(channel("none", 3, null, null)),
                "频道 3 的播放地址无效");
        assertInvalid(fixtureWithChannels(channel("bad-rtsp", 4, "http://host/live", null)),
                "频道 4 的播放地址无效");
        assertInvalid(fixtureWithChannels(channel("bad-hls", 5, null, "rtsp://host/live")),
                "频道 5 的播放地址无效");
    }

    @Test
    public void rejectsMalformedPayload() throws Exception {
        assertInvalid("{not-json", "发布配置 JSON 无效");
    }

    @Test
    public void exposesImmutableLists() throws Exception {
        PublishedConfig value = new ConfigJsonParser().parse(fixtureWithChannels(
                channel("channel-1", 1, "rtsp://host/live", null)
        ));

        assertUnmodifiable(value.getChannels());
        assertUnmodifiable(value.getAnnouncements());
        assertUnmodifiable(value.getHotel().getGalleryUrls());
    }

    private static void assertInvalid(String json, String message) throws Exception {
        try {
            new ConfigJsonParser().parse(json);
            fail("expected invalid configuration");
        } catch (ConfigValidationException error) {
            assertEquals(message, error.getMessage());
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void assertUnmodifiable(List<?> values) {
        try {
            ((List) values).add(new Object());
            fail("expected immutable list");
        } catch (UnsupportedOperationException expected) {
            // Expected.
        }
    }

    private static String fixtureWithChannels(String... channels) {
        StringBuilder channelJson = new StringBuilder();
        for (int index = 0; index < channels.length; index++) {
            if (index > 0) {
                channelJson.append(',');
            }
            channelJson.append(channels[index]);
        }
        return "{"
                + "\"version\": 1651,"
                + "\"etag\": \"W/\\\"iptv-config-1651\\\"\","
                + "\"server_time\": \"2026-08-21T08:30:00+00:00\","
                + "\"hotel\": {"
                + "\"name\": \"轻语测试酒店\","
                + "\"welcome_message\": \"欢迎入住\","
                + "\"description\": \"酒店图文介绍\","
                + "\"phone\": \"0377-12345678\","
                + "\"address\": \"河南省南阳市\","
                + "\"logo_url\": null,"
                + "\"gallery_urls\": [\"http://192.168.81.140:8000/api/v1/terminal/assets/lobby.jpg\"]"
                + "},"
                + "\"channels\": [" + channelJson + "],"
                + "\"announcements\": [{"
                + "\"id\": \"notice-1\","
                + "\"title\": \"维护公告\","
                + "\"summary\": \"今晚进行网络维护\","
                + "\"content\": \"维护期间直播可能短暂中断。\","
                + "\"starts_at\": \"2026-08-21T08:00:00+08:00\","
                + "\"ends_at\": \"2026-08-22T08:00:00+08:00\","
                + "\"sort_order\": 10"
                + "}]"
                + "}";
    }

    private static String channel(String id, int number, String rtspUrl, String hlsUrl) {
        return channel(id, number, rtspUrl, hlsUrl, null);
    }

    private static String channel(String id, int number, String rtspUrl, String hlsUrl,
                                  String preferredProtocol) {
        return "{"
                + "\"id\": \"" + id + "\","
                + "\"number\": " + number + ","
                + "\"name\": \"CCTV-" + number + "\","
                + "\"slug\": \"cctv-" + number + "\","
                + "\"sort_order\": " + number + ","
                + "\"logo_url\": null,"
                + "\"rtsp_url\": " + jsonString(rtspUrl) + ","
                + "\"hls_url\": " + jsonString(hlsUrl)
                + (preferredProtocol == null ? "" : ",\"preferred_protocol\": "
                + jsonString(preferredProtocol))
                + "}";
    }

    private static String jsonString(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private static String vodTitle(String titleId, String episodeId, String category,
                                   int episodeNumber, String mediaUrl) {
        return "{\"id\":\"" + titleId + "\",\"title\":\"演示节目\","
                + "\"category\":\"" + category + "\",\"cover_url\":null,"
                + "\"introduction\":\"简介\",\"sort_order\":1,\"episodes\":[{"
                + "\"id\":\"" + episodeId + "\",\"episode_number\":" + episodeNumber + ","
                + "\"name\":\"正片\",\"media_url\":\"" + mediaUrl + "\","
                + "\"duration_ms\":300000,\"width\":1920,\"height\":1080,"
                + "\"video_codec\":\"h264\",\"audio_codec\":\"aac\",\"sort_order\":1}]}";
    }
}
