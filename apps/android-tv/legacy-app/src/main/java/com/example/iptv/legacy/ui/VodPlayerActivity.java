package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.VodEpisode;
import com.example.iptv.legacy.model.VodTitle;
import com.example.iptv.legacy.player.LegacyVodPlayerController;
import com.google.android.exoplayer2.ui.PlayerView;

import java.util.List;
import java.util.Locale;

public final class VodPlayerActivity extends Activity {
    static final String EXTRA_EPISODE_ID = "vod_episode_id";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LegacyIptvApplication application;
    private VodTitle title;
    private String initialEpisodeId;
    private LegacyVodPlayerController controller;
    private PlayerView playerView;
    private TextView titleView;
    private TextView timeView;
    private View episodePanel;
    private final Runnable progressTick = new Runnable() {
        @Override public void run() {
            if (controller != null) {
                titleView.setText(title.getTitle() + " · " + controller.getCurrentEpisode().getName());
                timeView.setText(formatTime(controller.getPosition()) + " / "
                        + formatTime(controller.getDuration()));
                handler.postDelayed(this, 500L);
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_vod_player);
        application = (LegacyIptvApplication) getApplication();
        title = findTitle(getIntent().getStringExtra(VodCatalogActivity.EXTRA_TITLE_ID));
        initialEpisodeId = getIntent().getStringExtra(EXTRA_EPISODE_ID);
        if (title == null || initialEpisodeId == null) { finish(); return; }
        playerView = (PlayerView) findViewById(R.id.vod_player);
        playerView.setUseController(false);
        titleView = (TextView) findViewById(R.id.vod_player_title);
        timeView = (TextView) findViewById(R.id.vod_player_time);
        episodePanel = findViewById(R.id.vod_episode_panel);
        bind(R.id.vod_previous, new View.OnClickListener() { @Override public void onClick(View v) { controller.previousEpisode(); } });
        bind(R.id.vod_rewind, new View.OnClickListener() { @Override public void onClick(View v) { controller.seekBy(-10000L); } });
        bind(R.id.vod_play_pause, new View.OnClickListener() { @Override public void onClick(View v) { controller.togglePlayPause(); } });
        bind(R.id.vod_forward, new View.OnClickListener() { @Override public void onClick(View v) { controller.seekBy(10000L); } });
        bind(R.id.vod_next, new View.OnClickListener() { @Override public void onClick(View v) { controller.nextEpisode(); } });
        bind(R.id.vod_episode_toggle, new View.OnClickListener() { @Override public void onClick(View v) { toggleEpisodePanel(); } });
        buildEpisodePanel();
    }

    @Override protected void onStart() {
        super.onStart();
        controller = new LegacyVodPlayerController(this, title.getEpisodes(), initialEpisodeId,
                application.getVodResumeStore());
        playerView.setPlayer(controller.getPlayer());
        handler.post(progressTick);
        findViewById(R.id.vod_play_pause).requestFocus();
    }

    @Override protected void onStop() {
        handler.removeCallbacksAndMessages(null);
        if (controller != null) {
            initialEpisodeId = controller.getCurrentEpisode().getId();
            playerView.setPlayer(null);
            controller.release();
            controller = null;
        }
        super.onStop();
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (controller != null && (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND)) {
            controller.seekBy(-10000L); return true;
        }
        if (controller != null && keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            controller.seekBy(10000L); return true;
        }
        if (controller != null && keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            controller.togglePlayPause(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && episodePanel.getVisibility() == View.VISIBLE) {
            episodePanel.setVisibility(View.GONE);
            findViewById(R.id.vod_episode_toggle).requestFocus();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void bind(int id, View.OnClickListener listener) { findViewById(id).setOnClickListener(listener); }

    private void toggleEpisodePanel() {
        boolean show = episodePanel.getVisibility() != View.VISIBLE;
        episodePanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            LinearLayout values = (LinearLayout) findViewById(R.id.vod_player_episodes);
            if (values.getChildCount() > 0) values.getChildAt(0).requestFocus();
        }
    }

    private void buildEpisodePanel() {
        LinearLayout container = (LinearLayout) findViewById(R.id.vod_player_episodes);
        List<VodEpisode> episodes = VodDetailActivity.sortedEpisodes(title);
        for (final VodEpisode episode : episodes) {
            Button button = (Button) LayoutInflater.from(this)
                    .inflate(R.layout.item_vod_episode, container, false);
            button.setText(episode.getEpisodeNumber() + "  " + episode.getName());
            button.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (int) (58f * getResources().getDisplayMetrics().density + 0.5f)));
            button.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    controller.selectEpisode(episode.getId());
                    episodePanel.setVisibility(View.GONE);
                }
            });
            container.addView(button);
        }
    }

    private VodTitle findTitle(String id) {
        PublishedConfig config = application.getSession().snapshot().getConfig();
        if (config == null || id == null) return null;
        for (VodTitle value : config.getVod()) if (id.equals(value.getId())) return value;
        return null;
    }

    private static String formatTime(long value) {
        long seconds = Math.max(0L, value) / 1000L;
        return String.format(Locale.US, "%02d:%02d", seconds / 60L, seconds % 60L);
    }
}
