package com.example.iptv.legacy.player;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class ChannelSwitchSchedulerTest {
    @Test
    public void commitsOnlyFinalSelectionInsideCoalescingWindow() {
        FakePoster poster = new FakePoster();
        ChannelSwitchScheduler scheduler = new ChannelSwitchScheduler(poster, 120L);
        final List<String> prepared = new ArrayList<String>();

        scheduler.submit(new Runnable() { @Override public void run() { prepared.add("c1"); } });
        scheduler.submit(new Runnable() { @Override public void run() { prepared.add("c2"); } });
        scheduler.submit(new Runnable() { @Override public void run() { prepared.add("c3"); } });
        poster.runPending();

        assertEquals(1, prepared.size());
        assertEquals("c3", prepared.get(0));
        assertEquals(120L, poster.lastDelayMs);
    }

    @Test
    public void cancelPreventsPendingSelectionFromRunning() {
        FakePoster poster = new FakePoster();
        ChannelSwitchScheduler scheduler = new ChannelSwitchScheduler(poster, 120L);
        final List<String> prepared = new ArrayList<String>();

        scheduler.submit(new Runnable() { @Override public void run() { prepared.add("c1"); } });
        scheduler.cancel();
        poster.runPending();

        assertEquals(0, prepared.size());
    }

    private static final class FakePoster implements ChannelSwitchScheduler.Poster {
        private Runnable pending;
        private long lastDelayMs;

        @Override public void postDelayed(Runnable runnable, long delayMs) {
            pending = runnable;
            lastDelayMs = delayMs;
        }

        @Override public void remove(Runnable runnable) {
            if (pending == runnable) pending = null;
        }

        void runPending() {
            Runnable value = pending;
            pending = null;
            if (value != null) value.run();
        }
    }
}
