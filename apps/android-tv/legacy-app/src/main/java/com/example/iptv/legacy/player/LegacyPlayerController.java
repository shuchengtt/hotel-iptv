package com.example.iptv.legacy.player;

import android.content.Context;
import android.net.TrafficStats;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import com.example.iptv.legacy.model.Channel;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.analytics.AnalyticsListener;
import com.google.android.exoplayer2.decoder.DecoderReuseEvaluation;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.source.rtsp.RtspMediaSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;

import java.net.SocketTimeoutException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

public final class LegacyPlayerController {
    public interface Callback {
        void onConnecting(Channel channel);
        void onPlaying(Channel channel);
        void onFailure(String code, String detail);
        void onDiagnostic(PlaybackDiagnostic diagnostic);
    }

    static final long DIAGNOSTIC_SAMPLE_MILLIS = 30000L;

    private final ExoPlayer player;
    private final Handler handler;
    private final PlaybackPolicy policy;
    private final Callback callback;
    private final RtspMediaSource.Factory rtspFactory =
            new RtspMediaSource.Factory().setForceUseRtpTcp(true);
    private final HlsMediaSource.Factory hlsFactory =
            new HlsMediaSource.Factory(new DefaultHttpDataSource.Factory());
    private Channel channel;
    private PlaybackPolicy.Protocol protocol;
    private int rtspFailures;
    private long generation;
    private final PlaybackMetricsTracker metricsTracker = new PlaybackMetricsTracker();
    private final DiagnosticEventGate diagnosticGate = new DiagnosticEventGate(10000L);
    private final DeviceProfile deviceProfile = currentDeviceProfile();
    private VideoProfile videoProfile = VideoProfile.unknown();
    private String diagnosticSessionId;
    private String decoderName;
    private String videoCodec;
    private Integer videoWidth;
    private Integer videoHeight;
    private Float videoFrameRate;
    private final Runnable diagnosticSample = new Runnable() {
        @Override
        public void run() {
            emitDiagnostic("sample");
            handler.postDelayed(this, DIAGNOSTIC_SAMPLE_MILLIS);
        }
    };

    public LegacyPlayerController(Context context, Callback callback) {
        this(context, callback, new Handler(Looper.getMainLooper()), new PlaybackPolicy());
    }

    LegacyPlayerController(Context context, Callback callback, Handler handler,
                           PlaybackPolicy policy) {
        this.callback = callback;
        this.handler = handler;
        this.policy = policy;
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(2000, 8000, 1500, 2000)
                .build();
        player = new ExoPlayer.Builder(context)
                .setLoadControl(loadControl)
                .build();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                long now = SystemClock.elapsedRealtime();
                if (state == Player.STATE_BUFFERING) {
                    if (metricsTracker.onBuffering(now)) {
                        emitDiagnostic("buffering_start");
                    }
                } else if (state == Player.STATE_READY && metricsTracker.isRebuffering()) {
                    metricsTracker.onReady(now);
                    emitDiagnostic("buffering_end");
                }
                if (state == Player.STATE_READY && channel != null) {
                    LegacyPlayerController.this.callback.onPlaying(channel);
                } else if (state == Player.STATE_ENDED && channel != null) {
                    handleFailure(PlaybackPolicy.FailureKind.SOURCE,
                            "SRC-01", "直播源已结束");
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                emitDiagnostic("player_error");
                PlaybackPolicy.FailureKind kind = classify(error);
                String code = kind == PlaybackPolicy.FailureKind.DECODER
                        ? "DEC-01"
                        : kind == PlaybackPolicy.FailureKind.SOURCE ? "SRC-01" : "PLY-01";
                handleFailure(kind, code, userDetail(code));
            }
        });
        player.addAnalyticsListener(new AnalyticsListener() {
            @Override
            public void onVideoDecoderInitialized(EventTime eventTime, String name,
                                                  long initializedTimestampMs,
                                                  long initializationDurationMs) {
                decoderName = name;
                updateVideoProfile();
                emitDiagnostic("decoder_initialized");
            }

            @Override
            public void onVideoInputFormatChanged(EventTime eventTime, Format format,
                                                  DecoderReuseEvaluation decoderReuseEvaluation) {
                videoCodec = format.sampleMimeType;
                videoWidth = format.width == Format.NO_VALUE ? null : Integer.valueOf(format.width);
                videoHeight = format.height == Format.NO_VALUE ? null : Integer.valueOf(format.height);
                videoFrameRate = format.frameRate == Format.NO_VALUE
                        ? null : Float.valueOf(format.frameRate);
                updateVideoProfile();
            }

            @Override
            public void onRenderedFirstFrame(EventTime eventTime, Object output,
                                             long renderTimeMs) {
                if (!metricsTracker.hasStartedPlayback()) {
                    metricsTracker.onReady(SystemClock.elapsedRealtime());
                    emitDiagnostic("first_frame");
                }
            }

            @Override
            public void onDroppedVideoFrames(EventTime eventTime, int droppedFrames,
                                             long elapsedMs) {
                metricsTracker.addDroppedFrames(droppedFrames);
                emitDiagnostic("dropped_frames");
            }

            @Override
            public void onAudioUnderrun(EventTime eventTime, int bufferSize,
                                        long bufferSizeMs, long elapsedSinceLastFeedMs) {
                metricsTracker.onAudioUnderrun();
                emitDiagnostic("audio_underrun");
            }
        });
    }

    public ExoPlayer getPlayer() {
        return player;
    }

    public void play(Channel value) {
        if (channel != null && diagnosticSessionId != null) {
            emitDiagnostic("stop");
        }
        generation++;
        handler.removeCallbacksAndMessages(null);
        channel = value;
        rtspFailures = 0;
        protocol = value.getRtspUrl() == null
                ? PlaybackPolicy.Protocol.HLS : PlaybackPolicy.Protocol.RTSP;
        diagnosticSessionId = UUID.randomUUID().toString();
        decoderName = null;
        videoCodec = null;
        videoWidth = null;
        videoHeight = null;
        videoFrameRate = null;
        videoProfile = VideoProfile.unknown();
        diagnosticGate.reset();
        metricsTracker.start(SystemClock.elapsedRealtime(), receivedBytes());
        emitDiagnostic("start");
        handler.postDelayed(diagnosticSample, DIAGNOSTIC_SAMPLE_MILLIS);
        prepareCurrent(generation);
    }

    public void release() {
        emitDiagnostic("stop");
        generation++;
        handler.removeCallbacksAndMessages(null);
        player.release();
    }

    private void prepareCurrent(long expectedGeneration) {
        if (channel == null || generation != expectedGeneration) {
            return;
        }
        String url = protocol == PlaybackPolicy.Protocol.RTSP
                ? channel.getRtspUrl() : channel.getHlsUrl();
        if (url == null) {
            callback.onFailure("SRC-01", "频道没有可用的本地播放地址");
            return;
        }
        callback.onConnecting(channel);
        MediaItem item = MediaItem.fromUri(url);
        MediaSource source = protocol == PlaybackPolicy.Protocol.RTSP
                ? rtspFactory.createMediaSource(item)
                : hlsFactory.createMediaSource(item);
        player.setMediaSource(source);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void handleFailure(PlaybackPolicy.FailureKind kind, String code, String detail) {
        if (channel == null) {
            return;
        }
        callback.onFailure(code, detail);
        if (protocol == PlaybackPolicy.Protocol.RTSP) {
            rtspFailures++;
        }
        final PlaybackPolicy.Action action = policy.afterFailure(
                protocol,
                rtspFailures,
                channel.getHlsUrl() != null,
                kind);
        if (action == PlaybackPolicy.Action.STOP_WITH_ERROR) {
            player.stop();
            return;
        }
        final long expectedGeneration = generation;
        long delay = policy.retryDelayMillis(rtspFailures);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (generation != expectedGeneration || channel == null) {
                    return;
                }
                if (action == PlaybackPolicy.Action.FALLBACK_HLS) {
                    protocol = PlaybackPolicy.Protocol.HLS;
                }
                prepareCurrent(expectedGeneration);
            }
        }, delay);
    }

    private static PlaybackPolicy.FailureKind classify(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String name = current.getClass().getName();
            if (name.contains("DecoderInitializationException")
                    || name.contains("MediaCodec")) {
                return PlaybackPolicy.FailureKind.DECODER;
            }
            if (current instanceof SocketTimeoutException) {
                return PlaybackPolicy.FailureKind.SOURCE;
            }
            current = current.getCause();
        }
        return PlaybackPolicy.FailureKind.SESSION;
    }

    private static String userDetail(String code) {
        if ("DEC-01".equals(code)) {
            return "设备无法初始化视频解码器";
        }
        if ("SRC-01".equals(code)) {
            return "直播源暂时不可用";
        }
        return "直播会话连接失败";
    }

    private void updateVideoProfile() {
        videoProfile = new VideoProfile(
                decoderName,
                DecoderClassifier.classify(decoderName),
                videoCodec,
                videoWidth,
                videoHeight,
                videoFrameRate);
    }

    private void emitDiagnostic(String event) {
        if (channel == null || diagnosticSessionId == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!diagnosticGate.shouldEmit(event, now)) {
            return;
        }
        PlaybackMetrics metrics = metricsTracker.snapshot(
                receivedBytes(), player.getTotalBufferedDuration(), now);
        callback.onDiagnostic(new PlaybackDiagnostic(
                diagnosticSessionId,
                event,
                utcNow(),
                channel.getId(),
                channel.getNumber(),
                channel.getName(),
                deviceProfile,
                videoProfile,
                metrics));
    }

    private static long receivedBytes() {
        return TrafficStats.getUidRxBytes(Process.myUid());
    }

    private static DeviceProfile currentDeviceProfile() {
        return new DeviceProfile(
                buildValue(Build.MANUFACTURER),
                buildValue(Build.MODEL),
                buildValue(Build.HARDWARE),
                buildValue(Build.BOARD),
                buildValue(Build.CPU_ABI),
                Build.VERSION.SDK_INT);
    }

    private static String buildValue(String value) {
        return value == null || value.trim().length() == 0 ? "unknown" : value.trim();
    }

    private static String utcNow() {
        SimpleDateFormat format = new SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }
}
