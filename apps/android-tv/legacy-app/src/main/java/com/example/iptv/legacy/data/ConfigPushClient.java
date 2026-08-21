package com.example.iptv.legacy.data;

import com.example.iptv.legacy.model.TerminalCredentials;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public final class ConfigPushClient {
    public interface Listener {
        void onPublished(long version);
        void onConnectionChanged(boolean connected);
    }

    private final OkHttpClient client;
    private final PushEventParser parser;
    private final ScheduledExecutorService scheduler;
    private WebSocket socket;
    private ScheduledFuture<?> pingTask;
    private ScheduledFuture<?> reconnectTask;
    private String serverUrl;
    private TerminalCredentials credentials;
    private Listener listener;
    private long generation;
    private boolean running;

    public ConfigPushClient() {
        this(new OkHttpClient(), new PushEventParser(),
                Executors.newSingleThreadScheduledExecutor());
    }

    ConfigPushClient(OkHttpClient client, PushEventParser parser,
                     ScheduledExecutorService scheduler) {
        this.client = client;
        this.parser = parser;
        this.scheduler = scheduler;
    }

    public synchronized void start(String serverUrl, TerminalCredentials credentials,
                                   Listener listener) throws TerminalApiException {
        stopLocked();
        this.serverUrl = ServerAddress.normalize(serverUrl);
        this.credentials = credentials;
        this.listener = listener;
        this.running = true;
        this.generation++;
        connect(this.generation);
    }

    public synchronized void stop() {
        stopLocked();
        generation++;
    }

    private void stopLocked() {
        running = false;
        cancel(pingTask);
        pingTask = null;
        cancel(reconnectTask);
        reconnectTask = null;
        if (socket != null) {
            socket.close(1000, "client closing");
            socket = null;
        }
        if (listener != null) {
            listener.onConnectionChanged(false);
        }
        listener = null;
    }

    private synchronized void connect(final long expectedGeneration)
            throws TerminalApiException {
        if (!isCurrent(expectedGeneration)) {
            return;
        }
        Request request = new Request.Builder()
                .url(buildWebSocketUrl(serverUrl, credentials))
                .build();
        socket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                synchronized (ConfigPushClient.this) {
                    if (!isCurrent(expectedGeneration)) {
                        webSocket.close(1000, "stale connection");
                        return;
                    }
                    if (listener != null) {
                        listener.onConnectionChanged(true);
                    }
                    startPing(webSocket, expectedGeneration);
                }
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                Long version = parser.publishedVersion(text);
                synchronized (ConfigPushClient.this) {
                    if (version != null && isCurrent(expectedGeneration) && listener != null) {
                        listener.onPublished(version.longValue());
                    }
                }
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                handleDisconnect(expectedGeneration);
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable error, Response response) {
                handleDisconnect(expectedGeneration);
            }
        });
    }

    private synchronized void startPing(final WebSocket webSocket,
                                        final long expectedGeneration) {
        cancel(pingTask);
        pingTask = scheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                synchronized (ConfigPushClient.this) {
                    if (!isCurrent(expectedGeneration)
                            || !webSocket.send("{\"type\":\"ping\"}")) {
                        cancel(pingTask);
                        pingTask = null;
                    }
                }
            }
        }, 30L, 30L, TimeUnit.SECONDS);
    }

    private synchronized void handleDisconnect(final long expectedGeneration) {
        if (!isCurrent(expectedGeneration)) {
            return;
        }
        cancel(pingTask);
        pingTask = null;
        socket = null;
        if (listener != null) {
            listener.onConnectionChanged(false);
        }
        cancel(reconnectTask);
        reconnectTask = scheduler.schedule(new Runnable() {
            @Override
            public void run() {
                synchronized (ConfigPushClient.this) {
                    try {
                        connect(expectedGeneration);
                    } catch (TerminalApiException ignored) {
                        handleDisconnect(expectedGeneration);
                    }
                }
            }
        }, 5L, TimeUnit.SECONDS);
    }

    private boolean isCurrent(long expectedGeneration) {
        return running && generation == expectedGeneration;
    }

    private static void cancel(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    static String buildWebSocketUrl(String serverUrl, TerminalCredentials credentials)
            throws TerminalApiException {
        String normalized;
        try {
            normalized = ServerAddress.normalize(serverUrl);
        } catch (IllegalArgumentException error) {
            throw new TerminalApiException("CFG-01", error.getMessage(), error);
        }
        String websocketUrl = normalized.startsWith("https://")
                ? "wss://" + normalized.substring("https://".length())
                : "ws://" + normalized.substring("http://".length());
        try {
            return websocketUrl + "/ws/terminal?device_id="
                    + URLEncoder.encode(credentials.getDeviceId(), "UTF-8")
                    + "&token=" + URLEncoder.encode(credentials.getToken(), "UTF-8");
        } catch (UnsupportedEncodingException error) {
            throw new TerminalApiException("CFG-01", "设备不支持 UTF-8 编码", error);
        }
    }
}
