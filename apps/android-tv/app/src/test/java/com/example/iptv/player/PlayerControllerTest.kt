package com.example.iptv.player

import com.example.iptv.domain.Channel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerTest {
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

        factory.engine.listener?.onError("lost")
        assertEquals(PlaybackStatus.ERROR, controller.state.value.status)
        val calls = factory.engine.playCount
        controller.retry()
        assertEquals(calls + 1, factory.engine.playCount)
        controller.release()
        assertTrue(factory.engine.released)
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
    val engine = FakeEngine()
    var forceTcp = false
    override fun create(forceRtpTcp: Boolean): PlaybackEngine {
        forceTcp = forceRtpTcp
        return engine
    }
}

private class FakeEngine : PlaybackEngine {
    override val player = null
    var listener: PlaybackEngine.Listener? = null
    var playCount = 0
    var released = false

    override fun play(channel: Channel, listener: PlaybackEngine.Listener) {
        this.listener = listener
        playCount += 1
    }

    override fun release() {
        released = true
    }
}
