package com.humanfactor.emf.repository.transport.http;

/**
 * Thrown when a mutating request (share / commit) reaches a node that is <b>draining</b> for shutdown
 * (production-readiness PROD-04). Maps to HTTP {@code 503 Service Unavailable}: the node is being pulled
 * from rotation, so the client should retry against another node. Read traffic is unaffected — only new
 * commits are refused, and in-flight work is left to finish.
 */
public final class NodeDrainingException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public NodeDrainingException() {
        super("node is draining; retry against another node");
    }
}
