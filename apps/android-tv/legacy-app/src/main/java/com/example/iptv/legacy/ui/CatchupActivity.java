package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.data.OkHttpTerminalApi;
import com.example.iptv.legacy.data.TerminalApiException;
import com.example.iptv.legacy.model.CatchupManifest;
import com.example.iptv.legacy.model.CatchupRange;
import com.example.iptv.legacy.model.Channel;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.player.LegacyCatchupPlayerController;
import com.example.iptv.legacy.player.LegacyCatchupTimeline;
import com.google.android.exoplayer2.ui.PlayerView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Landscape, remote-control-first catch-up playback for API 19 set-top boxes. */
public final class CatchupActivity extends Activity implements LegacyCatchupPlayerController.Listener {
    public static final String EXTRA_CHANNEL_ID = "catchup_channel_id";
    private static final TimeZone SHANGHAI = TimeZone.getTimeZone("Asia/Shanghai");
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Calendar selected = Calendar.getInstance(SHANGHAI);
    private LegacyIptvApplication application;
    private LegacyCatchupPlayerController controller;
    private PlayerView playerView;
    private TextView channelView;
    private TextView absoluteTime;
    private TextView statusView;
    private TextView hourView;
    private TextView minuteView;
    private Button jump;
    private Button retry;
    private final Runnable returnToLive = new Runnable() { @Override public void run() { finish(); } };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_catchup);
        application = (LegacyIptvApplication) getApplication();
        playerView = (PlayerView) findViewById(R.id.catchup_player);
        playerView.setUseController(false);
        channelView = (TextView) findViewById(R.id.catchup_channel);
        absoluteTime = (TextView) findViewById(R.id.catchup_absolute_time);
        statusView = (TextView) findViewById(R.id.catchup_status);
        hourView = (TextView) findViewById(R.id.catchup_hour);
        minuteView = (TextView) findViewById(R.id.catchup_minute);
        jump = (Button) findViewById(R.id.catchup_jump);
        retry = (Button) findViewById(R.id.catchup_retry);
        bindControls();
        renderSelectedTime();
    }

    @Override protected void onStart() {
        super.onStart();
        List<Channel> channels = channels();
        String channelId = getIntent().getStringExtra(EXTRA_CHANNEL_ID);
        if (channels.isEmpty() || channelId == null) { finish(); return; }
        controller = new LegacyCatchupPlayerController(this, channels, channelId, new ApiRepository());
        controller.setListener(this);
        playerView.setPlayer(controller.getPlayer());
        playerView.requestFocus();
    }

    @Override protected void onStop() {
        handler.removeCallbacksAndMessages(null);
        if (controller != null) {
            playerView.setPlayer(null);
            controller.release();
            controller = null;
        }
        super.onStop();
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (controller != null && getCurrentFocus() == playerView) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { controller.seekBySeconds(-30L); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { controller.seekBySeconds(30L); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { controller.channelUp(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { controller.channelDown(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                controller.togglePlayPause(); return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public void onStateChanged(LegacyCatchupPlayerController.State state) {
        channelView.setText(getString(R.string.catchup_channel_format,
                state.getChannel().getNumber(), state.getChannel().getName()));
        Long time = state.getPlaybackTime();
        if (time != null) {
            selected.setTimeInMillis(time.longValue());
            absoluteTime.setText(formatAbsolute(time.longValue()));
            renderSelectedTime();
        }
        statusView.setText(statusText(state));
        jump.setVisibility(state.getStatus() == LegacyCatchupPlayerController.Status.GAP
                && state.getNextAvailableStart() != null ? View.VISIBLE : View.GONE);
        retry.setVisibility(state.getStatus() == LegacyCatchupPlayerController.Status.ERROR ? View.VISIBLE : View.GONE);
        handler.removeCallbacks(returnToLive);
        if (state.getStatus() == LegacyCatchupPlayerController.Status.LATEST) {
            handler.postDelayed(returnToLive, 2000L);
        }
    }

    private void bindControls() {
        bind(R.id.catchup_yesterday, new View.OnClickListener() { @Override public void onClick(View value) { selected.add(Calendar.DAY_OF_YEAR, -1); selectTime(); } });
        bind(R.id.catchup_today, new View.OnClickListener() { @Override public void onClick(View value) { Calendar now = Calendar.getInstance(SHANGHAI); selected.set(Calendar.YEAR, now.get(Calendar.YEAR)); selected.set(Calendar.DAY_OF_YEAR, now.get(Calendar.DAY_OF_YEAR)); selectTime(); } });
        bind(R.id.catchup_hour_previous, new View.OnClickListener() { @Override public void onClick(View value) { selected.add(Calendar.HOUR_OF_DAY, -1); selectTime(); } });
        bind(R.id.catchup_hour_next, new View.OnClickListener() { @Override public void onClick(View value) { selected.add(Calendar.HOUR_OF_DAY, 1); selectTime(); } });
        bind(R.id.catchup_minute_previous, new View.OnClickListener() { @Override public void onClick(View value) { selected.add(Calendar.MINUTE, -1); selectTime(); } });
        bind(R.id.catchup_minute_next, new View.OnClickListener() { @Override public void onClick(View value) { selected.add(Calendar.MINUTE, 1); selectTime(); } });
        bind(R.id.catchup_rewind, new View.OnClickListener() { @Override public void onClick(View value) { controller.seekBySeconds(-30L); } });
        bind(R.id.catchup_play_pause, new View.OnClickListener() { @Override public void onClick(View value) { controller.togglePlayPause(); } });
        bind(R.id.catchup_forward, new View.OnClickListener() { @Override public void onClick(View value) { controller.seekBySeconds(30L); } });
        jump.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View value) {
            Long next = controller.getState().getNextAvailableStart(); if (next != null) controller.selectTime(next.longValue());
        } });
        retry.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View value) { controller.retry(); } });
    }

    private void selectTime() {
        renderSelectedTime();
        if (controller == null) return;
        CatchupRange.Availability availability = controller.getState().getAvailability();
        long value = selected.getTimeInMillis();
        if (availability == null || !availability.isSelectableMinute(value)) {
            statusView.setText(R.string.catchup_minute_unavailable);
            return;
        }
        controller.selectTime(value);
    }

    private void renderSelectedTime() {
        hourView.setText(String.format(Locale.US, "%02d", selected.get(Calendar.HOUR_OF_DAY)));
        minuteView.setText(String.format(Locale.US, "%02d", selected.get(Calendar.MINUTE)));
    }

    private List<Channel> channels() {
        PublishedConfig config = application.getSession().snapshot().getConfig();
        return config == null ? java.util.Collections.<Channel>emptyList() : config.getChannels();
    }

    private String statusText(LegacyCatchupPlayerController.State state) {
        if (state.getStatus() == LegacyCatchupPlayerController.Status.LOADING) return getString(R.string.catchup_loading);
        if (state.getStatus() == LegacyCatchupPlayerController.Status.PLAYING) return getString(R.string.catchup_playing);
        if (state.getStatus() == LegacyCatchupPlayerController.Status.PAUSED) return getString(R.string.catchup_paused);
        if (state.getStatus() == LegacyCatchupPlayerController.Status.GAP) return getString(R.string.catchup_gap);
        if (state.getStatus() == LegacyCatchupPlayerController.Status.LATEST) return getString(R.string.catchup_latest);
        if (state.getStatus() == LegacyCatchupPlayerController.Status.EMPTY) return getString(R.string.catchup_empty);
        return state.getErrorMessage() == null ? getString(R.string.catchup_error) : state.getErrorMessage();
    }

    private void bind(int id, View.OnClickListener listener) { findViewById(id).setOnClickListener(listener); }
    private static String formatAbsolute(long value) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        format.setTimeZone(SHANGHAI);
        return format.format(Long.valueOf(value));
    }

    private final class ApiRepository implements LegacyCatchupPlayerController.Repository {
        private final OkHttpTerminalApi api = new OkHttpTerminalApi();
        @Override public CatchupRange.Availability fetchRanges(String channelId) throws TerminalApiException {
            return api.fetchCatchupRanges(serverUrl(), credentials(), channelId);
        }
        @Override public CatchupManifest fetchManifest(String channelId, long startEpochMs) throws TerminalApiException {
            String server = serverUrl();
            return api.fetchCatchupManifest(server, credentials(), channelId, startEpochMs).withBaseUrl(server);
        }
        private String serverUrl() throws TerminalApiException {
            String value = application.getSettings().getServerUrl();
            if (value == null) throw new TerminalApiException("CFG-01", "服务器地址不可用");
            return value;
        }
        private TerminalCredentials credentials() throws TerminalApiException {
            TerminalCredentials value = application.getSettings().getCredentials();
            if (value == null) throw new TerminalApiException("AUTH-01", "终端凭据已失效");
            return value;
        }
    }
}
