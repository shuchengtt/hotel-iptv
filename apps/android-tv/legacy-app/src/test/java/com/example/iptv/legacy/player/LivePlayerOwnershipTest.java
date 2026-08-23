package com.example.iptv.legacy.player;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class LivePlayerOwnershipTest {
    @Test public void navigationReleasesLiveSynchronouslyAndResumeOwnsOnlyFreshController() {
        LivePlayerOwnership ownership = new LivePlayerOwnership();
        FakeController first = new FakeController();
        FakeController second = new FakeController();

        ownership.attach(first);
        ownership.releaseForNavigation();

        assertTrue(first.released);
        assertEquals(0, ownership.getOwnedCount());

        ownership.attach(second);
        ownership.releaseForStop();
        ownership.releaseForStop();

        assertTrue(second.released);
        assertEquals(0, ownership.getOwnedCount());
    }

    private static final class FakeController implements LivePlayerOwnership.Controller {
        boolean released;
        @Override public void release() { released = true; }
    }
}
