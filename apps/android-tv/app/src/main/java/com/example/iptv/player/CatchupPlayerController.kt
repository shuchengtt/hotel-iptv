package com.example.iptv.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.iptv.data.CatchupApiException
import com.example.iptv.data.CatchupAvailability
import com.example.iptv.data.CatchupBlock
import com.example.iptv.data.CatchupManifest
import com.example.iptv.data.CatchupRanges
import com.example.iptv.data.CatchupRepository
import com.example.iptv.domain.Channel
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object RecordedPlaybackTuning {
    const val MIN_BUFFER_MS = 5_000
    const val MAX_BUFFER_MS = 30_000
    const val PLAYBACK_BUFFER_MS = 1_000
    const val REBUFFER_PLAYBACK_MS = 2_000
}

interface CatchupPlaybackEngine {
    interface Listener {
        fun onReady() = Unit
        fun onEnded() = Unit
        fun onError(message: String) = Unit

        companion object { val NONE = object : Listener {} }
    }

    var listener: Listener
    val player: Player? get() = null
    val positionMs: Long get() = 0L
    val isPlaying: Boolean
    fun prepare(url: String, startPositionMs: Long)
    fun play()
    fun pause()
    fun retry()
    fun release()
}

fun interface CatchupPlaybackEngineFactory {
    fun create(): CatchupPlaybackEngine
}

class Media3CatchupPlaybackEngine(context: Context) : CatchupPlaybackEngine {
    private val exoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    RecordedPlaybackTuning.MIN_BUFFER_MS,
                    RecordedPlaybackTuning.MAX_BUFFER_MS,
                    RecordedPlaybackTuning.PLAYBACK_BUFFER_MS,
                    RecordedPlaybackTuning.REBUFFER_PLAYBACK_MS,
                )
                .build(),
        )
        .build()
    private val sourceFactory = ProgressiveMediaSource.Factory(
        DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true),
    )

    override var listener: CatchupPlaybackEngine.Listener = CatchupPlaybackEngine.Listener.NONE
    override val player: Player = exoPlayer
    override val positionMs: Long get() = exoPlayer.currentPosition.coerceAtLeast(0L)
    override val isPlaying: Boolean get() = exoPlayer.isPlaying

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> listener.onReady()
                    Player.STATE_ENDED -> listener.onEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                listener.onError(error.localizedMessage ?: "回看播放失败")
            }
        })
    }

    override fun prepare(url: String, startPositionMs: Long) {
        exoPlayer.setMediaSource(sourceFactory.createMediaSource(MediaItem.fromUri(url)), startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    override fun play() = exoPlayer.play()
    override fun pause() = exoPlayer.pause()
    override fun retry() { exoPlayer.prepare(); exoPlayer.play() }
    override fun release() = exoPlayer.release()
}

enum class CatchupPlaybackStatus { LOADING, PLAYING, PAUSED, GAP, LATEST, EMPTY, ERROR }

data class CatchupPlayerState(
    val channel: Channel,
    val availability: CatchupRanges? = null,
    val manifest: CatchupManifest? = null,
    val playbackTime: Instant? = null,
    val nextAvailableStart: Instant? = null,
    val status: CatchupPlaybackStatus = CatchupPlaybackStatus.LOADING,
    val errorMessage: String? = null,
)

class CatchupPlayerController(
    channels: List<Channel>,
    startChannelId: String,
    private val repository: CatchupRepository,
    engineFactory: CatchupPlaybackEngineFactory,
    private val scope: CoroutineScope,
) {
    val channels = channels.sortedWith(compareBy<Channel> { it.sortOrder }.thenBy { it.number })
    private var channelIndex = this.channels.indexOfFirst { it.id == startChannelId }.coerceAtLeast(0)
    private val mutableState = MutableStateFlow(CatchupPlayerState(requireNotNull(this.channels.getOrNull(channelIndex))))
    val state: StateFlow<CatchupPlayerState> = mutableState.asStateFlow()
    private val mutableActivePlayer = MutableStateFlow<Player?>(null)
    val activePlayer: StateFlow<Player?> = mutableActivePlayer.asStateFlow()
    private val mutableDisplayTime = MutableStateFlow<Instant?>(null)
    val displayTime: StateFlow<Instant?> = mutableDisplayTime.asStateFlow()
    private val engine = engineFactory.create()
    private var requestJob: Job? = null
    private var requestVersion = 0L
    private var currentMediaVersion: Long? = null
    private var currentBlockIndex = -1
    private var released = false

    val ownedPlayerCount: Int get() = if (released) 0 else 1

    init {
        engine.listener = object : CatchupPlaybackEngine.Listener {
            override fun onReady() {
                if (canHandleCurrentMediaCallback() && mutableState.value.status == CatchupPlaybackStatus.LOADING) {
                    mutableState.value = mutableState.value.copy(
                        status = CatchupPlaybackStatus.PLAYING,
                        errorMessage = null,
                    )
                    updateDisplayTime(playbackTime())
                }
            }

            override fun onEnded() {
                if (canHandleCurrentMediaCallback()) advanceBlock()
            }

            override fun onError(message: String) {
                if (canHandleCurrentMediaCallback()) {
                    mutableState.value = mutableState.value.copy(
                        status = CatchupPlaybackStatus.ERROR,
                        errorMessage = message,
                    )
                }
            }
        }
        mutableActivePlayer.value = engine.player
        loadChannel(preferredTime = null)
    }

    fun togglePlayPause() {
        if (released) return
        when (mutableState.value.status) {
            CatchupPlaybackStatus.PLAYING -> {
                updateDisplayTime(playbackTime())
                engine.pause()
                mutableState.value = mutableState.value.copy(status = CatchupPlaybackStatus.PAUSED)
            }
            CatchupPlaybackStatus.PAUSED -> {
                engine.play()
                mutableState.value = mutableState.value.copy(status = CatchupPlaybackStatus.PLAYING)
            }
            else -> Unit
        }
    }

    fun seekBySeconds(seconds: Long) {
        val current = mutableState.value
        val position = playbackTime() ?: return
        val ranges = current.availability?.ranges ?: return
        when (val result = CatchupTimeline.seek(position, seconds, ranges)) {
            is CatchupSeekResult.Position -> loadManifest(result.time)
            is CatchupSeekResult.Gap -> {
                enterGap(current, position, result.nextAvailableStart)
            }
            is CatchupSeekResult.Latest -> {
                enterLatest(current, result.time)
            }
        }
    }

    fun selectTime(time: Instant) {
        val availability = mutableState.value.availability ?: return
        if (availability.ranges.any { it.contains(time) }) loadManifest(time)
    }

    fun selectChannel(channelId: String) {
        val next = channels.indexOfFirst { it.id == channelId }
        if (next == -1 || next == channelIndex || released) return
        val priorTime = playbackTime()
        val version = beginNetworkLoad()
        channelIndex = next
        mutableState.value = CatchupPlayerState(currentChannel(), playbackTime = priorTime)
        updateDisplayTime(priorTime)
        loadChannel(priorTime, version)
    }

    fun channelUp() = selectChannel(channels[(channelIndex + 1) % channels.size].id)

    fun channelDown() = selectChannel(channels[(channelIndex - 1 + channels.size) % channels.size].id)

    fun retry() {
        if (!released) loadChannel(playbackTime())
    }

    fun playbackTime(): Instant? {
        val state = mutableState.value
        val manifest = state.manifest ?: return state.playbackTime
        val block = manifest.blocks.getOrNull(currentBlockIndex) ?: return state.playbackTime
        return block.start.plusMillis(engine.positionMs.coerceAtLeast(0L))
    }

    fun refreshPlaybackClock() {
        if (!released && mutableState.value.status == CatchupPlaybackStatus.PLAYING && engine.isPlaying) {
            updateDisplayTime(playbackTime())
        }
    }

    fun release() {
        if (released) return
        released = true
        invalidatePendingRequest(cancelPendingJob = true)
        currentMediaVersion = null
        engine.listener = CatchupPlaybackEngine.Listener.NONE
        mutableActivePlayer.value = null
        engine.release()
    }

    private fun loadChannel(preferredTime: Instant?, version: Long = beginNetworkLoad()) {
        mutableState.value = mutableState.value.copy(
            availability = null,
            manifest = null,
            nextAvailableStart = null,
            status = CatchupPlaybackStatus.LOADING,
            errorMessage = null,
        )
        requestJob = scope.launch {
            try {
                val availability = repository.fetchRanges(currentChannel().id)
                if (!isCurrent(version)) return@launch
                if (availability.status == CatchupAvailability.EMPTY) {
                    mutableState.value = mutableState.value.copy(
                        availability = availability,
                        playbackTime = null,
                        status = CatchupPlaybackStatus.EMPTY,
                    )
                    return@launch
                }
                val target = preferredTime?.let { CatchupTimeline.preserveChannelTime(it, availability.ranges) }
                    ?: availability.ranges.firstOrNull()?.start
                if (target == null) {
                    mutableState.value = mutableState.value.copy(availability = availability, status = CatchupPlaybackStatus.EMPTY)
                    return@launch
                }
                val manifest = repository.fetchManifest(currentChannel().id, target)
                if (isCurrent(version)) activateManifest(availability, manifest, target, version)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent(version)) publishError(error)
            }
        }
    }

    private fun loadManifest(target: Instant) {
        val availability = mutableState.value.availability ?: return
        val version = beginNetworkLoad()
        mutableState.value = mutableState.value.copy(
            playbackTime = target,
            nextAvailableStart = null,
            status = CatchupPlaybackStatus.LOADING,
            errorMessage = null,
        )
        requestJob = scope.launch {
            try {
                val manifest = repository.fetchManifest(currentChannel().id, target)
                if (isCurrent(version)) activateManifest(availability, manifest, target, version)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isCurrent(version)) publishError(error)
            }
        }
    }

    private fun activateManifest(
        availability: CatchupRanges,
        manifest: CatchupManifest,
        requestedTime: Instant,
        version: Long,
    ) {
        val blockIndex = manifest.blocks.indexOfFirst { requestedTime >= it.start && requestedTime < it.end }
        if (blockIndex < 0) {
            if (requestedTime >= manifest.latest) {
                enterLatest(
                    mutableState.value.copy(availability = availability),
                    manifest.latest,
                    cancelPendingJob = false,
                )
            } else {
                enterGap(
                    mutableState.value.copy(availability = availability),
                    requestedTime,
                    manifest.nextAvailableStart,
                    cancelPendingJob = false,
                )
            }
            return
        }
        currentBlockIndex = blockIndex
        val block = manifest.blocks[blockIndex]
        val positionMs = Duration.between(block.start, requestedTime).toMillis().coerceAtLeast(0L)
        mutableState.value = mutableState.value.copy(
            availability = availability,
            manifest = manifest,
            playbackTime = requestedTime,
            nextAvailableStart = null,
            status = CatchupPlaybackStatus.LOADING,
            errorMessage = null,
        )
        updateDisplayTime(requestedTime)
        currentMediaVersion = version
        engine.prepare(block.url, positionMs)
    }

    private fun advanceBlock() {
        if (released) return
        val state = mutableState.value
        val manifest = state.manifest ?: return
        when (val transition = CatchupTimeline.onBlockEnded(
            currentBlockIndex,
            manifest.blocks,
            manifest.latest,
            manifest.nextAvailableStart,
        )) {
            is CatchupBlockTransition.Next -> {
                currentBlockIndex += 1
                currentMediaVersion = null
                mutableState.value = state.copy(
                    playbackTime = transition.block.start,
                    nextAvailableStart = null,
                    status = CatchupPlaybackStatus.LOADING,
                )
                updateDisplayTime(transition.block.start)
                currentMediaVersion = requestVersion
                engine.prepare(transition.block.url, 0L)
            }
            is CatchupBlockTransition.Gap -> {
                enterGap(state, manifest.blocks[currentBlockIndex].end, transition.nextAvailableStart)
            }
            is CatchupBlockTransition.Latest -> {
                enterLatest(state, transition.time)
            }
        }
    }

    private fun enterGap(
        state: CatchupPlayerState,
        time: Instant,
        nextAvailableStart: Instant?,
        cancelPendingJob: Boolean = true,
    ) {
        invalidatePendingRequest(cancelPendingJob)
        currentMediaVersion = null
        engine.pause()
        mutableState.value = state.copy(
            playbackTime = time,
            nextAvailableStart = nextAvailableStart,
            status = CatchupPlaybackStatus.GAP,
        )
        updateDisplayTime(time)
    }

    private fun enterLatest(
        state: CatchupPlayerState,
        time: Instant,
        cancelPendingJob: Boolean = true,
    ) {
        invalidatePendingRequest(cancelPendingJob)
        currentMediaVersion = null
        engine.pause()
        mutableState.value = state.copy(
            playbackTime = time,
            nextAvailableStart = null,
            status = CatchupPlaybackStatus.LATEST,
        )
        updateDisplayTime(time)
    }

    private fun nextRequestVersion(): Long {
        invalidatePendingRequest(cancelPendingJob = true)
        return requestVersion
    }

    private fun beginNetworkLoad(): Long {
        val version = nextRequestVersion()
        if (currentMediaVersion != null) engine.pause()
        currentMediaVersion = null
        return version
    }

    private fun invalidatePendingRequest(cancelPendingJob: Boolean) {
        requestVersion += 1
        if (cancelPendingJob) {
            requestJob?.cancel()
            requestJob = null
        }
    }

    private fun isCurrent(version: Long): Boolean = !released && version == requestVersion

    private fun canHandleCurrentMediaCallback(): Boolean =
        !released && currentMediaVersion != null && currentMediaVersion == requestVersion

    private fun currentChannel(): Channel = channels[channelIndex]

    private fun publishError(error: Exception) {
        val message = (error as? CatchupApiException)?.error?.uiMessage ?: error.message ?: "回看服务异常"
        mutableState.value = mutableState.value.copy(status = CatchupPlaybackStatus.ERROR, errorMessage = message)
    }

    private fun updateDisplayTime(time: Instant?) {
        if (time != null && mutableDisplayTime.value != time) mutableDisplayTime.value = time
    }
}
