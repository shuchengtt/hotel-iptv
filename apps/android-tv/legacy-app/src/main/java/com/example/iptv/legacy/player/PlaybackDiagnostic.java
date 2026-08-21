package com.example.iptv.legacy.player;

import org.json.JSONException;
import org.json.JSONObject;

public final class PlaybackDiagnostic {
    private final String sessionId;
    private final String event;
    private final String capturedAt;
    private final String channelId;
    private final int channelNumber;
    private final String channelName;
    private final DeviceProfile device;
    private final VideoProfile video;
    private final PlaybackMetrics metrics;

    public PlaybackDiagnostic(String sessionId, String event, String capturedAt,
                              String channelId, int channelNumber, String channelName,
                              DeviceProfile device, VideoProfile video, PlaybackMetrics metrics) {
        this.sessionId = sessionId;
        this.event = event;
        this.capturedAt = capturedAt;
        this.channelId = channelId;
        this.channelNumber = channelNumber;
        this.channelName = channelName;
        this.device = device;
        this.video = video;
        this.metrics = metrics;
    }

    public static PlaybackDiagnostic fixture(String sessionId, String event, String capturedAt,
                                             String channelId, int channelNumber,
                                             String channelName, PlaybackMetrics metrics) {
        return new PlaybackDiagnostic(
                sessionId,
                event,
                capturedAt,
                channelId,
                channelNumber,
                channelName,
                new DeviceProfile("unknown", "unknown", "unknown", "unknown", "unknown", 19),
                VideoProfile.unknown(),
                metrics);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject channelJson = new JSONObject();
        channelJson.put("id", channelId);
        channelJson.put("number", channelNumber);
        channelJson.put("name", channelName);

        JSONObject deviceJson = new JSONObject();
        deviceJson.put("manufacturer", device.getManufacturer());
        deviceJson.put("model", device.getModel());
        deviceJson.put("hardware", device.getHardware());
        deviceJson.put("board", device.getBoard());
        deviceJson.put("cpu_abi", device.getCpuAbi());
        deviceJson.put("api_level", device.getApiLevel());

        JSONObject videoJson = new JSONObject();
        videoJson.put("decoder_name", nullable(video.getDecoderName()));
        videoJson.put("decoder_kind", video.getDecoderKind());
        videoJson.put("codec", nullable(video.getCodec()));
        videoJson.put("width", nullable(video.getWidth()));
        videoJson.put("height", nullable(video.getHeight()));
        videoJson.put("frame_rate", nullable(video.getFrameRate()));

        JSONObject metricsJson = new JSONObject();
        metricsJson.put("startup_ms", nullable(metrics.getStartupMs()));
        metricsJson.put("rebuffer_count", metrics.getRebufferCount());
        metricsJson.put("rebuffer_ms", metrics.getRebufferMs());
        metricsJson.put("dropped_frames", metrics.getDroppedFrames());
        metricsJson.put("audio_underruns", metrics.getAudioUnderruns());
        metricsJson.put("received_bytes", metrics.getReceivedBytes());
        metricsJson.put("buffered_duration_ms", metrics.getBufferedDurationMs());

        JSONObject root = new JSONObject();
        root.put("session_id", sessionId);
        root.put("event", event);
        root.put("captured_at", capturedAt);
        root.put("channel", channelJson);
        root.put("device", deviceJson);
        root.put("video", videoJson);
        root.put("metrics", metricsJson);
        return root;
    }

    public String getEvent() { return event; }
    public VideoProfile getVideo() { return video; }
    public PlaybackMetrics getMetrics() { return metrics; }

    private static Object nullable(Object value) {
        return value == null ? JSONObject.NULL : value;
    }
}
