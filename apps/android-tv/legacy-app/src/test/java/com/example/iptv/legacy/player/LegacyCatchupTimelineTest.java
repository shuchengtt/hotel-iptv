package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class LegacyCatchupTimelineTest {
    private static final long HOUR = 60L * 60L * 1000L;

    @Test public void twelveHourWindowAndDayLabelsUseAbsoluteEpochMillis() {
        long end = 1787313600000L;
        CatchupRange window = LegacyCatchupTimeline.twelveHourBounds(end);
        assertEquals(end - 12L * HOUR, window.getStart());
        assertEquals(end, window.getEnd());
        assertEquals("今天", LegacyCatchupTimeline.dayLabel(end - HOUR, end));
        assertEquals("昨天", LegacyCatchupTimeline.dayLabel(end - 22L * HOUR, end));
    }

    @Test public void onlyPlayableMinutesAreEnabledAndSeekingAcrossGapReportsNextRange() {
        CatchupRange first = new CatchupRange(0L, 60L * 1000L);
        CatchupRange second = new CatchupRange(2L * 60L * 1000L, 3L * 60L * 1000L);
        assertTrue(LegacyCatchupTimeline.isMinuteAvailable(0L, Arrays.asList(first, second)));
        assertFalse(LegacyCatchupTimeline.isMinuteAvailable(60L * 1000L, Arrays.asList(first, second)));
        LegacyCatchupTimeline.SeekResult result = LegacyCatchupTimeline.seek(
                45L * 1000L, 30L, Arrays.asList(first, second));
        assertEquals(LegacyCatchupTimeline.SeekResult.Kind.GAP, result.getKind());
        assertEquals(second.getStart(), result.getNextAvailableStart().longValue());
    }

    @Test public void thirtySecondSeekClampsThenReachesLatest() {
        CatchupRange range = new CatchupRange(100L * 1000L, 160L * 1000L);
        assertEquals(100L * 1000L, LegacyCatchupTimeline.seek(
                110L * 1000L, -30L, Collections.singletonList(range)).getTime());
        LegacyCatchupTimeline.SeekResult latest = LegacyCatchupTimeline.seek(
                150L * 1000L, 30L, Collections.singletonList(range));
        assertEquals(LegacyCatchupTimeline.SeekResult.Kind.LATEST, latest.getKind());
        assertEquals(160L * 1000L, latest.getTime());
    }

    @Test public void manifestTransitionsToContiguousBlockGapOrLatest() {
        CatchupManifest.Block first = new CatchupManifest.Block(0L, 30D, "/playback/get?one");
        CatchupManifest.Block second = new CatchupManifest.Block(30L * 1000L, 30D, "/playback/get?two");
        assertEquals(LegacyCatchupTimeline.BlockTransition.Kind.NEXT,
                LegacyCatchupTimeline.onBlockEnded(0, Arrays.asList(first, second), 60L * 1000L, null).getKind());
        assertEquals(LegacyCatchupTimeline.BlockTransition.Kind.GAP,
                LegacyCatchupTimeline.onBlockEnded(0, Collections.singletonList(first), 90L * 1000L, 80L * 1000L).getKind());
        assertEquals(LegacyCatchupTimeline.BlockTransition.Kind.LATEST,
                LegacyCatchupTimeline.onBlockEnded(0, Collections.singletonList(first), 30L * 1000L, null).getKind());
    }
}
