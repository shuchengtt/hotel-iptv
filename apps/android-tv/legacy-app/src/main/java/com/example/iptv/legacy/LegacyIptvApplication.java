package com.example.iptv.legacy;

import android.app.Application;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import com.example.iptv.legacy.data.AndroidSettingsStore;
import com.example.iptv.legacy.data.AtomicConfigStore;
import com.example.iptv.legacy.data.ConfigJsonParser;
import com.example.iptv.legacy.data.ConfigPushClient;
import com.example.iptv.legacy.data.OkHttpTerminalApi;
import com.example.iptv.legacy.data.LegacyVodResumeStore;
import com.example.iptv.legacy.session.LegacyRepository;
import com.example.iptv.legacy.session.LegacySession;
import com.example.iptv.legacy.session.DiagnosticExecutorFactory;

import java.util.concurrent.ScheduledThreadPoolExecutor;

public final class LegacyIptvApplication extends Application {
    private AndroidSettingsStore settings;
    private LegacySession session;
    private LegacyRepository repository;
    private LegacyVodResumeStore vodResumeStore;

    @Override
    public void onCreate() {
        super.onCreate();
        settings = new AndroidSettingsStore(this);
        vodResumeStore = new LegacyVodResumeStore(this);
        AtomicConfigStore cache = new AtomicConfigStore(getFilesDir());
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(2);
        session = new LegacySession();
        repository = new LegacyRepository(
                settings,
                cache,
                new OkHttpTerminalApi(),
                new ConfigJsonParser(),
                session,
                executor,
                DiagnosticExecutorFactory.create(),
                executor,
                new ConfigPushClient(executor),
                installedVersionName(),
                Build.VERSION.RELEASE == null ? "unknown" : Build.VERSION.RELEASE
        );
    }

    public LegacySession getSession() {
        return session;
    }

    public LegacyRepository getRepository() {
        return repository;
    }

    public AndroidSettingsStore getSettings() {
        return settings;
    }

    public LegacyVodResumeStore getVodResumeStore() { return vodResumeStore; }

    private String installedVersionName() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName == null ? "legacy" : info.versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            return "legacy";
        }
    }
}
