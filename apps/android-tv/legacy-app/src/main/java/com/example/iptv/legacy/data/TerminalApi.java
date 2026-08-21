package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.WeatherData;

public interface TerminalApi {
    TerminalCredentials register(String serverUrl, String installationId, String appVersion)
            throws TerminalApiException;

    ConfigResponse fetchConfig(String serverUrl, TerminalCredentials credentials, String etag)
            throws TerminalApiException;

    void heartbeat(String serverUrl, TerminalCredentials credentials, String androidVersion,
                   String appVersion, String currentChannelId, Long configurationVersion)
            throws TerminalApiException;

    WeatherData fetchWeather(String serverUrl, TerminalCredentials credentials)
            throws TerminalApiException;
}
