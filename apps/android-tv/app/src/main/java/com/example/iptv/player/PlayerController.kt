package com.example.iptv.player

import android.content.Context
import android.util.Log
import androidx.media3.common.C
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
    fun play(channel: Channel, listener: Listener)
    fun prepare(channel: Channel)
    fun setActive(active: Boolean)
    fun setListener(listener: Listener?)
    fun seekToLive()
    fun release()

    interface Listener {
        fun onPlaying()
        fun onError(message: String)
    }
}

fun interface PlaybackEngineFactory {
    fun create(forceRtpTcp: Boolean): PlaybackEngine
}

internal object LivePlaybackTuning {
    const val MIN_BUFFER_MS = 1_000
    const val MAX_BUFFER_MS = 2_000
    const val PLAYBACK_BUFFER_MS = 250
    const val REBUFFER_PLAYBACK_MS = 500
}

class Media3PlaybackEngineFactory(private val context: Context) : PlaybackEngineFactory {
    override fun create(forceRtpTcp: Boolean): PlaybackEngine = Media3PlaybackEngine(context, forceRtpTcp)
}

@UnstableApi
private class Media3PlaybackEngine(context: Context, forceRtpTcp: Boolean) : PlaybackEngine {
    private val rtspFactory = RtspMediaSource.Factory().setForceUseRtpTcp(forceRtpTcp)
    private val hlsFactory = HlsMediaSource.Factory(DefaultHttpDataSource.Factory())
    // Keep a small live buffer: RTSP runs on the hotel LAN and reconnects instead of retaining stale data.
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            LivePlaybackTuning.MIN_BUFFER_MS,
            LivePlaybackTuning.MAX_BUFFER_MS,
            LivePlaybackTuning.PLAYBACK_BUFFER_MS,
            LivePlaybackTuning.REBUFFER_PLAYBACK_MS,
        )
        .build()
    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(loadControl)
        .build()
    override val player: Player = exoPlayer
    private var preparedChannelId: String? = null
    private var playerListener: Player.Listener? = null

    override fun prepare(channel: Channel) {
        if (preparedChannelId == channel.id) return
        val url = channel.rtspUrl ?: channel.hlsUrl ?: return
        val mediaSource: MediaSource = if (url.startsWith("http", ignoreCase = true)) {
            hlsFactory.createMediaSource(MediaItem.fromUri(url))
        } else {
            rtspFactory.createMediaSource(MediaItem.fromUri(url))
        }
        exoPlayer.setMediaSource(mediaSource)
        exoPlayer.prepare()
        preparedChannelId = channel.id
    }

    override fun setActive(active: Boolean) {
        exoPlayer.playWhenReady = active
    }

    override fun setListener(listener: PlaybackEngine.Listener?) {
        playerListener?.let(exoPlayer::removeListener)
        playerListener = if (listener == null) {
            null
        } else {
            val wrapped = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) listener.onPlaying()
                }

                override fun onPlayerError(error: PlaybackException) {
                    listener.onError(error.localizedMessage ?: "直播信号中断")
                }
            }
            exoPlayer.addListener(wrapped)
            // A warm (previously prepared) engine is already in STATE_READY, so onPlaybackStateChanged
            // will NOT fire again. Without this, the overlay would be stuck on "正在连接" forever when
            // switching back to a channel that was pre-buffered. Report PLAYING immediately in that case.
            if (exoPlayer.playbackState == Player.STATE_READY) listener.onPlaying()
            wrapped
        }
    }

    override fun seekToLive() {
        // Jump to the live edge so a resumed (previously paused) channel shows current content instead
        // of the stale frame from when it was last on screen. TIME_UNSET => end of timeline == live edge.
        runCatching { exoPlayer.seekTo(C.TIME_UNSET) }
    }

    override fun play(channel: Channel, listener: PlaybackEngine.Listener) {
        prepare(channel)
        setListener(listener)
        setActive(true)
    }

    override fun release() {
        setListener(null)
        exoPlayer.release()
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

    // Exposes the ExoPlayer that should be bound to the on-screen PlayerView.
    // It changes on every channel switch so the UI can swap the surface instantly.
    private val _activePlayer = MutableStateFlow<Player?>(null)
    val activePlayer: StateFlow<Player?> = _activePlayer.asStateFlow()

    private var activeEngine: PlaybackEngine? = null

    private val activeListener = object : PlaybackEngine.Listener {
        override fun onPlaying() {
            Log.d("IptvPlayer", "onPlaying: ${channels[index].id}")
            _state.value = _state.value.copy(status = PlaybackStatus.PLAYING)
            scheduleOverlayHide()
        }

        override fun onError(message: String) {
            Log.d("IptvPlayer", "onError: ${channels[index].id} -> $message")
            _state.value = _state.value.copy(
                status = PlaybackStatus.ERROR,
                errorMessage = message,
                overlayVisible = true,
            )
        }
    }

    init {
        playCurrent()
    }

    fun channelUp() = switchTo((index + 1) % channels.size)

    fun channelDown() = switchTo((index - 1 + channels.size) % channels.size)

    fun select(channelId: String) {
        channels.indexOfFirst { it.id == channelId }.takeIf { it >= 0 }?.let(::switchTo)
        _state.value = _state.value.copy(channelListVisible = false)
    }

    fun onDigit(digit: Int) {
        if (digit !in 0..9) return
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

    fun retry() = playCurrent(forceRecreate = true)

    fun release() {
        numericCommit?.cancel()
        overlayHide?.cancel()
        activeEngine?.release()
        activeEngine = null
        _activePlayer.value = null
    }

    private fun switchTo(newIndex: Int) {
        index = newIndex
        playCurrent()
    }

    private fun playCurrent(forceRecreate: Boolean = false) {
        val channel = channels[index]
        _state.value = _state.value.copy(
            channel = channel,
            status = PlaybackStatus.CONNECTING,
            errorMessage = null,
            numericInput = "",
            overlayVisible = true,
        )
        Log.d("IptvPlayer", "connecting: ${channel.id} recreate=$forceRecreate")
        activeEngine?.release()
        val engine = engineFactory.create(true)
        activeEngine = engine
        engine.play(channel, activeListener)
        _activePlayer.value = engine.player
    }

    private fun scheduleOverlayHide() {
        overlayHide?.cancel()
        overlayHide = scope.launch {
            delay(OVERLAY_MILLIS)
            _state.value = _state.value.copy(overlayVisible = false)
        }
    }

    private var numericCommit: Job? = null
    private var overlayHide: Job? = null

    companion object {
        const val NUMERIC_COMMIT_MILLIS = 2_000L
        private const val OVERLAY_MILLIS = 3_000L
    }
}
