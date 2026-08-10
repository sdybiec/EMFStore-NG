package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.operation.AbstractOperation;

/**
 * Renders one operation as a human label for the commit/update/merge/history trees (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2, §8). One shared renderer keeps the semantic labelling
 * consistent across all four surfaces; {@link #basic()} is the default, and richer element-aware renderers (the
 * eventual extraction from {@code ConflictSurface.describe}) can be contributed.
 */
@FunctionalInterface
public interface OperationRenderer {

    String label(AbstractOperation op);

    static OperationRenderer basic() {
        return new BasicOperationRenderer();
    }
}
