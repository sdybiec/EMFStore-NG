package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;

/**
 * A lightweight history row returned over the wire (spec §6.3): enough to render a history
 * view without shipping the full change package of every version. The client fetches the
 * actual operations on demand via {@code getChanges}. Carries the topology ({@code previous},
 * {@code mergedFrom}) and any named {@code tags} on the version so a history view can draw
 * parent/merge edges and tag lanes without extra round-trips.
 */
public record VersionSummary(VersionId id, String branch, String author, String message,
                             int operations, boolean hasSnapshot,
                             VersionId previous, VersionId mergedFrom, List<String> tags) {

    public VersionSummary {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /** The root version has no parent. */
    public boolean isRoot() {
        return previous == null;
    }

    /** A cross-branch merge has a second parent. */
    public boolean isMerge() {
        return mergedFrom != null;
    }

    /** Whether this version carries at least one named tag. */
    public boolean isTagged() {
        return !tags.isEmpty();
    }
}
