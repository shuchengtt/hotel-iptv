package com.example.iptv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackMetricsTrackerTest {
    @Test
    fun `measures startup rebuffer drops underruns bytes and buffered duration`() {
        val tracker = PlaybackMetricsTracker()
        tracker.start(nowMs = 1_000, receivedBytes = 10_000)

        tracker.onFirstFrame(nowMs = 2_600)
        assertEquals(true, tracker.onBuffering(nowMs = 3_000))
        assertEquals(true, tracker.onReady(nowMs = 3_750))
        tracker.addDroppedFrames(8)
        tracker.onAudioUnderrun()

        assertEquals(
            PlaybackMetrics(
                startupMs = 1_600,
                rebufferCount = 1,
                rebufferMs = 750,
                droppedFrames = 8,
                audioUnderruns = 1,
                receivedBytes = 2_000_000,
                bufferedDurationMs = 900,
            ),
            tracker.snapshot(receivedBytes = 2_010_000, bufferedDurationMs = 900, nowMs = 4_000),
        )
    }

    @Test
    fun `initial buffering belongs to startup and is not a rebuffer`() {
        val tracker = PlaybackMetricsTracker()
        tracker.start(nowMs = 1_000, receivedBytes = -1)

        assertEquals(false, tracker.onBuffering(nowMs = 1_100))
        assertNull(tracker.snapshot(-1, 0, 1_500).startupMs)
        tracker.onFirstFrame(nowMs = 2_000)

        val result = tracker.snapshot(-1, 0, 2_000)
        assertEquals(1_000L, result.startupMs)
        assertEquals(0, result.rebufferCount)
        assertEquals(0, result.receivedBytes)
    }

    @Test
    fun `starting a new playback generation resets all accumulated values`() {
        val tracker = PlaybackMetricsTracker()
        tracker.start(nowMs = 1_000, receivedBytes = 100)
        tracker.onFirstFrame(nowMs = 1_500)
        tracker.onBuffering(nowMs = 1_600)
        tracker.addDroppedFrames(5)
        tracker.onAudioUnderrun()

        tracker.start(nowMs = 5_000, receivedBytes = 1_000)

        assertEquals(
            PlaybackMetrics(null, 0, 0, 0, 0, 500, 250),
            tracker.snapshot(receivedBytes = 1_500, bufferedDurationMs = 250, nowMs = 5_500),
        )
    }
}
