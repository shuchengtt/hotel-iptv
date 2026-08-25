package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.Channel;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class PlaybackSourceResolverTest {
    private final PlaybackSourceResolver resolver = new PlaybackSourceResolver();

    @Test
    public void publishedHlsIsPreferredWhenBothLocalUrlsExist() {
        PlaybackSourceResolver.Source source = resolver.resolve(channel("hls", "rtsp://hotel/live/c1",
                "http://hotel/live-hls/live/c1/index.m3u8"));

        assertEquals(PlaybackPolicy.Protocol.HLS, source.getProtocol());
        assertEquals("http://hotel/live-hls/live/c1/index.m3u8", source.getUrl());
    }

    @Test
    public void publishedRtspPreferenceAndMissingPreferredUrlUseAvailableSource() {
        assertEquals(PlaybackPolicy.Protocol.RTSP, resolver.resolve(channel(
                "rtsp", "rtsp://hotel/live/c1", "http://hotel/live/c1.m3u8")).getProtocol());
        assertEquals(PlaybackPolicy.Protocol.RTSP, resolver.resolve(channel(
                "hls", "rtsp://hotel/live/c1", null)).getProtocol());
        assertEquals(PlaybackPolicy.Protocol.HLS, resolver.resolve(channel(
                "rtsp", null, "http://hotel/live/c1.m3u8")).getProtocol());
    }

    private static Channel channel(String preferred, String rtsp, String hls) {
        return new Channel("c1", 1, "CCTV-1", "cctv1", 1, null, rtsp, hls, preferred);
    }
}
