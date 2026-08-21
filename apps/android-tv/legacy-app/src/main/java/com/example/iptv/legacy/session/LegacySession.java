package com.example.iptv.legacy.session;

import android.os.Handler;
import android.os.Looper;

import com.example.iptv.legacy.model.PublishedConfig;
import com.example.iptv.legacy.model.WeatherData;

import java.util.concurrent.CopyOnWriteArrayList;

public final class LegacySession {
    public enum State {
        NEEDS_SETUP,
        LOADING,
        READY,
        UNAVAILABLE
    }

    public interface Listener {
        void onSessionChanged(Snapshot snapshot);
    }

    public interface Dispatcher {
        void dispatch(Runnable runnable);
    }

    public static final class Snapshot {
        private final State state;
        private final boolean stale;
        private final PublishedConfig config;
        private final WeatherData weather;
        private final String errorCode;
        private final String errorMessage;

        private Snapshot(State state, boolean stale, PublishedConfig config,
                         WeatherData weather, String errorCode, String errorMessage) {
            this.state = state;
            this.stale = stale;
            this.config = config;
            this.weather = weather;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
        }

        public static Snapshot needsSetup() {
            return new Snapshot(State.NEEDS_SETUP, false, null, null, null, null);
        }

        public static Snapshot loading() {
            return new Snapshot(State.LOADING, false, null, null, null, null);
        }

        public static Snapshot ready(PublishedConfig config, WeatherData weather,
                                     boolean stale, String errorCode, String errorMessage) {
            return new Snapshot(State.READY, stale, config, weather, errorCode, errorMessage);
        }

        public static Snapshot unavailable(String errorCode, String errorMessage) {
            return new Snapshot(State.UNAVAILABLE, false, null, null, errorCode, errorMessage);
        }

        public State getState() { return state; }
        public boolean isStale() { return stale; }
        public PublishedConfig getConfig() { return config; }
        public WeatherData getWeather() { return weather; }
        public String getErrorCode() { return errorCode; }
        public String getErrorMessage() { return errorMessage; }
    }

    private final Dispatcher dispatcher;
    private final CopyOnWriteArrayList<Listener> listeners =
            new CopyOnWriteArrayList<Listener>();
    private volatile Snapshot snapshot = Snapshot.loading();

    public LegacySession() {
        final Handler handler = new Handler(Looper.getMainLooper());
        this.dispatcher = new Dispatcher() {
            @Override
            public void dispatch(Runnable runnable) {
                handler.post(runnable);
            }
        };
    }

    public LegacySession(Dispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    public Snapshot snapshot() {
        return snapshot;
    }

    public void addListener(final Listener listener) {
        listeners.addIfAbsent(listener);
        final Snapshot current = snapshot;
        dispatcher.dispatch(new Runnable() {
            @Override public void run() { listener.onSessionChanged(current); }
        });
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    void publish(final Snapshot value) {
        snapshot = value;
        dispatcher.dispatch(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : listeners) {
                    listener.onSessionChanged(value);
                }
            }
        });
    }
}
