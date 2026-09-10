package com.humanfactor.emf.repository.api;

/**
 * Thrown when a create would overwrite something that is already there — a project that is already shared, a branch
 * name already in use, or an import into an id that already holds a history.
 *
 * <h2>Why this type exists</h2>
 * All three were raised as a bare {@link IllegalStateException}, which the HTTP transport used to map to 409 by a
 * blanket rule. That rule was the reason a datastore failure could reach a client claiming a stale base, so it was
 * removed — and these three, which are genuine 409 Conflicts, fell to 500 with it. They are named now, rather than
 * riding a rule broad enough to sweep in every infrastructure fault.
 *
 * <p>It is a <b>caller</b> error, and the distinction that matters is against the two it used to be confused with:
 *
 * <ul>
 *   <li>Not a {@link CommitRejectedException}. Nothing here is a commit. There is no base to update onto and no
 *       lock to wait for; retrying the same request is refused identically, forever. The remedy is a different id
 *       or name — or noticing that the work is already done.</li>
 *   <li>Not a server fault. A 500 tells a caller to retry later or page someone; this is a request that will never
 *       succeed as written, and saying so is the whole value of the type.</li>
 * </ul>
 *
 * <h2>What it deliberately does not carry</h2>
 * No structured resource/id payload. The caller supplied the id that collided, so handing it back adds nothing they
 * do not already hold — unlike {@code CommitRejectedException.actualHead()}, which is a fact only the server knows.
 * The message names the collision for a human reading a log.
 */
public final class AlreadyExistsException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AlreadyExistsException(String message) {
        super(message);
    }

    /** A project id that is already shared or already holds an imported history. */
    public static AlreadyExistsException project(String projectId) {
        return new AlreadyExistsException("project already exists: " + projectId);
    }

    /** A branch name already in use on {@code projectId}. */
    public static AlreadyExistsException branch(String projectId, String branchName) {
        return new AlreadyExistsException(
                "branch already exists on " + projectId + ": " + branchName);
    }
}
