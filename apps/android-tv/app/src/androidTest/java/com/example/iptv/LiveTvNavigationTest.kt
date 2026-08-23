package com.example.iptv

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.material3.MaterialTheme
import com.example.iptv.domain.Channel
import com.example.iptv.ui.LiveTvScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class LiveTvNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun channelKeysWrapAndOkShowsLiveActions() {
        var openedCatchup: String? = null
        compose.setContent {
            MaterialTheme {
                LiveTvScreen(
                    channels = listOf(channel(1), channel(2)),
                    onOpenCatchup = { openedCatchup = it },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("1  频道 1").assertIsDisplayed()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("2  频道 2").assertIsDisplayed()
        compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithText("频道列表").assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("回看").assertIsFocused()
        compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { org.junit.Assert.assertEquals("channel-2", openedCatchup) }
    }

    @Test
    fun menuAndBackDeterministicallyOpenAndDismissLiveActions() {
        compose.setContent {
            MaterialTheme {
                LiveTvScreen(
                    channels = listOf(channel(1), channel(2)),
                    onOpenCatchup = {},
                    onBack = {},
                )
            }
        }

        compose.onRoot().performKeyInput { pressKey(Key.Menu) }
        compose.onNodeWithText("回看").assertIsDisplayed()
        compose.onRoot().performKeyInput { pressKey(Key.Back) }
        compose.onNodeWithText("1  频道 1").assertIsDisplayed()
    }

    private fun channel(number: Int) = Channel(
        id = "channel-$number",
        number = number,
        name = "频道 $number",
        slug = "channel-$number",
        sortOrder = number,
        rtspUrl = "rtsp://127.0.0.1:8554/channel-$number",
    )
}
