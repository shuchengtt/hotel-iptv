package com.example.iptv.player

import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import com.example.iptv.domain.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class PlaybackStatus { CONNECTING, PLAYING, ERROR }

data class LiveTvState(
    val channel: Channel,
    val status: PlaybackStatus = PlaybackStatus.CONNECTING,
    val errorMessage: String? = null,
    val channelListVisible: Boolean = false,
    val numericInput: String = "",
    val overlayVisible: Boolean = true,
)

interface PlaybackEngine {
    val player: Player?

    fun replace(
        target: PlaybackTarget,
        generation: Long,
        listener: Listener,
    )

    fun seekToLive()
    fun release()

    interface Listener {
        fun onPlaying(generation: Long)
        fun onError(generation: Long, failure: PlaybackFailure)
    }
}

fun interface PlaybackEngineFactory {
    fun create(protocol: LiveProtocol): PlaybackEngine
}

internal object LivePlaybackTuning {
    const val HLS_MIN_BUFFER_MS = 6_000
    const val HLS_MAX_BUFFER_MS = 12_000
    const val HLS_PLAYBACK_BUFFER_MS = 1_500
    const val HLS_REBUFFER_PLAYBACK_MS = 3_000
    const val HLS_LIVE_OFFSET_MS = 6_000L

    const val RTSP_MIN_BUFFER_MS = 3_000
    const val RTSP_MAX_BUFFER_MS = 8_000
    const val RTSP_PLAYBACK_BUFFER_MS = 1_000
    const val RTSP_REBUFFER_PLAYBACK_MS = 2_000
}

class Media3PlaybackEngineFactory(private val context: Context) : PlaybackEngineFactory {
    override fun create(protocol: LiveProtocol): PlaybackEngine = Media3PlaybackEngine(context, protocol)
}

@UnstableApi
private class Media3PlaybackEngine(
    context: Context,
    private val protocol: LiveProtocol,
) : PlaybackEngine {
    private val hlsFactory = HlsMediaSource.Factory(DefaultHttpDataSource.Factory())
    private val rtspFactory = RtspMediaSource.Factory().setForceUseRtpTcp(true)
    private val exoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(createLoadControl(protocol))
        .build()
    override val player: Player = exoPlayer
    private var playerListener: Player.Listener? = null

    override fun replace(
        target: PlaybackTarget,
        generation: Long,
        listener: PlaybackEngine.Listener,
    ) {
        require(target.protocol == protocol) { "播放器协议与播放地址不匹配" }
        playerListener?.let(exoPlayer::removeListener)
        val wrapped = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) listener.onPlaying(generation)
            }

            override fun onPlayerError(error: PlaybackException) {
                listener.onError(
                    generation,
                    PlaybackFailure(
                        message = error.localizedMessage ?: "直播信号中断",
                        decoderFailure = error.errorCodeName.startsWith("ERROR_CODE_DECODING"),
                    ),
                )
            }
        }
        playerListener = wrapped
        exoPlayer.addListener(wrapped)
        exoPlayer.setMediaSource(createMediaSource(target))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    override fun seekToLive() {
        runCatching { exoPlayer.seekToDefaultPosition() }
    }

    override fun release() {
        playerListener?.let(exoPlayer::removeListener)
        playerListener = null
        exoPlayer.release()
    }

    private fun createMediaSource(target: PlaybackTarget): MediaSource = when (protocol) {
        LiveProtocol.HLS -> {
            val item = MediaItem.Builder()
                .setUri(target.url)
                .setLiveConfiguration(
                    MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(LivePlaybackTuning.HLS_LIVE_OFFSET_MS)
                        .build(),
                )
                .build()
            hlsFactory.createMediaSource(item)
        }

        LiveProtocol.RTSP -> rtspFactory.createMediaSource(MediaItem.fromUri(target.url))
    }

    private companion object {
        fun createLoadControl(protocol: LiveProtocol): DefaultLoadControl {
            val durations = when (protocol) {
                LiveProtocol.HLS -> intArrayOf(
                    LivePlaybackTuning.HLS_MIN_BUFFER_MS,
                    LivePlaybackTuning.HLS_MAX_BUFFER_MS,
                    LivePlaybackTuning.HLS_PLAYBACK_BUFFER_MS,
                    LivePlaybackTuning.HLS_REBUFFER_PLAYBACK_MS,
                )

                LiveProtocol.RTSP -> intArrayOf(
                    LivePlaybackTuning.RTSP_MIN_BUFFER_MS,
                    LivePlaybackTuning.RTSP_MAX_BUFFER_MS,
                    LivePlaybackTuning.RTSP_PLAYBACK_BUFFER_MS,
                    LivePlaybackTuning.RTSP_REBUFFER_PLAYBACK_MS,
                )
            }
            return DefaultLoadControl.Builder()
                .setBufferDurationsMs(durations[0], durations[1], durations[2], durations[3])
                .build()
        }
    }
}

class PlayerController(
    channels: List<Channel>,
    private val engineFactory: PlaybackEngineFactory,
    private val scope: CoroutineScope,
    startChannelId: String? = null,
) {
    val channels: List<Channel> = channels.sortedWith(compareBy<Channel> { it.sortOrder }.thenBy { it.number })
    private var index = this.channels.indexOfFirst { it.id == startChannelId }.takeIf { it >= 0 } ?: 0
    private val _state = MutableStateFlow(LiveTvState(requireNotNull(this.channels.getOrNull(index))))
    val state: StateFlow<LiveTvState> = _state.asStateFlow()
    private val _activePlayer = MutableStateFlow<Player?>(null)
    val activePlayer: StateFlow<Player?> = _activePlayer.asStateFlow()

    private var policy = LivePlaybackPolicy(this.channels[index])
    private var activeEngine: PlaybackEngine? = null
    private var activeProtocol: LiveProtocol? = null
    private var generation = 0L
    private var released = false
    private var numericCommit: Job? = null
    private var overlayHide: Job? = null
    private var switchCommit: Job? = null

    init {
        startTarget(LivePlaybackPolicy.initial(this.channels[index]), nextGeneration())
    }

    fun channelUp() = switchTo((index + 1) % channels.size)

    fun channelDown() = switchTo((index - 1 + channels.size) % channels.size)

    fun select(channelId: String) {
        channels.indexOfFirst { it.id == channelId }.takeIf { it >= 0 }?.let(::switchTo)
        _state.value = _state.value.copy(channelListVisible = false)
    }

    fun onDigit(digit: Int) {
        if (digit !in 0..9 || released) return
        val next = (_state.value.numericInput + digit).takeLast(3)
        _state.value = _state.value.copy(numericInput = next, overlayVisible = true)
        numericCommit?.cancel()
        numericCommit = scope.launch {
            delay(NUMERIC_COMMIT_MILLIS)
            commitNumericSelection()
        }
    }

    fun commitNumericSelection() {
        numericCommit?.cancel()
        numericCommit = null
        val number = _state.value.numericInput.toIntOrNull()
        _state.value = _state.value.copy(numericInput = "")
        channels.indexOfFirst { it.number == number }.takeIf { it >= 0 }?.let(::switchTo)
    }

    fun toggleChannelList() {
        _state.value = _state.value.copy(
            channelListVisible = !_state.value.channelListVisible,
            overlayVisible = true,
        )
    }

    fun retry() {
        if (released) return
        switchCommit?.cancel()
        policy = LivePlaybackPolicy(channels[index])
        setConnectingState(channels[index])
        startTarget(LivePlaybackPolicy.initial(channels[index]), nextGeneration())
    }

    fun release() {
        if (released) return
        released = true
        generation += 1
        numericCommit?.cancel()
        overlayHide?.cancel()
        switchCommit?.cancel()
        activeEngine?.release()
        activeEngine = null
        activeProtocol = null
        _activePlayer.value = null
    }

    private fun switchTo(newIndex: Int) {
        if (released) return
        index = newIndex
        policy = LivePlaybackPolicy(channels[index])
        setConnectingState(channels[index])
        val pendingGeneration = nextGeneration()
        switchCommit?.cancel()
        switchCommit = scope.launch {
            delay(SWITCH_COALESCE_MILLIS)
            if (!released && pendingGeneration == generation) {
                startTarget(LivePlaybackPolicy.initial(channels[index]), pendingGeneration)
            }
        }
    }

    private fun startTarget(target: PlaybackTarget, targetGeneration: Long) {
        if (released || targetGeneration != generation || target.channelId != channels[index].id) return
        Log.d("IptvPlayer", "connecting: ${target.channelId} protocol=${target.protocol} generation=$targetGeneration")
        val engine = if (activeEngine == null || activeProtocol != target.protocol) {
            activeEngine?.release()
            activeEngine = null
            activeProtocol = null
            _activePlayer.value = null
            engineFactory.create(target.protocol).also {
                activeEngine = it
                activeProtocol = target.protocol
                _activePlayer.value = it.player
            }
        } else {
            requireNotNull(activeEngine)
        }
        engine.replace(target, targetGeneration, listenerFor(target))
    }

    private fun listenerFor(target: PlaybackTarget) = object : PlaybackEngine.Listener {
        override fun onPlaying(generation: Long) {
            if (!isCurrent(generation, target)) return
            Log.d("IptvPlayer", "playing: ${target.channelId} protocol=${target.protocol}")
            _state.value = _state.value.copy(status = PlaybackStatus.PLAYING, errorMessage = null)
            scheduleOverlayHide()
        }

        override fun onError(generation: Long, failure: PlaybackFailure) {
            if (!isCurrent(generation, target)) return
            Log.d("IptvPlayer", "error: ${target.channelId} protocol=${target.protocol} -> ${failure.message}")
            when (policy.onFailure(target.protocol, failure.decoderFailure)) {
                PlaybackAction.RetryHls -> policy.hlsTarget()?.let { startTarget(it, nextGeneration()) }
                    ?: showError(failure.message)

                PlaybackAction.FallbackRtsp -> policy.rtspTarget()?.let { startTarget(it, nextGeneration()) }
                    ?: showError(failure.message)

                PlaybackAction.Stop -> showError(failure.message)
            }
        }
    }

    private fun isCurrent(callbackGeneration: Long, target: PlaybackTarget): Boolean =
        !released && callbackGeneration == generation && target.channelId == channels[index].id

    private fun showError(message: String) {
        _state.value = _state.value.copy(
            status = PlaybackStatus.ERROR,
            errorMessage = message,
            overlayVisible = true,
        )
    }

    private fun setConnectingState(channel: Channel) {
        overlayHide?.cancel()
        _state.value = _state.value.copy(
            channel = channel,
            status = PlaybackStatus.CONNECTING,
            errorMessage = null,
            numericInput = "",
            overlayVisible = true,
        )
    }

    private fun nextGeneration(): Long {
        generation += 1
        return generation
    }

    private fun scheduleOverlayHide() {
        overlayHide?.cancel()
        overlayHide = scope.launch {
            delay(OVERLAY_MILLIS)
            _state.value = _state.value.copy(overlayVisible = false)
        }
    }

    companion object {
        const val NUMERIC_COMMIT_MILLIS = 2_000L
        const val SWITCH_COALESCE_MILLIS = 120L
        private const val OVERLAY_MILLIS = 3_000L
    }
}
