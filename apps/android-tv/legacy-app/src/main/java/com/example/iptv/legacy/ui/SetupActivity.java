package com.example.iptv.legacy.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.example.iptv.legacy.LegacyIptvApplication;
import com.example.iptv.legacy.R;
import com.example.iptv.legacy.data.ServerAddress;
import com.example.iptv.legacy.session.LegacySession;

public final class SetupActivity extends Activity implements LegacySession.Listener {
    private LegacyIptvApplication application;
    private EditText serverInput;
    private Button connectButton;
    private ProgressBar progress;
    private TextView errorText;
    private boolean openingHome;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_setup);
        application = (LegacyIptvApplication) getApplication();
        serverInput = (EditText) findViewById(R.id.setup_server);
        connectButton = (Button) findViewById(R.id.setup_connect);
        progress = (ProgressBar) findViewById(R.id.setup_progress);
        errorText = (TextView) findViewById(R.id.setup_error);

        String savedServer = application.getSettings().getServerUrl();
        if (savedServer != null) {
            serverInput.setText(savedServer);
            serverInput.setSelection(savedServer.length());
        }
        connectButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { connect(); }
        });
        serverInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView view, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    connect();
                    return true;
                }
                return false;
            }
        });
        serverInput.requestFocus();
    }

    @Override
    protected void onStart() {
        super.onStart();
        application.getSession().addListener(this);
    }

    @Override
    protected void onStop() {
        application.getSession().removeListener(this);
        super.onStop();
    }

    @Override
    public void onSessionChanged(LegacySession.Snapshot snapshot) {
        if (snapshot.getState() == LegacySession.State.READY && !openingHome) {
            openingHome = true;
            Intent intent = new Intent(this, HomeActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            finish();
        } else if (snapshot.getState() == LegacySession.State.UNAVAILABLE) {
            setBusy(false);
            errorText.setText(ErrorMessage.fromCode(
                    snapshot.getErrorCode(), snapshot.getErrorMessage()));
            errorText.setVisibility(View.VISIBLE);
            connectButton.requestFocus();
        }
    }

    private void connect() {
        final String normalized;
        try {
            normalized = ServerAddress.normalize(serverInput.getText().toString());
        } catch (IllegalArgumentException error) {
            errorText.setText(error.getMessage());
            errorText.setVisibility(View.VISIBLE);
            serverInput.requestFocus();
            return;
        }
        errorText.setVisibility(View.GONE);
        setBusy(true);
        application.getRepository().register(normalized);
    }

    private void setBusy(boolean busy) {
        serverInput.setEnabled(!busy);
        connectButton.setEnabled(!busy);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }
}
