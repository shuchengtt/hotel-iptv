package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.os.Bundle;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;

public final class HomeActivity extends Activity {
    private LegacyIptvApplication application;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home_status);
        application = (LegacyIptvApplication) getApplication();
    }

    @Override
    protected void onStart() {
        super.onStart();
        application.getRepository().startBackgroundWork();
    }

    @Override
    protected void onStop() {
        application.getRepository().stopBackgroundWork();
        super.onStop();
    }
}
