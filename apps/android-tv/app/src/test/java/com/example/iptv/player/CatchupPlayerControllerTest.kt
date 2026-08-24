package com.example.iptv.player

import com.example.iptv.data.CatchupAvailability
import com.example.iptv.data.CatchupBlock
import com.example.iptv.data.CatchupManifest
import com.example.iptv.data.CatchupRange
import com.example.iptv.data.CatchupRanges
import com.example.iptv.data.CatchupRepository
import com.example.iptv.data.CatchupGateway
import com.example.iptv.data.DefaultCatchupRepository
import com.example.iptv.data.TerminalCredentials
import com.example.iptv.data.TerminalSettings
import com.example.iptv.data.toDomain
import com.example.iptv.domain.Channel
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatchupPlayerControllerTest {
    private val start = Instant.parse("2026-08-24T00:00:00Z")

    @Test
    fun `loads first recorded block with recorded media buffering and one player`() = runTest {
        val engine = FakeCatchupEngine()
        val controller = CatchupPlayerController(
            channels = channels(),
            startChannelId = "c1",
            repository = FakeCatchupRepository(start),
            engineFactory = CatchupPlaybackEngineFactory { engine },
            scope = this,
        )

        advanceUntilIdle()

        assertEquals(5_000, RecordedPlaybackTuning.MIN_BUFFER_MS)
        assertEquals(30_000, RecordedPlaybackTuning.MAX_BUFFER_MS)
        assertEquals("https://iptv.local/c1/first.mp4", engine.preparedUrl)
        assertEquals(0L, engine.preparedPositionMs)
        assertEquals(1, engine.prepareCount)
        assertEquals(1, controller.ownedPlayerCount)
        assertFalse(engine.released)
    }

    @Test
    fun `relative API playback fixture reaches Media3 as an absolute media item URL`() = runTest {
        val engine = FakeCatchupEngine()
        val controller = CatchupPlayerController(
            channels = channels(),
            startChannelId = "c1",
            repository = DefaultCatchupRepository(
                ControllerFixtureSettings(),
                RelativePlaybackFixtureGateway(start),
            ),
            engineFactory = CatchupPlaybackEngineFactory { engine },
            scope = this,
        )

        advanceUntilIdle()

        assertEquals(
            "https://iptv.local/playback/get?channel=c1&start=2026-08-24T00%3A00%3A00Z",
            engine.preparedMediaItemUrl,
        )
        controller.release()
    }

    @Test
    fun `play pause and thirty second seek fetches a fresh manifest`() = runTest {
        val repository = FakeCatchupRepository(start)
        val engine = FakeCatchupEngine()
        val controller = controller(repository, engine)
        advanceUntilIdle()
        engine.listener.onReady()

        controller.togglePlayPause()
        assertEquals(1, engine.pauseCount)
        controller.togglePlayPause()
        assertEquals(1, engine.playCount)
        controller.seekBySeconds(30)
        advanceUntilIdle()

        assertEquals(listOf(start, start.plusSeconds(30)), repository.manifestRequests)
        assertEquals("https://iptv.local/c1/second.mp4", engine.preparedUrl)
        assertEquals(0L, engine.preparedPositionMs)

        controller.retry()
        advanceUntilIdle()
        assertEquals(start.plusSeconds(30), repository.manifestRequests.last())
    }

    @Test
    fun `block end advances then surfaces recording gap and latest`() = runTest {
        val repository = FakeCatchupRepository(start)
        val engine = FakeCatchupEngine()
        val controller = controller(repository, engine)
        advanceUntilIdle()

        engine.listener.onEnded()
        assertEquals("https://iptv.local/c1/second.mp4", engine.preparedUrl)
        engine.listener.onEnded()
        assertEquals(CatchupPlaybackStatus.GAP, controller.state.value.status)
        assertEquals(1, engine.pauseCount)
        assertEquals(start.plusSeconds(90), controller.state.value.nextAvailableStart)

        controller.selectTime(start.plusSeconds(90))
        advanceUntilIdle()
        engine.listener.onEnded()
        assertEquals(CatchupPlaybackStatus.LATEST, controller.state.value.status)
        assertEquals(2, engine.pauseCount)
        assertEquals(start.plusSeconds(120), controller.state.value.playbackTime)
    }

    @Test
    fun `seek into a gap pauses immediately and cannot resume stale media`() = runTest {
        val engine = FakeCatchupEngine()
        val controller = controller(FakeCatchupRepository(start), engine)
        advanceUntilIdle()

        controller.seekBySeconds(60)

        assertEquals(CatchupPlaybackStatus.GAP, controller.state.value.status)
        assertEquals(1, engine.pauseCount)
        assertFalse(engine.isPlaying)
        controller.togglePlayPause()
        assertEquals(1, engine.pauseCount)
        assertEquals(0, engine.playCount)
        assertEquals(CatchupPlaybackStatus.GAP, controller.state.value.status)
    }

    @Test
    fun `seek to latest pauses immediately and cannot resume stale media`() = runTest {
        val engine = FakeCatchupEngine()
        val controller = controller(FakeCatchupRepository(start), engine)
        advanceUntilIdle()
        controller.selectTime(start.plusSeconds(90))
        advanceUntilIdle()

        controller.seekBySeconds(30)

        assertEquals(CatchupPlaybackStatus.LATEST, controller.state.value.status)
        assertEquals(2, engine.pauseCount)
        assertFalse(engine.isPlaying)
        controller.togglePlayPause()
        assertEquals(2, engine.pauseCount)
        assertEquals(0, engine.playCount)
        assertEquals(CatchupPlaybackStatus.LATEST, controller.state.value.status)
    }

    @Test
    fun `channel switch stops recorded media and ignores stale callbacks while the replacement loads`() = runTest {
        val repository = DelayedCatchupRepository(start)
        val engine = FakeCatchupEngine()
        val controller = controller(repository, engine)
        advanceUntilIdle()
        repository.delay("c2")
        val pausesBefore = engine.pauseCount

        controller.selectChannel("c2")
        runCurrent()

        assertEquals(pausesBefore + 1, engine.pauseCount)
        assertFalse(engine.isPlaying)
        assertEquals(CatchupPlaybackStatus.LOADING, controller.state.value.status)
        engine.listener.onReady()
        assertEquals(CatchupPlaybackStatus.LOADING, controller.state.value.status)
        assertFalse(engine.isPlaying)

        repository.complete("c2")
        advanceUntilIdle()
        controller.release()
    }

    @Test
    fun `absolute seek stops recorded media and ignores stale callbacks while its manifest loads`() = runTest {
        val repository = TerminalRaceRepository(start)
        val engine = FakeCatchupEngine()
        val controller = controller(repository, engine)
        advanceUntilIdle()
        repository.delay(start.plusSeconds(30))
        val pausesBefore = engine.pauseCount

        controller.seekBySeconds(30)
        runCurrent()

        assertTrue(repository.isPending(start.plusSeconds(30)))
        assertEquals(pausesBefore + 1, engine.pauseCount)
        assertFalse(engine.isPlaying)
        engine.listener.onEnded()
        engine.listener.onError("stale playback error")
        engine.listener.onReady()
        assertEquals(CatchupPlaybackStatus.LOADING, controller.state.value.status)
        assertFalse(engine.isPlaying)

        repository.complete(start.plusSeconds(30))
        advanceUntilIdle()
        controller.release()
    }

    @Test
    fun `failed retry stays paused and ignores stale callbacks until a replacement is prepared`() = runTest {
        val repository = FailingCatchupRepository(start)
        val engine = FakeCatchupEngine()
        val controller = controller(repository, engine)
        advanceUntilIdle()
        repository.failNextManifest = true

        controller.retry()
        advanceUntilIdle()

        assertEquals(CatchupPlaybackStatus.ERROR, controller.state.value.status)
        assertFalse(engine.isPlaying)
        engine.listener.onReady()
        assertEquals(CatchupPlaybackStatus.ERROR, controller.state.value.status)
        assertFalse(engine.isPlaying)
        controller.release()
    }

    @Test
    fun `switching channel preserves absolute time when it remains recorded`() = runTest {
        val repository = FakeCatchupRepository(start)
        val engine = FakeCatchupEngine()
        val controller = controller(repository, engine)
        advanceUntilIdle()

        controller.seekBySeconds(30)
        advanceUntilIdle()
        controller.selectChannel("c2")
        advanceUntilIdle()

        assertEquals("c2", controller.state.value.channel.id)
        assertEquals(start.plusSeconds(30), repository.manifestRequests.last())
        assertEquals("https://iptv.local/c2/second.mp4", engine.preparedUrl)
    }

    @Test
    fun `channel up and down wrap while preserving the current absolute selection`() = runTest {
        val repository = FakeCatchupRepository(start)
        val engine = FakeCatchupEngine()
        val controller = controller(repository, engine)
        advanceUntilIdle()
        controller.seekBySeconds(30)
        advanceUntilIdle()

        controller.channelDown()
        advanceUntilIdle()
        assertEquals("c2", controller.state.value.channel.id)
        assertEquals(start.plusSeconds(30), repository.manifestRequests.last())

        controller.channelUp()
        advanceUntilIdle()
        assertEquals("c1", controller.state.value.channel.id)
        assertEquals(start.plusSeconds(30), repository.manifestRequests.last())
    }

    @Test
    fun `display clock advances only while recorded playback is active`() = runTest {
        val engine = FakeCatchupEngine()
        val controller = controller(FakeCatchupRepository(start), engine)
        advanceUntilIdle()
        engine.listener.onReady()
        engine.positionMs = 5_000L

        controller.refreshPlaybackClock()
        assertEquals(start.plusSeconds(5), controller.displayTime.value)

        controller.togglePlayPause()
        engine.positionMs = 9_000L
        controller.refreshPlaybackClock()
        assertEquals(start.plusSeconds(5), controller.displayTime.value)

        controller.release()
        assertEquals(start.plusSeconds(5), controller.displayTime.value)
    }

    @Test
    fun `superseded async result cannot replace newer channel and release clears ownership`() = runTest {
        val repository = DelayedCatchupRepository(start)
        val engine = FakeCatchupEngine()
        val controller = CatchupPlayerController(
            channels = channels(),
            startChannelId = "c1",
            repository = repository,
            engineFactory = CatchupPlaybackEngineFactory { engine },
            scope = this,
        )
        advanceUntilIdle()
        controller.selectChannel("c2")
        repository.complete("c2")
        advanceUntilIdle()
        repository.complete("c1")
        advanceUntilIdle()

        assertEquals("c2", controller.state.value.channel.id)
        assertEquals("https://iptv.local/c2/first.mp4", engine.preparedUrl)
        controller.release()
        assertTrue(engine.released)
        assertNull(controller.activePlayer.value)
        assertEquals(0, controller.ownedPlayerCount)
    }

    private fun TestScope.controller(repository: CatchupRepository, engine: FakeCatchupEngine) = CatchupPlayerController(
        channels = channels(),
        startChannelId = "c1",
        repository = repository,
        engineFactory = CatchupPlaybackEngineFactory { engine },
        scope = this,
    )

    private fun channels() = listOf(channel("c1", 1), channel("c2", 2))

    private fun channel(id: String, number: Int) = Channel(
        id = id,
        number = number,
        name = "频道 $number",
        slug = id,
        sortOrder = number,
        rtspUrl = "rtsp://iptv.local/$id",
    )
}

private class FakeCatchupEngine : CatchupPlaybackEngine {
    override var listener: CatchupPlaybackEngine.Listener = CatchupPlaybackEngine.Listener.NONE
    override val player = null
    override var positionMs = 0L
    override var isPlaying = true
    var preparedUrl: String? = null
    var preparedMediaItemUrl: String? = null
    var preparedPositionMs: Long? = null
    var prepareCount = 0
    var playCount = 0
    var pauseCount = 0
    var released = false

    override fun prepare(url: String, startPositionMs: Long) {
        preparedUrl = url
        preparedMediaItemUrl = androidx.media3.common.MediaItem.fromUri(url).requestMetadata.mediaUri?.toString() ?: url
        preparedPositionMs = startPositionMs
        prepareCount += 1
        isPlaying = true
    }

    override fun play() { isPlaying = true; playCount += 1 }
    override fun pause() { isPlaying = false; pauseCount += 1 }
    override fun retry() = Unit
    override fun release() { released = true }
}

private open class FakeCatchupRepository(private val start: Instant) : CatchupRepository {
    val manifestRequests = mutableListOf<Instant>()

    override suspend fun fetchRanges(channelId: String): CatchupRanges = ranges(channelId)

    override suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest {
        manifestRequests += start
        return manifest(channelId, start)
    }

    protected fun ranges(channelId: String): CatchupRanges {
        val window = CatchupRange(this.start, this.start.plusSeconds(120))
        val playable = listOf(
            CatchupRange(this.start, this.start.plusSeconds(60)),
            CatchupRange(this.start.plusSeconds(90), this.start.plusSeconds(120)),
        )
        return CatchupRanges(
            channelId = channelId,
            window = window,
            earliest = playable.first().start,
            latest = playable.last().end,
            ranges = playable,
            gaps = listOf(CatchupRange(this.start.plusSeconds(60), this.start.plusSeconds(90))),
            status = CatchupAvailability.AVAILABLE,
        )
    }

    protected fun manifest(channelId: String, requested: Instant): CatchupManifest {
        val base = when {
            requested < start.plusSeconds(30) -> start
            requested < start.plusSeconds(60) -> start.plusSeconds(30)
            else -> start.plusSeconds(90)
        }
        val duration = 30.0
        val blocks = if (base == start) {
            listOf(
                CatchupBlock(start, duration, "https://iptv.local/$channelId/first.mp4"),
                CatchupBlock(start.plusSeconds(30), duration, "https://iptv.local/$channelId/second.mp4"),
            )
        } else {
            listOf(CatchupBlock(base, duration, "https://iptv.local/$channelId/second.mp4"))
        }
        return CatchupManifest(
            requestedStart = requested,
            actualStart = base,
            latest = start.plusSeconds(120),
            blocks = blocks,
            nextAvailableStart = if (base < start.plusSeconds(60)) start.plusSeconds(90) else null,
        )
    }
}

private class DelayedCatchupRepository(start: Instant) : FakeCatchupRepository(start) {
    private val delayed = mutableSetOf<String>()
    private val replies = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<Unit>>()

    override suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest {
        if (channelId in delayed) {
            withContext(NonCancellable) { replies.getOrPut(channelId) { kotlinx.coroutines.CompletableDeferred() }.await() }
        }
        return manifest(channelId, start)
    }

    fun delay(channelId: String) {
        delayed += channelId
    }

    fun complete(channelId: String) {
        replies.getOrPut(channelId) { kotlinx.coroutines.CompletableDeferred() }.complete(Unit)
    }
}

private class FailingCatchupRepository(start: Instant) : FakeCatchupRepository(start) {
    var failNextManifest = false

    override suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest {
        if (failNextManifest) {
            failNextManifest = false
            error("manifest unavailable")
        }
        return super.fetchManifest(channelId, start)
    }
}

private class ControllerFixtureSettings : TerminalSettings {
    override val serverUrl = MutableStateFlow<String?>("https://iptv.local")
    override val credentials = MutableStateFlow<TerminalCredentials?>(TerminalCredentials("device-1", "token-1"))
}

private class RelativePlaybackFixtureGateway(private val start: Instant) : CatchupGateway {
    override suspend fun fetchCatchupRanges(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
    ): CatchupRanges = CatchupRanges(
        channelId = channelId,
        window = CatchupRange(start, start.plusSeconds(60)),
        earliest = start,
        latest = start.plusSeconds(60),
        ranges = listOf(CatchupRange(start, start.plusSeconds(60))),
        gaps = emptyList(),
        status = CatchupAvailability.AVAILABLE,
    )

    override suspend fun fetchCatchupManifest(
        serverUrl: String,
        credentials: TerminalCredentials,
        channelId: String,
        start: Instant,
    ): CatchupManifest = catchupFixtureJson
        .decodeFromString<com.example.iptv.data.CatchupManifestPayload>(
            """{"requested_start":"2026-08-24T00:00:00Z","actual_start":"2026-08-24T00:00:00Z","latest":"2026-08-24T00:01:00Z","blocks":[{"start":"2026-08-24T00:00:00Z","duration_seconds":60.0,"url":"/playback/get?channel=c1&start=2026-08-24T00%3A00%3A00Z"}],"next_available_start":null}""",
        )
        .toDomain()
}

private val catchupFixtureJson = Json { ignoreUnknownKeys = true }

private class TerminalRaceRepository(start: Instant) : FakeCatchupRepository(start) {
    private val delayed = mutableSetOf<Instant>()
    private val replies = mutableMapOf<Instant, kotlinx.coroutines.CompletableDeferred<Unit>>()

    override suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest {
        if (start in delayed) {
            withContext(NonCancellable) { replies.getOrPut(start) { kotlinx.coroutines.CompletableDeferred() }.await() }
        }
        return manifest(channelId, start)
    }

    fun delay(time: Instant) {
        delayed += time
    }

    fun isPending(time: Instant): Boolean = replies[time]?.isCompleted == false

    fun complete(time: Instant) {
        replies.getOrPut(time) { kotlinx.coroutines.CompletableDeferred() }.complete(Unit)
    }
}
