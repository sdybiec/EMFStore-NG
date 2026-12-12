package com.humanfactor.emf.repository.client;

import java.util.List;
import java.util.Objects;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * What an update would meet, worked out without applying it ({@link SynchronizationController#previewConflicts()}).
 *
 * <p>{@code decisions} are the hard conflicts exactly as a merge of the same span would put them to its policy:
 * each groups the local and incoming operations that conflict with one another, directly or through a third. An
 * empty list means the update would merge without asking. {@code theirs} is the project as the server holds it at
 * {@code head}: the working copy with the local pending operations reversed out and the incoming span applied, on
 * an overlay, so the working copy itself is untouched. It is a snapshot for reading the other side's values; writing
 * to it changes nothing anywhere else, and it reads through to the working copy, so it is only meaningful on the
 * model's thread and until the working copy next changes.
 *
 * @param base      the version the working copy is based on
 * @param head      the server head the preview was taken against; equal to {@code base} when already up to date
 * @param decisions the hard conflicts, grouped as the merge groups them
 * @param theirs    the project at {@code head}
 */
public record ConflictPreview(VersionId base, VersionId head, List<Decision> decisions, Project theirs) {

    public ConflictPreview {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(head, "head");
        decisions = List.copyOf(decisions);
        Objects.requireNonNull(theirs, "theirs");
    }

    /** Whether an update would have to ask a merge policy anything. */
    public boolean hasConflicts() {
        return !decisions.isEmpty();
    }
}
