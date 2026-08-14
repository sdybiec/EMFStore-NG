package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * A live, bidirectional presence connection to one project (design note {@code presence-websocket-channel.md}). The
 * local client announces where it is editing and — through the {@link PresenceTransport#open subscription it was
 * opened with} — receives the project's current peer view. Closing the channel withdraws the local presence and
 * tears the connection down.
 *
 * <p>Announcing is idempotent per node: re-announcing the same {@link ModelElementId} keeps the original
 * {@code since} timestamp (a heartbeat, not a move), while announcing a different node restamps it.
 */
public interface PresenceChannel extends AutoCloseable {

    /** Announce that the local user is now editing at {@code structureNode}. */
    void announce(ModelElementId structureNode);

    /** Announce that the local user is no longer at any node, keeping the channel open. */
    void withdraw();

    /** Withdraw and tear down the channel. Idempotent. */
    @Override
    void close();
}
