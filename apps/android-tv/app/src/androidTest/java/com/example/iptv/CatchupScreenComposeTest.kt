package com.example.iptv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.platform.testTag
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
                TargetViewport(1280, 720) {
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
        compose.onNodeWithText("今天").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("08 时").assertIsFocused()
        compose.onNodeWithText("08 时").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("00 分").assertIsFocused()
        compose.onNodeWithText("00 分").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("02 分").assertIsFocused()
        compose.runOnIdle { engine.listener.onEnded(); engine.listener.onEnded() }
        compose.onNodeWithText("跳到下一可用时间").assertIsDisplayed()
    }

    @Test
    fun catchupVideoSurfaceDpadSwitchesChannelAndBackReturnsLiveAt1080p() {
        val engine = ComposeCatchupEngine()
        var returned = 0
        compose.setContent {
            MaterialTheme {
                TargetViewport(1920, 1080) {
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

        compose.onNodeWithTag("catchup-video-surface").performClick()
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

    @Test
    fun catchupLongLabelsAndControlsStayInside720pViewport() {
        assertLongLabelLayout(1280, 720)
    }

    @Test
    fun catchupLongLabelsAndControlsStayInside1080pViewport() {
        assertLongLabelLayout(1920, 1080)
    }

    private fun assertLongLabelLayout(widthPx: Int, heightPx: Int) {
        val channel = channel("c1", 1).copy(name = "超长频道名称".repeat(24))
        compose.setContent {
            MaterialTheme {
                TargetViewport(widthPx, heightPx) {
                    CatchupScreen(
                        channels = listOf(channel),
                        startChannelId = channel.id,
                        repository = ComposeCatchupRepository(),
                        onBackToLive = {},
                        engineFactory = CatchupPlaybackEngineFactory { ComposeCatchupEngine() },
                    )
                }
            }
        }

        val rootBounds = compose.onNodeWithTag("catchup-root").fetchSemanticsNode().boundsInRoot
        val titleBounds = compose.onNodeWithTag("catchup-channel-title").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val timeBounds = compose.onNodeWithTag("catchup-playback-time").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val controlsBounds = compose.onNodeWithTag("catchup-controls").assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        org.junit.Assert.assertEquals(widthPx.toFloat(), rootBounds.width, 0.5f)
        org.junit.Assert.assertEquals(heightPx.toFloat(), rootBounds.height, 0.5f)
        assertBoundsInside("频道名称", titleBounds, rootBounds)
        assertBoundsInside("回看时间", timeBounds, rootBounds)
        assertBoundsInside("回看控件", controlsBounds, rootBounds)
        org.junit.Assert.assertTrue("顶部文字与控件重叠", timeBounds.bottom <= controlsBounds.top)
        org.junit.Assert.assertTrue("长频道标签超过两行", textLineCount("catchup-channel-title") <= 2)
        org.junit.Assert.assertEquals(1, textLineCount("catchup-playback-time"))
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

    private fun textLineCount(tag: String): Int {
        var lineCount = 0
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { getTextLayoutResult ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            getTextLayoutResult(results)
            lineCount = results.single().lineCount
        }
        return lineCount
    }

    private fun assertBoundsInside(label: String, child: Rect, parent: Rect) {
        org.junit.Assert.assertTrue("$label 超出左边界", child.left >= parent.left)
        org.junit.Assert.assertTrue("$label 超出上边界", child.top >= parent.top)
        org.junit.Assert.assertTrue("$label 超出右边界", child.right <= parent.right)
        org.junit.Assert.assertTrue("$label 超出下边界", child.bottom <= parent.bottom)
    }
}

@Composable
private fun TargetViewport(widthPx: Int, heightPx: Int, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    Box(
        Modifier
            .requiredSize(with(density) { widthPx.toDp() }, with(density) { heightPx.toDp() })
            .testTag("catchup-root"),
    ) {
        content()
    }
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
    private val second = CatchupRange(start.plusSeconds(120), start.plusSeconds(180))

    override suspend fun fetchRanges(channelId: String) = CatchupRanges(
        channelId = channelId,
        window = CatchupRange(start, start.plusSeconds(180)),
        earliest = first.start,
        latest = second.end,
        ranges = listOf(first, second),
        gaps = listOf(CatchupRange(first.end, second.start)),
        status = CatchupAvailability.AVAILABLE,
    )

    override suspend fun fetchManifest(channelId: String, start: Instant): CatchupManifest {
        val base = if (start < this.start.plusSeconds(60)) this.start else this.start.plusSeconds(120)
        val blocks = if (base == this.start) listOf(
            CatchupBlock(base, 30.0, "https://iptv.local/$channelId/first.mp4"),
            CatchupBlock(base.plusSeconds(30), 30.0, "https://iptv.local/$channelId/second.mp4"),
        ) else listOf(CatchupBlock(base, 30.0, "https://iptv.local/$channelId/last.mp4"))
        return CatchupManifest(
            requestedStart = start,
            actualStart = base,
            latest = this.start.plusSeconds(180),
            blocks = blocks,
            nextAvailableStart = if (base == this.start) this.start.plusSeconds(120) else null,
        )
    }
}
