package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * The cross-node fan-out (design note {@code presence-websocket-channel.md}, fleet fan-out): two {@link PresenceHub}s
 * joined by one {@link InMemoryPresenceRelay} — standing in for the fleet relay — must show each other's users, remove
 * them on withdraw, fade a node that goes silent by TTL, keep a remote peer warm on the heartbeat republish, and never
 * double-count a hub's own relayed echo. The in-memory relay delivers synchronously, so these are deterministic with a
 * hand-driven clock.
 */
class PresenceHubRelayTest {

    /** A connection sink that remembers the latest snapshot it was handed. */
    private static final class CapturingSink implements PresenceHub.Sink {
        volatile List<PresencePeer> last = List.of();

        @Override
        public void present(List<PresencePeer> peers) {
            last = peers;
        }

        List<String> users() {
            return last.stream().map(PresencePeer::username).toList();
        }
    }

    private static PresenceHub hub(PresenceRelay relay, String nodeId, AtomicLong clock) {
        return new PresenceHub(Duration.ofSeconds(30), clock::get, relay, nodeId);
    }

    @Test
    void aUserOnOneNodeIsVisibleToAPeerOnAnother() {
        InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
        AtomicLong clock = new AtomicLong();
        PresenceHub nodeA = hub(relay, "A", clock);
        PresenceHub nodeB = hub(relay, "B", clock);

        // bob announces on node B before ana even connects to node A.
        PresenceHub.Registration bob = nodeB.join("P", "cb", "bob", new CapturingSink());
        bob.announce("nb", Instant.EPOCH);

        // ana joins node A and is handed the current view — which already includes the remote bob.
        CapturingSink anaSink = new CapturingSink();
        PresenceHub.Registration ana = nodeA.join("P", "ca", "ana", anaSink);
        assertEquals(List.of("bob"), anaSink.users(), "the newcomer on node A sees the remote peer on node B");

        // ana's own announce fans locally and reaches node B.
        ana.announce("na", Instant.EPOCH);
        assertEquals(List.of("ana", "bob"), nodeA.snapshot("P").stream().map(PresencePeer::username).toList());
        assertEquals(List.of("ana", "bob"), nodeB.snapshot("P").stream().map(PresencePeer::username).toList());
    }

    @Test
    void withdrawOnOneNodeRemovesThePeerElsewhere() {
        InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
        AtomicLong clock = new AtomicLong();
        PresenceHub nodeA = hub(relay, "A", clock);
        PresenceHub nodeB = hub(relay, "B", clock);

        PresenceHub.Registration bob = nodeB.join("P", "cb", "bob", new CapturingSink());
        bob.announce("nb", Instant.EPOCH);
        CapturingSink anaSink = new CapturingSink();
        nodeA.join("P", "ca", "ana", anaSink); // sees bob
        assertEquals(List.of("bob"), anaSink.users());

        bob.withdraw();
        assertEquals(List.of(), anaSink.users(), "the remote peer's withdraw is relayed to node A");
    }

    @Test
    void closingAConnectionRemovesTheRemotePeer() {
        InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
        AtomicLong clock = new AtomicLong();
        PresenceHub nodeA = hub(relay, "A", clock);
        PresenceHub nodeB = hub(relay, "B", clock);

        PresenceHub.Registration bob = nodeB.join("P", "cb", "bob", new CapturingSink());
        bob.announce("nb", Instant.EPOCH);
        CapturingSink anaSink = new CapturingSink();
        nodeA.join("P", "ca", "ana", anaSink);
        assertEquals(List.of("bob"), anaSink.users());

        bob.close(); // bob's socket drops on node B
        assertEquals(List.of(), anaSink.users(), "node A drops the remote peer whose connection closed");
    }

    @Test
    void aSilentRemoteNodeFadesByTtl() {
        InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
        AtomicLong clockA = new AtomicLong();
        AtomicLong clockB = new AtomicLong();
        PresenceHub nodeA = hub(relay, "A", clockA);
        PresenceHub nodeB = hub(relay, "B", clockB);

        PresenceHub.Registration bob = nodeB.join("P", "cb", "bob", new CapturingSink());
        bob.announce("nb", Instant.EPOCH);
        assertEquals(1, nodeA.snapshot("P").size(), "node A sees the remote bob");

        clockA.set(Duration.ofSeconds(30).toMillis()); // node B goes silent; node A's TTL elapses with no refresh
        assertTrue(nodeA.snapshot("P").isEmpty(), "a remote node that stops relaying fades out by TTL");
    }

    @Test
    void aHeartbeatRepublishKeepsARemotePeerWarm() {
        InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
        AtomicLong clockA = new AtomicLong();
        AtomicLong clockB = new AtomicLong();
        PresenceHub nodeA = hub(relay, "A", clockA);
        PresenceHub nodeB = hub(relay, "B", clockB);

        PresenceHub.Registration bob = nodeB.join("P", "cb", "bob", new CapturingSink());
        bob.announce("nb", Instant.EPOCH);

        clockA.set(20_000); // 20s later, still within TTL
        bob.touch();        // the client heartbeat drives a touch on node B, which republishes bob (PRESENT)
        clockA.set(40_000); // now past the ORIGINAL 30s TTL, but the republish refreshed bob's lastSeen at 20s
        assertEquals(List.of("bob"), nodeA.snapshot("P").stream().map(PresencePeer::username).toList(),
                "the heartbeat republish kept the remote peer warm past its original TTL");
    }

    @Test
    void aHubIgnoresItsOwnRelayedEcho() {
        InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
        AtomicLong clock = new AtomicLong();
        PresenceHub nodeA = hub(relay, "A", clock); // the only hub — the relay echoes A's writes back to A

        PresenceHub.Registration ana = nodeA.join("P", "ca", "ana", new CapturingSink());
        ana.announce("na", Instant.EPOCH);

        assertEquals(List.of("ana"), nodeA.snapshot("P").stream().map(PresencePeer::username).toList(),
                "ana appears once — the hub filtered its own echoed PRESENT out of the remote view");
    }

    @Test
    void aUserPresentOnTwoNodesIsCountedOnce() {
        InMemoryPresenceRelay relay = new InMemoryPresenceRelay();
        AtomicLong clock = new AtomicLong();
        PresenceHub nodeA = hub(relay, "A", clock);
        PresenceHub nodeB = hub(relay, "B", clock);

        nodeA.join("P", "ca", "ana", new CapturingSink()).announce("na", Instant.EPOCH);
        nodeB.join("P", "cb", "ana", new CapturingSink()).announce("na2", Instant.EPOCH); // same user, other node

        assertEquals(List.of("ana"), nodeA.snapshot("P").stream().map(PresencePeer::username).toList(),
                "a user connected to two nodes collapses to one presence entry");
    }
}
