package com.humanfactor.emf.repository.transport.http;

/**
 * Thrown when a request is shed because the node is <b>at capacity</b> — the concurrency load-shedder is full
 * (PROD-14), or the event-stream follower budget is spent. Maps to HTTP {@code 503 Service Unavailable} carrying
 * {@code X-Vellum-Unavailable: overloaded} (or {@code event-stream-capacity}).
 *
 * <h2>Why this is not {@link NodeDrainingException}</h2>
 * Both are 503 and they call for <b>opposite</b> client behaviour. A draining node is being pulled from
 * rotation, so the remedy is to go to a different node. An overloaded node is doing too much right now, and the
 * rest of the fleet is usually doing too much as well — so the remedy is to wait out {@code Retry-After} and come
 * back, not to move the load onto a peer that is equally busy.
 *
 * <p>Until this type existed the client mapped <em>every</em> 503 to {@code NodeDrainingException}, so a shed
 * request reported a node that was draining when none was, and discarded both the server's message and its
 * {@code Retry-After}. A client acting on that would answer an overload by redistributing it. The defect surfaced
 * as an intermittent CI failure — a {@code revokeRole} shed by a deliberately one-permit load-shedder, reported
 * as a drain — which is the mild version of how it would have presented in production.
 *
 * @see NodeDrainingException the other 503, told apart by {@code X-Vellum-Unavailable}
 */
public final class NodeOverloadedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final long retryAfterMillis;

    public NodeOverloadedException(String message, long retryAfterMillis) {
        super(message);
        this.retryAfterMillis = retryAfterMillis;
    }

    /**
     * How long the server asked the caller to wait, in milliseconds, or {@code 0} when it said nothing.
     *
     * <p>A hint and not a contract: it is the server's estimate of when capacity is likely to exist, and a
     * client that sleeps it out exactly will arrive with every other client the server told the same number. Use
     * it as the floor of a backoff with jitter rather than as the delay itself.
     */
    public long retryAfterMillis() {
        return retryAfterMillis;
    }

    /** Whether the server supplied a {@code Retry-After} at all, so a caller can tell 0 from absent. */
    public boolean hasRetryAfter() {
        return retryAfterMillis > 0;
    }
}
