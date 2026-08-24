package com.example.iptv.legacy.model;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Validated contiguous MP4 blocks for a requested recording instant. */
public final class CatchupManifest {
    private final long requestedStart;
    private final long actualStart;
    private final long latest;
    private final List<Block> blocks;
    private final Long nextAvailableStart;

    public CatchupManifest(long requestedStart, long actualStart, long latest, List<Block> blocks,
                           Long nextAvailableStart) {
        this.requestedStart = requestedStart;
        this.actualStart = actualStart;
        this.latest = latest;
        if (blocks == null || blocks.isEmpty()) throw new IllegalArgumentException("回看清单必须包含分段");
        this.blocks = Collections.unmodifiableList(new ArrayList<Block>(blocks));
        this.nextAvailableStart = nextAvailableStart;
        validate();
    }

    public long getRequestedStart() { return requestedStart; }
    public long getActualStart() { return actualStart; }
    public long getLatest() { return latest; }
    public List<Block> getBlocks() { return blocks; }
    public Long getNextAvailableStart() { return nextAvailableStart; }

    public CatchupManifest withBaseUrl(String serverUrl) {
        List<Block> resolved = new ArrayList<Block>();
        URI origin = playbackOrigin(serverUrl);
        for (Block block : blocks) {
            resolved.add(new Block(block.start, block.durationMs / 1000D,
                    resolvePlaybackUrl(origin, block.url)));
        }
        return new CatchupManifest(requestedStart, actualStart, latest, resolved, nextAvailableStart);
    }

    private static URI playbackOrigin(String value) {
        try {
            URI origin = new URI(value);
            String scheme = origin.getScheme();
            if (scheme == null || origin.getHost() == null || origin.getUserInfo() != null
                    || origin.getRawQuery() != null || origin.getRawFragment() != null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                throw invalidPlaybackUrl();
            }
            return new URI(scheme.toLowerCase(), null, origin.getHost().toLowerCase(),
                    origin.getPort(), null, null, null);
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw invalidPlaybackUrl();
        }
    }

    private static String resolvePlaybackUrl(URI origin, String value) {
        try {
            URI relative = new URI(value);
            if (relative.isAbsolute() || relative.getRawAuthority() != null || relative.isOpaque()
                    || relative.getRawFragment() != null
                    || !"/playback/get".equals(relative.getRawPath())) {
                throw invalidPlaybackUrl();
            }
            URI resolved = origin.resolve(relative);
            if (!sameOrigin(origin, resolved)) throw invalidPlaybackUrl();
            return resolved.toASCIIString();
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (Exception error) {
            throw invalidPlaybackUrl();
        }
    }

    private static boolean sameOrigin(URI expected, URI actual) {
        return expected.getScheme().equalsIgnoreCase(actual.getScheme())
                && expected.getHost().equalsIgnoreCase(actual.getHost())
                && expected.getPort() == actual.getPort();
    }

    private static IllegalArgumentException invalidPlaybackUrl() {
        return new IllegalArgumentException("回看分段地址必须是同源 /playback/get 地址");
    }

    private void validate() {
        Block first = blocks.get(0);
        if (actualStart != first.start || actualStart > requestedStart || requestedStart >= first.end) {
            throw new IllegalArgumentException("首个回看分段必须覆盖请求时间");
        }
        for (int index = 1; index < blocks.size(); index++) {
            if (blocks.get(index - 1).end != blocks.get(index).start) {
                throw new IllegalArgumentException("回看分段必须连续且不能跨越录像空档");
            }
        }
        long finalEnd = blocks.get(blocks.size() - 1).end;
        if (finalEnd > latest) throw new IllegalArgumentException("回看分段不能晚于最新可回放时间");
        if (finalEnd == latest) {
            if (nextAvailableStart != null) throw new IllegalArgumentException("最新位置不能包含下一时间段");
        } else if (nextAvailableStart == null || nextAvailableStart.longValue() <= finalEnd
                || nextAvailableStart.longValue() >= latest) {
            throw new IllegalArgumentException("下一可回放时间无效");
        }
    }

    public static final class Block {
        private final long start;
        private final long durationMs;
        private final long end;
        private final String url;

        public Block(long start, double durationSeconds, String url) {
            if (Double.isInfinite(durationSeconds) || Double.isNaN(durationSeconds) || durationSeconds <= 0D) {
                throw new IllegalArgumentException("回看分段时长必须为正数");
            }
            double milliseconds = durationSeconds * 1000D;
            durationMs = Math.round(milliseconds);
            if (Math.abs(milliseconds - durationMs) > 0.00001D || durationMs <= 0L
                    || durationMs > 30L * 60L * 1000L) {
                throw new IllegalArgumentException("回看分段时长不能超过三十分钟");
            }
            if (url == null || url.trim().length() == 0) throw new IllegalArgumentException("回看分段地址不能为空");
            this.start = start;
            this.end = start + durationMs;
            if (this.end < start) throw new IllegalArgumentException("回看分段时间溢出");
            this.url = url;
        }

        public long getStart() { return start; }
        public long getDurationMs() { return durationMs; }
        public long getEnd() { return end; }
        public String getUrl() { return url; }
    }
}
