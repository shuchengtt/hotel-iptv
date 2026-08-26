package com.example.iptv.legacy.player;

import android.content.Context;
import android.net.TrafficStats;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import com.example.iptv.legacy.BuildConfig;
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
        void onPlayerChanged(ExoPlayer player);
    }

    static final long DIAGNOSTIC_SAMPLE_MILLIS = 30000L;
    static final long SWITCH_COALESCE_MILLIS = 120L;

    private final Context context;
    private final Handler handler;
    private final PlaybackPolicy policy;
    private final PlaybackSourceResolver sourceResolver;
    private final Callback callback;
    private final ChannelSwitchScheduler switchScheduler;
    private final RtspMediaSource.Factory rtspFactory =
            new RtspMediaSource.Factory().setForceUseRtpTcp(true);
    private final HlsMediaSource.Factory hlsFactory =
            new HlsMediaSource.Factory(new DefaultHttpDataSource.Factory());
    private ExoPlayer player;
    private Player.Listener playerListener;
    private AnalyticsListener analyticsListener;
    private PlaybackPolicy.Protocol playerProtocol;
    private Channel channel;
    private PlaybackPolicy.Protocol protocol;
    private int hlsFailures;
    private long generation;
    private long mediaGeneration;
    private boolean switchPending;
    private Runnable retryRunnable;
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
        @Override public void run() {
            emitDiagnostic("sample");
            handler.postDelayed(this, DIAGNOSTIC_SAMPLE_MILLIS);
        }
    };

    public LegacyPlayerController(Context context, Callback callback) {
        this(context, callback, new Handler(Looper.getMainLooper()), new PlaybackPolicy(),
                new PlaybackSourceResolver(
                        BuildConfig.CCTV1_DIAGNOSTIC_HLS_URL,
                        BuildConfig.PREFER_PUBLISHED_HLS));
    }

    LegacyPlayerController(Context context, Callback callback, final Handler handler,
                           PlaybackPolicy policy, PlaybackSourceResolver sourceResolver) {
        this.context = context.getApplicationContext();
        this.callback = callback;
        this.handler = handler;
        this.policy = policy;
        this.sourceResolver = sourceResolver;
        this.switchScheduler = new ChannelSwitchScheduler(new ChannelSwitchScheduler.Poster() {
            @Override public void postDelayed(Runnable runnable, long delayMs) {
                handler.postDelayed(runnable, delayMs);
            }

            @Override public void remove(Runnable runnable) {
                handler.removeCallbacks(runnable);
            }
        }, SWITCH_COALESCE_MILLIS);
        player = createPlayer(PlaybackPolicy.Protocol.HLS);
        playerProtocol = PlaybackPolicy.Protocol.HLS;
    }

    public ExoPlayer getPlayer() {
        return player;
    }

    public void play(final Channel value) {
        finishDiagnostics();
        generation++;
        cancelRetry();
        channel = value;
        hlsFailures = 0;
        final PlaybackSourceResolver.Source source;
        try {
            source = sourceResolver.resolve(value);
        } catch (IllegalArgumentException error) {
            callback.onFailure("SRC-01", error.getMessage());
            return;
        }
        protocol = source.getProtocol();
        switchPending = true;
        callback.onConnecting(value);
        final long expectedGeneration = generation;
        switchScheduler.submit(new Runnable() {
            @Override public void run() {
                if (expectedGeneration != generation || channel != value) return;
                switchPending = false;
                ensurePlayer(source.getProtocol());
                startDiagnostics();
                prepareCurrent(expectedGeneration);
            }
        });
    }

    public void release() {
        finishDiagnostics();
        generation++;
        switchPending = false;
        switchScheduler.cancel();
        cancelRetry();
        handler.removeCallbacks(diagnosticSample);
        if (player != null) {
            player.release();
            player = null;
        }
    }

    private ExoPlayer createPlayer(PlaybackPolicy.Protocol value) {
        DefaultLoadControl loadControl;
        if (value == PlaybackPolicy.Protocol.HLS) {
            loadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(6000, 12000, 1500, 3000)
                    .build();
        } else {
            loadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(3000, 8000, 1000, 2000)
                    .build();
        }
        ExoPlayer created = new ExoPlayer.Builder(context)
                .setLoadControl(loadControl)
                .build();
        return created;
    }

    private void ensurePlayer(PlaybackPolicy.Protocol requiredProtocol) {
        if (player != null && playerProtocol == requiredProtocol) return;
        if (player != null) {
            detachListeners(player);
            player.release();
        }
        player = createPlayer(requiredProtocol);
        playerProtocol = requiredProtocol;
        callback.onPlayerChanged(player);
    }

    private void attachListeners(final ExoPlayer targetPlayer,
                                 final long expectedGeneration,
                                 final long expectedMediaGeneration) {
        detachListeners(targetPlayer);
        playerListener = new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (!acceptCallback(targetPlayer, expectedGeneration,
                        expectedMediaGeneration)) return;
                long now = SystemClock.elapsedRealtime();
                if (state == Player.STATE_BUFFERING) {
                    if (metricsTracker.onBuffering(now)) emitDiagnostic("buffering_start");
                } else if (state == Player.STATE_READY && metricsTracker.isRebuffering()) {
                    metricsTracker.onReady(now);
                    emitDiagnostic("buffering_end");
                }
                if (state == Player.STATE_READY) {
                    callback.onPlaying(channel);
                } else if (state == Player.STATE_ENDED) {
                    handleFailure(PlaybackPolicy.FailureKind.SOURCE, "SRC-01", "直播源已结束");
                }
            }

            @Override public void onPlayerError(PlaybackException error) {
                if (!acceptCallback(targetPlayer, expectedGeneration,
                        expectedMediaGeneration)) return;
                emitDiagnostic("player_error");
                PlaybackPolicy.FailureKind kind = classify(error);
                String code = kind == PlaybackPolicy.FailureKind.DECODER
                        ? "DEC-01" : kind == PlaybackPolicy.FailureKind.SOURCE ? "SRC-01" : "PLY-01";
                handleFailure(kind, code, userDetail(code));
            }
        };
        targetPlayer.addListener(playerListener);
        analyticsListener = new AnalyticsListener() {
            @Override public void onVideoDecoderInitialized(
                    EventTime eventTime, String name, long initializedTimestampMs,
                    long initializationDurationMs) {
                if (!acceptCallback(targetPlayer, expectedGeneration,
                        expectedMediaGeneration)) return;
                decoderName = name;
                updateVideoProfile();
                emitDiagnostic("decoder_initialized");
            }

            @Override public void onVideoInputFormatChanged(
                    EventTime eventTime, Format format, DecoderReuseEvaluation evaluation) {
                if (!acceptCallback(targetPlayer, expectedGeneration,
                        expectedMediaGeneration)) return;
                videoCodec = format.sampleMimeType;
                videoWidth = format.width == Format.NO_VALUE ? null : Integer.valueOf(format.width);
                videoHeight = format.height == Format.NO_VALUE ? null : Integer.valueOf(format.height);
                videoFrameRate = format.frameRate == Format.NO_VALUE
                        ? null : Float.valueOf(format.frameRate);
                updateVideoProfile();
            }

            @Override public void onRenderedFirstFrame(EventTime eventTime, Object output,
                                                        long renderTimeMs) {
                if (!acceptCallback(targetPlayer, expectedGeneration,
                        expectedMediaGeneration) || metricsTracker.hasStartedPlayback()) return;
                metricsTracker.onReady(SystemClock.elapsedRealtime());
                emitDiagnostic("first_frame");
            }

            @Override public void onDroppedVideoFrames(EventTime eventTime, int droppedFrames,
                                                       long elapsedMs) {
                if (!acceptCallback(targetPlayer, expectedGeneration,
                        expectedMediaGeneration)) return;
                metricsTracker.addDroppedFrames(droppedFrames);
                emitDiagnostic("dropped_frames");
            }

            @Override public void onAudioUnderrun(EventTime eventTime, int bufferSize,
                                                  long bufferSizeMs, long elapsedSinceLastFeedMs) {
                if (!acceptCallback(targetPlayer, expectedGeneration,
                        expectedMediaGeneration)) return;
                metricsTracker.onAudioUnderrun();
                emitDiagnostic("audio_underrun");
            }
        };
        targetPlayer.addAnalyticsListener(analyticsListener);
    }

    private boolean acceptCallback(ExoPlayer sourcePlayer, long expectedGeneration,
                                   long expectedMediaGeneration) {
        return sourcePlayer == player && !switchPending && channel != null
                && callbackMatches(generation, mediaGeneration, expectedGeneration,
                        expectedMediaGeneration);
    }

    static boolean callbackMatches(long currentGeneration, long currentMediaGeneration,
                                   long expectedGeneration, long expectedMediaGeneration) {
        return currentGeneration == expectedGeneration
                && currentMediaGeneration == expectedMediaGeneration;
    }

    private void detachListeners(ExoPlayer targetPlayer) {
        if (playerListener != null) {
            targetPlayer.removeListener(playerListener);
            playerListener = null;
        }
        if (analyticsListener != null) {
            targetPlayer.removeAnalyticsListener(analyticsListener);
            analyticsListener = null;
        }
    }

    private void prepareCurrent(long expectedGeneration) {
        if (channel == null || generation != expectedGeneration || player == null) return;
        final PlaybackSourceResolver.Source source;
        try {
            source = sourceResolver.sourceFor(channel, protocol);
        } catch (IllegalArgumentException error) {
            callback.onFailure("SRC-01", error.getMessage());
            return;
        }
        ensurePlayer(source.getProtocol());
        final long expectedMediaGeneration = ++mediaGeneration;
        attachListeners(player, expectedGeneration, expectedMediaGeneration);
        callback.onConnecting(channel);
        MediaItem item = source.getProtocol() == PlaybackPolicy.Protocol.HLS
                ? new MediaItem.Builder().setUri(source.getUrl()).setLiveTargetOffsetMs(6000L).build()
                : MediaItem.fromUri(source.getUrl());
        MediaSource mediaSource = source.getProtocol() == PlaybackPolicy.Protocol.HLS
                ? hlsFactory.createMediaSource(item) : rtspFactory.createMediaSource(item);
        player.setMediaSource(mediaSource);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void handleFailure(PlaybackPolicy.FailureKind kind, String code, String detail) {
        if (channel == null || player == null) return;
        mediaGeneration++;
        callback.onFailure(code, detail);
        if (protocol == PlaybackPolicy.Protocol.HLS) hlsFailures++;
        final PlaybackPolicy.Action action = policy.afterFailure(
                protocol, hlsFailures, channel.getRtspUrl() != null, kind);
        if (action == PlaybackPolicy.Action.STOP_WITH_ERROR) {
            player.stop();
            return;
        }
        final long expectedGeneration = generation;
        retryRunnable = new Runnable() {
            @Override public void run() {
                retryRunnable = null;
                if (generation != expectedGeneration || channel == null) return;
                if (action == PlaybackPolicy.Action.FALLBACK_RTSP) {
                    protocol = PlaybackPolicy.Protocol.RTSP;
                    ensurePlayer(protocol);
                }
                prepareCurrent(expectedGeneration);
            }
        };
        handler.postDelayed(retryRunnable, policy.retryDelayMillis(action));
    }

    private void cancelRetry() {
        if (retryRunnable != null) {
            handler.removeCallbacks(retryRunnable);
            retryRunnable = null;
        }
    }

    private void startDiagnostics() {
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
        handler.removeCallbacks(diagnosticSample);
        handler.postDelayed(diagnosticSample, DIAGNOSTIC_SAMPLE_MILLIS);
    }

    private void finishDiagnostics() {
        if (diagnosticSessionId != null) emitDiagnostic("stop");
        diagnosticSessionId = null;
        handler.removeCallbacks(diagnosticSample);
    }

    private void updateVideoProfile() {
        videoProfile = new VideoProfile(decoderName, DecoderClassifier.classify(decoderName),
                videoCodec, videoWidth, videoHeight, videoFrameRate);
    }

    private void emitDiagnostic(String event) {
        if (channel == null || diagnosticSessionId == null || player == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!diagnosticGate.shouldEmit(event, now)) return;
        PlaybackMetrics metrics = metricsTracker.snapshot(
                receivedBytes(), player.getTotalBufferedDuration(), now);
        callback.onDiagnostic(new PlaybackDiagnostic(
                diagnosticSessionId, event, utcNow(), channel.getId(), channel.getNumber(),
                channel.getName(), deviceProfile, videoProfile, metrics));
    }

    private static PlaybackPolicy.FailureKind classify(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String name = current.getClass().getName();
            if (name.contains("DecoderInitializationException") || name.contains("MediaCodec")) {
                return PlaybackPolicy.FailureKind.DECODER;
            }
            if (current instanceof SocketTimeoutException) return PlaybackPolicy.FailureKind.SOURCE;
            current = current.getCause();
        }
        return PlaybackPolicy.FailureKind.SESSION;
    }

    private static String userDetail(String code) {
        if ("DEC-01".equals(code)) return "设备无法初始化视频解码器";
        if ("SRC-01".equals(code)) return "直播源暂时不可用";
        return "直播会话连接失败";
    }

    private static long receivedBytes() {
        return TrafficStats.getUidRxBytes(Process.myUid());
    }

    private static DeviceProfile currentDeviceProfile() {
        return new DeviceProfile(buildValue(Build.MANUFACTURER), buildValue(Build.MODEL),
                buildValue(Build.HARDWARE), buildValue(Build.BOARD), buildValue(Build.CPU_ABI),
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
