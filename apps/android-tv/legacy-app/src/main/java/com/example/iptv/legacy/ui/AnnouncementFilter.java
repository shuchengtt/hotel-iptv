package com.example.iptv.legacy.ui;

import com.example.iptv.legacy.model.Announcement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class AnnouncementFilter {
    private AnnouncementFilter() {
    }

    public static List<Announcement> active(List<Announcement> items, long nowMillis) {
        List<Announcement> result = new ArrayList<Announcement>();
        for (Announcement item : items) {
            try {
                long startsAt = IsoTimeParser.parseMillis(item.getStartsAt());
                long endsAt = IsoTimeParser.parseMillis(item.getEndsAt());
                if (startsAt <= nowMillis && nowMillis <= endsAt) {
                    result.add(item);
                }
            } catch (Exception ignored) {
                // Malformed publication windows are not shown on the terminal.
            }
        }
        Collections.sort(result, new Comparator<Announcement>() {
            @Override
            public int compare(Announcement left, Announcement right) {
                int order = Integer.compare(left.getSortOrder(), right.getSortOrder());
                if (order != 0) {
                    return order;
                }
                return left.getStartsAt().compareTo(right.getStartsAt());
            }
        });
        return result;
    }
}
