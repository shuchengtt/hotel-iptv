package com.example.iptv.player

import androidx.media3.common.Player
import com.example.iptv.domain.Channel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerTest {
    @Test
    fun `decoder initialization errors are classified as decoder failures`() {
        assertTrue(isDecoderFailureCode("ERROR_CODE_DECODER_INIT_FAILED"))
        assertTrue(isDecoderFailureCode("ERROR_CODE_DECODING_FORMAT_UNSUPPORTED"))
        assertFalse(isDecoderFailureCode("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
    }

    @Test
    fun `live playback uses stable HLS and RTSP buffer profiles`() {
        assertEquals(6_000, LivePlaybackTuning.HLS_MIN_BUFFER_MS)
        assertEquals(12_000, LivePlaybackTuning.HLS_MAX_BUFFER_MS)
        assertEquals(1_500, LivePlaybackTuning.HLS_PLAYBACK_BUFFER_MS)
        assertEquals(3_000, LivePlaybackTuning.HLS_REBUFFER_PLAYBACK_MS)
        assertEquals(6_000L, LivePlaybackTuning.HLS_LIVE_OFFSET_MS)
        assertEquals(3_000, LivePlaybackTuning.RTSP_MIN_BUFFER_MS)
        assertEquals(8_000, LivePlaybackTuning.RTSP_MAX_BUFFER_MS)
        assertEquals(1_000, LivePlaybackTuning.RTSP_PLAYBACK_BUFFER_MS)
        assertEquals(2_000, LivePlaybackTuning.RTSP_REBUFFER_PLAYBACK_MS)
    }

    @Test
    fun `rapid navigation updates OSD immediately and prepares only final HLS target`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)
        factory.engine.targets.clear()

        controller.channelUp()
        controller.channelUp()

        assertEquals("c3", controller.state.value.channel.id)
        assertEquals(PlaybackStatus.CONNECTING, controller.state.value.status)
        assertEquals(1, factory.createCount)
        advanceTimeBy(PlayerController.SWITCH_COALESCE_MILLIS + 1)
        runCurrent()

        assertEquals(listOf("c3"), factory.engine.targets.map { it.target.channelId })
        assertFalse(factory.engine.released)
    }

    @Test
    fun `normal HLS navigation retains one engine and wraps channels`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)

        controller.channelDown()
        assertEquals(3, controller.state.value.channel.number)
        advanceTimeBy(PlayerController.SWITCH_COALESCE_MILLIS + 1)
        controller.channelUp()
        advanceTimeBy(PlayerController.SWITCH_COALESCE_MILLIS + 1)

        assertEquals(1, controller.state.value.channel.number)
        assertEquals(1, factory.createCount)
        assertFalse(factory.engine.released)
    }

    @Test
    fun `stale callbacks cannot play or trigger fallback`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)
        val stale = factory.engine.targets.single()

        controller.channelUp()
        stale.listener.onPlaying(stale.generation)
        stale.listener.onError(
            stale.generation,
            PlaybackFailure("old failure", decoderFailure = false),
        )

        assertEquals(PlaybackStatus.CONNECTING, controller.state.value.status)
        assertEquals(1, factory.createCount)
        advanceTimeBy(PlayerController.SWITCH_COALESCE_MILLIS + 1)
        assertEquals("c2", factory.engine.targets.last().target.channelId)
    }

    @Test
    fun `stale analytics cannot upload diagnostics for the obsolete generation`() = runTest {
        val factory = FakeEngineFactory()
        val diagnostics = RecordingDiagnosticSink()
        val controller = PlayerController(
            channels = channels(),
            engineFactory = factory,
            scope = this,
            diagnosticSink = diagnostics,
            nowMillis = { 1_000L },
            receivedBytes = { 10_000L },
        )
        val stale = factory.latest()

        controller.channelUp()
        stale.listener.onPlaybackEvent(stale.generation, PlaybackEngineEvent.FirstFrame)

        assertFalse(diagnostics.values.any { it.event == "first_frame" })
        assertTrue(diagnostics.values.all { it.channel.id == "c1" })
        controller.release()
    }

    @Test
    fun `first frame diagnostic identifies HLS path without query data`() = runTest {
        val factory = FakeEngineFactory()
        val diagnostics = RecordingDiagnosticSink()
        val channel = channel(1, "c1").copy(
            hlsUrl = "http://hotel/live-hls/live/cctv1/index.m3u8?token=secret",
        )
        val controller = PlayerController(
            channels = listOf(channel),
            engineFactory = factory,
            scope = this,
            diagnosticSink = diagnostics,
            nowMillis = { 2_500L },
            receivedBytes = { 20_000L },
        )

        factory.latest().listener.onPlaybackEvent(factory.latest().generation, PlaybackEngineEvent.FirstFrame)

        val diagnostic = diagnostics.values.last()
        assertEquals("first_frame", diagnostic.event)
        assertEquals("hls", diagnostic.protocol)
        assertEquals("/live-hls/live/cctv1/index.m3u8", diagnostic.mediaPath)
        assertFalse(diagnostic.mediaPath.contains("secret"))
        controller.release()
    }

    @Test
    fun `bounded HLS retry falls back once and manual retry returns to HLS`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)

        factory.latest().fail()
        assertEquals(LiveProtocol.HLS, factory.latest().target.protocol)
        assertEquals(1, factory.createCount)

        factory.latest().fail()
        assertEquals(LiveProtocol.RTSP, factory.latest().target.protocol)
        assertEquals(2, factory.createCount)
        assertTrue(factory.engines.first().released)

        factory.latest().fail()
        assertEquals(PlaybackStatus.ERROR, controller.state.value.status)
        assertEquals(2, factory.createCount)

        controller.retry()
        assertEquals(LiveProtocol.HLS, factory.latest().target.protocol)
        assertEquals(3, factory.createCount)
    }

    @Test
    fun `decoder failure stops without retry`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)

        factory.latest().fail(decoderFailure = true)

        assertEquals(PlaybackStatus.ERROR, controller.state.value.status)
        assertEquals(1, factory.engine.targets.size)
    }

    @Test
    fun `new channel resets HLS fallback counter`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)
        factory.latest().fail()

        controller.channelUp()
        advanceTimeBy(PlayerController.SWITCH_COALESCE_MILLIS + 1)
        factory.latest().fail()

        assertEquals(LiveProtocol.HLS, factory.latest().target.protocol)
        assertEquals(1, factory.createCount)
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
    fun `release is idempotent and releases active engine once`() = runTest {
        val factory = FakeEngineFactory()
        val controller = PlayerController(channels(), factory, this)

        controller.release()
        controller.release()

        assertEquals(1, factory.engine.releaseCount)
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
        rtspUrl = "rtsp://192.168.1.10:8554/live/$id",
        hlsUrl = "http://192.168.1.10:8080/live-hls/live/$id/index.m3u8",
    )
}

private data class TargetCall(
    val target: PlaybackTarget,
    val generation: Long,
    val listener: PlaybackEngine.Listener,
) {
    fun fail(decoderFailure: Boolean = false) {
        listener.onError(generation, PlaybackFailure("lost", decoderFailure))
    }
}

private class RecordingDiagnosticSink : PlaybackDiagnosticSink {
    val values = mutableListOf<PlaybackDiagnostic>()

    override fun submit(diagnostic: PlaybackDiagnostic) {
        values += diagnostic
    }
}

private class FakeEngineFactory : PlaybackEngineFactory {
    val engines = mutableListOf<FakeEngine>()
    val createCount: Int get() = engines.size
    val engine: FakeEngine get() = engines.last()

    override fun create(protocol: LiveProtocol): PlaybackEngine =
        FakeEngine(protocol).also(engines::add)

    fun latest(): TargetCall = engine.targets.last()
}

private class FakeEngine(val protocol: LiveProtocol) : PlaybackEngine {
    override val player: Player? = null
    val targets = mutableListOf<TargetCall>()
    var released = false
    var releaseCount = 0

    override fun replace(
        target: PlaybackTarget,
        generation: Long,
        listener: PlaybackEngine.Listener,
    ) {
        targets += TargetCall(target, generation, listener)
    }

    override fun seekToLive() = Unit

    override fun release() {
        releaseCount += 1
        released = true
    }
}
