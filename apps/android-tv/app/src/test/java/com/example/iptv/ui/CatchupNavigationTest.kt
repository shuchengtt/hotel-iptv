package com.example.iptv.ui

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchupNavigationTest {
    @Test
    fun `live action layer exposes channel catchup and home routes`() {
        assertEquals(listOf("频道列表", "回看", "返回首页"), liveActionLabels)
        assertEquals("catchup/channel-1", Routes.catchup("channel-1"))
        assertTrue(Routes.CATCHUP in Routes.all)
    }

    @Test
    fun `opening catchup releases live player before navigation`() {
        val events = mutableListOf<String>()

        releaseLiveThenOpenCatchup({ events += "release" }, { events += "navigate" })

        assertEquals(listOf("release", "navigate"), events)
    }

    @Test
    fun `picker keeps deterministic focus and skips disabled minutes`() {
        val start = Instant.parse("2026-08-24T00:00:00Z")
        val minutes = listOf(start, start.plusSeconds(60), start.plusSeconds(120))

        assertEquals(1, initialCatchupMinuteFocus(minutes, setOf(start.plusSeconds(60))))
        assertEquals(2, nextEnabledCatchupMinute(1, 1, minutes, setOf(start.plusSeconds(60), start.plusSeconds(120))))
        assertEquals(0, nextEnabledCatchupMinute(1, -1, minutes, setOf(start, start.plusSeconds(60))))
        assertFalse(catchupMinuteEnabled(start, setOf(start.plusSeconds(60))))
        assertEquals(-1, initialCatchupMinuteFocus(minutes, emptySet()))
    }

    @Test
    fun `catchup controls use stable dimensions at television resolutions`() {
        assertTrue(catchupControlLayoutFits(1280, 720))
        assertTrue(catchupControlLayoutFits(1920, 1080))
        assertFalse(catchupControlLayoutFits(960, 540))
    }
}
