package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;

/**
 * Records an operation a caller wrote by hand, as the model actually holds it.
 *
 * <p>An operation carries the values it replaces — a map put's old value, a removal's index — so that it can be
 * undone. A recorder that watches the model fills those in itself. A caller that writes operations by hand, as a
 * browser app does through {@code WorkspaceSession.recordAll}, can get them wrong, and nothing used to notice: the
 * forward effect is the same, but the undo is not. The browser engine derives its base by undoing the pending edits,
 * so a wrong old value silently changed the base — found when the browser's journal rebuilt a base from the server's
 * operations and the two disagreed (design ledger, 2026-12-10). This corrects them against the model before
 * recording, by the same rules the merge uses to re-record a kept edit.
 */
public final class RecordedOperations {

    private RecordedOperations() {
    }

    /**
     * Applies {@code op} to {@code project} with its old values and indices corrected to what the project holds, and
     * returns the corrected operation to record; {@code null} when it changes nothing (a removal of something absent),
     * in which case nothing is applied and nothing should be recorded.
     */
    public static AbstractOperation correctedAndApplied(AbstractOperation op, Project project) {
        return MergeRerecord.correctAndApply(op, project);
    }
}
