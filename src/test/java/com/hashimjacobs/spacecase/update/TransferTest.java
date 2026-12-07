package com.hashimjacobs.spacecase.update;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransferTest {

    private static final long MB = 1024 * 1024;
    private static final long MS = 1_000_000L;

    private long now;
    private final Transfer transfer = new Transfer(() -> now);

    @Test
    void saysHowMuchOfHowMuch() {
        transfer.sample(MB * 413 / 10, 96 * MB);
        assertEquals("41.3 of 96.0 MB", transfer.summary());
        assertEquals(41.3 / 96, transfer.fraction(), 1e-3);
    }

    @Test
    void bothFiguresShareTheTotalsUnit() {
        transfer.sample(512, 3 * MB);
        assertEquals("0.0 of 3.0 MB", transfer.summary());
        transfer.sample(300, 2048);
        assertEquals("0.3 of 2.0 KB", transfer.summary());
        transfer.sample(10, 900);
        assertEquals("10 of 900 B", transfer.summary());
    }

    @Test
    void withNoSizeThereIsNoFraction() {
        transfer.sample(5 * MB, -1);
        assertEquals(-1, transfer.fraction());
        assertEquals("5.0 MB", transfer.summary());
    }

    @Test
    void theSpeedAppearsAfterASecondAndFollowsTheDownload() {
        transfer.sample(0, 100 * MB);
        now = 500 * MS;
        transfer.sample(MB, 100 * MB);
        assertEquals("1.0 of 100.0 MB", transfer.summary(), "half a second is too short to call a speed");
        now = 1000 * MS;
        transfer.sample(2 * MB, 100 * MB);
        assertEquals("2.0 of 100.0 MB, 2.0 MB/s", transfer.summary());
        now = 2000 * MS;
        transfer.sample(8 * MB, 100 * MB);
        assertEquals("8.0 of 100.0 MB, 4.0 MB/s", transfer.summary(), "halfway from 2 towards the 6 just measured");
    }

    @Test
    void theScreenIsToldTenTimesASecondAndAlwaysAtTheEnd() {
        assertTrue(transfer.sample(1, 1000), "the first report");
        now = 50 * MS;
        assertFalse(transfer.sample(2, 1000));
        now = 99 * MS;
        assertFalse(transfer.sample(3, 1000));
        now = 100 * MS;
        assertTrue(transfer.sample(4, 1000));
        now = 101 * MS;
        assertTrue(transfer.sample(1000, 1000), "the last report, however soon after another");
        assertEquals(1.0, transfer.fraction());
    }
}
