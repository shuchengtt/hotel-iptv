package com.example.iptv.player

import com.example.iptv.domain.Channel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerTest {
    @Test
    fun `live playback uses a bounded low latency buffer`() {
        assertEquals(1_000, LivePlaybackTuning.MIN_BUFFER_MS)
        assertEquals(2_000, LivePlaybackTuning.MAX_BUFFER_MS)
        assertEquals(250, LivePlaybackTuning.PLAYBACK_BUFFER_MS)
        assertEquals(500, LivePlaybackTuning.REBUFFER_PLAYBACK_MS)
    }

    @Test
    fun `only one playback engine remains allocated while changing channels`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)
        runCurrent()

        assertEquals(1, factory.engines.count { !it.released })

        val firstEngine = factory.engines.single { !it.released }
        controller.channelUp()
        runCurrent()

        assertTrue(firstEngine.released)
        assertEquals(1, factory.engines.count { !it.released })
    }

    @Test
    fun `player always requests TCP and channel navigation wraps`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)
        assertTrue(factory.forceTcp)
        assertEquals(1, controller.state.value.channel.number)

        controller.channelDown()
        assertEquals(3, controller.state.value.channel.number)
        controller.channelUp()
        assertEquals(1, controller.state.value.channel.number)
        controller.channelUp()
        assertEquals(2, controller.state.value.channel.number)
    }

    @Test
    fun `numeric selection commits after two seconds`() = runTest {
        val controller = PlayerController(channels(), FakeEngineFactory(), this)
        controller.onDigit(3)
        assertEquals("3", controller.state.value.numericInput)
        advanceTimeBy(PlayerController.NUMERIC_COMMIT_MILLIS + 1)
        assertEquals(3, controller.state.value.channel.number)
        assertEquals("", controller.state.value.numericInput)
    }

    @Test
    fun `OK toggles list errors retry and release closes engine`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)
        controller.toggleChannelList()
        assertTrue(controller.state.value.channelListVisible)
        controller.toggleChannelList()
        assertFalse(controller.state.value.channelListVisible)

        factory.engines.single { it.currentListener != null }.currentListener?.onError("lost")
        assertEquals(PlaybackStatus.ERROR, controller.state.value.status)
        val calls = factory.prepareCount
        controller.retry()
        assertEquals(calls + 1, factory.prepareCount)
        controller.release()
        assertTrue(factory.engines.all { it.released })
    }

    private fun channels() = listOf(
        channel(1, "c1"),
        channel(2, "c2"),
        channel(3, "c3"),
    )

    private fun channel(number: Int, id: String) = Channel(
        id = id,
        number = number,
        name = "频道 $number",
        slug = id,
        sortOrder = number,
        rtspUrl = "rtsp://192.168.1.10:8554/$id",
    )
}

private class FakeEngineFactory : PlaybackEngineFactory {
    val engines = mutableListOf<FakeEngine>()
    var forceTcp = false
    var prepareCount = 0

    override fun create(forceRtpTcp: Boolean): PlaybackEngine {
        forceTcp = forceRtpTcp
        return FakeEngine { prepareCount += 1 }.also(engines::add)
    }
}

private class FakeEngine(private val onPrepare: () -> Unit) : PlaybackEngine {
    override val player = null
    var currentListener: PlaybackEngine.Listener? = null
    var released = false

    override fun prepare(channel: Channel) {
        onPrepare()
    }

    override fun setActive(active: Boolean) = Unit

    override fun setListener(listener: PlaybackEngine.Listener?) {
        currentListener = listener
    }

    override fun seekToLive() = Unit

    override fun play(channel: Channel, listener: PlaybackEngine.Listener) {
        currentListener = listener
        prepare(channel)
    }

    override fun release() {
        released = true
    }
}
