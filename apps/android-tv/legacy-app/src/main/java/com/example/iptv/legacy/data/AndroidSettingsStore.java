package com.example.iptv.legacy.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.example.iptv.legacy.model.TerminalCredentials;

import java.io.IOException;
import java.util.UUID;

public final class AndroidSettingsStore implements SettingsStore {
    private static final String PREFERENCES = "legacy_iptv_settings";
    private static final String SERVER_URL = "server_url";
    private static final String INSTALLATION_ID = "installation_id";
    private static final String DEVICE_ID = "device_id";
    private static final String TOKEN = "terminal_token";
    private static final String CONFIG_ETAG = "config_etag";
    private static final String CONFIG_VERSION = "config_version";

    private final SharedPreferences preferences;
    private final ConfigStore configStore;

    public AndroidSettingsStore(Context context) {
        this(
                context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE),
                new AtomicConfigStore(context.getFilesDir())
        );
    }

    AndroidSettingsStore(SharedPreferences preferences, ConfigStore configStore) {
        this.preferences = preferences;
        this.configStore = configStore;
    }

    @Override
    public String getServerUrl() {
        return preferences.getString(SERVER_URL, null);
    }

    @Override
    public synchronized void saveServerUrl(String input) throws IOException {
        String normalized = ServerAddress.normalize(input);
        String previous = getServerUrl();
        if (normalized.equals(previous)) {
            return;
        }
        configStore.clear();
        boolean saved = preferences.edit()
                .putString(SERVER_URL, normalized)
                .remove(DEVICE_ID)
                .remove(TOKEN)
                .remove(CONFIG_ETAG)
                .remove(CONFIG_VERSION)
                .commit();
        if (!saved) {
            throw new IOException("无法保存服务器地址");
        }
    }

    @Override
    public synchronized String getOrCreateInstallationId() {
        String existing = preferences.getString(INSTALLATION_ID, null);
        if (existing != null && existing.length() > 0) {
            return existing;
        }
        String generated = UUID.randomUUID().toString();
        if (!preferences.edit().putString(INSTALLATION_ID, generated).commit()) {
            throw new IllegalStateException("无法保存设备安装标识");
        }
        return generated;
    }

    @Override
    public TerminalCredentials getCredentials() {
        String deviceId = preferences.getString(DEVICE_ID, null);
        String token = preferences.getString(TOKEN, null);
        if (deviceId == null || deviceId.length() == 0 || token == null || token.length() == 0) {
            return null;
        }
        return new TerminalCredentials(deviceId, token);
    }

    @Override
    public void saveCredentials(TerminalCredentials credentials) {
        if (!preferences.edit()
                .putString(DEVICE_ID, credentials.getDeviceId())
                .putString(TOKEN, credentials.getToken())
                .commit()) {
            throw new IllegalStateException("无法保存终端凭据");
        }
    }

    @Override
    public String getConfigEtag() {
        return preferences.getString(CONFIG_ETAG, null);
    }

    @Override
    public long getConfigVersion() {
        return preferences.getLong(CONFIG_VERSION, 0L);
    }

    @Override
    public void saveConfigMetadata(String etag, long version) {
        if (!preferences.edit()
                .putString(CONFIG_ETAG, etag)
                .putLong(CONFIG_VERSION, version)
                .commit()) {
            throw new IllegalStateException("无法保存配置版本");
        }
    }

    @Override
    public synchronized void clearRegistration() throws IOException {
        configStore.clear();
        boolean saved = preferences.edit()
                .remove(DEVICE_ID)
                .remove(TOKEN)
                .remove(CONFIG_ETAG)
                .remove(CONFIG_VERSION)
                .commit();
        if (!saved) {
            throw new IOException("无法清除终端注册信息");
        }
    }
}
