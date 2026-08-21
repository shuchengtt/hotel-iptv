package com.example.iptv.legacy.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class PublishedConfig {
    private final long version;
    private final String etag;
    private final String serverTime;
    private final HotelContent hotel;
    private final List<Channel> channels;
    private final List<Announcement> announcements;

    public PublishedConfig(long version, String etag, String serverTime, HotelContent hotel,
                           List<Channel> channels, List<Announcement> announcements) {
        this.version = version;
        this.etag = etag;
        this.serverTime = serverTime;
        this.hotel = hotel;
        this.channels = Collections.unmodifiableList(new ArrayList<Channel>(channels));
        this.announcements = Collections.unmodifiableList(
                new ArrayList<Announcement>(announcements));
    }

    public long getVersion() { return version; }
    public String getEtag() { return etag; }
    public String getServerTime() { return serverTime; }
    public HotelContent getHotel() { return hotel; }
    public List<Channel> getChannels() { return channels; }
    public List<Announcement> getAnnouncements() { return announcements; }
}
