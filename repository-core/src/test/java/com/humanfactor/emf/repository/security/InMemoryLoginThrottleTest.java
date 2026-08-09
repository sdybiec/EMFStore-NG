package com.humanfactor.emf.repository.security;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Failed-login backoff ({@link InMemoryLoginThrottle}, ADR&nbsp;0003 Phase&nbsp;3): locks at the threshold, the
 * window grows exponentially and is capped, an elapsed window frees the subject, and a success resets the count.
 * A fixed clock makes the timing deterministic.
 */
class InMemoryLoginThrottleTest {

    @Test
    void locksAtTheThresholdAndFreesAfterTheWindow() {
        AtomicLong clock = new AtomicLong(0);
        InMemoryLoginThrottle throttle = new InMemoryLoginThrottle(3, 1_000, 8_000, clock::get);

        assertFalse(throttle.isLocked("u"));
        throttle.recordFailure("u");
        throttle.recordFailure("u");
        assertFalse(throttle.isLocked("u"), "below the threshold");

        throttle.recordFailure("u"); // third failure → locked for the base window (1000ms)
        assertTrue(throttle.isLocked("u"));
        clock.set(999);
        assertTrue(throttle.isLocked("u"));
        clock.set(1_000);
        assertFalse(throttle.isLocked("u"), "the window has elapsed");
    }

    @Test
    void theWindowDoublesPerFailureUpToTheCap() {
        AtomicLong clock = new AtomicLong(0);
        InMemoryLoginThrottle throttle = new InMemoryLoginThrottle(1, 1_000, 4_000, clock::get);

        throttle.recordFailure("u");   // shift 0 → 1000ms, until 1000
        clock.set(1_000);
        throttle.recordFailure("u");   // shift 1 → 2000ms, until 3000
        clock.set(3_000);
        throttle.recordFailure("u");   // shift 2 → 4000ms (== cap), until 7000
        clock.set(7_000);
        throttle.recordFailure("u");   // shift 3 → 8000ms, capped to 4000, until 11000

        clock.set(10_999);
        assertTrue(throttle.isLocked("u"), "still locked one ms before the capped window ends");
        clock.set(11_000);
        assertFalse(throttle.isLocked("u"), "window was capped at 4000ms, not 8000ms");
    }

    @Test
    void aSuccessResetsTheCount() {
        AtomicLong clock = new AtomicLong(0);
        InMemoryLoginThrottle throttle = new InMemoryLoginThrottle(2, 1_000, 8_000, clock::get);

        throttle.recordFailure("u");
        throttle.recordFailure("u");
        assertTrue(throttle.isLocked("u"));

        clock.set(1_000);
        throttle.recordSuccess("u");
        throttle.recordFailure("u"); // count restarted → one failure is below the threshold
        assertFalse(throttle.isLocked("u"));
    }
}
