package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.data.LegacyVodResumeStore;
import com.example.iptv.legacy.image.SampledImageLoader;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.VodEpisode;
import com.example.iptv.legacy.model.VodTitle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class VodDetailActivity extends Activity {
    private LegacyIptvApplication application;
    private VodTitle title;
    private final SampledImageLoader imageLoader = new SampledImageLoader();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vod_detail);
        application = (LegacyIptvApplication) getApplication();
        title = findTitle(getIntent().getStringExtra(VodCatalogActivity.EXTRA_TITLE_ID));
        if (title == null) { finish(); return; }
        ((TextView) findViewById(R.id.vod_detail_title)).setText(title.getTitle());
        ((TextView) findViewById(R.id.vod_detail_intro)).setText(title.getIntroduction());
        loadCover((ImageView) findViewById(R.id.vod_detail_cover));
        final List<VodEpisode> episodes = sortedEpisodes(title);
        final VodEpisode first = episodes.get(0);
        Button play = (Button) findViewById(R.id.vod_detail_play);
        Long position = application.getVodResumeStore().positionFor(first.getId());
        long start = LegacyVodResumeStore.startPosition(
                position == null ? 0L : position.longValue(), first.getDurationMs());
        play.setText(start > 0L ? R.string.vod_resume : R.string.vod_play_now);
        play.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { play(first.getId()); }
        });
        LinearLayout container = (LinearLayout) findViewById(R.id.vod_detail_episodes);
        for (final VodEpisode episode : episodes) {
            Button button = (Button) LayoutInflater.from(this)
                    .inflate(R.layout.item_vod_episode, container, false);
            button.setText(episodes.size() == 1 ? episode.getName()
                    : String.valueOf(episode.getEpisodeNumber()));
            button.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { play(episode.getId()); }
            });
            container.addView(button);
        }
        play.requestFocus();
    }

    private void play(String episodeId) {
        startActivity(new Intent(this, VodPlayerActivity.class)
                .putExtra(VodCatalogActivity.EXTRA_TITLE_ID, title.getId())
                .putExtra(VodPlayerActivity.EXTRA_EPISODE_ID, episodeId));
    }

    private VodTitle findTitle(String id) {
        PublishedConfig config = application.getSession().snapshot().getConfig();
        if (config == null || id == null) return null;
        for (VodTitle value : config.getVod()) if (id.equals(value.getId())) return value;
        return null;
    }

    static List<VodEpisode> sortedEpisodes(VodTitle value) {
        List<VodEpisode> episodes = new ArrayList<VodEpisode>(value.getEpisodes());
        Collections.sort(episodes, new Comparator<VodEpisode>() {
            @Override public int compare(VodEpisode left, VodEpisode right) {
                if (left.getSortOrder() != right.getSortOrder()) {
                    return left.getSortOrder() < right.getSortOrder() ? -1 : 1;
                }
                return left.getEpisodeNumber() < right.getEpisodeNumber() ? -1
                        : left.getEpisodeNumber() == right.getEpisodeNumber() ? 0 : 1;
            }
        });
        return episodes;
    }

    private void loadCover(final ImageView target) {
        if (title.getCoverUrl() == null) return;
        imageLoader.load(title.getCoverUrl(), 560, 780, application.getSettings().getCredentials(),
                new SampledImageLoader.Callback() {
                    @Override public void onLoaded(Bitmap bitmap) { target.setImageBitmap(bitmap); }
                    @Override public void onFailed() { }
                });
    }
}
