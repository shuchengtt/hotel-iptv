package com.example.iptv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.material3.MaterialTheme
import com.example.iptv.data.CatchupAvailability
import com.example.iptv.data.CatchupBlock
import com.example.iptv.data.CatchupManifest
import com.example.iptv.data.CatchupRange
import com.example.iptv.data.CatchupRanges
import com.example.iptv.data.CatchupRepository
import com.example.iptv.domain.Channel
import com.example.iptv.player.CatchupPlaybackEngine
import com.example.iptv.player.CatchupPlaybackEngineFactory
import com.example.iptv.ui.CatchupScreen
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class CatchupScreenComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun catchupRendersDisabledMinutesAndGapJumpAt720p() {
        val engine = ComposeCatchupEngine()
        compose.setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(1280.dp, 720.dp)) {
                    CatchupScreen(
                        channels = channels(),
                        startChannelId = "c1",
                        repository = ComposeCatchupRepository(),
                        onBackToLive = {},
                        engineFactory = CatchupPlaybackEngineFactory { engine },
                    )
                }
            }
        }

        compose.onNodeWithText("今天").assertIsDisplayed()
        compose.onNodeWithText("今天").assertIsFocused()
        compose.onNodeWithText("01 分").assertIsNotEnabled()
        compose.runOnIdle { engine.listener.onEnded(); engine.listener.onEnded() }
        compose.onNodeWithText("跳到下一可用时间").assertIsDisplayed()
    }

    @Test
    fun catchupDpadSwitchesChannelAndBackReturnsLiveAt1080p() {
        val engine = ComposeCatchupEngine()
        var returned = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.requiredSize(1920.dp, 1080.dp)) {
                    CatchupScreen(
                        channels = channels(),
                        startChannelId = "c1",
                        repository = ComposeCatchupRepository(),
                        onBackToLive = { returned += 1 },
                        engineFactory = CatchupPlaybackEngineFactory { engine },
                    )
                }
            }
        }

        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("回看 · 2  频道 2").assertIsDisplayed()
        compose.onRoot().performKeyInput { pressKey(Key.Back) }
        compose.runOnIdle { assert(returned == 1) }
    }

    @Test
    fun latestMessageReturnsToNewLiveRouteAfterDelay() {
        val engine = ComposeCatchupEngine()
        var returned = 0
        compose.setContent {
            MaterialTheme {
                CatchupScreen(
                    channels = channels(),
                    startChannelId = "c1",
                    repository = ComposeCatchupRepository(),
                    onBackToLive = { returned += 1 },
                    engineFactory = CatchupPlaybackEngineFactory { engine },
                )
            }
        }

        compose.runOnIdle { engine.listener.onEnded(); engine.listener.onEnded() }
        compose.onNodeWithText("跳到下一可用时间").performClick()
        compose.runOnIdle { engine.listener.onEnded() }
        compose.onNodeWithText("已到达最新可回看位置").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(2_100L)
        compose.runOnIdle { org.junit.Assert.assertEquals(1, returned) }
    }

    private fun channels() = listOf(channel("c1", 1), channel("c2", 2))

    private fun channel(id: String, number: Int) = Channel(
        id = id,
        number = number,
        name = "频道 $number",
        slug = id,
        sortOrder = number,
        rtspUrl = "rtsp://127.0.0.1/$id",
    )
}

private class ComposeCatchupEngine : CatchupPlaybackEngine {
    override var listener: CatchupPlaybackEngine.Listener = CatchupPlaybackEngine.Listener.NONE
    override val player = null
    override val positionMs = 0L
    override var isPlaying = true
    override fun prepare(url: String, startPositionMs: Long) = Unit
    override fun play() { isPlaying = true }
    override fun pause() { isPlaying = false }
    override fun retry() = Unit
    override fun release() = Unit
}

private class ComposeCatchupRepository : CatchupRepository {
    private val start = Instant.parse("2026-08-24T00:00:00Z")
    private val first = CatchupRange(start, start.plusSeconds(60))
    private val second = CatchupRange(start.plusSeconds(90), start.plusSeconds(120))

    override suspend fun fetchRanges(channelId: String) = CatchupRanges(
        channelId = channelId,
        window = CatchupRange(start, start.plusSeconds(120)),
        earliest = first.start,
        latest = second.end,
        ranges = listOf(first, second),
        gaps = listOf(CatchupRange(first.end, second.start)),
        status = CatchupAvailability.AVAILABLE,
    )

    override suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest {
        val base = if (start < this.start.plusSeconds(60)) this.start else this.start.plusSeconds(90)
        val blocks = if (base == this.start) listOf(
            CatchupBlock(base, 30.0, "https://iptv.local/$channelId/first.mp4"),
            CatchupBlock(base.plusSeconds(30), 30.0, "https://iptv.local/$channelId/second.mp4"),
        ) else listOf(CatchupBlock(base, 30.0, "https://iptv.local/$channelId/last.mp4"))
        return CatchupManifest(
            requestedStart = start,
            actualStart = base,
            latest = this.start.plusSeconds(120),
            blocks = blocks,
            nextAvailableStart = if (base == this.start) this.start.plusSeconds(90) else null,
        )
    }
}
