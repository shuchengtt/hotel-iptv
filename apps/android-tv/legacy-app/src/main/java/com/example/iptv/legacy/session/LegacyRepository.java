package com.example.iptv.legacy.session;

import com.example.iptv.legacy.data.ConfigJsonParser;
import com.example.iptv.legacy.data.ConfigPushClient;
import com.example.iptv.legacy.data.ConfigResponse;
import com.example.iptv.legacy.data.ConfigStore;
import com.example.iptv.legacy.data.ConfigValidationException;
import com.example.iptv.legacy.data.SettingsStore;
import com.example.iptv.legacy.data.TerminalApi;
import com.example.iptv.legacy.data.TerminalApiException;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.WeatherData;
import com.example.iptv.legacy.player.PlaybackDiagnostic;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class LegacyRepository {
    private final SettingsStore settings;
    private final ConfigStore cache;
    private final TerminalApi api;
    private final ConfigJsonParser parser;
    private final LegacySession session;
    private final Executor executor;
    private final Executor diagnosticExecutor;
    private final ScheduledExecutorService scheduler;
    private final ConfigPushClient pushClient;
    private final String appVersion;
    private final String androidVersion;
    private final AtomicBoolean refreshQueued = new AtomicBoolean(false);
    private ScheduledFuture<?> heartbeatTask;
    private ScheduledFuture<?> weatherTask;
    private ScheduledFuture<?> pollingTask;
    private volatile String currentChannelId;

    public LegacyRepository(SettingsStore settings, ConfigStore cache, TerminalApi api,
                            ConfigJsonParser parser, LegacySession session, Executor executor) {
        this(settings, cache, api, parser, session, executor, executor,
                null, null, "legacy", "4.4.2");
    }

    public LegacyRepository(SettingsStore settings, ConfigStore cache, TerminalApi api,
                            ConfigJsonParser parser, LegacySession session, Executor executor,
                            Executor diagnosticExecutor,
                            ScheduledExecutorService scheduler, ConfigPushClient pushClient,
                            String appVersion, String androidVersion) {
        this.settings = settings;
        this.cache = cache;
        this.api = api;
        this.parser = parser;
        this.session = session;
        this.executor = executor;
        this.diagnosticExecutor = diagnosticExecutor;
        this.scheduler = scheduler;
        this.pushClient = pushClient;
        this.appVersion = appVersion;
        this.androidVersion = androidVersion;
    }

    public void loadCachedThenRefresh() {
        executor.execute(new Runnable() {
            @Override public void run() { loadCachedThenRefreshNow(); }
        });
    }

    public void register(final String serverUrl) {
        session.publish(LegacySession.Snapshot.loading());
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    settings.saveServerUrl(serverUrl);
                    TerminalCredentials credentials = settings.getCredentials();
                    if (credentials == null) {
                        credentials = api.register(
                                settings.getServerUrl(),
                                settings.getOrCreateInstallationId(),
                                appVersion);
                        settings.saveCredentials(credentials);
                    }
                    loadCachedThenRefreshNow();
                } catch (Exception error) {
                    publishFailure(error);
                }
            }
        });
    }

    public void changeServer(final String serverUrl) {
        stopBackgroundWork();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    settings.saveServerUrl(serverUrl);
                    session.publish(LegacySession.Snapshot.needsSetup());
                } catch (Exception error) {
                    publishFailure(error);
                }
            }
        });
    }

    public void refresh() {
        if (!refreshQueued.compareAndSet(false, true)) {
            return;
        }
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    refreshNow();
                } finally {
                    refreshQueued.set(false);
                }
            }
        });
    }

    public synchronized void startBackgroundWork() {
        if (scheduler == null || pushClient == null || heartbeatTask != null) {
            return;
        }
        final String serverUrl = settings.getServerUrl();
        final TerminalCredentials credentials = settings.getCredentials();
        if (serverUrl == null || credentials == null) {
            return;
        }
        try {
            pushClient.start(serverUrl, credentials, new ConfigPushClient.Listener() {
                @Override
                public void onPublished(long version) {
                    PublishedConfig config = session.snapshot().getConfig();
                    long current = config == null ? 0L : config.getVersion();
                    if (RefreshDecision.shouldFetch(current, version)) {
                        refresh();
                    }
                }

                @Override public void onConnectionChanged(boolean connected) { }
            });
        } catch (TerminalApiException ignored) {
            // Periodic polling remains active when push setup fails.
        }
        heartbeatTask = scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() { sendHeartbeat(); }
        }, 0L, 30L, TimeUnit.SECONDS);
        weatherTask = scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() { refreshWeather(); }
        }, 0L, 10L, TimeUnit.MINUTES);
        pollingTask = scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() { refresh(); }
        }, 60L, 60L, TimeUnit.SECONDS);
    }

    public synchronized void stopBackgroundWork() {
        cancel(heartbeatTask);
        cancel(weatherTask);
        cancel(pollingTask);
        heartbeatTask = null;
        weatherTask = null;
        pollingTask = null;
        if (pushClient != null) {
            pushClient.stop();
        }
    }

    public void setCurrentChannelId(String channelId) {
        currentChannelId = channelId;
    }

    public void reportPlaybackDiagnostic(final PlaybackDiagnostic diagnostic) {
        diagnosticExecutor.execute(new Runnable() {
            @Override
            public void run() {
                String serverUrl = settings.getServerUrl();
                TerminalCredentials credentials = settings.getCredentials();
                if (serverUrl == null || credentials == null) {
                    return;
                }
                try {
                    api.reportPlaybackDiagnostic(serverUrl, credentials, diagnostic);
                } catch (TerminalApiException ignored) {
                    // Diagnostics must never interrupt live playback.
                }
            }
        });
    }

    private void loadCachedThenRefreshNow() {
        if (settings.getServerUrl() == null) {
            session.publish(LegacySession.Snapshot.needsSetup());
            return;
        }
        if (settings.getCredentials() == null) {
            session.publish(LegacySession.Snapshot.needsSetup());
            return;
        }

        PublishedConfig cached = readCached();
        if (cached != null) {
            session.publish(LegacySession.Snapshot.ready(cached, null, true, null, null));
        } else {
            session.publish(LegacySession.Snapshot.loading());
        }
        refreshNow();
    }

    private PublishedConfig readCached() {
        try {
            String json = cache.read();
            return json == null ? null : parser.parse(json);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void refreshNow() {
        String serverUrl = settings.getServerUrl();
        TerminalCredentials credentials = settings.getCredentials();
        if (serverUrl == null || credentials == null) {
            session.publish(LegacySession.Snapshot.needsSetup());
            return;
        }
        try {
            fetchAndApply(serverUrl, credentials);
        } catch (TerminalApiException error) {
            if ("AUTH-01".equals(error.getCode())) {
                try {
                    TerminalCredentials replacement = api.register(
                            serverUrl,
                            settings.getOrCreateInstallationId(),
                            appVersion);
                    settings.saveCredentials(replacement);
                    fetchAndApply(serverUrl, replacement);
                    stopBackgroundWork();
                    startBackgroundWork();
                    return;
                } catch (Exception recoveryError) {
                    publishFailure(recoveryError);
                    return;
                }
            }
            publishFailure(error);
        } catch (Exception error) {
            publishFailure(error);
        }
    }

    private void fetchAndApply(String serverUrl, TerminalCredentials credentials)
            throws TerminalApiException, IOException, ConfigValidationException {
        ConfigResponse response = api.fetchConfig(
                serverUrl, credentials, settings.getConfigEtag());
        LegacySession.Snapshot current = session.snapshot();
        if (response.getStatus() == ConfigResponse.Status.NOT_MODIFIED) {
            if (current.getConfig() == null) {
                response = api.fetchConfig(serverUrl, credentials, null);
            } else {
                session.publish(LegacySession.Snapshot.ready(
                        current.getConfig(), current.getWeather(), false, null, null));
                return;
            }
        }
        applyUpdated(response);
    }

    private void applyUpdated(ConfigResponse response) throws IOException,
            ConfigValidationException, TerminalApiException {
        if (response.getStatus() != ConfigResponse.Status.UPDATED || response.getBody() == null) {
            throw new TerminalApiException("CFG-01", "服务器没有返回可用配置");
        }
        PublishedConfig config = parser.parse(response.getBody());
        if (!config.getEtag().equals(response.getEtag())) {
            throw new TerminalApiException("CFG-01", "配置 ETag 与响应头不一致");
        }
        PublishedConfig currentConfig = session.snapshot().getConfig();
        long currentVersion = currentConfig == null ? 0L : currentConfig.getVersion();
        if (!RefreshDecision.shouldAccept(currentVersion, config.getVersion())) {
            throw new TerminalApiException("CFG-01", "服务器返回了旧版本配置");
        }
        cache.replace(response.getBody());
        settings.saveConfigMetadata(config.getEtag(), config.getVersion());
        session.publish(LegacySession.Snapshot.ready(config, null, false, null, null));
    }

    private void sendHeartbeat() {
        String serverUrl = settings.getServerUrl();
        TerminalCredentials credentials = settings.getCredentials();
        if (serverUrl == null || credentials == null) {
            return;
        }
        PublishedConfig config = session.snapshot().getConfig();
        try {
            api.heartbeat(
                    serverUrl,
                    credentials,
                    androidVersion,
                    appVersion,
                    currentChannelId,
                    config == null ? null : Long.valueOf(config.getVersion()));
        } catch (TerminalApiException ignored) {
            // A later heartbeat retries; playback and cached content stay available.
        }
    }

    private void refreshWeather() {
        String serverUrl = settings.getServerUrl();
        TerminalCredentials credentials = settings.getCredentials();
        LegacySession.Snapshot current = session.snapshot();
        if (serverUrl == null || credentials == null || current.getConfig() == null) {
            return;
        }
        try {
            WeatherData weather = api.fetchWeather(serverUrl, credentials);
            LegacySession.Snapshot latest = session.snapshot();
            if (latest.getConfig() != null) {
                session.publish(LegacySession.Snapshot.ready(
                        latest.getConfig(), weather, latest.isStale(),
                        latest.getErrorCode(), latest.getErrorMessage()));
            }
        } catch (TerminalApiException ignored) {
            // Existing weather remains visible until the next scheduled refresh.
        }
    }

    private void publishFailure(Exception error) {
        LegacySession.Snapshot current = session.snapshot();
        String code = error instanceof TerminalApiException
                ? ((TerminalApiException) error).getCode() : "CFG-01";
        String message = error.getMessage() == null ? "配置暂时不可用" : error.getMessage();
        if (current.getConfig() != null) {
            session.publish(LegacySession.Snapshot.ready(
                    current.getConfig(), current.getWeather(), true, code, message));
        } else {
            session.publish(LegacySession.Snapshot.unavailable(code, message));
        }
    }

    private static void cancel(ScheduledFuture<?> task) {
        if (task != null) {
            task.cancel(false);
        }
    }
}
