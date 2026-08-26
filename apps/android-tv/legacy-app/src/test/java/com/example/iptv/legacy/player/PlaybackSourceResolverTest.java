package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.Channel;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class PlaybackSourceResolverTest {
    private static final String DIAGNOSTIC_HLS =
            "http://10.4.1.2:8080/hls/239.3.1.129:8008.m3u8";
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

    @Test
    public void diagnosticBuildUsesDirectHlsForCctv1() {
        PlaybackSourceResolver configured = new PlaybackSourceResolver(DIAGNOSTIC_HLS, false);
        PlaybackSourceResolver.Source source = configured.resolve(channel(
                "rtsp", "rtsp://hotel/cctv1", "http://hotel/hls/cctv1.m3u8"));

        assertEquals(PlaybackPolicy.Protocol.HLS, source.getProtocol());
        assertEquals(DIAGNOSTIC_HLS, source.getUrl());
        assertEquals(DIAGNOSTIC_HLS,
                configured.sourceFor(channel(
                        "rtsp", "rtsp://hotel/cctv1", "http://hotel/hls/cctv1.m3u8"),
                        PlaybackPolicy.Protocol.HLS).getUrl());
    }

    @Test
    public void diagnosticBuildLeavesOtherChannelsOnPublishedPreference() {
        PlaybackSourceResolver configured = new PlaybackSourceResolver(DIAGNOSTIC_HLS, false);
        PlaybackSourceResolver.Source source = configured.resolve(new Channel(
                "c2", 2, "CCTV-2", "cctv2", 2, null,
                "rtsp://hotel/cctv2", "http://hotel/hls/cctv2.m3u8", "rtsp"));

        assertEquals(PlaybackPolicy.Protocol.RTSP, source.getProtocol());
        assertEquals("rtsp://hotel/cctv2", source.getUrl());
    }

    @Test
    public void localHlsDiagnosticUsesPublishedHls() {
        PlaybackSourceResolver configured = new PlaybackSourceResolver("", true);
        PlaybackSourceResolver.Source source = configured.resolve(channel(
                "rtsp", "rtsp://hotel/cctv1", "http://hotel/hls/cctv1.m3u8"));

        assertEquals(PlaybackPolicy.Protocol.HLS, source.getProtocol());
        assertEquals("http://hotel/hls/cctv1.m3u8", source.getUrl());
    }

    private static Channel channel(String preferred, String rtsp, String hls) {
        return new Channel("c1", 1, "CCTV-1", "cctv1", 1, null, rtsp, hls, preferred);
    }
}
