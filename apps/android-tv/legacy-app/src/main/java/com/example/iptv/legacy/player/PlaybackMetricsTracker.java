package com.example.iptv.legacy.player;

public final class PlaybackMetricsTracker {
    private long startedAtMs;
    private long initialReceivedBytes;
    private Long startupMs;
    private boolean ready;
    private long bufferingStartedAtMs = -1L;
    private int rebufferCount;
    private long rebufferMs;
    private int droppedFrames;
    private int audioUnderruns;

    public void start(long nowMs, long receivedBytes) {
        startedAtMs = nowMs;
        initialReceivedBytes = receivedBytes;
        startupMs = null;
        ready = false;
        bufferingStartedAtMs = -1L;
        rebufferCount = 0;
        rebufferMs = 0L;
        droppedFrames = 0;
        audioUnderruns = 0;
    }

    public boolean onBuffering(long nowMs) {
        if (ready && bufferingStartedAtMs < 0L) {
            bufferingStartedAtMs = nowMs;
            rebufferCount++;
            return true;
        }
        return false;
    }

    public void onReady(long nowMs) {
        if (!ready) {
            startupMs = Long.valueOf(Math.max(0L, nowMs - startedAtMs));
            ready = true;
        }
        if (bufferingStartedAtMs >= 0L) {
            rebufferMs += Math.max(0L, nowMs - bufferingStartedAtMs);
            bufferingStartedAtMs = -1L;
        }
    }

    public void addDroppedFrames(int count) {
        droppedFrames += Math.max(0, count);
    }

    public void onAudioUnderrun() {
        audioUnderruns++;
    }

    public boolean hasStartedPlayback() {
        return ready;
    }

    public boolean isRebuffering() {
        return bufferingStartedAtMs >= 0L;
    }

    public PlaybackMetrics snapshot(long receivedBytes, long bufferedDurationMs, long nowMs) {
        long activeRebufferMs = bufferingStartedAtMs < 0L
                ? 0L : Math.max(0L, nowMs - bufferingStartedAtMs);
        long bytes = initialReceivedBytes >= 0L && receivedBytes >= initialReceivedBytes
                ? receivedBytes - initialReceivedBytes : 0L;
        return new PlaybackMetrics(
                startupMs,
                rebufferCount,
                rebufferMs + activeRebufferMs,
                droppedFrames,
                audioUnderruns,
                bytes,
                Math.max(0L, bufferedDurationMs));
    }
}
