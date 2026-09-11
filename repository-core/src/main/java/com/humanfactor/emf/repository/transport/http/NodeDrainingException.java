package com.humanfactor.emf.repository.transport.http;

/**
 * Thrown when a mutating request (share / commit) reaches a node that is <b>draining</b> for shutdown
 * (production-readiness PROD-04). Maps to HTTP {@code 503 Service Unavailable} carrying
 * {@code X-Vellum-Unavailable: draining}: the node is being pulled from rotation, so the client should retry
 * against another node. Read traffic is unaffected — only new commits are refused, and in-flight work is left to
 * finish.
 *
 * <p><b>Not the only 503.</b> A shed request answers {@link NodeOverloadedException}, and the remedy is the
 * opposite one — wait, rather than move to a peer that is just as busy. The header is what tells them apart; the
 * client once mapped every 503 to this type and reported drains that were not happening.
 */
public final class NodeDrainingException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public NodeDrainingException() {
        this("node is draining; retry against another node");
    }

    /**
     * Keeps the server's own wording rather than restating it.
     *
     * <p>The no-argument form discards whatever the server said, which is fine when this type is constructed
     * server-side and wrong when a client is rebuilding it from a response — the message is the only place a
     * server can explain a refusal in terms the exception's name does not already cover.
     */
    public NodeDrainingException(String message) {
        super(message);
    }
}
