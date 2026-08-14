package com.example.iptv

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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

    private fun setHomeContent(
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
                            name = "轻语测试酒店",
                            welcomeMessage = "draft message",
                            description = description,
                            phone = "13812341234",
                            address = "南阳市卧龙区演示路 1 号",
                        ),
                    ),
                    credentials = null,
                    weatherState = MutableStateFlow(
                        WeatherState.Ready("南阳", "多云", 9.6, null, false),
                    ),
                    clock = { LocalTime.of(11, 25) },
                    onLive = onLive,
                    onAnnouncements = onAnnouncements,
                )
            }
        }
    }
}
