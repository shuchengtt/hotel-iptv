package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.model.Channel;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.player.ChannelNavigator;
import com.example.iptv.legacy.player.LegacyPlayerController;
import com.example.iptv.legacy.player.LivePlayerOwnership;
import com.example.iptv.legacy.player.NumericChannelEntry;
import com.example.iptv.legacy.player.PlaybackDiagnostic;
import com.example.iptv.legacy.player.PlaybackMetrics;
import com.example.iptv.legacy.player.VideoProfile;
import com.google.android.exoplayer2.ui.PlayerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class LiveTvActivity extends Activity implements LegacyPlayerController.Callback {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final NumericChannelEntry numericEntry = new NumericChannelEntry(2000L);
    private final List<Channel> channels = new ArrayList<Channel>();
    private LegacyIptvApplication application;
    private LegacyPlayerController controller;
    private final LivePlayerOwnership liveOwnership = new LivePlayerOwnership();
    private PlayerView playerView;
    private TextView channelOsd;
    private TextView playbackStatus;
    private TextView numericOsd;
    private TextView diagnostics;
    private View channelPanel;
    private LinearLayout channelContainer;
    private int currentIndex;
    private final Runnable commitNumeric = new Runnable() {
        @Override
        public void run() {
            Integer number = numericEntry.commitIfDue(System.currentTimeMillis());
            if (number == null) {
                return;
            }
            numericOsd.setVisibility(View.GONE);
            int index = ChannelNavigator.indexForNumber(channels, number.intValue());
            if (index >= 0) {
                switchTo(index);
            } else {
                showFailure("PLY-01", "未找到频道 " + number);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_live_tv);
        application = (LegacyIptvApplication) getApplication();
        playerView = (PlayerView) findViewById(R.id.live_player);
        playerView.setUseController(false);
        playerView.setKeepContentOnPlayerReset(true);
        channelOsd = (TextView) findViewById(R.id.live_channel_osd);
        playbackStatus = (TextView) findViewById(R.id.live_status);
        numericOsd = (TextView) findViewById(R.id.live_numeric);
        diagnostics = (TextView) findViewById(R.id.live_diagnostics);
        channelPanel = findViewById(R.id.live_channel_panel);
        channelContainer = (LinearLayout) findViewById(R.id.live_channel_container);
        findViewById(R.id.live_catchup).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { openCatchup(); }
        });
        PublishedConfig config = application.getSession().snapshot().getConfig();
        if (config != null) {
            channels.addAll(config.getChannels());
        }
        Collections.sort(channels, new Comparator<Channel>() {
            @Override public int compare(Channel left, Channel right) {
                if (left.getSortOrder() != right.getSortOrder()) {
                    return left.getSortOrder() < right.getSortOrder() ? -1 : 1;
                }
                return left.getNumber() < right.getNumber() ? -1
                        : left.getNumber() == right.getNumber() ? 0 : 1;
            }
        });
        buildChannelList();
        if (channels.isEmpty()) {
            showFailure("CFG-01", getString(R.string.no_live_channels));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!channels.isEmpty() && controller == null) {
            final LegacyPlayerController fresh = new LegacyPlayerController(this, this);
            controller = fresh;
            liveOwnership.attach(new LivePlayerOwnership.Controller() {
                @Override public void release() { fresh.release(); }
            });
            playerView.setPlayer(controller.getPlayer());
            switchTo(currentIndex);
        }
    }

    @Override
    protected void onStop() {
        handler.removeCallbacksAndMessages(null);
        releaseLiveController(false);
        application.getRepository().setCurrentChannelId(null);
        super.onStop();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int digit = digitForKeyCode(keyCode);
        if (digit >= 0) {
            numericEntry.push(digit, System.currentTimeMillis());
            numericOsd.setText(String.valueOf(numericEntry.getPendingNumber()));
            numericOsd.setVisibility(View.VISIBLE);
            handler.removeCallbacks(commitNumeric);
            handler.postDelayed(commitNumeric, 2000L);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            switchTo(ChannelNavigator.next(currentIndex, channels.size()));
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_INFO) {
            diagnostics.setVisibility(
                    diagnostics.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            switchTo(ChannelNavigator.previous(currentIndex, channels.size()));
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            toggleChannelPanel();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && channelPanel.getVisibility() == View.VISIBLE) {
            channelPanel.setVisibility(View.GONE);
            playerView.requestFocus();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onConnecting(Channel channel) {
        channelOsd.setText(getString(
                R.string.channel_osd_format, channel.getNumber(), channel.getName()));
        channelOsd.setVisibility(View.VISIBLE);
        playbackStatus.setText(R.string.connecting_live);
        playbackStatus.setTextColor(Color.WHITE);
        playbackStatus.setVisibility(View.VISIBLE);
    }

    @Override
    public void onPlaying(Channel channel) {
        playbackStatus.setVisibility(View.GONE);
        handler.postDelayed(new Runnable() {
            @Override public void run() { channelOsd.setVisibility(View.GONE); }
        }, 3000L);
    }

    @Override
    public void onFailure(String code, String detail) {
        showFailure(code, detail);
    }

    @Override
    public void onDiagnostic(PlaybackDiagnostic diagnostic) {
        application.getRepository().reportPlaybackDiagnostic(diagnostic);
        diagnostics.setText(formatDiagnostic(diagnostic));
    }

    @Override
    public void onPlayerChanged(com.google.android.exoplayer2.ExoPlayer player) {
        playerView.setPlayer(player);
    }

    private void switchTo(int index) {
        if (index < 0 || index >= channels.size()) {
            return;
        }
        currentIndex = index;
        Channel channel = channels.get(index);
        channelPanel.setVisibility(View.GONE);
        numericEntry.clear();
        numericOsd.setVisibility(View.GONE);
        application.getRepository().setCurrentChannelId(channel.getId());
        if (controller != null) {
            controller.play(channel);
        }
    }

    private void buildChannelList() {
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int index = 0; index < channels.size(); index++) {
            final int selectedIndex = index;
            Channel channel = channels.get(index);
            TextView item = (TextView) inflater.inflate(
                    R.layout.item_channel, channelContainer, false);
            item.setText(getString(
                    R.string.channel_list_format, channel.getNumber(), channel.getName()));
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { switchTo(selectedIndex); }
            });
            channelContainer.addView(item);
        }
    }

    private void openCatchup() {
        if (currentIndex < 0 || currentIndex >= channels.size()) return;
        handler.removeCallbacksAndMessages(null);
        releaseLiveController(true);
        startActivity(new Intent(this, CatchupActivity.class)
                .putExtra(CatchupActivity.EXTRA_CHANNEL_ID, channels.get(currentIndex).getId()));
    }

    private void releaseLiveController(boolean navigation) {
        playerView.setPlayer(null);
        if (navigation) liveOwnership.releaseForNavigation(); else liveOwnership.releaseForStop();
        controller = null;
        application.getRepository().setCurrentChannelId(null);
    }

    private void toggleChannelPanel() {
        if (channels.isEmpty()) {
            return;
        }
        boolean show = channelPanel.getVisibility() != View.VISIBLE;
        channelPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && channelContainer.getChildCount() > currentIndex) {
            channelContainer.getChildAt(currentIndex).requestFocus();
        } else {
            playerView.requestFocus();
        }
    }

    private void showFailure(String code, String detail) {
        playbackStatus.setText(getString(R.string.playback_error_format, code, detail));
        playbackStatus.setTextColor(0xFFFFCC80);
        playbackStatus.setVisibility(View.VISIBLE);
        channelOsd.setVisibility(View.VISIBLE);
    }

    private static int digitForKeyCode(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_0;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    private String formatDiagnostic(PlaybackDiagnostic diagnostic) {
        VideoProfile video = diagnostic.getVideo();
        PlaybackMetrics metrics = diagnostic.getMetrics();
        String dimensions = video.getWidth() == null || video.getHeight() == null
                ? "-" : video.getWidth() + "x" + video.getHeight();
        String startup = metrics.getStartupMs() == null
                ? "-" : metrics.getStartupMs() + " ms";
        String decoderKind = "hardware".equals(video.getDecoderKind())
                ? getString(R.string.diagnostic_hardware)
                : "software".equals(video.getDecoderKind())
                ? getString(R.string.diagnostic_software)
                : getString(R.string.diagnostic_unknown);
        return getString(
                R.string.diagnostic_format,
                video.getDecoderName() == null ? "-" : video.getDecoderName(),
                decoderKind,
                dimensions,
                video.getFrameRate() == null ? "-" : String.valueOf(video.getFrameRate()),
                startup,
                metrics.getRebufferCount(),
                metrics.getRebufferMs(),
                metrics.getDroppedFrames(),
                metrics.getAudioUnderruns(),
                metrics.getReceivedBytes() / (1024L * 1024L),
                metrics.getBufferedDurationMs(),
                diagnostic.getEvent());
    }
}
