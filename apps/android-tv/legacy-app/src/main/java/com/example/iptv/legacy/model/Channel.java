package com.example.iptv.legacy.model;

public final class Channel {
    private final String id;
    private final int number;
    private final String name;
    private final String slug;
    private final int sortOrder;
    private final String logoUrl;
    private final String rtspUrl;
    private final String hlsUrl;
    private final String preferredProtocol;

    public Channel(String id, int number, String name, String slug, int sortOrder,
                   String logoUrl, String rtspUrl, String hlsUrl) {
        this(id, number, name, slug, sortOrder, logoUrl, rtspUrl, hlsUrl, "hls");
    }

    public Channel(String id, int number, String name, String slug, int sortOrder,
                   String logoUrl, String rtspUrl, String hlsUrl,
                   String preferredProtocol) {
        this.id = id;
        this.number = number;
        this.name = name;
        this.slug = slug;
        this.sortOrder = sortOrder;
        this.logoUrl = logoUrl;
        this.rtspUrl = rtspUrl;
        this.hlsUrl = hlsUrl;
        this.preferredProtocol = preferredProtocol;
    }

    public String getId() { return id; }
    public int getNumber() { return number; }
    public String getName() { return name; }
    public String getSlug() { return slug; }
    public int getSortOrder() { return sortOrder; }
    public String getLogoUrl() { return logoUrl; }
    public String getRtspUrl() { return rtspUrl; }
    public String getHlsUrl() { return hlsUrl; }
    public String getPreferredProtocol() { return preferredProtocol; }
}
