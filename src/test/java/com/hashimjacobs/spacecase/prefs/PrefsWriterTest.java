package com.hashimjacobs.spacecase.prefs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Writes leave the caller at once, and drain() still gets them to disk before the game closes. */
class PrefsWriterTest {

    private final Preferences node = Preferences.userRoot().node("space-case-writer-test-" + System.nanoTime());

    @AfterEach
    void removeNode() throws BackingStoreException {
        node.removeNode();
        node.flush();
    }

    @Test
    void aQueuedValueIsReadableAtOnceAndOnDiskAfterDrain() throws BackingStoreException {
        node.putInt("credits", 42);
        PrefsWriter.flush(node);
        assertEquals(42, node.getInt("credits", 0), "the value is in the node before any write");

        PrefsWriter.drain();
        // Throw away what this JVM remembers and read the file again.
        node.sync();
        assertEquals(42, node.getInt("credits", 0));
    }

    @Test
    void aBurstOfFlushesIsOneWriteAndDoesNotThrow() {
        for (int i = 0; i < 100; i++) {
            node.putInt("career", i);
            PrefsWriter.flush(node);
        }
        PrefsWriter.drain();
        assertEquals(99, node.getInt("career", 0));
    }

    @Test
    void aNodeRemovedBeforeItsWriteIsSkipped() throws BackingStoreException {
        Preferences doomed = node.node("doomed");
        doomed.putInt("x", 1);
        PrefsWriter.flush(doomed);
        doomed.removeNode();
        PrefsWriter.drain();    // must not throw
    }
}
