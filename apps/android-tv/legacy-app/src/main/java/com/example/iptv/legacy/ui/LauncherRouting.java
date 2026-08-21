package com.example.iptv.legacy.ui;

import com.example.iptv.legacy.session.LegacySession;

public final class LauncherRouting {
    public enum Route {
        SETUP,
        HOME,
        STATUS
    }

    private LauncherRouting() {
    }

    public static Route route(LegacySession.State state) {
        if (state == LegacySession.State.NEEDS_SETUP) {
            return Route.SETUP;
        }
        if (state == LegacySession.State.READY) {
            return Route.HOME;
        }
        return Route.STATUS;
    }
}
