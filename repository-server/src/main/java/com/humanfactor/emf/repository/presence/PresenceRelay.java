package com.humanfactor.emf.repository.presence;

import java.util.function.Consumer;

/**
 * A publish/subscribe relay that carries {@link PresenceUpdate}s <b>between nodes</b> (design note
 * {@code presence-websocket-channel.md}, fleet fan-out) so a user connected to one node is visible to peers connected
 * to another. It is the presence sibling of {@code AdminEventBus}, and it drops in behind exactly this interface:
 *
 * <ul>
 *   <li>{@link #none()} — the single-node default. Publishes nowhere, delivers nothing; a {@link PresenceHub} over it
 *       sees only its own connections. This is the whole feature for Local Vellum and any deployment where all
 *       collaborators share one node.</li>
 *   <li>{@link InMemoryPresenceRelay} — an in-process bus joining several hubs in one JVM (its role in tests, and the
 *       seam the fleet relay implements).</li>
 *   <li>{@link JdbcPresenceRelay} — the fleet-wide binding: publish appends to a shared table, each node tails it and
 *       fans remote updates to its hub. Best-effort, no durability, no mailboxes — the client TTL still fades a stale
 *       peer, so a lost update self-heals.</li>
 * </ul>
 *
 * <p>Delivery must be <b>non-blocking and isolated</b>: a slow or throwing subscriber must never stall a publisher or
 * another subscriber (an update is only a hint).
 */
public interface PresenceRelay {

    /** Publishes a node-level presence change to peer nodes (best-effort). */
    void publish(PresenceUpdate update);

    /** Subscribes a listener for updates from peer nodes; {@link Subscription#close()} detaches it. */
    Subscription subscribe(Consumer<PresenceUpdate> listener);

    /** A live subscription; closing it detaches the listener. */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    /** The single-node relay: a no-op publisher with no subscribers — the default a hub uses off the fleet. */
    static PresenceRelay none() {
        return NoRelay.INSTANCE;
    }

    /** The {@link #none()} singleton. */
    final class NoRelay implements PresenceRelay {
        private static final NoRelay INSTANCE = new NoRelay();
        private static final Subscription CLOSED = () -> { };

        private NoRelay() {
        }

        @Override
        public void publish(PresenceUpdate update) {
            // no peers to relay to
        }

        @Override
        public Subscription subscribe(Consumer<PresenceUpdate> listener) {
            return CLOSED;
        }
    }
}
