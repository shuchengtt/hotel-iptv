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
    fun `live actions keep deterministic focus and cycle without channel navigation`() {
        assertEquals(0, initialLiveActionFocus())
        assertEquals(1, nextLiveActionFocus(0, 1, liveActionLabels.size))
        assertEquals(2, nextLiveActionFocus(0, -1, liveActionLabels.size))
        assertEquals(0, nextLiveActionFocus(2, 1, liveActionLabels.size))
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
    fun `picker vertical navigation orders date hour and minute`() {
        assertEquals(CatchupSelector.HOUR, nextCatchupSelector(CatchupSelector.DATE, 1))
        assertEquals(CatchupSelector.MINUTE, nextCatchupSelector(CatchupSelector.HOUR, 1))
        assertEquals(CatchupSelector.HOUR, nextCatchupSelector(CatchupSelector.MINUTE, -1))
        assertEquals(CatchupSelector.DATE, nextCatchupSelector(CatchupSelector.HOUR, -1))
    }

    @Test
    fun `catchup controls use stable dimensions at television resolutions`() {
        assertTrue(catchupControlLayoutFits(1280, 720))
        assertTrue(catchupControlLayoutFits(1920, 1080))
        assertFalse(catchupControlLayoutFits(960, 540))
    }

    @Test
    fun `catchup selector labels Shanghai days and keeps unavailable minutes disabled`() {
        val today = Instant.parse("2026-08-24T00:30:00Z")
        val yesterday = Instant.parse("2026-08-23T15:30:00Z")
        val available = setOf(today.truncatedTo(java.time.temporal.ChronoUnit.MINUTES))
        val options = catchupMinuteOptions(today, available)

        assertEquals("今天", catchupDateLabel(today, today))
        assertEquals("昨天", catchupDateLabel(yesterday, today))
        assertTrue(options.first { it.time == today.truncatedTo(java.time.temporal.ChronoUnit.MINUTES) }.enabled)
        assertFalse(options.first { it.time == today.truncatedTo(java.time.temporal.ChronoUnit.MINUTES).plusSeconds(60) }.enabled)
    }
}
