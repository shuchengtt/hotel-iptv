package com.example.iptv.legacy.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class PlaybackMetricsTrackerTest {
    @Test
    public void measuresStartupRebufferDropsUnderrunsAndReceivedBytes() {
        PlaybackMetricsTracker tracker = new PlaybackMetricsTracker();
        tracker.start(1000L, 10000L);

        tracker.onReady(2600L);
        tracker.onBuffering(3000L);
        tracker.onReady(3750L);
        tracker.addDroppedFrames(8);
        tracker.onAudioUnderrun();
        PlaybackMetrics result = tracker.snapshot(2010000L, 900L, 4000L);

        assertEquals(Long.valueOf(1600L), result.getStartupMs());
        assertEquals(1, result.getRebufferCount());
        assertEquals(750L, result.getRebufferMs());
        assertEquals(8, result.getDroppedFrames());
        assertEquals(1, result.getAudioUnderruns());
        assertEquals(2000000L, result.getReceivedBytes());
        assertEquals(900L, result.getBufferedDurationMs());
    }

    @Test
    public void initialBufferingIsPartOfStartupNotARebuffer() {
        PlaybackMetricsTracker tracker = new PlaybackMetricsTracker();
        tracker.start(1000L, -1L);

        tracker.onBuffering(1100L);
        PlaybackMetrics beforeReady = tracker.snapshot(-1L, 0L, 1500L);
        tracker.onReady(2000L);
        PlaybackMetrics afterReady = tracker.snapshot(-1L, 0L, 2000L);

        assertNull(beforeReady.getStartupMs());
        assertEquals(0, beforeReady.getRebufferCount());
        assertEquals(Long.valueOf(1000L), afterReady.getStartupMs());
        assertEquals(0, afterReady.getRebufferCount());
        assertEquals(0L, afterReady.getReceivedBytes());
    }
}
