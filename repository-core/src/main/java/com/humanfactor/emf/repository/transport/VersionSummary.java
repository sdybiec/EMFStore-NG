package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * A lightweight history row returned over the wire (spec §6.3): enough to render a history
 * view without shipping the full change package of every version. The client fetches the
 * actual operations on demand via {@code getChanges}.
 */
public record VersionSummary(VersionId id, String branch, String author, String message,
                             int operations, boolean hasSnapshot,
                             VersionId previous, VersionId mergedFrom) {

    /** The root version has no parent. */
    public boolean isRoot() {
        return previous == null;
    }

    /** A cross-branch merge has a second parent. */
    public boolean isMerge() {
        return mergedFrom != null;
    }
}
