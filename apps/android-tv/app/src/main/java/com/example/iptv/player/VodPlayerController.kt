package com.example.iptv.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.example.iptv.data.VodResumeStorage
import com.example.iptv.domain.VodEpisode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

interface VodPlaybackEngine {
    interface Listener {
        fun onReady() = Unit
        fun onEnded() = Unit
        fun onError(message: String) = Unit

        companion object { val NONE = object : Listener {} }
    }

    var listener: Listener
    val position: Long
    val duration: Long
    val playing: Boolean
    val player: Player? get() = null
    fun prepare(url: String, startPositionMs: Long)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun retry()
    fun release()
}

class Media3VodPlaybackEngine(context: Context) : VodPlaybackEngine {
    private val exoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(5_000, 30_000, 1_000, 2_000)
                .build(),
        )
        .build()
    private val mediaSourceFactory = ProgressiveMediaSource.Factory(
        DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true),
    )
    override var listener: VodPlaybackEngine.Listener = VodPlaybackEngine.Listener.NONE
    override val position: Long get() = exoPlayer.currentPosition.coerceAtLeast(0L)
    override val duration: Long get() = exoPlayer.duration.coerceAtLeast(0L)
    override val playing: Boolean get() = exoPlayer.isPlaying
    override val player: Player = exoPlayer

    init {
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> listener.onReady()
                    Player.STATE_ENDED -> listener.onEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                listener.onError(error.message ?: "视频播放失败")
            }
        })
    }

    override fun prepare(url: String, startPositionMs: Long) {
        val source = mediaSourceFactory.createMediaSource(MediaItem.fromUri(url))
        exoPlayer.setMediaSource(source, startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    override fun play() { exoPlayer.play() }
    override fun pause() { exoPlayer.pause() }
    override fun seekTo(positionMs: Long) { exoPlayer.seekTo(positionMs) }
    override fun retry() { exoPlayer.prepare(); exoPlayer.play() }
    override fun release() { exoPlayer.release() }
}

data class VodPlayerState(
    val episode: VodEpisode,
    val error: String? = null,
    val completed: Boolean = false,
)

class VodPlayerController(
    episodes: List<VodEpisode>,
    initialEpisodeId: String,
    private val engine: VodPlaybackEngine,
    private val resumeStore: VodResumeStorage,
    scope: CoroutineScope,
) {
    private val episodes = episodes.sortedWith(compareBy(VodEpisode::sortOrder, VodEpisode::episodeNumber))
    private var index = this.episodes.indexOfFirst { it.id == initialEpisodeId }.coerceAtLeast(0)
    private val mutableState = MutableStateFlow(VodPlayerState(requireNotNull(this.episodes.getOrNull(index))))
    val state: StateFlow<VodPlayerState> = mutableState.asStateFlow()
    val player: Player? get() = engine.player
    val position: Long get() = engine.position
    val duration: Long get() = engine.duration
    val playing: Boolean get() = engine.playing
    private val saveJob: Job

    init {
        engine.listener = object : VodPlaybackEngine.Listener {
            override fun onReady() {
                mutableState.value = mutableState.value.copy(error = null)
            }

            override fun onEnded() {
                resumeStore.remove(current().id)
                if (index < this@VodPlayerController.episodes.lastIndex) {
                    selectIndex(index + 1, persistCurrent = false)
                } else {
                    mutableState.value = mutableState.value.copy(completed = true)
                    engine.pause()
                }
            }

            override fun onError(message: String) {
                mutableState.value = mutableState.value.copy(error = message)
            }
        }
        prepareCurrent()
        saveJob = scope.launch {
            while (isActive) {
                delay(10_000L)
                if (engine.playing) resumeStore.save(current().id, engine.position)
            }
        }
    }

    fun togglePlayPause() {
        if (engine.playing) engine.pause() else engine.play()
    }

    fun seekBy(deltaMs: Long) = seekTo(engine.position + deltaMs)

    fun seekTo(positionMs: Long) {
        val upper = engine.duration.takeIf { it > 0 } ?: current().durationMs
        engine.seekTo(positionMs.coerceIn(0L, upper))
    }

    fun previousEpisode(): Boolean = selectIndex(index - 1)
    fun nextEpisode(): Boolean = selectIndex(index + 1)

    fun selectEpisode(episodeId: String): Boolean =
        selectIndex(episodes.indexOfFirst { it.id == episodeId })

    fun retry() {
        mutableState.value = mutableState.value.copy(error = null, completed = false)
        engine.retry()
    }

    fun release() {
        saveJob.cancel()
        resumeStore.commit(current().id, engine.position)
        engine.release()
    }

    private fun selectIndex(next: Int, persistCurrent: Boolean = true): Boolean {
        if (next !in episodes.indices || next == index) return false
        if (persistCurrent) resumeStore.commit(current().id, engine.position)
        index = next
        mutableState.value = VodPlayerState(current())
        prepareCurrent()
        return true
    }

    private fun prepareCurrent() {
        val episode = current()
        val start = VodResumePolicy.startPosition(
            resumeStore.positionFor(episode.id) ?: 0L,
            episode.durationMs,
        )
        engine.prepare(episode.mediaUrl, start)
    }

    private fun current(): VodEpisode = episodes[index]
}
