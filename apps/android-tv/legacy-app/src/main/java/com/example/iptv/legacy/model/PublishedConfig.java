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
    private final List<VodTitle> vod;

    public PublishedConfig(long version, String etag, String serverTime, HotelContent hotel,
                           List<Channel> channels, List<Announcement> announcements) {
        this(version, etag, serverTime, hotel, channels, announcements,
                Collections.<VodTitle>emptyList());
    }

    public PublishedConfig(long version, String etag, String serverTime, HotelContent hotel,
                           List<Channel> channels, List<Announcement> announcements,
                           List<VodTitle> vod) {
        this.version = version;
        this.etag = etag;
        this.serverTime = serverTime;
        this.hotel = hotel;
        this.channels = Collections.unmodifiableList(new ArrayList<Channel>(channels));
        this.announcements = Collections.unmodifiableList(
                new ArrayList<Announcement>(announcements));
        this.vod = Collections.unmodifiableList(new ArrayList<VodTitle>(vod));
    }

    public long getVersion() { return version; }
    public String getEtag() { return etag; }
    public String getServerTime() { return serverTime; }
    public HotelContent getHotel() { return hotel; }
    public List<Channel> getChannels() { return channels; }
    public List<Announcement> getAnnouncements() { return announcements; }
    public List<VodTitle> getVod() { return vod; }
}
