package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;

import java.io.IOException;

public interface SettingsStore {
    String getServerUrl();
    void saveServerUrl(String input) throws IOException;
    String getOrCreateInstallationId();
    TerminalCredentials getCredentials();
    void saveCredentials(TerminalCredentials credentials);
    String getConfigEtag();
    long getConfigVersion();
    void saveConfigMetadata(String etag, long version);
    void clearRegistration() throws IOException;
}
