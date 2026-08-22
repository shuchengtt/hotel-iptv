package com.example.iptv.legacy.data;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class LegacyVodResumeStoreTest {
    @Test
    public void boundsPrunesAndCommitsResumeEntries() {
        FakePreferences preferences = new FakePreferences();
        LegacyVodResumeStore store = new LegacyVodResumeStore(preferences, new LegacyVodResumeStore.Clock() {
            private long value;
            @Override public long now() { return ++value; }
        });
        for (int index = 0; index < 205; index++) {
            store.savePosition("episode-" + index, index * 1000L);
        }
        assertNull(store.positionFor("episode-0"));
        assertEquals(Long.valueOf(204000L), store.positionFor("episode-204"));
        store.prune(new HashSet<String>(Arrays.asList("episode-203", "episode-204")));
        assertEquals(2, store.size());
        store.commitPosition("episode-204", 222000L);
        assertEquals(1, preferences.syncWrites);
        assertEquals(Long.valueOf(222000L), store.positionFor("episode-204"));
    }

    @Test
    public void finalTwoMinutesRestartFromBeginning() {
        assertEquals(0L, LegacyVodResumeStore.startPosition(481000L, 600000L));
        assertEquals(240000L, LegacyVodResumeStore.startPosition(240000L, 600000L));
    }
}

final class FakePreferences implements LegacyVodResumeStore.Preferences {
    private String value;
    int syncWrites;
    @Override public String read() { return value; }
    @Override public boolean write(String value, boolean synchronous) {
        this.value = value;
        if (synchronous) syncWrites++;
        return true;
    }
}
