package com.example.iptv

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.material3.MaterialTheme
import com.example.iptv.domain.Announcement
import com.example.iptv.ui.AnnouncementDetailScreen
import com.example.iptv.ui.AnnouncementListScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.runtime.mutableStateOf

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class ContentNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun announcementListOpensDetailAndBackReturnsToList() {
        val item = Announcement(
            id = "notice-1",
            title = "早餐时间调整",
            summary = "早餐厅临时调整",
            content = "早餐供应时间调整为七点至十点。",
            startsAt = "2026-08-13T00:00:00Z",
            endsAt = "2026-08-14T00:00:00Z",
            sortOrder = 1,
        )
        var opened: String? = null
        var returned = false
        val showDetail = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                if (showDetail.value) {
                    AnnouncementDetailScreen(
                        item,
                        onBack = {
                            returned = true
                            showDetail.value = false
                        },
                    )
                } else {
                    AnnouncementListScreen(
                        listOf(item),
                        onOpen = {
                            opened = it
                            showDetail.value = true
                        },
                        onBack = {},
                    )
                }
            }
        }
        compose.onNodeWithText("返回").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText("早餐时间调整").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals("notice-1", opened) }
        compose.onNodeWithText("早餐供应时间调整为七点至十点。").assertIsDisplayed()
        compose.onNodeWithText("返回公告列表").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals(true, returned) }
    }
}
