package com.humanfactor.emf.repository.transport.http.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.security.SessionId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/**
 * Unit coverage for {@link StreamTicketStore} (ADR 0015 phase 0.2): short-lived, single-use, optionally project-bound
 * tickets for browser SSE / presence auth. Uses a mutable clock to exercise expiry deterministically.
 */
class StreamTicketStoreTest {

    private final MutableClock clock = new MutableClock(Instant.ofEpochSecond(1_000));
    private final StreamTicketStore store = new StreamTicketStore(Duration.ofSeconds(60), clock);
    private final SessionId session = new SessionId("sess-1");

    @Test
    void mintThenRedeemReturnsTheSession() {
        String ticket = store.mint(session, null);
        assertEquals(session, store.redeem(ticket, "any-project").orElseThrow());
    }

    @Test
    void redeemIsSingleUse() {
        String ticket = store.mint(session, null);
        assertTrue(store.redeem(ticket, "p1").isPresent(), "first redeem succeeds");
        assertTrue(store.redeem(ticket, "p1").isEmpty(), "the ticket is consumed — a replay is refused");
    }

    @Test
    void anExpiredTicketIsRejectedAndConsumed() {
        String ticket = store.mint(session, null);
        clock.advance(Duration.ofSeconds(61)); // past the 60s TTL
        assertTrue(store.redeem(ticket, "p1").isEmpty(), "an expired ticket does not resolve");
    }

    @Test
    void aProjectBoundTicketOnlyRedeemsForItsProject() {
        String ticket = store.mint(session, "p1");
        assertTrue(store.redeem(ticket, "p2").isEmpty(), "wrong project ⇒ refused (and consumed)");

        String again = store.mint(session, "p1");
        assertEquals(session, store.redeem(again, "p1").orElseThrow(), "right project ⇒ resolves");
    }

    @Test
    void anUnboundTicketRedeemsForAnyProject() {
        assertEquals(session, store.redeem(store.mint(session, null), "whatever").orElseThrow());
    }

    @Test
    void unknownOrBlankTokensAreEmpty() {
        assertTrue(store.redeem("no-such-token", "p1").isEmpty());
        assertTrue(store.redeem("", "p1").isEmpty());
        assertTrue(store.redeem(null, "p1").isEmpty());
    }

    @Test
    void ttlSecondsIsExposedForTheClientToRefresh() {
        assertEquals(60, store.ttlSeconds());
    }

    /** A {@link Clock} whose instant can be advanced, so ticket expiry is deterministic in tests. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }
}
