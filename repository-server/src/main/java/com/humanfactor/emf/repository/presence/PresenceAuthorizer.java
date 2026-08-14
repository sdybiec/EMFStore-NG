package com.humanfactor.emf.repository.presence;

/**
 * Authorizes a presence subscription at the WebSocket handshake (design note {@code presence-websocket-channel.md}).
 * Presence is READ-gated exactly like a checkout: the production binding resolves the {@code sessionId}, checks the
 * session holds READ on {@code projectId} (the same {@code headOf} gate the version-event stream uses), and returns
 * the authenticated username to attribute presence to. Returning {@code null} (or throwing) rejects the upgrade with
 * 403 before any socket is created.
 *
 * <p>The username comes from here — the authenticated session — never from the client, so presence cannot be spoofed
 * onto another user's name. This seam keeps {@link PresenceWebSocketServlet} independent of the server internals and
 * lets tests supply a stub authorizer.
 */
@FunctionalInterface
public interface PresenceAuthorizer {

    /**
     * @return the authenticated username to attribute presence to when the session holds READ on the project, or
     *         {@code null} to reject the subscription.
     */
    String authorize(String sessionId, String projectId);
}
