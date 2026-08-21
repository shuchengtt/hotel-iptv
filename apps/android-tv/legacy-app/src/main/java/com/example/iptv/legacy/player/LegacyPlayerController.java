package com.example.iptv.legacy.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.example.iptv.legacy.model.Channel;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.source.rtsp.RtspMediaSource;
import com.google.android.exoplayer2.upstream.DefaultHttpDataSource;

import java.net.SocketTimeoutException;

public final class LegacyPlayerController {
    public interface Callback {
        void onConnecting(Channel channel);
        void onPlaying(Channel channel);
        void onFailure(String code, String detail);
    }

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
                if (state == Player.STATE_READY && channel != null) {
                    LegacyPlayerController.this.callback.onPlaying(channel);
                } else if (state == Player.STATE_ENDED && channel != null) {
                    handleFailure(PlaybackPolicy.FailureKind.SOURCE,
                            "SRC-01", "直播源已结束");
                }
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                PlaybackPolicy.FailureKind kind = classify(error);
                String code = kind == PlaybackPolicy.FailureKind.DECODER
                        ? "DEC-01"
                        : kind == PlaybackPolicy.FailureKind.SOURCE ? "SRC-01" : "PLY-01";
                handleFailure(kind, code, userDetail(code));
            }
        });
    }

    public ExoPlayer getPlayer() {
        return player;
    }

    public void play(Channel value) {
        generation++;
        handler.removeCallbacksAndMessages(null);
        channel = value;
        rtspFailures = 0;
        protocol = value.getRtspUrl() == null
                ? PlaybackPolicy.Protocol.HLS : PlaybackPolicy.Protocol.RTSP;
        prepareCurrent(generation);
    }

    public void release() {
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
}
