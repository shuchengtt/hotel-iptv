package com.example.iptv.legacy.player;

import com.google.android.exoplayer2.Player;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public final class GenerationBoundPlayerListenerTest {
    @Test public void replacementListenersKeepTheirOwnGenerationForReadyEndedAndError() {
        RecordingCallback callback = new RecordingCallback();
        GenerationBoundPlayerListener.Callback oldListener = GenerationBoundPlayerListener.create(41L, callback);
        GenerationBoundPlayerListener.Callback newListener = GenerationBoundPlayerListener.create(42L, callback);

        oldListener.onPlaybackStateChanged(Player.STATE_READY);
        oldListener.onPlaybackStateChanged(Player.STATE_ENDED);
        oldListener.dispatchError("old");
        newListener.onPlaybackStateChanged(Player.STATE_READY);
        newListener.onPlaybackStateChanged(Player.STATE_ENDED);
        newListener.dispatchError("new");

        assertEquals(Arrays.asList(
                "ready:41", "ended:41", "error:41:old",
                "ready:42", "ended:42", "error:42:new"), callback.events);
    }

    private static final class RecordingCallback implements LegacyCatchupPlayerController.Engine.Listener {
        final List<String> events = new ArrayList<String>();
        @Override public void onReady(long generation) { events.add("ready:" + generation); }
        @Override public void onEnded(long generation) { events.add("ended:" + generation); }
        @Override public void onError(long generation, String message) { events.add("error:" + generation + ":" + message); }
    }
}
