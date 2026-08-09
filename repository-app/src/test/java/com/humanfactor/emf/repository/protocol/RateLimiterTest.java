package com.humanfactor.emf.repository.protocol;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link RateLimiter}: fixed-window per-key limiting, and a live reconfigure of the limit and window. */
class RateLimiterTest {

    @Test
    void allowsUpToTheLimitThenRejectsWithinTheWindow() {
        AtomicLong now = new AtomicLong(0);
        RateLimiter limiter = new RateLimiter(2, 1_000, now::get);
        assertTrue(limiter.tryAcquire("a"));
        assertTrue(limiter.tryAcquire("a"));
        assertFalse(limiter.tryAcquire("a"), "third in the window is rejected");
        assertTrue(limiter.tryAcquire("b"), "a different key has its own window");

        now.addAndGet(1_000); // window rolls over
        assertTrue(limiter.tryAcquire("a"));
    }

    @Test
    void reconfigureRetunesTheLimitAndWindowLive() {
        AtomicLong now = new AtomicLong(0);
        RateLimiter limiter = new RateLimiter(1, 1_000, now::get);
        assertTrue(limiter.tryAcquire("a"));
        assertFalse(limiter.tryAcquire("a"), "at the limit of 1");

        limiter.reconfigure(5, 2_000); // operator raises the limit + widens the window
        assertEquals(5, limiter.maxPerWindow());
        assertEquals(2_000, limiter.windowMillis());
        // Advance past the new window so it rolls over, then the raised limit of 5 applies.
        now.addAndGet(2_000);
        for (int i = 0; i < 5; i++) {
            assertTrue(limiter.tryAcquire("a"), "request " + i + " within the raised limit");
        }
        assertFalse(limiter.tryAcquire("a"), "now at the new limit of 5");

        assertThrows(IllegalArgumentException.class, () -> limiter.reconfigure(0, 1_000));
        assertThrows(IllegalArgumentException.class, () -> limiter.reconfigure(1, 0));
    }
}
