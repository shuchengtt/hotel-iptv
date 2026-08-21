package com.example.iptv.legacy.player;

public final class PlaybackPolicy {
    public enum Protocol { RTSP, HLS }
    public enum FailureKind { DECODER, SESSION, SOURCE }
    public enum Action { RETRY_RTSP, FALLBACK_HLS, STOP_WITH_ERROR }

    public Action afterFailure(Protocol protocol, int failures, boolean hasHls,
                               FailureKind kind) {
        if (kind == FailureKind.DECODER || protocol == Protocol.HLS) {
            return Action.STOP_WITH_ERROR;
        }
        if (failures <= 1) {
            return Action.RETRY_RTSP;
        }
        return hasHls ? Action.FALLBACK_HLS : Action.STOP_WITH_ERROR;
    }

    public long retryDelayMillis(int failureNumber) {
        return failureNumber <= 1 ? 1000L : 3000L;
    }
}
