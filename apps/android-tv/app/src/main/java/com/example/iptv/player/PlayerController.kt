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

class Media3PlaybackEngineFactory(private val context: Context) : PlaybackEngineFactory {
    override fun create(forceRtpTcp: Boolean): PlaybackEngine = Media3PlaybackEngine(context, forceRtpTcp)
}

@UnstableApi
private class Media3PlaybackEngine(context: Context, forceRtpTcp: Boolean) : PlaybackEngine {
    private val rtspFactory = RtspMediaSource.Factory().setForceUseRtpTcp(forceRtpTcp)
    private val hlsFactory = HlsMediaSource.Factory(DefaultHttpDataSource.Factory())
    // Low-latency buffer tuning (M3UAndroid zapping proven idea): keep the *playback* threshold low
    // (500ms) so the first frame shows as soon as an IDR arrives instead of waiting for a big buffer.
    // IMPORTANT (Media3 1.5.1): DefaultLoadControl.Builder only exposes setBufferDurationsMs(min,max,
    // bufferForPlayback, bufferForRebuffer). The 5th duration bufferForPlaybackAfterRebufferMs is fixed
    // at its 5000ms default and is asserted to be <= minBufferMs. So minBufferMs MUST be >= 5000 here,
    // otherwise player construction throws IllegalArgumentException and the app crashes on launch.
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            5000, // minBufferMs  (>= default bufferForPlaybackAfterRebufferMs 5000)
            7000, // maxBufferMs
            500,  // bufferForPlaybackMs  — low startup threshold => fast first frame
            5000, // bufferForRebufferMs  (<= maxBufferMs)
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
    private val warmRadius: Int = 2,
    // Hard cap on simultaneously prepared players. Most TV-box SoCs only allow a handful of
    // hardware decoder instances at once (M3UAndroid hit this, too); beyond the cap we evict
    // the least-recently-used engine so a weak box never runs out of decoders.
    private val maxPoolSize: Int = 5,
) {
    val channels: List<Channel> = channels.sortedWith(compareBy<Channel> { it.sortOrder }.thenBy { it.number })
    private var index = this.channels.indexOfFirst { it.id == startChannelId }.takeIf { it >= 0 } ?: 0
    private val _state = MutableStateFlow(LiveTvState(requireNotNull(this.channels.getOrNull(index))))
    val state: StateFlow<LiveTvState> = _state.asStateFlow()

    // Exposes the ExoPlayer that should be bound to the on-screen PlayerView.
    // It changes on every channel switch so the UI can swap the surface instantly.
    private val _activePlayer = MutableStateFlow<Player?>(null)
    val activePlayer: StateFlow<Player?> = _activePlayer.asStateFlow()

    // channelId -> prepared engine. Warm neighbors stay connected+buffered (playWhenReady=false)
    // so a switch to them renders from an already-received IDR with no reconnect wait.
    // accessOrder=true so iteration order is LRU; used by the safety eviction below.
    private val pool = LinkedHashMap<String, PlaybackEngine>(16, 0.75f, true)
    private var maintainJob: Job? = null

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
        maintainJob?.cancel()
        pool.values.forEach(PlaybackEngine::release)
        pool.clear()
    }

    private fun switchTo(newIndex: Int) {
        index = newIndex
        playCurrent()
    }

    private fun engineFor(channel: Channel): PlaybackEngine {
        return pool[channel.id] ?: run {
            val engine = engineFactory.create(true)
            engine.prepare(channel)
            pool[channel.id] = engine
            engine
        }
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
        if (forceRecreate) {
            pool.remove(channel.id)?.release()
        }
        // `wasWarm` tells us the engine already exists (pre-buffered neighbour) — on resume we must
        // seek to the live edge, otherwise it keeps showing the stale frame from when it was last on.
        val wasWarm = pool.containsKey(channel.id)
        Log.d("IptvPlayer", "connecting: ${channel.id} warm=$wasWarm")
        val engine = engineFor(channel)
        // Demote every other engine to warm (connected, buffered, not rendering, no status listener).
        // Snapshot via toList() so we don't accidentally bump LRU access order during iteration.
        pool.values.toList().forEach { other ->
            if (other !== engine) {
                other.setActive(false)
                other.setListener(null)
            }
        }
        engine.setListener(activeListener)
        engine.setActive(true)
        if (wasWarm) engine.seekToLive()
        _activePlayer.value = engine.player
        maintainJob?.cancel()
        maintainJob = scope.launch { maintainPool() }
    }

    private fun maintainPool() {
        val lo = (index - warmRadius).coerceAtLeast(0)
        val hi = (index + warmRadius).coerceAtMost(channels.size - 1)
        val keep = (lo..hi).mapTo(mutableSetOf()) { channels[it].id }
        for (i in lo..hi) {
            val neighbor = channels[i]
            if (neighbor.id == channels[index].id) continue
            val warm = engineFor(neighbor)
            warm.setActive(false)
        }
        val iterator = pool.entries.iterator()
        while (iterator.hasNext()) {
            val (id, engine) = iterator.next()
            if (id !in keep) {
                engine.release()
                iterator.remove()
            }
        }
        // Safety net: never exceed the hardware decoder budget. Evict least-recently-used engines
        // (iteration order is LRU thanks to accessOrder=true) while keeping the active channel.
        var evictTarget = pool.size - maxPoolSize
        if (evictTarget > 0) {
            val evictIt = pool.entries.iterator()
            val activeId = channels[index].id
            while (evictIt.hasNext() && evictTarget > 0) {
                val (id, engine) = evictIt.next()
                if (id != activeId) {
                    engine.release()
                    evictIt.remove()
                    evictTarget--
                }
            }
        }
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
