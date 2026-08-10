package com.humanfactor.emf.repository.editsession;

/**
 * Thrown when an {@link EditSessionHost} cannot open a new session because it is at capacity and no idle session
 * could be evicted to make room (spec §3.2, Tier B). An {@link IllegalStateException} so existing callers still
 * catch it, but distinct so a future HTTP transport can map it to {@code 503 Service Unavailable} — the correct
 * backpressure signal when a node's edit-session budget is exhausted.
 */
public final class EditSessionUnavailableException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public EditSessionUnavailableException(int maxSessions) {
        super("edit-session host is at capacity (" + maxSessions + " sessions); retry later or use another node");
    }

    public EditSessionUnavailableException(int maxSessions, String reason) {
        super("edit-session host unavailable (" + reason + ", cap " + maxSessions + "); use another node");
    }

    /** Reconstructs the exception from a transport (a {@code 503}) carrying the server's message. */
    public EditSessionUnavailableException(String message) {
        super(message);
    }
}
