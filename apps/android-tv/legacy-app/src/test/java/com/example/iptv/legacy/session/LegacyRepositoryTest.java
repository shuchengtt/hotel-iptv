package com.example.iptv.legacy.session;

import com.example.iptv.legacy.data.ConfigJsonParser;
import com.example.iptv.legacy.data.ConfigResponse;
import com.example.iptv.legacy.data.ConfigStore;
import com.example.iptv.legacy.data.SettingsStore;
import com.example.iptv.legacy.data.TerminalApi;
import com.example.iptv.legacy.data.TerminalApiException;
import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.WeatherData;
import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;
import com.example.iptv.legacy.player.PlaybackDiagnostic;
import com.example.iptv.legacy.player.PlaybackMetrics;

import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.Executor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LegacyRepositoryTest {
    private FakeSettings settings;
    private MemoryConfigStore cache;
    private FakeTerminalApi api;
    private LegacySession session;
    private LegacyRepository repository;

    @Before
    public void setUp() {
        settings = new FakeSettings();
        cache = new MemoryConfigStore();
        api = new FakeTerminalApi();
        session = new LegacySession(new LegacySession.Dispatcher() {
            @Override public void dispatch(Runnable runnable) { runnable.run(); }
        });
        repository = new LegacyRepository(
                settings,
                cache,
                api,
                new ConfigJsonParser(),
                session,
                new Executor() {
                    @Override public void execute(Runnable command) { command.run(); }
                }
        );
    }

    @Test
    public void missingServerStartsInNeedsSetup() {
        repository.loadCachedThenRefresh();

        assertEquals(LegacySession.State.NEEDS_SETUP, session.snapshot().getState());
    }

    @Test
    public void cachedConfigRemainsReadyWhenRefreshFails() throws Exception {
        prepareRegisteredTerminal();
        cache.replace(validConfigJson(1651L));
        api.configFailure = new TerminalApiException("NET-01", "offline");

        repository.loadCachedThenRefresh();

        LegacySession.Snapshot snapshot = session.snapshot();
        assertEquals(LegacySession.State.READY, snapshot.getState());
        assertTrue(snapshot.isStale());
        assertEquals(1651L, snapshot.getConfig().getVersion());
        assertEquals("NET-01", snapshot.getErrorCode());
    }

    @Test
    public void successfulRefreshAtomicallyPublishesNewConfig() throws Exception {
        prepareRegisteredTerminal();
        api.configResponse = ConfigResponse.updated(
                validConfigJson(1652L), "W/\"iptv-config-1652\"");

        repository.loadCachedThenRefresh();

        LegacySession.Snapshot snapshot = session.snapshot();
        assertEquals(LegacySession.State.READY, snapshot.getState());
        assertFalse(snapshot.isStale());
        assertEquals(1652L, snapshot.getConfig().getVersion());
        assertEquals(validConfigJson(1652L), cache.read());
        assertEquals(1652L, settings.configVersion);
        assertEquals("W/\"iptv-config-1652\"", settings.configEtag);
    }

    @Test
    public void invalidNewConfigDoesNotReplaceCachedConfig() throws Exception {
        prepareRegisteredTerminal();
        cache.replace(validConfigJson(1651L));
        api.configResponse = ConfigResponse.updated(
                validConfigJson(1652L).replace("rtsp://host/live", "ftp://host/live"),
                "W/\"iptv-config-1652\"");

        repository.loadCachedThenRefresh();

        assertEquals(1651L, session.snapshot().getConfig().getVersion());
        assertTrue(session.snapshot().isStale());
        assertEquals(validConfigJson(1651L), cache.read());
    }

    @Test
    public void registerStoresCredentialsAndLoadsConfiguration() throws Exception {
        settings.serverUrl = null;
        api.registration = new TerminalCredentials("new-device", "new-token");
        api.configResponse = ConfigResponse.updated(
                validConfigJson(1653L), "W/\"iptv-config-1653\"");

        repository.register("http://192.168.81.140:8080");

        assertEquals("http://192.168.81.140:8080", settings.serverUrl);
        assertEquals("new-device", settings.credentials.getDeviceId());
        assertEquals(LegacySession.State.READY, session.snapshot().getState());
    }

    @Test
    public void playbackDiagnosticUsesSavedTerminalCredentials() {
        prepareRegisteredTerminal();
        PlaybackDiagnostic diagnostic = PlaybackDiagnostic.fixture(
                "session-1",
                "sample",
                "2026-08-21T08:15:30Z",
                "channel-1",
                1,
                "CCTV-1",
                new PlaybackMetrics(1000L, 0, 0L, 0, 0, 1000L, 500L));

        repository.reportPlaybackDiagnostic(diagnostic);

        assertEquals(settings.serverUrl, api.diagnosticServerUrl);
        assertEquals(settings.credentials, api.diagnosticCredentials);
        assertEquals(diagnostic, api.diagnostic);
    }

    @Test
    public void missingServerTerminalIsReRegisteredBeforeConfigRetry() throws Exception {
        prepareRegisteredTerminal();
        cache.replace(validConfigJson(1651L));
        api.configFailure = new TerminalApiException("TERM-01", "missing");
        api.failConfigOnce = true;
        api.registration = new TerminalCredentials("device-2", "token-2");
        api.configResponse = ConfigResponse.updated(
                validConfigJson(1652L), "W/\"iptv-config-1652\"");

        repository.loadCachedThenRefresh();

        assertEquals("device-2", settings.credentials.getDeviceId());
        assertEquals("token-2", settings.credentials.getToken());
        assertEquals(1652L, session.snapshot().getConfig().getVersion());
        assertFalse(session.snapshot().isStale());
    }

    @Test
    public void invalidTokenDoesNotAttemptUnauthenticatedRotation() throws Exception {
        prepareRegisteredTerminal();
        cache.replace(validConfigJson(1651L));
        api.configFailure = new TerminalApiException("AUTH-01", "invalid token");
        api.registration = new TerminalCredentials("device-2", "token-2");

        repository.loadCachedThenRefresh();

        assertEquals("device-1", settings.credentials.getDeviceId());
        assertEquals(0, api.registrationCalls);
        assertTrue(session.snapshot().isStale());
    }

    private void prepareRegisteredTerminal() {
        settings.serverUrl = "http://192.168.81.140:8080";
        settings.credentials = new TerminalCredentials("device-1", "token-1");
    }

    private static String validConfigJson(long version) {
        return "{"
                + "\"version\":" + version + ","
                + "\"etag\":\"W/\\\"iptv-config-" + version + "\\\"\","
                + "\"server_time\":\"2026-08-21T10:00:00Z\","
                + "\"hotel\":null,"
                + "\"channels\":[{"
                + "\"id\":\"channel-1\",\"number\":1,\"name\":\"CCTV-1\","
                + "\"slug\":\"cctv-1\",\"sort_order\":1,\"logo_url\":null,"
                + "\"rtsp_url\":\"rtsp://host/live\",\"hls_url\":null}],"
                + "\"announcements\":[]"
                + "}";
    }

    private static final class MemoryConfigStore implements ConfigStore {
        private String value;
        @Override public String read() { return value; }
        @Override public void replace(String json) { value = json; }
        @Override public void clear() { value = null; }
    }

    private static final class FakeSettings implements SettingsStore {
        private String serverUrl;
        private String installationId = "install-1";
        private TerminalCredentials credentials;
        private String configEtag;
        private long configVersion;

        @Override public String getServerUrl() { return serverUrl; }
        @Override public void saveServerUrl(String input) {
            serverUrl = input.endsWith("/") ? input.substring(0, input.length() - 1) : input;
        }
        @Override public String getOrCreateInstallationId() { return installationId; }
        @Override public TerminalCredentials getCredentials() { return credentials; }
        @Override public void saveCredentials(TerminalCredentials value) { credentials = value; }
        @Override public String getConfigEtag() { return configEtag; }
        @Override public long getConfigVersion() { return configVersion; }
        @Override public void saveConfigMetadata(String etag, long version) {
            configEtag = etag;
            configVersion = version;
        }
        @Override public void clearRegistration() {
            credentials = null;
            configEtag = null;
            configVersion = 0L;
        }
    }

    private static final class FakeTerminalApi implements TerminalApi {
        private TerminalCredentials registration;
        private ConfigResponse configResponse = ConfigResponse.notModified();
        private TerminalApiException configFailure;
        private boolean failConfigOnce;
        private String diagnosticServerUrl;
        private TerminalCredentials diagnosticCredentials;
        private PlaybackDiagnostic diagnostic;
        private int registrationCalls;

        @Override
        public TerminalCredentials register(String serverUrl, String installationId,
                                            String appVersion) throws TerminalApiException {
            registrationCalls++;
            if (registration == null) {
                throw new TerminalApiException("REG-01", "missing fake registration");
            }
            return registration;
        }

        @Override
        public ConfigResponse fetchConfig(String serverUrl, TerminalCredentials credentials,
                                          String etag) throws TerminalApiException {
            if (configFailure != null) {
                if (failConfigOnce) {
                    failConfigOnce = false;
                    TerminalApiException failure = configFailure;
                    configFailure = null;
                    throw failure;
                }
                throw configFailure;
            }
            return configResponse;
        }

        @Override
        public void heartbeat(String serverUrl, TerminalCredentials credentials,
                              String androidVersion, String appVersion, String currentChannelId,
                              Long configurationVersion) {
        }

        @Override
        public WeatherData fetchWeather(String serverUrl, TerminalCredentials credentials) {
            return new WeatherData(false, null, null, null, null, false);
        }

        @Override
        public CatchupRange.Availability fetchCatchupRanges(String serverUrl,
                                                             TerminalCredentials credentials,
                                                             String channelId) throws TerminalApiException {
            throw new TerminalApiException("NET-01", "not used by repository tests");
        }

        @Override
        public CatchupManifest fetchCatchupManifest(String serverUrl, TerminalCredentials credentials,
                                                    String channelId, long startEpochMs)
                throws TerminalApiException {
            throw new TerminalApiException("NET-01", "not used by repository tests");
        }

        @Override
        public void reportPlaybackDiagnostic(String serverUrl, TerminalCredentials credentials,
                                             PlaybackDiagnostic diagnostic) {
            diagnosticServerUrl = serverUrl;
            diagnosticCredentials = credentials;
            this.diagnostic = diagnostic;
        }
    }
}
