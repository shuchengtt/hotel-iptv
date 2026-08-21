package com.example.iptv.legacy.session;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RefreshDecisionTest {
    @Test
    public void onlyNewerPublishedVersionTriggersFetch() {
        assertFalse(RefreshDecision.shouldFetch(1651L, 1651L));
        assertFalse(RefreshDecision.shouldFetch(1651L, 1650L));
        assertTrue(RefreshDecision.shouldFetch(1651L, 1652L));
        assertTrue(RefreshDecision.shouldFetch(0L, 1L));
    }

    @Test
    public void fetchedConfigurationCannotRollBackActiveVersion() {
        assertTrue(RefreshDecision.shouldAccept(1651L, 1651L));
        assertTrue(RefreshDecision.shouldAccept(1651L, 1652L));
        assertFalse(RefreshDecision.shouldAccept(1651L, 1650L));
    }
}
