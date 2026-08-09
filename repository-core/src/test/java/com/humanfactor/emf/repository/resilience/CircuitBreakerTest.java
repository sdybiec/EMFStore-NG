package com.humanfactor.emf.repository.resilience;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit coverage for {@link CircuitBreaker} (production-readiness PROD-12): it opens after a failure threshold
 * and fails fast, half-opens after the cooldown, closes on a trial success, and re-opens on a trial failure.
 */
class CircuitBreakerTest {

    private final AtomicLong clock = new AtomicLong(0);

    private CircuitBreaker breaker(int threshold, long cooldown) {
        return new CircuitBreaker("db", threshold, cooldown, clock::get);
    }

    private static void fail() throws Exception {
        throw new IOException("dependency down");
    }

    @Test
    void opensAfterTheFailureThresholdAndFailsFast() {
        CircuitBreaker cb = breaker(3, 1000);
        for (int i = 0; i < 3; i++) {
            assertThrows(IOException.class, () -> cb.call(CircuitBreakerTest::failStatic));
        }
        assertEquals(CircuitBreaker.State.OPEN, cb.state());

        // While open, the guarded action is NOT called — the breaker fails fast.
        AtomicInteger calls = new AtomicInteger();
        assertThrows(CircuitOpenException.class, () -> cb.call(() -> {
            calls.incrementAndGet();
            return "unreached";
        }));
        assertEquals(0, calls.get());
    }

    @Test
    void halfOpensAfterCooldownThenClosesOnSuccess() throws Exception {
        CircuitBreaker cb = breaker(1, 500);
        assertThrows(IOException.class, () -> cb.call(CircuitBreakerTest::failStatic));
        assertEquals(CircuitBreaker.State.OPEN, cb.state());

        clock.addAndGet(600); // cooldown elapsed
        String result = cb.call(() -> "recovered"); // half-open trial succeeds
        assertEquals("recovered", result);
        assertEquals(CircuitBreaker.State.CLOSED, cb.state());
    }

    @Test
    void reopensIfTheHalfOpenTrialFails() {
        CircuitBreaker cb = breaker(1, 500);
        assertThrows(IOException.class, () -> cb.call(CircuitBreakerTest::failStatic));
        clock.addAndGet(600);
        assertThrows(IOException.class, () -> cb.call(CircuitBreakerTest::failStatic)); // trial fails
        assertEquals(CircuitBreaker.State.OPEN, cb.state());
    }

    private static String failStatic() throws Exception {
        fail();
        return null;
    }
}
