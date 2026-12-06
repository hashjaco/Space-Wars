package com.hashimjacobs.spacecase.prefs;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * Writes preference nodes to disk off the FX thread.
 *
 * Clearing a level credits each pilot's career, credits and help, files a high score and records
 * the clear: half a dozen flushes, each a locked file write. On a Raspberry Pi's SD card that was a
 * tenth of a second on the frame the flagship died, and more with every pilot. The values are in
 * the node the moment they are put, so nothing in the game waits on the write; only the disk does.
 *
 * A node already queued is not queued again, so a burst of puts costs one write. The JDK syncs
 * every node from a shutdown hook as well, and {@link #drain} is called on the way out, so a write
 * still queued when the game closes is not lost.
 */
public final class PrefsWriter {

    private static final Set<Preferences> QUEUED = ConcurrentHashMap.newKeySet();
    /**
     * How long a queued node waits before it is written. A write holds the node's lock, and a
     * level clear puts to the same nodes once per pilot: written at once, the second pilot's put
     * waited out the first pilot's write on the FX thread. Waiting lets the burst land first.
     */
    private static final long SETTLE_MILLIS = 1500;
    private static final ScheduledExecutorService WRITER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "prefs-writer");
        thread.setDaemon(true);
        return thread;
    });

    private PrefsWriter() {
    }

    /** Queues {@code node} to be written. Returns at once. */
    public static void flush(Preferences node) {
        if (!QUEUED.add(node)) {
            return;
        }
        WRITER.schedule(() -> {
            // Off the queue before the write, so a put that lands during it queues another. Gone
            // already if drain() wrote it.
            if (!QUEUED.remove(node)) {
                return;
            }
            try {
                node.flush();
            } catch (BackingStoreException | IllegalStateException unwritable) {
                // Losing a preference is not worth interrupting play over; a removed node has
                // nothing left to write.
            }
        }, SETTLE_MILLIS, TimeUnit.MILLISECONDS);
    }

    /** Writes every queued node now, on the caller's thread. For shutdown and for tests that read the disk. */
    public static void drain() {
        for (Preferences node : QUEUED.toArray(Preferences[]::new)) {
            QUEUED.remove(node);
            try {
                node.flush();
            } catch (BackingStoreException | IllegalStateException unwritable) {
                // The JDK's own shutdown sync is the backstop.
            }
        }
    }
}
