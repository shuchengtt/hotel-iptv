package com.example.iptv.legacy.player;

import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;

/** Binds ExoPlayer callbacks to the immutable media generation that installed them. */
final class GenerationBoundPlayerListener {
    private GenerationBoundPlayerListener() { }

    static Callback create(long generation,
                           LegacyCatchupPlayerController.Engine.Listener callback) {
        if (callback == null) throw new IllegalArgumentException("callback");
        return new Callback(generation, callback);
    }

    static final class Callback implements Player.Listener {
        private final long generation;
        private final LegacyCatchupPlayerController.Engine.Listener callback;

        Callback(long generation, LegacyCatchupPlayerController.Engine.Listener callback) {
            this.generation = generation;
            this.callback = callback;
        }

            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) callback.onReady(generation);
                else if (state == Player.STATE_ENDED) callback.onEnded(generation);
            }

            @Override public void onPlayerError(PlaybackException error) {
                dispatchError(error.getMessage());
            }

        void dispatchError(String message) {
            callback.onError(generation, message);
        }
    }
}
