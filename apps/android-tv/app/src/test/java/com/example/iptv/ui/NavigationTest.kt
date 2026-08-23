package com.example.iptv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTest {
    @Test
    fun `all television routes are stable and welcome follows registration`() {
        assertEquals(
            setOf(
                "setup",
                "welcome",
                "live",
                "catchup/{channelId}",
                "hotel",
                "announcements",
                "announcements/{announcementId}",
                "vod",
                "vod/{titleId}",
                "vod/{titleId}/{episodeId}/play",
            ),
            Routes.all,
        )
        assertEquals(Routes.WELCOME, Routes.POST_REGISTRATION_START)
        assertEquals("announcements/notice-1", Routes.announcementDetail("notice-1"))
        assertTrue(Routes.SETUP !in listOf(Routes.POST_REGISTRATION_START))
    }
}
