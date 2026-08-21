package com.example.iptv.legacy.model;

public final class Announcement {
    private final String id;
    private final String title;
    private final String summary;
    private final String content;
    private final String startsAt;
    private final String endsAt;
    private final int sortOrder;

    public Announcement(String id, String title, String summary, String content,
                        String startsAt, String endsAt, int sortOrder) {
        this.id = id;
        this.title = title;
        this.summary = summary;
        this.content = content;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.sortOrder = sortOrder;
    }

    public String getId() { return id; }
    public String getTitle() { return title; }
    public String getSummary() { return summary; }
    public String getContent() { return content; }
    public String getStartsAt() { return startsAt; }
    public String getEndsAt() { return endsAt; }
    public int getSortOrder() { return sortOrder; }
}
