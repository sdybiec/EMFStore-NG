package com.humanfactor.emf.repository.security;

/**
 * Raised when a permission change would leave a project with no ADMIN (spec §13.2). A project must always keep
 * at least one ADMIN, so the sole admin can be neither revoked nor demoted.
 *
 * <p>The HTTP transport maps this type to 409 Conflict <b>by name</b>, and tags the response
 * {@code X-Vellum-Conflict: last-admin} so the client rebuilds this type rather than guessing from the status.
 *
 * <p>It extends {@link IllegalStateException} for source compatibility with callers that catch that, and no longer
 * for the reason originally recorded here — which was that the transport mapped {@code IllegalStateException} to
 * 409. That rule worked for this class and was wrong for everything else it caught: the client turns 409 into a
 * commit rejection, so datastore failures raised as {@code IllegalStateException} reached clients claiming a stale
 * base. Do not reintroduce a blanket mapping; name the type.
 */
public class LastAdminException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public LastAdminException(String message) {
        super(message);
    }
}
