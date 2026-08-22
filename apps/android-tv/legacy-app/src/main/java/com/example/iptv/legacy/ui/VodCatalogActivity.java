package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.image.SampledImageLoader;
import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.model.VodEpisode;
import com.example.iptv.legacy.model.VodTitle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class VodCatalogActivity extends Activity {
    static final String EXTRA_TITLE_ID = "vod_title_id";
    private LegacyIptvApplication application;
    private final SampledImageLoader imageLoader = new SampledImageLoader();
    private LinearLayout container;
    private TextView empty;
    private List<VodTitle> titles = Collections.emptyList();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_vod_catalog);
        application = (LegacyIptvApplication) getApplication();
        PublishedConfig config = application.getSession().snapshot().getConfig();
        if (config != null) titles = config.getVod();
        container = (LinearLayout) findViewById(R.id.vod_title_container);
        empty = (TextView) findViewById(R.id.vod_empty);
        bindCategory(R.id.vod_category_movie, "movie");
        bindCategory(R.id.vod_category_series, "tv_series");
        bindCategory(R.id.vod_category_variety, "variety");
        bindCategory(R.id.vod_category_animation, "animation");
        bindCategory(R.id.vod_category_short, "short_drama");
        pruneResume();
        render("movie");
        findViewById(R.id.vod_category_movie).requestFocus();
    }

    private void bindCategory(int id, final String category) {
        findViewById(id).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { render(category); }
        });
    }

    private void render(String category) {
        container.removeAllViews();
        List<VodTitle> visible = new ArrayList<VodTitle>();
        for (VodTitle title : titles) if (category.equals(title.getCategory())) visible.add(title);
        Collections.sort(visible, new Comparator<VodTitle>() {
            @Override public int compare(VodTitle left, VodTitle right) {
                if (left.getSortOrder() != right.getSortOrder()) {
                    return left.getSortOrder() < right.getSortOrder() ? -1 : 1;
                }
                return left.getTitle().compareTo(right.getTitle());
            }
        });
        empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
        for (final VodTitle title : visible) {
            View tile = LayoutInflater.from(this).inflate(R.layout.item_vod_title, container, false);
            ((TextView) tile.findViewById(R.id.vod_title_name)).setText(title.getTitle());
            loadCover(title.getCoverUrl(), (ImageView) tile.findViewById(R.id.vod_title_cover));
            tile.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    startActivity(new Intent(VodCatalogActivity.this, VodDetailActivity.class)
                            .putExtra(EXTRA_TITLE_ID, title.getId()));
                }
            });
            container.addView(tile);
        }
    }

    private void loadCover(String url, final ImageView target) {
        if (url == null || url.length() == 0) return;
        TerminalCredentials credentials = application.getSettings().getCredentials();
        imageLoader.load(url, 420, 600, credentials, new SampledImageLoader.Callback() {
            @Override public void onLoaded(Bitmap bitmap) { target.setImageBitmap(bitmap); }
            @Override public void onFailed() { }
        });
    }

    private void pruneResume() {
        Set<String> ids = new HashSet<String>();
        for (VodTitle title : titles) {
            for (VodEpisode episode : title.getEpisodes()) ids.add(episode.getId());
        }
        application.getVodResumeStore().prune(ids);
    }
}
