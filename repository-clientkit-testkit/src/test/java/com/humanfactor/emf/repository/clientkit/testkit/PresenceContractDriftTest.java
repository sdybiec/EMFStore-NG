package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceTransport;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The self-test that gives {@link PresenceTransportContract} its authority.</b> Four realistic defects, each of
 * which leaves presence looking like it works: peers appear, positions update, nothing throws.
 *
 * <p>Two of them are the failures that motivated the contract in the first place. A transport that publishes
 * <em>deltas</em> rather than full snapshots breaks every caller that does
 * {@code registry.replace(project, snapshot)} — the recommended usage — by silently erasing every peer not in the
 * latest frame. A transport that restamps {@code since} on a heartbeat turns "ana has been here 20 minutes" into
 * "ana just arrived", every few seconds, forever.
 */
class PresenceContractDriftTest {

    @Test
    void theContractCatchesATransportThatPublishesDeltas() {
        AssertionError failure = assertThrows(AssertionError.class,
                () -> contractOver(DeltaSnapshots::new).aSnapshotIsTheFullPeerListNotADelta(),
                "a delta-shaped transport silently erases peers from every registry.replace caller");
        assertTrue(failure.getMessage().contains("authoritative list")
                        || failure.getMessage().contains("timed out"), failure.getMessage());
    }

    @Test
    void theContractCatchesAHeartbeatThatRestamps() {
        AssertionError failure = assertThrows(AssertionError.class,
                () -> contractOver(RestampsEveryAnnounce::new).reAnnouncingTheSameNodeKeepsTheOriginalSince());
        assertTrue(failure.getMessage().contains("heartbeat was reported as a move")
                        || failure.getMessage().contains("expected"), failure.getMessage());
    }

    @Test
    void theContractCatchesACloseThatDoesNotWithdraw() {
        assertThrows(AssertionError.class,
                () -> contractOver(CloseDoesNotWithdraw::new).closingWithdrawsTheLocalPresence(),
                "a stale presence outlives the session that owned it");
    }

    @Test
    void theContractCatchesACloseThatIsNotIdempotent() {
        assertThrows(AssertionError.class,
                () -> contractOver(CloseThrowsTwice::new).closeIsIdempotent());
    }

    /** The contract over an honest hub, with each transport wrapped by {@code defect}. */
    private static PresenceTransportContract contractOver(UnaryOperator<PresenceTransport> defect) {
        InMemoryPresenceHub hub = new InMemoryPresenceHub();
        return new PresenceTransportContract() {
            @Override
            protected PresenceTransport transportFor(String username) {
                return defect.apply(hub.transportFor(username));
            }

            @Override
            protected Duration timeout() {
                return Duration.ofMillis(400); // these are meant to fail; do not wait the full five seconds
            }
        };
    }

    // ---- the injected defects ------------------------------------------------------------------------------------

    /** Publishes only the most recent entry, so a caller doing {@code replace(...)} drops every other peer. */
    private static final class DeltaSnapshots implements PresenceTransport {
        private final PresenceTransport delegate;

        DeltaSnapshots(PresenceTransport delegate) {
            this.delegate = delegate;
        }

        @Override
        public PresenceChannel open(String projectId, Consumer<List<Presence>> onPresence) {
            return delegate.open(projectId, peers ->
                    onPresence.accept(peers.isEmpty() ? List.of() : List.of(peers.get(peers.size() - 1))));
        }
    }

    /** Implements the heartbeat as withdraw-then-announce, which restamps {@code since} every time. */
    private static final class RestampsEveryAnnounce implements PresenceTransport {
        private final PresenceTransport delegate;

        RestampsEveryAnnounce(PresenceTransport delegate) {
            this.delegate = delegate;
        }

        @Override
        public PresenceChannel open(String projectId, Consumer<List<Presence>> onPresence) {
            PresenceChannel channel = delegate.open(projectId, onPresence);
            return new PresenceChannel() {
                @Override public void announce(ModelElementId node) {
                    channel.withdraw();   // the defect: every announce looks like a fresh arrival
                    channel.announce(node);
                }
                @Override public void withdraw() { channel.withdraw(); }
                @Override public void close() { channel.close(); }
            };
        }
    }

    /** Tears down locally without telling the hub, leaving a presence nobody owns. */
    private static final class CloseDoesNotWithdraw implements PresenceTransport {
        private final PresenceTransport delegate;

        CloseDoesNotWithdraw(PresenceTransport delegate) {
            this.delegate = delegate;
        }

        @Override
        public PresenceChannel open(String projectId, Consumer<List<Presence>> onPresence) {
            PresenceChannel channel = delegate.open(projectId, onPresence);
            return new PresenceChannel() {
                @Override public void announce(ModelElementId node) { channel.announce(node); }
                @Override public void withdraw() { channel.withdraw(); }
                @Override public void close() { /* the defect: the peer is never withdrawn */ }
            };
        }
    }

    /** Throws on a second close, so a caller with a finally-block and an early close crashes. */
    private static final class CloseThrowsTwice implements PresenceTransport {
        private final PresenceTransport delegate;

        CloseThrowsTwice(PresenceTransport delegate) {
            this.delegate = delegate;
        }

        @Override
        public PresenceChannel open(String projectId, Consumer<List<Presence>> onPresence) {
            PresenceChannel channel = delegate.open(projectId, onPresence);
            return new PresenceChannel() {
                private boolean closed;

                @Override public void announce(ModelElementId node) { channel.announce(node); }
                @Override public void withdraw() { channel.withdraw(); }

                @Override public void close() {
                    if (closed) {
                        throw new IllegalStateException("already closed");
                    }
                    closed = true;
                    channel.close();
                }
            };
        }
    }
}
