package com.humanfactor.emf.repository.clientkit.emf;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimingStatsTest {

    private static long ms(long millis) {
        return millis * 1_000_000L;
    }

    @Test
    void accumulatesCountAverageMaxAndTotal() {
        TimingStats stats = new TimingStats();
        stats.record(ms(1));
        stats.record(ms(3));
        stats.record(ms(2));

        assertEquals(3, stats.count());
        assertEquals(2.0, stats.averageMillis(), 1e-6);
        assertEquals(3.0, stats.maxMillis(), 1e-6);
        assertEquals(6.0, stats.totalMillis(), 1e-6);
    }

    @Test
    void resetClearsEverything() {
        TimingStats stats = new TimingStats();
        stats.record(ms(5));
        stats.reset();

        assertEquals(0, stats.count());
        assertEquals(0.0, stats.averageMillis());
        assertEquals(0.0, stats.maxMillis());
    }

    @Test
    void emptyStatsAreZero() {
        TimingStats stats = new TimingStats();
        assertEquals(0, stats.count());
        assertEquals(0.0, stats.averageMillis());
        assertTrue(stats.summary("op").startsWith("op: n=0"));
    }
}
