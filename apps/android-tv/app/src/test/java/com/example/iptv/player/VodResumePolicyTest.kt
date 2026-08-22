package com.example.iptv.player

import org.junit.Assert.assertEquals
import org.junit.Test

class VodResumePolicyTest {
    @Test
    fun `final two minutes are treated as complete`() {
        val duration = 600_000L
        assertEquals(0L, VodResumePolicy.startPosition(duration - 119_000L, duration))
        assertEquals(240_000L, VodResumePolicy.startPosition(240_000L, duration))
        assertEquals(0L, VodResumePolicy.startPosition(-1L, duration))
    }
}
