package com.example.iptv

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.material3.MaterialTheme
import com.example.iptv.data.WeatherState
import com.example.iptv.domain.HotelContent
import com.example.iptv.domain.PublishedConfig
import com.example.iptv.ui.WelcomeScreen
import java.time.LocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class HomeScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun homeShowsApprovedContentAndLimitsDescriptionToThreeLines() {
        setHomeContent()

        compose.onNodeWithText("酒店介绍").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("电视直播").assertIsDisplayed()
        compose.onNodeWithText("电影播放").assertIsDisplayed()
        compose.onNodeWithText("公告信息").assertIsDisplayed()
        compose.onNodeWithText("欢迎入住").assertIsDisplayed()
        compose.onNodeWithText("南阳 | 多云 10\u2103 | 11:25").assertIsDisplayed()

        var descriptionLineCount = 0
        compose.onNodeWithTag("home-description").performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { getTextLayoutResult ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            getTextLayoutResult(results)
            descriptionLineCount = results.single().lineCount
        }
        compose.runOnIdle { assertEquals(3, descriptionLineCount) }
    }

    @Test
    fun everyHomeTileSupportsPointerClickActions() {
        var liveOpened = false
        var announcementsOpened = false
        setHomeContent(
            onLive = { liveOpened = true },
            onAnnouncements = { announcementsOpened = true },
        )

        compose.onNodeWithTag("home-tile-hotel").performClick()
        compose.onNodeWithText("酒店介绍").assertIsDisplayed()

        compose.onNodeWithTag("home-tile-live").performClick()
        compose.runOnIdle { assertTrue(liveOpened) }

        compose.onNodeWithTag("home-tile-movie").performClick()
        compose.onNodeWithText("功能正在开发中").assertIsDisplayed()
        compose.onNodeWithText("确定").assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitUntil(timeoutMillis = 2_000) {
            compose.onAllNodesWithText("功能正在开发中").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("功能正在开发中").assertDoesNotExist()

        compose.onNodeWithTag("home-tile-announcements").performClick()
        compose.runOnIdle { assertTrue(announcementsOpened) }
    }

    @Test
    fun longTopBarContentStaysSingleLineInsideTheScreenWithoutOverlap() {
        val hotelName = "南阳国际会议中心酒店贵宾楼".repeat(8)
        val city = "南阳市卧龙区".repeat(4)
        val condition = "多云转晴局部阵雨".repeat(4)
        val status = "$city | $condition 10\u2103 | 11:25"
        setHomeContent(
            hotelName = hotelName,
            weatherState = WeatherState.Ready(city, condition, 9.6, null, false),
        )

        val hotelNode = compose.onNodeWithTag("home-hotel-name").assertIsDisplayed()
        val statusNode = compose.onNodeWithTag("home-weather-status").assertIsDisplayed()
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val hotelBounds = hotelNode.fetchSemanticsNode().boundsInRoot
        val statusBounds = statusNode.fetchSemanticsNode().boundsInRoot

        assertEquals(
            hotelName,
            hotelNode.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text]
                .single().text,
        )
        assertEquals(
            status,
            statusNode.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text]
                .single().text,
        )
        assertEquals(1, taggedTextLineCount("home-hotel-name"))
        assertEquals(1, taggedTextLineCount("home-weather-status"))
        assertTrue("酒店名称与天气状态发生重叠", hotelBounds.right <= statusBounds.left)
        assertTrue("酒店名称超出屏幕左侧", hotelBounds.left >= rootBounds.left)
        assertTrue("天气状态超出屏幕右侧", statusBounds.right <= rootBounds.right)
    }

    @Test
    fun longContactContentStaysInsideWelcomePanelAboveBottomTilesAt1280x720() {
        val address = "地".repeat(500)
        val phone = "1".repeat(64)
        setHomeContent(address = address, phone = phone)

        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val panelBounds = compose.onNodeWithTag("home-welcome-panel")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val addressBounds = compose.onNodeWithTag("home-address")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val phoneBounds = compose.onNodeWithTag("home-phone")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val tileRowBounds = compose.onNodeWithTag("home-tile-row")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot

        assertEquals(1280f, rootBounds.width, 0.5f)
        assertEquals(720f, rootBounds.height, 0.5f)
        assertEquals(2, taggedTextLineCount("home-address"))
        assertEquals(1, taggedTextLineCount("home-phone"))
        assertBoundsInside("地址", addressBounds, panelBounds)
        assertBoundsInside("电话", phoneBounds, panelBounds)
        assertBoundsInside("欢迎面板", panelBounds, rootBounds)
        assertTrue("欢迎面板与底部入口重叠", panelBounds.bottom <= tileRowBounds.top)
        assertTrue("地址与底部入口重叠", addressBounds.bottom <= tileRowBounds.top)
        assertTrue("电话与底部入口重叠", phoneBounds.bottom <= tileRowBounds.top)
    }

    private fun setHomeContent(
        hotelName: String = "轻语测试酒店",
        address: String = "南阳市卧龙区演示路 1 号",
        phone: String = "13812341234",
        weatherState: WeatherState = WeatherState.Ready("南阳", "多云", 9.6, null, false),
        onLive: () -> Unit = {},
        onAnnouncements: () -> Unit = {},
    ) {
        val description = "酒店坐落于城市中心，提供舒适客房、餐饮、会议和礼宾服务。".repeat(8)
        compose.setContent {
            MaterialTheme {
                WelcomeScreen(
                    config = PublishedConfig(
                        version = 1,
                        etag = "v1",
                        serverTime = "2026-08-14T03:25:00Z",
                        hotel = HotelContent(
                            name = hotelName,
                            welcomeMessage = "draft message",
                            description = description,
                            phone = phone,
                            address = address,
                        ),
                    ),
                    credentials = null,
                    weatherState = MutableStateFlow(weatherState),
                    clock = { LocalTime.of(11, 25) },
                    onLive = onLive,
                    onAnnouncements = onAnnouncements,
                )
            }
        }
    }

    private fun taggedTextLineCount(tag: String): Int {
        var lineCount = 0
        compose.onNodeWithTag(tag).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { getTextLayoutResult ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            getTextLayoutResult(results)
            lineCount = results.single().lineCount
        }
        return lineCount
    }

    private fun assertBoundsInside(label: String, child: Rect, parent: Rect) {
        assertTrue("$label 超出左边界", child.left >= parent.left)
        assertTrue("$label 超出上边界", child.top >= parent.top)
        assertTrue("$label 超出右边界", child.right <= parent.right)
        assertTrue("$label 超出下边界", child.bottom <= parent.bottom)
    }
}
