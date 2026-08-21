package com.example.iptv.legacy.session;

public final class RefreshDecision {
    private RefreshDecision() {
    }

    public static boolean shouldFetch(long currentVersion, long publishedVersion) {
        return publishedVersion > currentVersion;
    }

    public static boolean shouldAccept(long currentVersion, long fetchedVersion) {
        return fetchedVersion >= currentVersion;
    }
}
