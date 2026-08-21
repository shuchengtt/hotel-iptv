package com.example.iptv.legacy.ui;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class IsoTimeParserTest {
    @Test
    public void parsesUtcAndOffsetTimesWithoutJavaTime() throws Exception {
        assertEquals(1787270400000L,
                IsoTimeParser.parseMillis("2026-08-21T00:00:00+00:00"));
        assertEquals(1787270400000L,
                IsoTimeParser.parseMillis("2026-08-21T08:00:00+08:00"));
        assertEquals(1787270400000L,
                IsoTimeParser.parseMillis("2026-08-20T16:00:00-08:00"));
        assertEquals(1787270400123L,
                IsoTimeParser.parseMillis("2026-08-21T00:00:00.123456Z"));
    }
}
