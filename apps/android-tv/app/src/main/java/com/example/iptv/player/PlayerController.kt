package com.example.iptv.player

import android.content.Context
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import com.example.iptv.domain.Channel
import java.time.Instant
import java.util.UUID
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

sealed interface PlaybackEngineEvent {
    data object Buffering : PlaybackEngineEvent
    data object Ready : PlaybackEngineEvent
    data object FirstFrame : PlaybackEngineEvent
    data class VideoDecoderInitialized(val name: String) : PlaybackEngineEvent
    data class AudioDecoderInitialized(val name: String) : PlaybackEngineEvent
    data class VideoFormat(
        val codec: String?,
        val width: Int?,
        val height: Int?,
        val frameRate: Float?,
    ) : PlaybackEngineEvent

    data class AudioFormat(val codec: String?) : PlaybackEngineEvent
    data class DroppedFrames(val count: Int) : PlaybackEngineEvent
    data object AudioUnderrun : PlaybackEngineEvent
}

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
        fun onPlaybackEvent(generation: Long, event: PlaybackEngineEvent) = Unit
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
    private var analyticsListener: AnalyticsListener? = null

    override fun replace(
        target: PlaybackTarget,
        generation: Long,
        listener: PlaybackEngine.Listener,
    ) {
        require(target.protocol == protocol) { "播放器协议与播放地址不匹配" }
        playerListener?.let(exoPlayer::removeListener)
        analyticsListener?.let(exoPlayer::removeAnalyticsListener)
        val wrapped = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> listener.onPlaybackEvent(generation, PlaybackEngineEvent.Buffering)
                    Player.STATE_READY -> {
                        listener.onPlaybackEvent(generation, PlaybackEngineEvent.Ready)
                        listener.onPlaying(generation)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                listener.onError(
                    generation,
                    PlaybackFailure(
                        message = error.localizedMessage ?: "直播信号中断",
                        decoderFailure = isDecoderFailureCode(error.errorCodeName),
                    ),
                )
            }
        }
        val analytics = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                listener.onPlaybackEvent(
                    generation,
                    PlaybackEngineEvent.VideoDecoderInitialized(decoderName),
                )
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                listener.onPlaybackEvent(
                    generation,
                    PlaybackEngineEvent.AudioDecoderInitialized(decoderName),
                )
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                listener.onPlaybackEvent(
                    generation,
                    PlaybackEngineEvent.VideoFormat(
                        codec = format.sampleMimeType,
                        width = format.width.takeUnless { it == Format.NO_VALUE },
                        height = format.height.takeUnless { it == Format.NO_VALUE },
                        frameRate = format.frameRate.takeUnless { it == Format.NO_VALUE.toFloat() },
                    ),
                )
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                listener.onPlaybackEvent(generation, PlaybackEngineEvent.AudioFormat(format.sampleMimeType))
            }

            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long,
            ) {
                listener.onPlaybackEvent(generation, PlaybackEngineEvent.FirstFrame)
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long,
            ) {
                listener.onPlaybackEvent(generation, PlaybackEngineEvent.DroppedFrames(droppedFrames))
            }

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                listener.onPlaybackEvent(generation, PlaybackEngineEvent.AudioUnderrun)
            }
        }
        playerListener = wrapped
        analyticsListener = analytics
        exoPlayer.addListener(wrapped)
        exoPlayer.addAnalyticsListener(analytics)
        exoPlayer.setMediaSource(createMediaSource(target))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    override fun seekToLive() {
        runCatching { exoPlayer.seekToDefaultPosition() }
    }

    override fun release() {
        playerListener?.let(exoPlayer::removeListener)
        analyticsListener?.let(exoPlayer::removeAnalyticsListener)
        playerListener = null
        analyticsListener = null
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

internal fun isDecoderFailureCode(errorCodeName: String): Boolean =
    errorCodeName.startsWith("ERROR_CODE_DECODING") ||
        errorCodeName == "ERROR_CODE_DECODER_INIT_FAILED"

class PlayerController(
    channels: List<Channel>,
    private val engineFactory: PlaybackEngineFactory,
    private val scope: CoroutineScope,
    startChannelId: String? = null,
    private val diagnosticSink: PlaybackDiagnosticSink = PlaybackDiagnosticSink.NONE,
    private val nowMillis: () -> Long = SystemClock::elapsedRealtime,
    private val receivedBytes: () -> Long = { TrafficStats.getUidRxBytes(Process.myUid()) },
    private val capturedAt: () -> String = { Instant.now().toString() },
    private val device: DiagnosticDevice = DiagnosticDevice.current(),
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
    private var diagnosticSample: Job? = null
    private val metricsTracker = PlaybackMetricsTracker()
    private var diagnosticContext: DiagnosticContext? = null
    private var videoDecoder: String? = null
    private var videoCodec: String? = null
    private var videoWidth: Int? = null
    private var videoHeight: Int? = null
    private var videoFrameRate: Float? = null
    private var audioCodec: String? = null
    private var audioDecoder: String? = null
    private var firstFrameEmitted = false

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
        finishDiagnostics()
        policy = LivePlaybackPolicy(channels[index])
        setConnectingState(channels[index])
        startTarget(LivePlaybackPolicy.initial(channels[index]), nextGeneration())
    }

    fun release() {
        if (released) return
        finishDiagnostics()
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
        finishDiagnostics()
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
        beginDiagnostics(target, targetGeneration)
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
            emitDiagnostic("player_error")
            when (policy.onFailure(target.protocol, failure.decoderFailure)) {
                PlaybackAction.RetryHls -> policy.hlsTarget()?.let {
                    finishDiagnostics()
                    startTarget(it, nextGeneration())
                }
                    ?: showError(failure.message)

                PlaybackAction.FallbackRtsp -> policy.rtspTarget()?.let {
                    finishDiagnostics()
                    startTarget(it, nextGeneration())
                }
                    ?: showError(failure.message)

                PlaybackAction.Stop -> {
                    showError(failure.message)
                    finishDiagnostics()
                }
            }
        }

        override fun onPlaybackEvent(generation: Long, event: PlaybackEngineEvent) {
            if (!isCurrent(generation, target)) return
            when (event) {
                PlaybackEngineEvent.Buffering -> if (metricsTracker.onBuffering(nowMillis())) {
                    emitDiagnostic("buffering_start")
                }

                PlaybackEngineEvent.Ready -> if (metricsTracker.onReady(nowMillis())) {
                    emitDiagnostic("buffering_end")
                }

                PlaybackEngineEvent.FirstFrame -> if (!firstFrameEmitted) {
                    firstFrameEmitted = true
                    metricsTracker.onFirstFrame(nowMillis())
                    emitDiagnostic("first_frame")
                }

                is PlaybackEngineEvent.VideoDecoderInitialized -> {
                    videoDecoder = event.name
                    emitDiagnostic("decoder_initialized")
                }

                is PlaybackEngineEvent.AudioDecoderInitialized -> {
                    audioDecoder = event.name
                    emitDiagnostic("decoder_initialized")
                }

                is PlaybackEngineEvent.VideoFormat -> {
                    videoCodec = event.codec
                    videoWidth = event.width
                    videoHeight = event.height
                    videoFrameRate = event.frameRate
                }

                is PlaybackEngineEvent.AudioFormat -> audioCodec = event.codec
                is PlaybackEngineEvent.DroppedFrames -> {
                    metricsTracker.addDroppedFrames(event.count)
                    emitDiagnostic("dropped_frames")
                }

                PlaybackEngineEvent.AudioUnderrun -> {
                    metricsTracker.onAudioUnderrun()
                    emitDiagnostic("audio_underrun")
                }
            }
        }
    }

    private fun beginDiagnostics(target: PlaybackTarget, targetGeneration: Long) {
        val channel = channels[index]
        diagnosticContext = DiagnosticContext(
            sessionId = UUID.randomUUID().toString(),
            channel = channel,
            target = target,
            generation = targetGeneration,
            fallbackState = if (target.protocol == LiveProtocol.RTSP && policy.hlsTarget() != null) {
                "rtsp_fallback"
            } else {
                "primary"
            },
        )
        metricsTracker.start(nowMillis(), receivedBytes())
        videoDecoder = null
        videoCodec = null
        videoWidth = null
        videoHeight = null
        videoFrameRate = null
        audioCodec = null
        audioDecoder = null
        firstFrameEmitted = false
        emitDiagnostic("start")
        diagnosticSample?.cancel()
        if (diagnosticSink !== PlaybackDiagnosticSink.NONE) {
            diagnosticSample = scope.launch {
                while (true) {
                    delay(DIAGNOSTIC_SAMPLE_MILLIS)
                    emitDiagnostic("sample")
                }
            }
        }
    }

    private fun finishDiagnostics() {
        if (diagnosticContext?.generation == generation) emitDiagnostic("stop")
        diagnosticSample?.cancel()
        diagnosticSample = null
        diagnosticContext = null
    }

    private fun emitDiagnostic(event: String) {
        val context = diagnosticContext ?: return
        if (released || context.generation != generation) return
        val bufferedDuration = activeEngine?.player?.totalBufferedDuration ?: 0
        diagnosticSink.submit(
            PlaybackDiagnostic(
                sessionId = context.sessionId,
                event = event,
                capturedAt = capturedAt(),
                channel = DiagnosticChannel(context.channel.id, context.channel.number, context.channel.name),
                device = device,
                video = DiagnosticVideo(
                    decoderName = videoDecoder,
                    decoderKind = classifyDecoder(videoDecoder),
                    codec = videoCodec,
                    width = videoWidth,
                    height = videoHeight,
                    frameRate = videoFrameRate,
                ),
                metrics = metricsTracker.snapshot(
                    receivedBytes = receivedBytes(),
                    bufferedDurationMs = bufferedDuration,
                    nowMs = nowMillis(),
                ).toDiagnostic(),
                protocol = context.target.protocol.name.lowercase(),
                mediaPath = PlaybackDiagnostic.sanitizeMediaPath(context.target.url),
                fallbackState = context.fallbackState,
                generation = context.generation,
                audioCodec = audioCodec,
                audioDecoder = audioDecoder,
            ),
        )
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
        private const val DIAGNOSTIC_SAMPLE_MILLIS = 30_000L
    }

    private data class DiagnosticContext(
        val sessionId: String,
        val channel: Channel,
        val target: PlaybackTarget,
        val generation: Long,
        val fallbackState: String,
    )
}
