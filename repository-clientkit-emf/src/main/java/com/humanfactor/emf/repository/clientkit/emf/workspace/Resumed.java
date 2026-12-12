package com.humanfactor.emf.repository.clientkit.emf.workspace;

import java.util.Objects;
import java.util.Optional;

/**
 * What {@link EmfWorkspace#resume} opened: a handle at the server's head, and whether it got there from the kept
 * copy or by checking the project out whole; or, from a copy kept with uncommitted operations
 * ({@link EmfWorkspaceProject#keepWithPending}), a handle at the copy's version with those operations pending.
 *
 * @param project           the handle: at head with nothing uncommitted, or at the copy's version with the
 *                          operations kept with it pending
 * @param fullCheckoutBecause empty when the kept copy was used; otherwise why it was not, and the project was
 *                            checked out whole instead
 */
public record Resumed(EmfWorkspaceProject project, Optional<String> fullCheckoutBecause) {

    public Resumed {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(fullCheckoutBecause, "fullCheckoutBecause");
    }

    /** Whether the kept copy was used rather than a full checkout. */
    public boolean fromTheKeptCopy() {
        return fullCheckoutBecause.isEmpty();
    }
}
