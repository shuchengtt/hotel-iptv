package com.example.iptv.legacy.player;

/** Keeps the live Activity's controller lifetime explicit and idempotent. */
public final class LivePlayerOwnership {
    public interface Controller { void release(); }

    private Controller controller;

    public void attach(Controller value) {
        if (value == null) throw new IllegalArgumentException("controller");
        release();
        controller = value;
    }

    public void releaseForNavigation() { release(); }
    public void releaseForStop() { release(); }
    public int getOwnedCount() { return controller == null ? 0 : 1; }

    private void release() {
        if (controller == null) return;
        Controller current = controller;
        controller = null;
        current.release();
    }
}
