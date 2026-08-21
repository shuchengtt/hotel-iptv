package com.example.iptv.legacy.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PlaybackPolicyTest {
    @Test
    public void retriesRtspOnceThenFallsBackToHls() {
        PlaybackPolicy policy = new PlaybackPolicy();

        assertEquals(PlaybackPolicy.Action.RETRY_RTSP, policy.afterFailure(
                PlaybackPolicy.Protocol.RTSP, 1, true, PlaybackPolicy.FailureKind.SOURCE));
        assertEquals(PlaybackPolicy.Action.FALLBACK_HLS, policy.afterFailure(
                PlaybackPolicy.Protocol.RTSP, 2, true, PlaybackPolicy.FailureKind.SOURCE));
        assertEquals(1000L, policy.retryDelayMillis(1));
        assertEquals(3000L, policy.retryDelayMillis(2));
    }

    @Test
    public void stopsWhenFallbackUnavailableOrDecoderFails() {
        PlaybackPolicy policy = new PlaybackPolicy();

        assertEquals(PlaybackPolicy.Action.STOP_WITH_ERROR, policy.afterFailure(
                PlaybackPolicy.Protocol.RTSP, 2, false, PlaybackPolicy.FailureKind.SOURCE));
        assertEquals(PlaybackPolicy.Action.STOP_WITH_ERROR, policy.afterFailure(
                PlaybackPolicy.Protocol.HLS, 1, true, PlaybackPolicy.FailureKind.SOURCE));
        assertEquals(PlaybackPolicy.Action.STOP_WITH_ERROR, policy.afterFailure(
                PlaybackPolicy.Protocol.RTSP, 1, true, PlaybackPolicy.FailureKind.DECODER));
    }
}
