package com.humanfactor.emf.repository.clientkit.emf.workspace;

import java.util.Objects;
import java.util.Optional;

/**
 * What {@link EmfWorkspace#resume} opened: a handle at the server's head either way, and whether it got there
 * from the kept copy or by checking the project out whole.
 *
 * @param project           the handle, at head and with nothing uncommitted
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
