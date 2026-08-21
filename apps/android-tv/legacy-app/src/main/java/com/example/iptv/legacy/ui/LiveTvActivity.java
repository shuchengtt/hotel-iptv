package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.os.Bundle;

import com.example.iptv.legacy.R;

public final class LiveTvActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live_status);
    }
}
