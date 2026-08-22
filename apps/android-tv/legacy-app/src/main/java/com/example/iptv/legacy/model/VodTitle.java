package com.example.iptv.legacy.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class VodTitle {
    private final String id;
    private final String title;
    private final String category;
    private final String coverUrl;
    private final String introduction;
    private final int sortOrder;
    private final List<VodEpisode> episodes;

    public VodTitle(String id, String title, String category, String coverUrl,
                    String introduction, int sortOrder, List<VodEpisode> episodes) {
        this.id = id;
        this.title = title;
        this.category = category;
        this.coverUrl = coverUrl;
        this.introduction = introduction;
        this.sortOrder = sortOrder;
        this.episodes = Collections.unmodifiableList(new ArrayList<VodEpisode>(episodes));
    }

    public String getId() { return id; }
    public String getTitle() { return title; }
    public String getCategory() { return category; }
    public String getCoverUrl() { return coverUrl; }
    public String getIntroduction() { return introduction; }
    public int getSortOrder() { return sortOrder; }
    public List<VodEpisode> getEpisodes() { return episodes; }
}
