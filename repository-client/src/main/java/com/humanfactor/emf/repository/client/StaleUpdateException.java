package com.humanfactor.emf.repository.client;

/**
 * An update was fetched against a base this workspace has since left, so it was not applied.
 *
 * <p>Thrown by {@link SynchronizationController#applyUpdate} when the base moved between the fetch and the apply. The
 * span was diffed against the old base and would land on a state nothing compared it to, so it is refused, and the
 * remedy is always the same: fetch again. Typed so a caller that can do that, such as an automatic update, can tell
 * this refusal from every other {@link IllegalStateException}; it stays one, so callers that caught the old type still
 * catch it.
 */
public final class StaleUpdateException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public StaleUpdateException(String message) {
        super(message);
    }
}
