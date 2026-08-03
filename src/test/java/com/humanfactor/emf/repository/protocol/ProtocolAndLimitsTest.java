package com.humanfactor.emf.repository.protocol;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolAndLimitsTest {

    private final ProtocolNegotiator negotiator =
            new ProtocolNegotiator(FormatVersion.of(1, 3), FormatVersion.of(1, 1));

    @Test
    void compatibleClientNegotiates() {
        assertEquals(FormatVersion.of(1, 2), negotiator.negotiate(FormatVersion.of(1, 2)));
    }

    @Test
    void tooOldClientRejected() {
        assertThrows(IncompatibleProtocolException.class, () -> negotiator.negotiate(FormatVersion.of(1, 0)));
    }

    @Test
    void newerClientRejected() {
        assertThrows(IncompatibleProtocolException.class, () -> negotiator.negotiate(FormatVersion.of(1, 5)));
    }

    @Test
    void majorMismatchRejected() {
        assertThrows(IncompatibleProtocolException.class, () -> negotiator.negotiate(FormatVersion.of(2, 0)));
    }

    @Test
    void rateLimiterAllowsThenBlocksThenResets() {
        AtomicLong now = new AtomicLong(0);
        RateLimiter limiter = new RateLimiter(2, 1000, now::get);
        assertTrue(limiter.tryAcquire("s"));
        assertTrue(limiter.tryAcquire("s"));
        assertFalse(limiter.tryAcquire("s")); // over limit within the window
        now.set(1500);                          // new window
        assertTrue(limiter.tryAcquire("s"));
    }
}
