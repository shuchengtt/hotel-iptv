package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.image.SampledImageLoader;
import com.example.iptv.legacy.model.TerminalCredentials;
import com.example.iptv.legacy.session.LegacySession;

import java.util.ArrayList;
import java.util.List;

public final class HomeActivity extends Activity implements LegacySession.Listener {
    private LegacyIptvApplication application;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HomePresenter presenter = new HomePresenter();
    private final SampledImageLoader imageLoader = new SampledImageLoader();
    private final List<String> galleryUrls = new ArrayList<String>();
    private ImageView backgroundA;
    private ImageView backgroundB;
    private ImageView visibleBackground;
    private TextView hotelName;
    private TextView statusLine;
    private TextView welcomeTitle;
    private TextView description;
    private SampledImageLoader.LoadRequest imageRequest;
    private int galleryIndex = -1;
    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            render(application.getSession().snapshot());
            handler.postDelayed(this, 30_000L);
        }
    };
    private final Runnable carouselTick = new Runnable() {
        @Override public void run() { loadNextBackground(); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);
        application = (LegacyIptvApplication) getApplication();
        backgroundA = (ImageView) findViewById(R.id.home_background_a);
        backgroundB = (ImageView) findViewById(R.id.home_background_b);
        hotelName = (TextView) findViewById(R.id.home_hotel_name);
        statusLine = (TextView) findViewById(R.id.home_status);
        welcomeTitle = (TextView) findViewById(R.id.home_welcome_title);
        description = (TextView) findViewById(R.id.home_description);
        bindNavigation(R.id.home_hotel, HotelActivity.class);
        bindNavigation(R.id.home_live, LiveTvActivity.class);
        bindNavigation(R.id.home_announcements, AnnouncementListActivity.class);
        findViewById(R.id.home_movie).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                new AlertDialog.Builder(HomeActivity.this)
                        .setTitle(R.string.movie_playback)
                        .setMessage(R.string.feature_in_development)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        application.getSession().addListener(this);
        application.getRepository().startBackgroundWork();
        handler.post(clockTick);
    }

    @Override
    protected void onStop() {
        application.getSession().removeListener(this);
        application.getRepository().stopBackgroundWork();
        handler.removeCallbacks(clockTick);
        handler.removeCallbacks(carouselTick);
        cancelImageRequest();
        super.onStop();
    }

    @Override
    public void onSessionChanged(LegacySession.Snapshot snapshot) {
        if (snapshot.getState() != LegacySession.State.READY || snapshot.getConfig() == null) {
            startActivity(new Intent(this, com.example.iptv.legacy.LauncherActivity.class));
            finish();
            return;
        }
        render(snapshot);
    }

    private void render(LegacySession.Snapshot snapshot) {
        if (snapshot.getConfig() == null) {
            return;
        }
        HomeViewModel viewModel = presenter.present(
                snapshot.getConfig(), snapshot.getWeather(), System.currentTimeMillis());
        hotelName.setText(viewModel.getHotelName());
        statusLine.setText(viewModel.getStatusLine());
        welcomeTitle.setText(viewModel.getWelcomeTitle());
        description.setText(viewModel.getDescription());
        if (!galleryUrls.equals(viewModel.getGalleryUrls())) {
            galleryUrls.clear();
            galleryUrls.addAll(viewModel.getGalleryUrls());
            galleryIndex = -1;
            visibleBackground = null;
            backgroundA.setImageDrawable(null);
            backgroundB.setImageDrawable(null);
            handler.removeCallbacks(carouselTick);
            loadNextBackground();
        }
    }

    private void bindNavigation(int viewId, final Class<? extends Activity> destination) {
        findViewById(viewId).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                startActivity(new Intent(HomeActivity.this, destination));
            }
        });
    }

    private void loadNextBackground() {
        handler.removeCallbacks(carouselTick);
        cancelImageRequest();
        if (galleryUrls.isEmpty()) {
            return;
        }
        galleryIndex = (galleryIndex + 1) % galleryUrls.size();
        final ImageView target = visibleBackground == backgroundA ? backgroundB : backgroundA;
        final TerminalCredentials credentials = application.getSettings().getCredentials();
        imageRequest = imageLoader.load(
                galleryUrls.get(galleryIndex),
                Math.max(getResources().getDisplayMetrics().widthPixels, 1),
                Math.max(getResources().getDisplayMetrics().heightPixels, 1),
                credentials,
                new SampledImageLoader.Callback() {
                    @Override
                    public void onLoaded(Bitmap bitmap) {
                        target.setImageBitmap(bitmap);
                        if (visibleBackground == null) {
                            target.setAlpha(1f);
                        } else {
                            target.setAlpha(0f);
                            target.animate().alpha(1f).setDuration(400L).start();
                            visibleBackground.animate().alpha(0f).setDuration(400L).start();
                        }
                        visibleBackground = target;
                        handler.postDelayed(carouselTick, 10_000L);
                    }

                    @Override
                    public void onFailed() {
                        handler.postDelayed(carouselTick, 2_000L);
                    }
                });
    }

    private void cancelImageRequest() {
        if (imageRequest != null) {
            imageRequest.cancel();
            imageRequest = null;
        }
    }
}
