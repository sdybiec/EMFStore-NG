package com.humanfactor.emf.repository.presence;

import java.util.Optional;

/**
 * Resolves a browser stream ticket to a session id value for the presence WebSocket upgrade (ADR 0015 phase 0.4),
 * without coupling the presence servlet to the HTTP server's {@code StreamTicketStore}. Given the {@code ?ticket=}
 * value and the {@code projectId} from the upgrade path, returns the session id string to authorize with, or empty
 * when the ticket is absent, unknown, expired, already used, or bound to a different project.
 */
@FunctionalInterface
public interface StreamTicketResolver {

    /** The session id value for {@code ticket} (when valid for {@code projectId}), or empty. */
    Optional<String> resolve(String ticket, String projectId);

    /** A resolver that redeems nothing — the default when no ticket store is wired (header-auth only). */
    StreamTicketResolver NONE = (ticket, projectId) -> Optional.empty();
}
