package com.example.iptv.legacy.model;

public final class TerminalCredentials {
    private final String deviceId;
    private final String token;

    public TerminalCredentials(String deviceId, String token) {
        this.deviceId = deviceId;
        this.token = token;
    }

    public String getDeviceId() { return deviceId; }
    public String getToken() { return token; }
}
