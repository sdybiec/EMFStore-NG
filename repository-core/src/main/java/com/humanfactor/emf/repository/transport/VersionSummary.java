package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;

/**
 * A lightweight history row returned over the wire (spec §6.3): enough to render a history
 * view without shipping the full change package of every version. The client fetches the
 * actual operations on demand via {@code getChanges}. Carries the topology ({@code previous},
 * {@code mergedFrom}) and any named {@code tags} on the version so a history view can draw
 * parent/merge edges and tag lanes without extra round-trips.
 *
 * <p>{@code stateDigest} is the version's state checksum where one exists — option B of
 * {@code docs/design/detecting-model-drift.md} digests where snapshots already land, so a row carries one exactly
 * when {@code hasSnapshot} is true and the blob was written since digests existed. <b>Null is not a mismatch</b>:
 * it means this row cannot answer, and a client that wants an answer for such a version asks the server to
 * compute one rather than reading the blank as agreement.
 */
public record VersionSummary(VersionId id, String branch, String author, String message,
                             int operations, boolean hasSnapshot, String stateDigest,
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

    /** Whether this row can be compared against a local digest at all. */
    public boolean hasStateDigest() {
        return stateDigest != null;
    }

    /** Whether this version carries at least one named tag. */
    public boolean isTagged() {
        return !tags.isEmpty();
    }
}
