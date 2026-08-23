package com.example.iptv.legacy.player;

import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Pure epoch-millisecond catch-up selection and block-transition rules. */
public final class LegacyCatchupTimeline {
    private static final long MINUTE_MS = 60000L;
    private static final long HOUR_MS = 60L * MINUTE_MS;
    private static final TimeZone SHANGHAI = TimeZone.getTimeZone("Asia/Shanghai");

    private LegacyCatchupTimeline() { }

    public static CatchupRange twelveHourBounds(long end) {
        return new CatchupRange(end - 12L * HOUR_MS, end);
    }

    public static String dayLabel(long time, long reference) {
        Calendar selected = Calendar.getInstance(SHANGHAI);
        Calendar current = Calendar.getInstance(SHANGHAI);
        selected.setTimeInMillis(time);
        current.setTimeInMillis(reference);
        int selectedDay = selected.get(Calendar.YEAR) * 400 + selected.get(Calendar.DAY_OF_YEAR);
        int currentDay = current.get(Calendar.YEAR) * 400 + current.get(Calendar.DAY_OF_YEAR);
        if (selectedDay == currentDay) return "今天";
        if (selectedDay == currentDay - 1) return "昨天";
        return String.format(Locale.US, "%04d-%02d-%02d", selected.get(Calendar.YEAR),
                selected.get(Calendar.MONTH) + 1, selected.get(Calendar.DAY_OF_MONTH));
    }

    public static boolean isMinuteAvailable(long minute, List<CatchupRange> ranges) {
        return indexContaining(floorMinute(minute), ranges) >= 0;
    }

    public static SeekResult seek(long position, long seconds, List<CatchupRange> ranges) {
        int index = indexContaining(position, ranges);
        if (index < 0) return SeekResult.gap(nextAfter(position, ranges));
        CatchupRange current = ranges.get(index);
        long target = position + seconds * 1000L;
        if (target < current.getStart()) return SeekResult.position(current.getStart());
        if (target < current.getEnd()) return SeekResult.position(target);
        return index + 1 < ranges.size() ? SeekResult.gap(Long.valueOf(ranges.get(index + 1).getStart()))
                : SeekResult.latest(current.getEnd());
    }

    public static BlockTransition onBlockEnded(int blockIndex, List<CatchupManifest.Block> blocks,
                                                long latest, Long nextAvailableStart) {
        if (blockIndex + 1 < blocks.size()) return BlockTransition.next(blocks.get(blockIndex + 1));
        CatchupManifest.Block current = blocks.get(blockIndex);
        return current.getEnd() == latest ? BlockTransition.latest(latest)
                : BlockTransition.gap(nextAvailableStart);
    }

    public static Long preserveChannelTime(long position, List<CatchupRange> ranges) {
        return indexContaining(position, ranges) >= 0 ? Long.valueOf(position) : null;
    }

    private static int indexContaining(long value, List<CatchupRange> ranges) {
        for (int index = 0; index < ranges.size(); index++) if (ranges.get(index).contains(value)) return index;
        return -1;
    }

    private static Long nextAfter(long value, List<CatchupRange> ranges) {
        for (CatchupRange range : ranges) if (range.getStart() > value) return Long.valueOf(range.getStart());
        return null;
    }

    private static long floorMinute(long value) {
        long remainder = value % MINUTE_MS;
        return remainder < 0L ? value - remainder - MINUTE_MS : value - remainder;
    }

    public static final class SeekResult {
        public enum Kind { POSITION, GAP, LATEST }
        private final Kind kind;
        private final long time;
        private final Long nextAvailableStart;
        private SeekResult(Kind kind, long time, Long nextAvailableStart) {
            this.kind = kind; this.time = time; this.nextAvailableStart = nextAvailableStart;
        }
        public static SeekResult position(long time) { return new SeekResult(Kind.POSITION, time, null); }
        public static SeekResult gap(Long next) { return new SeekResult(Kind.GAP, 0L, next); }
        public static SeekResult latest(long time) { return new SeekResult(Kind.LATEST, time, null); }
        public Kind getKind() { return kind; }
        public long getTime() { return time; }
        public Long getNextAvailableStart() { return nextAvailableStart; }
    }

    public static final class BlockTransition {
        public enum Kind { NEXT, GAP, LATEST }
        private final Kind kind;
        private final CatchupManifest.Block block;
        private final long time;
        private final Long nextAvailableStart;
        private BlockTransition(Kind kind, CatchupManifest.Block block, long time, Long next) {
            this.kind = kind; this.block = block; this.time = time; this.nextAvailableStart = next;
        }
        public static BlockTransition next(CatchupManifest.Block block) { return new BlockTransition(Kind.NEXT, block, 0L, null); }
        public static BlockTransition gap(Long next) { return new BlockTransition(Kind.GAP, null, 0L, next); }
        public static BlockTransition latest(long time) { return new BlockTransition(Kind.LATEST, null, time, null); }
        public Kind getKind() { return kind; }
        public CatchupManifest.Block getBlock() { return block; }
        public long getTime() { return time; }
        public Long getNextAvailableStart() { return nextAvailableStart; }
    }
}
