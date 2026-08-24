package com.example.iptv.player

import com.example.iptv.domain.Channel
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePlaybackPolicyTest {
    @Test
    fun `HLS is selected when both local URLs exist`() {
        assertEquals(LiveProtocol.HLS, LivePlaybackPolicy.initial(channel()).protocol)
    }

    @Test
    fun `RTSP is selected when HLS is absent`() {
        assertEquals(
            LiveProtocol.RTSP,
            LivePlaybackPolicy.initial(channel(hlsUrl = null)).protocol,
        )
    }

    @Test
    fun `one HLS failure retries then second failure falls back once`() {
        val policy = LivePlaybackPolicy(channel())

        assertEquals(PlaybackAction.RetryHls, policy.onFailure(LiveProtocol.HLS))
        assertEquals(PlaybackAction.FallbackRtsp, policy.onFailure(LiveProtocol.HLS))
        assertEquals(PlaybackAction.Stop, policy.onFailure(LiveProtocol.RTSP))
    }

    @Test
    fun `decoder failure stops immediately and missing RTSP cannot loop`() {
        val policy = LivePlaybackPolicy(channel(rtspUrl = ""))

        assertEquals(
            PlaybackAction.Stop,
            policy.onFailure(LiveProtocol.HLS, decoderFailure = true),
        )
        assertEquals(PlaybackAction.RetryHls, policy.onFailure(LiveProtocol.HLS))
        assertEquals(PlaybackAction.Stop, policy.onFailure(LiveProtocol.HLS))
    }

    private fun channel(
        hlsUrl: String? = "http://hotel/live-hls/live/cctv1/index.m3u8",
        rtspUrl: String = "rtsp://hotel:8554/live/cctv1",
    ) = Channel(
        id = "c1",
        number = 1,
        name = "CCTV-1",
        slug = "cctv1",
        sortOrder = 1,
        rtspUrl = rtspUrl,
        hlsUrl = hlsUrl,
    )
}
