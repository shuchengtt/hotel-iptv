package com.example.iptv.legacy.player;

public final class PlaybackPolicy {
    public enum Protocol { RTSP, HLS }
    public enum FailureKind { DECODER, SESSION, SOURCE }
    public enum Action { RETRY_HLS, FALLBACK_RTSP, STOP_WITH_ERROR }

    public Action afterFailure(Protocol protocol, int failures, boolean hasRtsp,
                               FailureKind kind) {
        if (kind == FailureKind.DECODER || protocol == Protocol.RTSP) {
            return Action.STOP_WITH_ERROR;
        }
        if (failures <= 1) {
            return Action.RETRY_HLS;
        }
        return hasRtsp ? Action.FALLBACK_RTSP : Action.STOP_WITH_ERROR;
    }

    public long retryDelayMillis(Action action) {
        return action == Action.RETRY_HLS ? 1000L : 0L;
    }
}
