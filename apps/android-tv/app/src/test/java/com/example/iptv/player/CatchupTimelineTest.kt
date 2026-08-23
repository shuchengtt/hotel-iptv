package com.example.iptv.player

import com.example.iptv.data.CatchupBlock
import com.example.iptv.data.CatchupAvailability
import com.example.iptv.data.CatchupRange
import com.example.iptv.data.CatchupRanges
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchupTimelineTest {
    private val ten = Instant.parse("2026-08-24T02:00:00Z")

    @Test
    fun `availability window is the twelve hours ending at the supplied absolute time`() {
        val bounds = CatchupTimeline.twelveHourBounds(ten)

        assertEquals(ten.minus(Duration.ofHours(12)), bounds.start)
        assertEquals(ten, bounds.end)
    }

    @Test
    fun `day labels use Asia Shanghai rather than UTC`() {
        val today = Instant.parse("2026-08-24T00:30:00Z")

        assertEquals("今天", CatchupTimeline.dayLabel(today, today))
        assertEquals("昨天", CatchupTimeline.dayLabel(Instant.parse("2026-08-23T15:30:00Z"), today))
    }

    @Test
    fun `missing minutes are disabled and initial minute is the latest valid minute`() {
        val ranges = listOf(range("2026-08-24T00:00:10Z", "2026-08-24T00:02:10Z"))

        assertFalse(CatchupTimeline.isMinuteAvailable(Instant.parse("2026-08-24T00:00:00Z"), ranges))
        assertTrue(CatchupTimeline.isMinuteAvailable(Instant.parse("2026-08-24T00:01:00Z"), ranges))
        assertEquals(Instant.parse("2026-08-24T00:02:00Z"), CatchupTimeline.initialMinute(ranges))
    }

    @Test
    fun `availability window rejects expired and future selectable minutes`() {
        val window = range("2026-08-24T00:00:00Z", "2026-08-24T00:10:00Z")
        val availability = CatchupRanges(
            channelId = "channel-1",
            window = window,
            earliest = Instant.parse("2026-08-24T00:01:00Z"),
            latest = Instant.parse("2026-08-24T00:09:00Z"),
            ranges = listOf(range("2026-08-24T00:01:00Z", "2026-08-24T00:09:00Z")),
            gaps = listOf(
                range("2026-08-24T00:00:00Z", "2026-08-24T00:01:00Z"),
                range("2026-08-24T00:09:00Z", "2026-08-24T00:10:00Z"),
            ),
            status = CatchupAvailability.AVAILABLE,
        )

        assertFalse(CatchupTimeline.isMinuteAvailable(Instant.parse("2026-08-23T23:59:00Z"), availability))
        assertTrue(CatchupTimeline.isMinuteAvailable(Instant.parse("2026-08-24T00:01:00Z"), availability))
        assertFalse(CatchupTimeline.isMinuteAvailable(Instant.parse("2026-08-24T00:10:00Z"), availability))
    }

    @Test
    fun `seek moves by absolute seconds and clamps at current interval start`() {
        val ranges = listOf(range("2026-08-24T00:00:00Z", "2026-08-24T00:02:00Z"))

        assertEquals(
            CatchupSeekResult.Position(Instant.parse("2026-08-24T00:00:20Z")),
            CatchupTimeline.seek(Instant.parse("2026-08-24T00:00:50Z"), -30, ranges),
        )
        assertEquals(
            CatchupSeekResult.Position(Instant.parse("2026-08-24T00:00:00Z")),
            CatchupTimeline.seek(Instant.parse("2026-08-24T00:00:20Z"), -30, ranges),
        )
    }

    @Test
    fun `repeated forward seeks stop at latest playable position`() {
        val ranges = listOf(range("2026-08-24T00:00:00Z", "2026-08-24T00:01:00Z"))

        assertEquals(
            CatchupSeekResult.Latest(Instant.parse("2026-08-24T00:01:00Z")),
            CatchupTimeline.seek(Instant.parse("2026-08-24T00:00:50Z"), 30, ranges),
        )
    }

    @Test
    fun `seek into a recording gap stops and exposes next available time`() {
        val ranges = listOf(
            range("2026-08-24T00:00:00Z", "2026-08-24T00:01:00Z"),
            range("2026-08-24T00:02:00Z", "2026-08-24T00:03:00Z"),
        )

        assertEquals(
            CatchupSeekResult.Gap(Instant.parse("2026-08-24T00:02:00Z")),
            CatchupTimeline.seek(Instant.parse("2026-08-24T00:00:50Z"), 30, ranges),
        )
    }

    @Test
    fun `ended block transitions to consecutive block then latest position`() {
        val blocks = listOf(
            CatchupBlock(Instant.parse("2026-08-24T00:00:00Z"), 30.0, "/first.mp4"),
            CatchupBlock(Instant.parse("2026-08-24T00:00:30Z"), 30.0, "/second.mp4"),
        )
        val latest = Instant.parse("2026-08-24T00:01:00Z")

        assertEquals(CatchupBlockTransition.Next(blocks[1]), CatchupTimeline.onBlockEnded(0, blocks, latest, null))
        assertEquals(CatchupBlockTransition.Latest(latest), CatchupTimeline.onBlockEnded(1, blocks, latest, null))
    }

    @Test
    fun `ended block at a gap exposes next available time`() {
        val block = CatchupBlock(Instant.parse("2026-08-24T00:00:00Z"), 30.0, "/first.mp4")

        assertEquals(
            CatchupBlockTransition.Gap(Instant.parse("2026-08-24T00:02:00Z")),
            CatchupTimeline.onBlockEnded(0, listOf(block), Instant.parse("2026-08-24T00:03:00Z"), Instant.parse("2026-08-24T00:02:00Z")),
        )
    }

    @Test
    fun `fractional block duration reaches latest position without millisecond truncation`() {
        val start = Instant.parse("2026-08-24T00:00:00Z")
        val block = CatchupBlock(start, 0.000000001, "/one-nanosecond.mp4")

        assertEquals(
            CatchupBlockTransition.Latest(start.plusNanos(1)),
            CatchupTimeline.onBlockEnded(0, listOf(block), start.plusNanos(1), null),
        )
    }

    @Test
    fun `channel switch preserves the same absolute time only when target has recording`() {
        val position = Instant.parse("2026-08-24T00:00:30Z")

        assertEquals(position, CatchupTimeline.preserveChannelTime(position, listOf(range("2026-08-24T00:00:00Z", "2026-08-24T00:01:00Z"))))
        assertNull(CatchupTimeline.preserveChannelTime(position, listOf(range("2026-08-24T00:01:00Z", "2026-08-24T00:02:00Z"))))
    }
}

private fun range(start: String, end: String) = CatchupRange(Instant.parse(start), Instant.parse(end))
