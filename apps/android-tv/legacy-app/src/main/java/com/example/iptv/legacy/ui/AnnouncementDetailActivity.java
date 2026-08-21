package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.model.Announcement;
import com.example.iptv.legacy.model.PublishedConfig;

public final class AnnouncementDetailActivity extends Activity {
    public static final String EXTRA_ANNOUNCEMENT_ID = "announcement_id";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_announcement_detail);
        String id = getIntent().getStringExtra(EXTRA_ANNOUNCEMENT_ID);
        LegacyIptvApplication application = (LegacyIptvApplication) getApplication();
        PublishedConfig config = application.getSession().snapshot().getConfig();
        Announcement selected = null;
        if (config != null) {
            for (Announcement item : config.getAnnouncements()) {
                if (item.getId().equals(id)) {
                    selected = item;
                    break;
                }
            }
        }
        if (selected == null) {
            finish();
            return;
        }
        ((TextView) findViewById(R.id.announcement_detail_title)).setText(selected.getTitle());
        ((TextView) findViewById(R.id.announcement_detail_time)).setText(
                getString(R.string.announcement_window_format,
                        selected.getStartsAt(), selected.getEndsAt()));
        ((TextView) findViewById(R.id.announcement_detail_content)).setText(selected.getContent());
        ((ScrollView) findViewById(R.id.announcement_detail_scroll)).requestFocus();
    }
}
