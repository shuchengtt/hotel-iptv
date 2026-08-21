package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.WeatherData;
import com.example.iptv.legacy.player.PlaybackDiagnostic;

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

    void reportPlaybackDiagnostic(String serverUrl, TerminalCredentials credentials,
                                  PlaybackDiagnostic diagnostic) throws TerminalApiException;
}
