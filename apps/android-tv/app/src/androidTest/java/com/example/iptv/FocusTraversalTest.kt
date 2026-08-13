package com.example.iptv

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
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
                    onHotel = {},
                    onAnnouncements = {},
                    onRefresh = {},
                )
            }
        }
        compose.onNodeWithText("电视直播").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText("电视直播").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("酒店介绍").assertIsFocused()
        compose.onNodeWithText("酒店介绍").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("酒店公告").assertIsFocused()
        compose.onNodeWithText("酒店公告").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("刷新配置").assertIsFocused()
    }
}
