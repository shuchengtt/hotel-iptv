package com.example.iptv.legacy.model;

public final class VodEpisode {
    private final String id;
    private final int episodeNumber;
    private final String name;
    private final String mediaUrl;
    private final long durationMs;
    private final int width;
    private final int height;
    private final String videoCodec;
    private final String audioCodec;
    private final int sortOrder;

    public VodEpisode(String id, int episodeNumber, String name, String mediaUrl,
                      long durationMs, int width, int height, String videoCodec,
                      String audioCodec, int sortOrder) {
        this.id = id;
        this.episodeNumber = episodeNumber;
        this.name = name;
        this.mediaUrl = mediaUrl;
        this.durationMs = durationMs;
        this.width = width;
        this.height = height;
        this.videoCodec = videoCodec;
        this.audioCodec = audioCodec;
        this.sortOrder = sortOrder;
    }

    public String getId() { return id; }
    public int getEpisodeNumber() { return episodeNumber; }
    public String getName() { return name; }
    public String getMediaUrl() { return mediaUrl; }
    public long getDurationMs() { return durationMs; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public String getVideoCodec() { return videoCodec; }
    public String getAudioCodec() { return audioCodec; }
    public int getSortOrder() { return sortOrder; }
}
