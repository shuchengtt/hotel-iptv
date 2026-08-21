package com.example.iptv.legacy.player;

import java.util.HashMap;
import java.util.Map;

public final class DiagnosticEventGate {
    private final long minimumIntervalMs;
    private final Map<String, Long> lastEmittedAt = new HashMap<String, Long>();

    public DiagnosticEventGate(long minimumIntervalMs) {
        this.minimumIntervalMs = minimumIntervalMs;
    }

    public boolean shouldEmit(String event, long nowMs) {
        if (!"dropped_frames".equals(event) && !"audio_underrun".equals(event)) {
            return true;
        }
        Long previous = lastEmittedAt.get(event);
        if (previous != null && nowMs - previous.longValue() < minimumIntervalMs) {
            return false;
        }
        lastEmittedAt.put(event, Long.valueOf(nowMs));
        return true;
    }

    public void reset() {
        lastEmittedAt.clear();
    }
}
