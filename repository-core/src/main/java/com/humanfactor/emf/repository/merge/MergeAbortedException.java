package com.humanfactor.emf.repository.merge;

/**
 * Thrown by a {@link HeadlessMergePolicy} to abort a merge (spec §3.2). The merge leaves
 * the workspace unchanged; the caller typically reports a conflict for later resolution.
 */
public final class MergeAbortedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public MergeAbortedException(String message) {
        super(message);
    }
}
