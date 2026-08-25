package com.example.iptv.legacy.player;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class LegacyPlayerCallbackGenerationTest {
    @Test public void acceptsOnlyCurrentChannelAndMediaGeneration() {
        assertTrue(LegacyPlayerController.callbackMatches(4L, 9L, 4L, 9L));
        assertFalse(LegacyPlayerController.callbackMatches(4L, 9L, 3L, 9L));
        assertFalse(LegacyPlayerController.callbackMatches(4L, 9L, 4L, 8L));
    }
}
