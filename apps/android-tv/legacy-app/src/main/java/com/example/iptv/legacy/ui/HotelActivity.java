package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.model.HotelContent;
import com.example.iptv.legacy.model.PublishedConfig;

public final class HotelActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_hotel);
        LegacyIptvApplication application = (LegacyIptvApplication) getApplication();
        PublishedConfig config = application.getSession().snapshot().getConfig();
        HotelContent hotel = config == null ? null : config.getHotel();
        ((TextView) findViewById(R.id.hotel_title)).setText(
                hotel == null ? getString(R.string.hotel_intro) : hotel.getName());
        ((TextView) findViewById(R.id.hotel_description)).setText(
                hotel == null ? "" : hotel.getDescription());
        ((TextView) findViewById(R.id.hotel_contact)).setText(hotel == null ? "" :
                getString(R.string.hotel_contact_format, hotel.getPhone(), hotel.getAddress()));
        ((ScrollView) findViewById(R.id.hotel_scroll)).requestFocus();
    }
}
