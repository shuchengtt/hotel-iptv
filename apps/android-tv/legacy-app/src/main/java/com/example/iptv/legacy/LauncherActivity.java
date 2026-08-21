package com.example.iptv.legacy;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.example.iptv.legacy.session.LegacySession;
import com.example.iptv.legacy.ui.ErrorMessage;
import com.example.iptv.legacy.ui.HomeActivity;
import com.example.iptv.legacy.ui.LauncherRouting;
import com.example.iptv.legacy.ui.SetupActivity;

public final class LauncherActivity extends Activity implements LegacySession.Listener {
    private LegacyIptvApplication application;
    private TextView status;
    private ProgressBar progress;
    private Button settingsButton;
    private boolean routed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_launcher);
        application = (LegacyIptvApplication) getApplication();
        status = (TextView) findViewById(R.id.launcher_status);
        progress = (ProgressBar) findViewById(R.id.launcher_progress);
        settingsButton = (Button) findViewById(R.id.launcher_settings);
        settingsButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { openSetup(); }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        routed = false;
        application.getSession().addListener(this);
        application.getRepository().loadCachedThenRefresh();
    }

    @Override
    protected void onStop() {
        application.getSession().removeListener(this);
        super.onStop();
    }

    @Override
    public void onSessionChanged(LegacySession.Snapshot snapshot) {
        if (routed || isFinishing()) {
            return;
        }
        LauncherRouting.Route route = LauncherRouting.route(snapshot.getState());
        if (route == LauncherRouting.Route.SETUP) {
            openSetup();
        } else if (route == LauncherRouting.Route.HOME) {
            routed = true;
            startActivity(new Intent(this, HomeActivity.class));
            finish();
        } else {
            boolean loading = snapshot.getState() == LegacySession.State.LOADING;
            progress.setVisibility(loading ? View.VISIBLE : View.GONE);
            settingsButton.setVisibility(loading ? View.GONE : View.VISIBLE);
            status.setText(loading
                    ? getString(R.string.starting_message)
                    : ErrorMessage.fromCode(snapshot.getErrorCode(), snapshot.getErrorMessage()));
            if (!loading) {
                settingsButton.requestFocus();
            }
        }
    }

    private void openSetup() {
        routed = true;
        startActivity(new Intent(this, SetupActivity.class));
        finish();
    }
}
