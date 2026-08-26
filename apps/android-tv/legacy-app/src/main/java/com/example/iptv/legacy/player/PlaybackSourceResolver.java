package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.Channel;

public final class PlaybackSourceResolver {
    private final String cctv1DiagnosticHlsUrl;
    private final boolean preferPublishedHls;

    public PlaybackSourceResolver() {
        this("", false);
    }

    public PlaybackSourceResolver(String cctv1DiagnosticHlsUrl,
                                  boolean preferPublishedHls) {
        this.cctv1DiagnosticHlsUrl = cctv1DiagnosticHlsUrl;
        this.preferPublishedHls = preferPublishedHls;
    }

    public Source resolve(Channel channel) {
        if (present(cctv1DiagnosticHlsUrl)
                && "cctv1".equalsIgnoreCase(channel.getSlug())) {
            return new Source(
                    PlaybackPolicy.Protocol.HLS,
                    cctv1DiagnosticHlsUrl.trim());
        }
        if (preferPublishedHls && present(channel.getHlsUrl())) {
            return new Source(PlaybackPolicy.Protocol.HLS, channel.getHlsUrl());
        }
        boolean preferRtsp = "rtsp".equals(channel.getPreferredProtocol());
        if (preferRtsp && present(channel.getRtspUrl())) {
            return new Source(PlaybackPolicy.Protocol.RTSP, channel.getRtspUrl());
        }
        if (present(channel.getHlsUrl())) {
            return new Source(PlaybackPolicy.Protocol.HLS, channel.getHlsUrl());
        }
        if (present(channel.getRtspUrl())) {
            return new Source(PlaybackPolicy.Protocol.RTSP, channel.getRtspUrl());
        }
        throw new IllegalArgumentException("频道没有可用的本地播放地址");
    }

    public Source sourceFor(Channel channel, PlaybackPolicy.Protocol protocol) {
        if (protocol == PlaybackPolicy.Protocol.HLS
                && present(cctv1DiagnosticHlsUrl)
                && "cctv1".equalsIgnoreCase(channel.getSlug())) {
            return new Source(protocol, cctv1DiagnosticHlsUrl.trim());
        }
        String url = protocol == PlaybackPolicy.Protocol.HLS
                ? channel.getHlsUrl() : channel.getRtspUrl();
        if (!present(url)) {
            throw new IllegalArgumentException("频道没有可用的" + protocol + "地址");
        }
        return new Source(protocol, url);
    }

    private static boolean present(String value) {
        return value != null && value.trim().length() > 0;
    }

    public static final class Source {
        private final PlaybackPolicy.Protocol protocol;
        private final String url;

        Source(PlaybackPolicy.Protocol protocol, String url) {
            this.protocol = protocol;
            this.url = url;
        }

        public PlaybackPolicy.Protocol getProtocol() { return protocol; }
        public String getUrl() { return url; }
    }
}
