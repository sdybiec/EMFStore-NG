package com.humanfactor.emf.repository.drift;

import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * What a drift check found: which project and version, what the server said the state should digest to, what the
 * local replica actually digests to, and <b>where they differ</b>.
 *
 * <p>The differences are the reason this is a record rather than a boolean. A mismatch that reports only "not
 * equal" tells an operator their model is wrong and nothing else, and hides the one distinction that decides what
 * to do about it — a genuine divergence versus two replicas holding the same value in a different representation.
 * {@link ProjectDigest#differences} makes an element-level answer cheap, so it belongs here rather than in a
 * follow-up investigation nobody has the state for any more.
 *
 * @param projectId the project whose state was checked
 * @param version   the version both sides claim to be at
 * @param expected  the digest the server computed for that version
 * @param actual    the digest of the local replica's state
 * @param differences element-level first differences, capped; empty when the digests differ for a reason the
 *                    element comparison cannot see, which is itself worth knowing
 */
public record DriftReport(String projectId, VersionId version, String expected, String actual,
                          List<String> differences) {

    public DriftReport {
        differences = differences == null ? List.of() : List.copyOf(differences);
    }

    /**
     * A one-line summary for a log, naming both digests.
     *
     * <p>Deliberately short and deliberately not the whole report: a log line that dumps every differing element
     * of a large model is a log line nobody reads. {@link #detail()} is for when somebody is looking.
     */
    @Override
    public String toString() {
        return "model drift in " + projectId + " at " + (version == null ? "(no version)" : version.value())
                + ": server " + expected + ", local " + actual
                + " (" + differences.size() + " differing element(s))";
    }

    /** The full report: the summary, then each differing element and facet on both sides. */
    public String detail() {
        if (differences.isEmpty()) {
            return this + "\n  no element-level difference was found, so the divergence is in something the "
                    + "element comparison does not cover — compare ProjectDigest.canonicalForm on both sides";
        }
        return this + "\n  " + String.join("\n  ", differences);
    }
}
