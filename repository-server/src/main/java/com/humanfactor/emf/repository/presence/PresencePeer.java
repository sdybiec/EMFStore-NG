package com.humanfactor.emf.repository.presence;

import java.time.Instant;

/**
 * One peer in a project's ephemeral presence view (design note {@code presence-websocket-channel.md}): who is
 * editing, at which structure node, since when. The {@code structureNode} is an <b>opaque pointer</b> — the server
 * never interprets it (the "push pointers, never payloads" rule the version-event channel already follows), so this
 * server-side type carries it as a plain {@link String} and needs no model dependency.
 *
 * <p>The {@code username} is always the authenticated identity the server stamped from the session — never a value a
 * client asserted — so presence cannot be spoofed onto another user's name.
 */
public record PresencePeer(String username, String structureNode, Instant since) {

    public PresencePeer {
        if (username == null) {
            throw new IllegalArgumentException("username");
        }
        if (structureNode == null) {
            throw new IllegalArgumentException("structureNode");
        }
        if (since == null) {
            throw new IllegalArgumentException("since");
        }
    }
}
