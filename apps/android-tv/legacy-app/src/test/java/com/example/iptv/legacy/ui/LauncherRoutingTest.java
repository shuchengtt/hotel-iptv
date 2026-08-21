package com.example.iptv.legacy.ui;

import com.example.iptv.legacy.session.LegacySession;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LauncherRoutingTest {
    @Test
    public void sessionStateSelectsDeterministicDestination() {
        assertEquals(LauncherRouting.Route.SETUP,
                LauncherRouting.route(LegacySession.State.NEEDS_SETUP));
        assertEquals(LauncherRouting.Route.HOME,
                LauncherRouting.route(LegacySession.State.READY));
        assertEquals(LauncherRouting.Route.STATUS,
                LauncherRouting.route(LegacySession.State.LOADING));
        assertEquals(LauncherRouting.Route.STATUS,
                LauncherRouting.route(LegacySession.State.UNAVAILABLE));
    }
}
