package com.example.iptv.legacy.player;

public final class PlaybackMetrics {
    private final Long startupMs;
    private final int rebufferCount;
    private final long rebufferMs;
    private final int droppedFrames;
    private final int audioUnderruns;
    private final long receivedBytes;
    private final long bufferedDurationMs;

    public PlaybackMetrics(Long startupMs, int rebufferCount, long rebufferMs,
                           int droppedFrames, int audioUnderruns, long receivedBytes,
                           long bufferedDurationMs) {
        this.startupMs = startupMs;
        this.rebufferCount = rebufferCount;
        this.rebufferMs = rebufferMs;
        this.droppedFrames = droppedFrames;
        this.audioUnderruns = audioUnderruns;
        this.receivedBytes = receivedBytes;
        this.bufferedDurationMs = bufferedDurationMs;
    }

    public Long getStartupMs() { return startupMs; }
    public int getRebufferCount() { return rebufferCount; }
    public long getRebufferMs() { return rebufferMs; }
    public int getDroppedFrames() { return droppedFrames; }
    public int getAudioUnderruns() { return audioUnderruns; }
    public long getReceivedBytes() { return receivedBytes; }
    public long getBufferedDurationMs() { return bufferedDurationMs; }
}
