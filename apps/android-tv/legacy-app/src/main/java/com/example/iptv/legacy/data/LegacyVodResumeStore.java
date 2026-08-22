package com.example.iptv.legacy.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LegacyVodResumeStore {
    public interface Preferences {
        String read();
        boolean write(String value, boolean synchronous);
    }

    public interface Clock { long now(); }

    private static final int MAX_ENTRIES = 200;
    private static final long COMPLETION_WINDOW_MS = 120000L;
    private final Preferences preferences;
    private final Clock clock;
    private Map<String, Entry> entries;

    public LegacyVodResumeStore(Context context) {
        this(new AndroidPreferences(context.getSharedPreferences("vod_resume", Context.MODE_PRIVATE)),
                new Clock() { @Override public long now() { return System.currentTimeMillis(); } });
    }

    public LegacyVodResumeStore(Preferences preferences, Clock clock) {
        this.preferences = preferences;
        this.clock = clock;
        this.entries = decode(preferences.read());
    }

    public synchronized Long positionFor(String episodeId) {
        Entry value = entries.get(episodeId);
        return value == null ? null : Long.valueOf(value.positionMs);
    }

    public synchronized void savePosition(String episodeId, long positionMs) {
        update(episodeId, positionMs, false);
    }

    public synchronized boolean commitPosition(String episodeId, long positionMs) {
        return update(episodeId, positionMs, true);
    }

    public synchronized void remove(String episodeId) {
        if (entries.remove(episodeId) != null) persist(false);
    }

    public synchronized void prune(Set<String> validEpisodeIds) {
        entries.keySet().retainAll(validEpisodeIds);
        persist(false);
    }

    public synchronized int size() { return entries.size(); }

    public static long startPosition(long positionMs, long durationMs) {
        if (positionMs <= 0L || durationMs <= 0L) return 0L;
        long clamped = Math.min(positionMs, durationMs);
        return durationMs - clamped < COMPLETION_WINDOW_MS ? 0L : clamped;
    }

    private boolean update(String episodeId, long positionMs, boolean synchronous) {
        if (episodeId == null || episodeId.trim().length() == 0) {
            throw new IllegalArgumentException("episodeId");
        }
        if (positionMs <= 0L) entries.remove(episodeId);
        else entries.put(episodeId, new Entry(positionMs, clock.now()));
        trim();
        return persist(synchronous);
    }

    private void trim() {
        if (entries.size() <= MAX_ENTRIES) return;
        List<Map.Entry<String, Entry>> values = new ArrayList<Map.Entry<String, Entry>>(entries.entrySet());
        Collections.sort(values, new Comparator<Map.Entry<String, Entry>>() {
            @Override public int compare(Map.Entry<String, Entry> left, Map.Entry<String, Entry> right) {
                return Long.compare(right.getValue().updatedAt, left.getValue().updatedAt);
            }
        });
        Map<String, Entry> next = new HashMap<String, Entry>();
        for (int index = 0; index < MAX_ENTRIES; index++) {
            Map.Entry<String, Entry> value = values.get(index);
            next.put(value.getKey(), value.getValue());
        }
        entries = next;
    }

    private boolean persist(boolean synchronous) {
        JSONObject root = new JSONObject();
        try {
            for (Map.Entry<String, Entry> item : entries.entrySet()) {
                JSONObject value = new JSONObject();
                value.put("position_ms", item.getValue().positionMs);
                value.put("updated_at", item.getValue().updatedAt);
                root.put(item.getKey(), value);
            }
        } catch (JSONException ignored) {
            return false;
        }
        return preferences.write(root.toString(), synchronous);
    }

    private static Map<String, Entry> decode(String raw) {
        Map<String, Entry> values = new HashMap<String, Entry>();
        if (raw == null || raw.trim().length() == 0) return values;
        try {
            JSONObject root = new JSONObject(raw);
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject value = root.getJSONObject(key);
                values.put(key, new Entry(value.optLong("position_ms", 0L),
                        value.optLong("updated_at", 0L)));
            }
        } catch (JSONException ignored) {
            values.clear();
        }
        return values;
    }

    private static final class Entry {
        final long positionMs;
        final long updatedAt;
        Entry(long positionMs, long updatedAt) { this.positionMs = positionMs; this.updatedAt = updatedAt; }
    }

    private static final class AndroidPreferences implements Preferences {
        private final SharedPreferences preferences;
        AndroidPreferences(SharedPreferences preferences) { this.preferences = preferences; }
        @Override public String read() { return preferences.getString("entries", null); }
        @Override public boolean write(String value, boolean synchronous) {
            SharedPreferences.Editor editor = preferences.edit().putString("entries", value);
            if (synchronous) return editor.commit();
            editor.apply();
            return true;
        }
    }
}
