package com.example.iptv.legacy.data;

public final class ConfigResponse {
    public enum Status {
        UPDATED,
        NOT_MODIFIED
    }

    private final Status status;
    private final String body;
    private final String etag;

    private ConfigResponse(Status status, String body, String etag) {
        this.status = status;
        this.body = body;
        this.etag = etag;
    }

    public static ConfigResponse updated(String body, String etag) {
        return new ConfigResponse(Status.UPDATED, body, etag);
    }

    public static ConfigResponse notModified() {
        return new ConfigResponse(Status.NOT_MODIFIED, null, null);
    }

    public Status getStatus() { return status; }
    public String getBody() { return body; }
    public String getEtag() { return etag; }
}
