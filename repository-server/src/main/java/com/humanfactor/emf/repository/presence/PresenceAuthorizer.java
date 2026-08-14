package com.humanfactor.emf.repository.presence;

/**
 * Authorizes a presence subscription at the WebSocket handshake (design note {@code presence-websocket-channel.md}).
 * Presence is READ-gated exactly like a checkout: the production binding resolves the {@code sessionId}, checks the
 * session holds READ on {@code projectId} (the same {@code headOf} gate the version-event stream uses), and returns
 * the authenticated username to attribute presence to.
 *
 * <p>The {@link Decision} distinguishes the two rejections so the handshake returns the right status — and so the
 * client reacts correctly: {@link Outcome#UNAUTHENTICATED} (no/expired session) is a <b>401</b> the client
 * transparently re-authenticates and retries, while {@link Outcome#DENIED} (a valid session without READ) is a
 * <b>403</b> the client must not retry. This is what makes a revoked READ <em>stick</em>: the dropped socket
 * reconnects, re-handshakes, and is denied.
 *
 * <p>The username always comes from here — the authenticated session — never from the client, so presence cannot be
 * spoofed onto another user's name. This seam keeps {@link PresenceWebSocketServlet} independent of the server
 * internals and lets tests supply a stub authorizer.
 */
@FunctionalInterface
public interface PresenceAuthorizer {

    /** Authorize (or reject) a subscription; see {@link Decision}. */
    Decision authorize(String sessionId, String projectId);

    /** Why a handshake was accepted or rejected. */
    enum Outcome {
        /** The session holds READ — proceed as {@code username}. */
        AUTHORIZED,
        /** No session, or the session has expired — a 401 the client re-authenticates and retries. */
        UNAUTHENTICATED,
        /** A valid session without READ on the project — a 403 the client must not retry. */
        DENIED
    }

    /** An authorization outcome, carrying the authenticated username only when {@link Outcome#AUTHORIZED}. */
    record Decision(Outcome outcome, String username) {

        public static Decision authorized(String username) {
            return new Decision(Outcome.AUTHORIZED, username);
        }

        public static Decision unauthenticated() {
            return new Decision(Outcome.UNAUTHENTICATED, null);
        }

        public static Decision denied() {
            return new Decision(Outcome.DENIED, null);
        }
    }
}
