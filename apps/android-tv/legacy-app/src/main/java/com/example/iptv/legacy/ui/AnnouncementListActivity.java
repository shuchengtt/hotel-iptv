package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.model.Announcement;
import com.example.iptv.legacy.model.PublishedConfig;

import java.util.Collections;
import java.util.List;

public final class AnnouncementListActivity extends Activity {
    private View lastFocused;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_announcement_list);
        LinearLayout container = (LinearLayout) findViewById(R.id.announcement_container);
        LegacyIptvApplication application = (LegacyIptvApplication) getApplication();
        PublishedConfig config = application.getSession().snapshot().getConfig();
        List<Announcement> announcements = config == null
                ? Collections.<Announcement>emptyList()
                : AnnouncementFilter.active(config.getAnnouncements(), System.currentTimeMillis());
        if (announcements.isEmpty()) {
            findViewById(R.id.announcement_empty).setVisibility(View.VISIBLE);
            findViewById(R.id.announcement_scroll).requestFocus();
            return;
        }
        LayoutInflater inflater = LayoutInflater.from(this);
        for (final Announcement announcement : announcements) {
            final View item = inflater.inflate(R.layout.item_announcement, container, false);
            ((TextView) item.findViewById(R.id.announcement_item_title))
                    .setText(announcement.getTitle());
            ((TextView) item.findViewById(R.id.announcement_item_summary))
                    .setText(announcement.getSummary());
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    lastFocused = item;
                    Intent intent = new Intent(
                            AnnouncementListActivity.this, AnnouncementDetailActivity.class);
                    intent.putExtra(AnnouncementDetailActivity.EXTRA_ANNOUNCEMENT_ID,
                            announcement.getId());
                    startActivity(intent);
                }
            });
            container.addView(item);
            if (lastFocused == null) {
                lastFocused = item;
            }
        }
        lastFocused.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (lastFocused != null) {
            lastFocused.requestFocus();
        }
    }
}
