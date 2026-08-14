package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

/** The server presence hub (design note presence-websocket-channel.md): per-project fan-out, TTL, and isolation. */
class PresenceHubTest {

    private final AtomicLong clock = new AtomicLong(0);
    private final LongSupplier now = clock::get;

    /** A connection sink that remembers the latest snapshot it was handed and whether it was closed. */
    private static final class CapturingSink implements PresenceHub.Sink {
        volatile List<PresencePeer> last = List.of();
        volatile boolean closed;

        @Override
        public void present(List<PresencePeer> peers) {
            last = peers;
        }

        @Override
        public void close() {
            closed = true;
        }

        List<String> users() {
            return last.stream().map(PresencePeer::username).toList();
        }
    }

    private PresenceHub hub(long ttlMillis) {
        return new PresenceHub(Duration.ofMillis(ttlMillis), now);
    }

    @Test
    void joinHandsTheNewcomerTheCurrentSnapshot() {
        PresenceHub hub = hub(30_000);
        CapturingSink ana = new CapturingSink();
        PresenceHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        anaReg.announce("na", Instant.EPOCH);

        CapturingSink bob = new CapturingSink();
        hub.join("P", "c2", "bob", bob); // joins after ana announced

        assertEquals(List.of("ana"), bob.users(), "the newcomer sees who is already present");
    }

    @Test
    void announceFansOutToEveryConnectionInTheProject() {
        PresenceHub hub = hub(30_000);
        CapturingSink ana = new CapturingSink();
        CapturingSink bob = new CapturingSink();
        PresenceHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        hub.join("P", "c2", "bob", bob);

        anaReg.announce("na", Instant.EPOCH);

        assertEquals(List.of("ana"), ana.users());
        assertEquals(List.of("ana"), bob.users());
    }

    @Test
    void theUsernameIsServerOwnedNotTakenFromTheAnnounce() {
        PresenceHub hub = hub(30_000);
        CapturingSink sink = new CapturingSink();
        PresenceHub.Registration reg = hub.join("P", "c1", "ana", sink);
        reg.announce("na", Instant.EPOCH);
        assertEquals("ana", sink.last.get(0).username(), "the peer carries the join identity, not a client value");
        assertEquals("na", sink.last.get(0).structureNode());
    }

    @Test
    void withdrawRemovesTheLocalPeerButKeepsTheConnection() {
        PresenceHub hub = hub(30_000);
        CapturingSink ana = new CapturingSink();
        CapturingSink bob = new CapturingSink();
        PresenceHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        PresenceHub.Registration bobReg = hub.join("P", "c2", "bob", bob);
        anaReg.announce("na", Instant.EPOCH);
        bobReg.announce("nb", Instant.EPOCH);

        anaReg.withdraw();
        assertEquals(List.of("bob"), bob.users());

        anaReg.announce("na2", Instant.EPOCH); // same connection can re-announce
        assertEquals(List.of("ana", "bob"), bob.users());
    }

    @Test
    void closeDropsThePeerForEveryoneElse() {
        PresenceHub hub = hub(30_000);
        CapturingSink bob = new CapturingSink();
        PresenceHub.Registration anaReg = hub.join("P", "c1", "ana", new CapturingSink());
        PresenceHub.Registration bobReg = hub.join("P", "c2", "bob", bob);
        anaReg.announce("na", Instant.EPOCH);
        bobReg.announce("nb", Instant.EPOCH);
        assertEquals(2, bob.last.size());

        anaReg.close();
        assertEquals(List.of("bob"), bob.users());
    }

    @Test
    void aSilentConnectionExpiresAfterTheTtl() {
        PresenceHub hub = hub(1_000);
        CapturingSink ana = new CapturingSink();
        PresenceHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        anaReg.announce("na", Instant.EPOCH);
        assertEquals(1, hub.snapshot("P").size());

        clock.set(1_000); // reached the TTL with no further frames
        assertTrue(hub.snapshot("P").isEmpty(), "a half-open connection fades out");
    }

    @Test
    void touchKeepsAConnectionAliveAcrossTheTtl() {
        PresenceHub hub = hub(1_000);
        CapturingSink ana = new CapturingSink();
        PresenceHub.Registration anaReg = hub.join("P", "c1", "ana", ana);
        anaReg.announce("na", Instant.EPOCH);

        clock.set(900);
        anaReg.touch(); // heartbeat before expiry
        clock.set(1_800); // 900ms since the last frame — still within TTL
        assertEquals(1, hub.snapshot("P").size());
    }

    @Test
    void presenceIsScopedPerProject() {
        PresenceHub hub = hub(30_000);
        PresenceHub.Registration inP = hub.join("P", "c1", "ana", new CapturingSink());
        CapturingSink other = new CapturingSink();
        hub.join("Q", "c2", "bob", other);
        inP.announce("na", Instant.EPOCH);

        assertEquals(1, hub.snapshot("P").size());
        assertTrue(hub.snapshot("Q").isEmpty(), "an announce in P must not appear in Q");
        assertTrue(other.users().isEmpty());
    }

    @Test
    void disconnectDropsAndClosesEveryConnectionOfAUser() {
        PresenceHub hub = hub(30_000);
        CapturingSink bob = new CapturingSink();
        CapturingSink anaSink1 = new CapturingSink();
        CapturingSink anaSink2 = new CapturingSink();
        PresenceHub.Registration ana1 = hub.join("P", "c1", "ana", anaSink1);
        PresenceHub.Registration ana2 = hub.join("P", "c2", "ana", anaSink2);
        PresenceHub.Registration bobReg = hub.join("P", "c3", "bob", bob);
        ana1.announce("na", Instant.EPOCH);
        ana2.announce("na2", Instant.EPOCH);
        bobReg.announce("nb", Instant.EPOCH);

        hub.disconnect("P", "ana"); // e.g. READ revoked for ana

        assertEquals(List.of("bob"), bob.users());
        assertTrue(anaSink1.closed, "the revoked connection's socket is closed");
        assertTrue(anaSink2.closed, "every one of the user's connections is closed");
    }

    @Test
    void twoConnectionsOfOneUserCollapseToASinglePeer() {
        PresenceHub hub = hub(30_000);
        PresenceHub.Registration ana1 = hub.join("P", "c1", "ana", new CapturingSink());
        PresenceHub.Registration ana2 = hub.join("P", "c2", "ana", new CapturingSink());
        ana1.announce("na", Instant.EPOCH);
        ana2.announce("na2", Instant.EPOCH);

        // The same human on two connections is one presence — the snapshot lists the username once (the client
        // registry keys by username too, so this matches what a peer ultimately sees).
        assertEquals(List.of("ana"), hub.snapshot("P").stream().map(PresencePeer::username).toList());
    }
}
