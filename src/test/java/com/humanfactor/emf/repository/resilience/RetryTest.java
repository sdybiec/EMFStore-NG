package com.humanfactor.emf.repository.resilience;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for {@link Retry} (production-readiness PROD-12): transient failures are retried with
 * exponential backoff, non-retryable failures fail fast (keeping crypto fail-closed), and backoff grows.
 */
class RetryTest {

    private final List<Long> slept = new ArrayList<>();

    private Retry retry(int attempts) {
        // No-op sleeper that records the requested backoff intervals.
        return new Retry(attempts, 10, 1000, e -> e instanceof IOException, slept::add);
    }

    @Test
    void succeedsAfteraFewTransientFailures() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        String result = retry(5).call(() -> {
            if (calls.incrementAndGet() < 3) {
                throw new IOException("connection reset");
            }
            return "ok";
        });
        assertEquals("ok", result);
        assertEquals(3, calls.get());
    }

    @Test
    void rethrowsANonRetryableFailureImmediately() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> retry(5).call(() -> {
            calls.incrementAndGet();
            throw new IllegalStateException("wrong key"); // not IOException → not transient
        }));
        assertEquals(1, calls.get()); // no retries — fail fast (crypto stays fail-closed)
    }

    @Test
    void throwsTheLastFailureAfterExhaustingAttempts() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IOException.class, () -> retry(3).call(() -> {
            calls.incrementAndGet();
            throw new IOException("still down");
        }));
        assertEquals(3, calls.get());
        assertEquals(List.of(10L, 20L), slept); // exponential backoff between the 3 attempts
    }
}
