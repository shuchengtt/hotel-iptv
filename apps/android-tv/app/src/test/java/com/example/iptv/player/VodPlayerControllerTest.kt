package com.example.iptv.player

import com.example.iptv.data.VodResumeStorage
import com.example.iptv.domain.VodEpisode
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VodPlayerControllerTest {
    @Test
    fun `resumes seeks switches episodes and persists before release`() = runTest {
        val engine = FakeVodEngine()
        val resume = FakeResumeStorage(mutableMapOf("episode-1" to 120_000L))
        val controller = VodPlayerController(episodes(), "episode-1", engine, resume, this)

        assertEquals("https://iptv.local/1.mp4", engine.preparedUrl)
        assertEquals(120_000L, engine.preparedPosition)
        engine.position = 5_000L
        engine.duration = 300_000L
        controller.seekBy(-10_000L)
        assertEquals(0L, engine.position)
        controller.seekBy(10_000L)
        assertEquals(10_000L, engine.position)

        engine.position = 80_000L
        controller.nextEpisode()
        assertEquals(80_000L, resume.values["episode-1"])
        assertEquals("episode-2", controller.state.value.episode.id)
        controller.previousEpisode()
        assertEquals("episode-1", controller.state.value.episode.id)

        engine.position = 90_000L
        controller.release()
        assertEquals(90_000L, resume.values["episode-1"])
        assertTrue(engine.released)
    }

    @Test
    fun `toggles playback saves periodically retries and advances on ended`() = runTest {
        val engine = FakeVodEngine()
        val resume = FakeResumeStorage()
        val controller = VodPlayerController(episodes(), "episode-1", engine, resume, this)
        controller.togglePlayPause()
        assertFalse(engine.playing)
        controller.togglePlayPause()
        assertTrue(engine.playing)

        engine.position = 55_000L
        advanceTimeBy(10_001L)
        assertEquals(55_000L, resume.values["episode-1"])
        engine.listener.onEnded()
        assertEquals("episode-2", controller.state.value.episode.id)
        engine.listener.onEnded()
        assertTrue(controller.state.value.completed)

        engine.listener.onError("网络错误")
        assertEquals("网络错误", controller.state.value.error)
        controller.retry()
        assertEquals(1, engine.retryCount)
        controller.release()
    }
}

private fun episodes() = listOf(
    VodEpisode("episode-1", 1, "第一集", "https://iptv.local/1.mp4", 300_000, 1920, 1080, "h264", "aac", 1),
    VodEpisode("episode-2", 2, "第二集", "https://iptv.local/2.mp4", 300_000, 1920, 1080, "h264", "aac", 2),
)

private class FakeResumeStorage(
    val values: MutableMap<String, Long> = mutableMapOf(),
) : VodResumeStorage {
    override fun positionFor(episodeId: String): Long? = values[episodeId]
    override fun save(episodeId: String, positionMs: Long) { values[episodeId] = positionMs }
    override fun commit(episodeId: String, positionMs: Long): Boolean { values[episodeId] = positionMs; return true }
    override fun remove(episodeId: String) { values.remove(episodeId) }
    override fun prune(validEpisodeIds: Set<String>) { values.keys.retainAll(validEpisodeIds) }
}

private class FakeVodEngine : VodPlaybackEngine {
    override var listener: VodPlaybackEngine.Listener = VodPlaybackEngine.Listener.NONE
    override var position: Long = 0
    override var duration: Long = 0
    override var playing: Boolean = true
    var preparedUrl = ""
    var preparedPosition = 0L
    var retryCount = 0
    var released = false
    override fun prepare(url: String, startPositionMs: Long) { preparedUrl = url; preparedPosition = startPositionMs; position = startPositionMs }
    override fun play() { playing = true }
    override fun pause() { playing = false }
    override fun seekTo(positionMs: Long) { position = positionMs }
    override fun retry() { retryCount++ }
    override fun release() { released = true }
}
