package com.example.iptv.legacy.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Absolute, half-open recording intervals use epoch milliseconds throughout. */
public final class CatchupRange {
    private final long start;
    private final long end;

    public CatchupRange(long start, long end) {
        if (start >= end) throw new IllegalArgumentException("回看时间段必须有正时长");
        this.start = start;
        this.end = end;
    }

    public long getStart() { return start; }
    public long getEnd() { return end; }
    public boolean contains(long time) { return time >= start && time < end; }

    public static final class Availability {
        private final String channelId;
        private final CatchupRange window;
        private final Long earliest;
        private final Long latest;
        private final List<CatchupRange> ranges;
        private final List<CatchupRange> gaps;
        private final boolean available;

        public Availability(String channelId, long windowStart, long windowEnd, Long earliest,
                            Long latest, List<CatchupRange> ranges, List<CatchupRange> gaps,
                            boolean available) {
            if (isBlank(channelId)) throw new IllegalArgumentException("回看频道不能为空");
            this.channelId = channelId;
            this.window = new CatchupRange(windowStart, windowEnd);
            this.earliest = earliest;
            this.latest = latest;
            this.ranges = copy(ranges);
            this.gaps = copy(gaps);
            this.available = available;
            validate();
        }

        public String getChannelId() { return channelId; }
        public long getWindowStart() { return window.getStart(); }
        public long getWindowEnd() { return window.getEnd(); }
        public Long getEarliest() { return earliest; }
        public Long getLatest() { return latest; }
        public List<CatchupRange> getRanges() { return ranges; }
        public List<CatchupRange> getGaps() { return gaps; }
        public boolean isAvailable() { return available; }
        public boolean isSelectableMinute(long time) {
            long minute = floorMinute(time);
            return window.contains(minute) && contains(ranges, minute);
        }

        private void validate() {
            validateOrdered(ranges, "回看时间段");
            validateOrdered(gaps, "回看空档");
            if (available) {
                if (ranges.isEmpty() || earliest == null || latest == null
                        || earliest.longValue() != ranges.get(0).start
                        || latest.longValue() != ranges.get(ranges.size() - 1).end) {
                    throw new IllegalArgumentException("回看边界与时间段不一致");
                }
            } else if (!ranges.isEmpty() || earliest != null || latest != null) {
                throw new IllegalArgumentException("无录像状态不能包含回看边界或时间段");
            }
            if (!same(complement(ranges, window), gaps)) {
                throw new IllegalArgumentException("回看空档必须与可回放时间段互补");
            }
        }

        private void validateOrdered(List<CatchupRange> values, String name) {
            long previous = window.start;
            for (CatchupRange value : values) {
                if (value.start < window.start || value.end > window.end || value.start < previous) {
                    throw new IllegalArgumentException(name + "必须按时间排序且位于查询窗口内");
                }
                previous = value.end;
            }
        }

        private static List<CatchupRange> complement(List<CatchupRange> ranges, CatchupRange window) {
            List<CatchupRange> result = new ArrayList<CatchupRange>();
            long cursor = window.start;
            for (CatchupRange range : ranges) {
                if (cursor < range.start) result.add(new CatchupRange(cursor, range.start));
                cursor = range.end;
            }
            if (cursor < window.end) result.add(new CatchupRange(cursor, window.end));
            return result;
        }

        private static boolean same(List<CatchupRange> left, List<CatchupRange> right) {
            if (left.size() != right.size()) return false;
            for (int index = 0; index < left.size(); index++) {
                if (left.get(index).start != right.get(index).start
                        || left.get(index).end != right.get(index).end) return false;
            }
            return true;
        }

        private static boolean contains(List<CatchupRange> values, long time) {
            for (CatchupRange value : values) if (value.contains(time)) return true;
            return false;
        }

        private static List<CatchupRange> copy(List<CatchupRange> values) {
            if (values == null) throw new IllegalArgumentException("回看时间段不能为空");
            return Collections.unmodifiableList(new ArrayList<CatchupRange>(values));
        }

        private static long floorMinute(long value) {
            long remainder = value % 60000L;
            return remainder < 0L ? value - remainder - 60000L : value - remainder;
        }

        private static boolean isBlank(String value) { return value == null || value.trim().length() == 0; }
    }
}
