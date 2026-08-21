package com.example.iptv.legacy.ui;

import com.example.iptv.legacy.model.Announcement;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class AnnouncementFilterTest {
    @Test
    public void filtersByInclusivePublicationWindowAndSortOrder() throws Exception {
        long noon = IsoTimeParser.parseMillis("2026-08-21T12:00:00+08:00");
        Announcement expired = notice("expired", "2026-08-20T10:00:00+08:00",
                "2026-08-21T11:59:59+08:00", 1);
        Announcement activeLater = notice("active-later", "2026-08-21T12:00:00+08:00",
                "2026-08-21T13:00:00+08:00", 20);
        Announcement activeFirst = notice("active-first", "2026-08-21T11:00:00+08:00",
                "2026-08-21T12:00:00+08:00", 10);
        Announcement future = notice("future", "2026-08-21T12:00:01+08:00",
                "2026-08-22T12:00:00+08:00", 0);

        List<Announcement> result = AnnouncementFilter.active(
                Arrays.asList(expired, activeLater, future, activeFirst), noon);

        assertEquals(Arrays.asList(activeFirst, activeLater), result);
    }

    @Test
    public void malformedAnnouncementTimeIsNotDisplayed() {
        Announcement invalid = notice("invalid", "not-a-time", "also-bad", 1);
        assertEquals(0, AnnouncementFilter.active(
                Arrays.asList(invalid), System.currentTimeMillis()).size());
    }

    private static Announcement notice(String id, String startsAt, String endsAt, int order) {
        return new Announcement(id, id, "summary", "content", startsAt, endsAt, order);
    }
}
