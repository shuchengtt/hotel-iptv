package com.example.iptv

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.pressBack
import androidx.tv.material3.MaterialTheme
import com.example.iptv.domain.HotelContent
import com.example.iptv.domain.PublishedConfig
import com.example.iptv.ui.WelcomeScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class FocusTraversalTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun welcomeCanBeTraversedUsingOnlyDpad() {
        compose.setContent {
            MaterialTheme {
                WelcomeScreen(
                    config = PublishedConfig(
                        version = 1,
                        etag = "v1",
                        serverTime = "2026-08-13T00:00:00Z",
                        hotel = HotelContent("演示酒店", "欢迎入住", "", "", ""),
                    ),
                    credentials = null,
                    onLive = {},
                    onAnnouncements = {},
                )
            }
        }
        compose.onNodeWithText("酒店介绍").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("酒店介绍").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("电视直播").assertIsFocused()
        compose.onNodeWithText("电视直播").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("电影播放").assertIsFocused()
        compose.onNodeWithText("电影播放").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("公告信息").assertIsFocused()
        compose.onNodeWithText("公告信息").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("电影播放").assertIsFocused()
        compose.onNodeWithText("电影播放").performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithText("功能正在开发中").assertIsDisplayed()
        compose.onNodeWithText("确定").assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.waitUntil(timeoutMillis = 2_000) {
            compose.onAllNodesWithText("功能正在开发中").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("功能正在开发中").assertDoesNotExist()

        compose.onNodeWithText("电影播放").assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithText("确定").assertIsFocused()
        pressBack()
        compose.waitUntil(timeoutMillis = 2_000) {
            compose.onAllNodesWithText("功能正在开发中").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("功能正在开发中").assertDoesNotExist()
    }
}
