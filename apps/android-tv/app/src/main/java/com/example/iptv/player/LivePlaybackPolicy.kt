package com.example.iptv.player

import com.example.iptv.domain.Channel

enum class LiveProtocol { HLS, RTSP }

data class PlaybackTarget(
    val protocol: LiveProtocol,
    val url: String,
    val channelId: String,
)

sealed interface PlaybackAction {
    data object RetryHls : PlaybackAction
    data object FallbackRtsp : PlaybackAction
    data object Stop : PlaybackAction
}

class LivePlaybackPolicy(private val channel: Channel) {
    private var hlsFailures = 0
    private var rtspFallbackUsed = false

    fun onFailure(
        protocol: LiveProtocol,
        decoderFailure: Boolean = false,
    ): PlaybackAction {
        if (decoderFailure || protocol == LiveProtocol.RTSP) return PlaybackAction.Stop
        hlsFailures += 1
        if (hlsFailures == 1) return PlaybackAction.RetryHls
        if (!rtspFallbackUsed && channel.rtspUrl.isNotBlank()) {
            rtspFallbackUsed = true
            return PlaybackAction.FallbackRtsp
        }
        return PlaybackAction.Stop
    }

    fun hlsTarget(): PlaybackTarget? = channel.hlsUrl
        ?.takeIf(String::isNotBlank)
        ?.let { PlaybackTarget(LiveProtocol.HLS, it, channel.id) }

    fun rtspTarget(): PlaybackTarget? = channel.rtspUrl
        .takeIf(String::isNotBlank)
        ?.let { PlaybackTarget(LiveProtocol.RTSP, it, channel.id) }

    companion object {
        fun initial(channel: Channel): PlaybackTarget =
            channel.hlsUrl
                ?.takeIf(String::isNotBlank)
                ?.let { PlaybackTarget(LiveProtocol.HLS, it, channel.id) }
                ?: channel.rtspUrl
                    .takeIf(String::isNotBlank)
                    ?.let { PlaybackTarget(LiveProtocol.RTSP, it, channel.id) }
                ?: error("频道 ${channel.number} 没有可播放地址")
    }
}

data class PlaybackFailure(
    val message: String,
    val decoderFailure: Boolean,
)
