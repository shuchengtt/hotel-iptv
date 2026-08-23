package com.example.iptv

import com.example.iptv.ui.catchupControlLayoutFits
import com.example.iptv.ui.initialCatchupMinuteFocus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchupFocusTest {
    @Test
    fun `television focus defaults to first enabled minute at supported resolutions`() {
        val minute = Instant.parse("2026-08-24T00:01:00Z")

        assertEquals(0, initialCatchupMinuteFocus(listOf(minute), setOf(minute)))
        assertTrue(catchupControlLayoutFits(1280, 720))
        assertTrue(catchupControlLayoutFits(1920, 1080))
    }
}
