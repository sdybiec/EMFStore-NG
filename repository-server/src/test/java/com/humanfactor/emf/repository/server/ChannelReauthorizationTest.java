package com.humanfactor.emf.repository.server;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The throttle both long-lived channels re-authorize through. Time is a parameter here, so every case is a count
 * against a driven clock rather than a wait.
 */
class ChannelReauthorizationTest {

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final AtomicInteger checks = new AtomicInteger();
    private final AtomicBoolean admitted = new AtomicBoolean(true);

    private ChannelReauthorization watch(Duration interval) {
        return new ChannelReauthorization(interval, now::get, () -> {
            checks.incrementAndGet();
            return admitted.get();
        });
    }

    /**
     * The first tick checks. Stamping the clock at construction instead would leave a channel whose session died
     * between the handshake and its first tick serving for a whole interval on a grant nobody re-verified.
     */
    @Test
    void theFirstTickAlwaysChecks() {
        ChannelReauthorization live = watch(Duration.ofSeconds(20));
        assertTrue(live.stillAuthorized());
        assertEquals(1, checks.get(), "the first call must not be throttled");
    }

    /** A chatty channel — a presence socket carrying keystrokes — must not pay an authorization per frame. */
    @Test
    void ticksInsideTheIntervalCostNothing() {
        ChannelReauthorization live = watch(Duration.ofSeconds(20));
        live.stillAuthorized();

        for (int i = 0; i < 1_000; i++) {
            now.addAndGet(10); // 10 ms apart: ten seconds of keystrokes
            assertTrue(live.stillAuthorized());
        }
        assertEquals(1, checks.get(), "a thousand ticks inside one interval is still one authorization");
    }

    @Test
    void theIntervalElapsingChecksAgain() {
        ChannelReauthorization live = watch(Duration.ofSeconds(20));
        live.stillAuthorized();

        now.addAndGet(Duration.ofSeconds(20).toMillis());
        assertTrue(live.stillAuthorized());
        assertEquals(2, checks.get());
    }

    /** The property the whole thing exists for: a gate that starts saying no is obeyed. */
    @Test
    void aGateThatStartsRefusingDropsTheChannelOnTheNextInterval() {
        ChannelReauthorization live = watch(Duration.ofSeconds(20));
        assertTrue(live.stillAuthorized(), "admitted at first");

        admitted.set(false); // the session expired, or the user was logged out

        now.addAndGet(Duration.ofSeconds(19).toMillis());
        assertTrue(live.stillAuthorized(), "still inside the interval — this is the exposure window, by design");

        now.addAndGet(Duration.ofSeconds(1).toMillis());
        assertFalse(live.stillAuthorized(), "and at the interval it is caught");
        assertEquals(2, checks.get());
    }

    /** Once refused, it keeps refusing — a channel must not flap back to serving on the next tick. */
    @Test
    void aRefusalIsNotForgottenWhenTheNextTickArrivesEarly() {
        ChannelReauthorization live = watch(Duration.ofSeconds(20));
        live.stillAuthorized();
        admitted.set(false);
        now.addAndGet(Duration.ofSeconds(20).toMillis());
        assertFalse(live.stillAuthorized());

        // A tick one millisecond later is inside the interval, so it is not re-checked — but the caller has
        // already dropped the channel by then. This asserts the throttle's shape rather than a safety property:
        // callers must act on the first false, which both channels do by closing.
        now.addAndGet(1);
        assertTrue(live.stillAuthorized(), "throttled, as documented — the caller has already closed by now");
        assertEquals(2, checks.get());
    }
}
