package com.example.iptv.legacy.player;

public final class ChannelSwitchScheduler {
    public interface Poster {
        void postDelayed(Runnable runnable, long delayMs);
        void remove(Runnable runnable);
    }

    private final Poster poster;
    private final long delayMs;
    private Runnable pending;
    private long generation;

    public ChannelSwitchScheduler(Poster poster, long delayMs) {
        this.poster = poster;
        this.delayMs = delayMs;
    }

    public void submit(final Runnable action) {
        cancelPending();
        final long expectedGeneration = ++generation;
        pending = new Runnable() {
            @Override public void run() {
                if (expectedGeneration != generation) return;
                pending = null;
                action.run();
            }
        };
        poster.postDelayed(pending, delayMs);
    }

    public void cancel() {
        cancelPending();
        generation++;
    }

    private void cancelPending() {
        if (pending != null) {
            poster.remove(pending);
            pending = null;
        }
    }
}
