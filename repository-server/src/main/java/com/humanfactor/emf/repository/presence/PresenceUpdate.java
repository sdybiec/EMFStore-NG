package com.humanfactor.emf.repository.presence;

import java.time.Instant;
import java.util.Objects;

/**
 * One node-level presence change relayed to peer nodes (design note {@code presence-websocket-channel.md}, fleet
 * fan-out). A {@link PresenceHub} publishes these on its {@link PresenceRelay} whenever the local truth for a user in a
 * project changes — {@link Kind#PRESENT} carries where the user is (an opaque {@code structureNode} + {@code since});
 * {@link Kind#ABSENT} says the user is no longer present from this node — and applies the ones it receives from other
 * nodes into its remote view. It is the presence analog of {@code AdminEvent}: a best-effort <em>hint</em>, never the
 * durable truth (there is no durable presence truth), TTL-healed if one is lost.
 *
 * <p>{@code origin} is the publishing node's identity; a hub ignores updates stamped with its own {@code origin} (it
 * already knows its local peers), so the relay may echo a publisher its own writes — the same uniform path
 * {@code JdbcAdminEventBus} follows.
 */
public record PresenceUpdate(String origin, String projectId, Kind kind, String username, String structureNode,
                             Instant since) {

    /** Whether the update adds/refreshes a peer or removes one. */
    public enum Kind {
        PRESENT,
        ABSENT
    }

    public PresenceUpdate {
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(username, "username");
        if (kind == Kind.PRESENT && (structureNode == null || since == null)) {
            throw new IllegalArgumentException("a PRESENT update needs a structureNode and a since");
        }
    }

    /** "{@code username} is present in {@code projectId} at {@code peer}'s node, from node {@code origin}." */
    public static PresenceUpdate present(String origin, String projectId, PresencePeer peer) {
        Objects.requireNonNull(peer, "peer");
        return new PresenceUpdate(origin, projectId, Kind.PRESENT, peer.username(), peer.structureNode(), peer.since());
    }

    /** "{@code username} is no longer present in {@code projectId} from node {@code origin}." */
    public static PresenceUpdate absent(String origin, String projectId, String username) {
        return new PresenceUpdate(origin, projectId, Kind.ABSENT, username, null, null);
    }

    /** The peer this update asserts is present (only defined for {@link Kind#PRESENT}). */
    public PresencePeer peer() {
        if (kind != Kind.PRESENT) {
            throw new IllegalStateException("no peer on an ABSENT update");
        }
        return new PresencePeer(username, structureNode, since);
    }
}
