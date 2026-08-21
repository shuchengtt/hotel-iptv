package com.example.iptv.legacy.data;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

public class AtomicConfigStoreTest {
    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void replacesAndReadsUtf8Configuration() throws Exception {
        AtomicConfigStore store = new AtomicConfigStore(temporaryFolder.getRoot());

        assertNull(store.read());
        store.replace("{\"hotel\":\"轻语酒店\"}");
        assertEquals("{\"hotel\":\"轻语酒店\"}", store.read());
        store.replace("{\"version\":2}");
        assertEquals("{\"version\":2}", store.read());
    }

    @Test
    public void failedReplacementKeepsLastValidFile() throws Exception {
        AtomicConfigStore original = new AtomicConfigStore(temporaryFolder.getRoot());
        original.replace("old");
        AtomicConfigStore failing = new AtomicConfigStore(
                temporaryFolder.getRoot(), new FailOnSecondMoveStrategy());

        try {
            failing.replace("new");
            fail("expected write failure");
        } catch (IOException expected) {
            // The original file must be restored below.
        }

        assertEquals("old", original.read());
    }

    @Test
    public void clearRemovesPublishedAndTemporaryFiles() throws Exception {
        AtomicConfigStore store = new AtomicConfigStore(temporaryFolder.getRoot());
        store.replace("cached");

        store.clear();

        assertNull(store.read());
    }

    private static final class FailOnSecondMoveStrategy
            implements AtomicConfigStore.MoveStrategy {
        private int moves;

        @Override
        public boolean move(File source, File destination) {
            moves++;
            return moves != 2 && source.renameTo(destination);
        }
    }
}
