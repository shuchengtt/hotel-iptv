package com.example.iptv.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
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
    fun release()

    interface Listener {
        fun onPlaying()
        fun onError(message: String)
    }
}

fun interface PlaybackEngineFactory {
    fun create(forceRtpTcp: Boolean): PlaybackEngine
}

class Media3PlaybackEngineFactory(private val context: Context) : PlaybackEngineFactory {
    override fun create(forceRtpTcp: Boolean): PlaybackEngine = Media3PlaybackEngine(context, forceRtpTcp)
}

@UnstableApi
private class Media3PlaybackEngine(context: Context, forceRtpTcp: Boolean) : PlaybackEngine {
    private val mediaSourceFactory = RtspMediaSource.Factory().setForceUseRtpTcp(forceRtpTcp)
    private val exoPlayer = ExoPlayer.Builder(context).setMediaSourceFactory(mediaSourceFactory).build()
    override val player: Player = exoPlayer
    private var playerListener: Player.Listener? = null

    override fun play(channel: Channel, listener: PlaybackEngine.Listener) {
        playerListener?.let(exoPlayer::removeListener)
        playerListener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) listener.onPlaying()
            }

            override fun onPlayerError(error: PlaybackException) {
                listener.onError(error.localizedMessage ?: "直播信号中断")
            }
        }.also(exoPlayer::addListener)
        exoPlayer.setMediaItem(MediaItem.fromUri(channel.rtspUrl))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    override fun release() {
        playerListener?.let(exoPlayer::removeListener)
        playerListener = null
        exoPlayer.release()
    }
}

class PlayerController(
    channels: List<Channel>,
    engineFactory: PlaybackEngineFactory,
    private val scope: CoroutineScope,
    startChannelId: String? = null,
) {
    val channels: List<Channel> = channels.sortedWith(compareBy<Channel> { it.sortOrder }.thenBy { it.number })
    private var index = this.channels.indexOfFirst { it.id == startChannelId }.takeIf { it >= 0 } ?: 0
    val engine: PlaybackEngine = engineFactory.create(true)
    private val mutableState = MutableStateFlow(LiveTvState(requireNotNull(this.channels.getOrNull(index))))
    val state: StateFlow<LiveTvState> = mutableState.asStateFlow()
    private var numericCommit: Job? = null
    private var overlayHide: Job? = null

    init {
        playCurrent()
    }

    fun channelUp() = switchTo((index + 1) % channels.size)

    fun channelDown() = switchTo((index - 1 + channels.size) % channels.size)

    fun select(channelId: String) {
        channels.indexOfFirst { it.id == channelId }.takeIf { it >= 0 }?.let(::switchTo)
        mutableState.value = mutableState.value.copy(channelListVisible = false)
    }

    fun onDigit(digit: Int) {
        if (digit !in 0..9) return
        val next = (mutableState.value.numericInput + digit).takeLast(3)
        mutableState.value = mutableState.value.copy(numericInput = next, overlayVisible = true)
        numericCommit?.cancel()
        numericCommit = scope.launch {
            delay(NUMERIC_COMMIT_MILLIS)
            commitNumericSelection()
        }
    }

    fun commitNumericSelection() {
        numericCommit?.cancel()
        numericCommit = null
        val number = mutableState.value.numericInput.toIntOrNull()
        mutableState.value = mutableState.value.copy(numericInput = "")
        channels.indexOfFirst { it.number == number }.takeIf { it >= 0 }?.let(::switchTo)
    }

    fun toggleChannelList() {
        mutableState.value = mutableState.value.copy(
            channelListVisible = !mutableState.value.channelListVisible,
            overlayVisible = true,
        )
    }

    fun retry() = playCurrent()

    fun release() {
        numericCommit?.cancel()
        overlayHide?.cancel()
        engine.release()
    }

    private fun switchTo(newIndex: Int) {
        index = newIndex
        playCurrent()
    }

    private fun playCurrent() {
        val channel = channels[index]
        mutableState.value = mutableState.value.copy(
            channel = channel,
            status = PlaybackStatus.CONNECTING,
            errorMessage = null,
            numericInput = "",
            overlayVisible = true,
        )
        engine.play(channel, object : PlaybackEngine.Listener {
            override fun onPlaying() {
                mutableState.value = mutableState.value.copy(status = PlaybackStatus.PLAYING)
                scheduleOverlayHide()
            }

            override fun onError(message: String) {
                mutableState.value = mutableState.value.copy(
                    status = PlaybackStatus.ERROR,
                    errorMessage = message,
                    overlayVisible = true,
                )
            }
        })
    }

    private fun scheduleOverlayHide() {
        overlayHide?.cancel()
        overlayHide = scope.launch {
            delay(OVERLAY_MILLIS)
            mutableState.value = mutableState.value.copy(overlayVisible = false)
        }
    }

    companion object {
        const val NUMERIC_COMMIT_MILLIS = 2_000L
        private const val OVERLAY_MILLIS = 3_000L
    }
}
