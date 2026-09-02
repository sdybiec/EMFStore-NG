package com.humanfactor.emf.repository.transport;

/**
 * Request headers that are part of the wire contract rather than one transport's private business — held in
 * core so every binding names them identically.
 *
 * <p>{@link #SESSION} is the one that matters. Authentication is per-transport plumbing but the credential is
 * not: a session minted by {@code login} on the JSON port is the same session the Hessian port accepts, and a
 * client that authenticates against one node authenticates against every port that node opens. Two bindings
 * spelling the header differently would not fail loudly — the second port would simply see no credential on
 * every request and refuse every caller, or (worse, before this was enforced) ignore the question entirely.
 */
public final class TransportHeaders {

    private TransportHeaders() {
    }

    /** Carries the caller's {@code SessionId} on every authenticated call, on every port. */
    public static final String SESSION = "X-Session-Id";
}
