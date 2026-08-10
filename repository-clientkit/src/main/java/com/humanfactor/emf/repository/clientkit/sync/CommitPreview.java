package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * What the Commit dialog shows before sending (drill-down {@code vellum-rcp-commit-update-dialogs.md} §3): the
 * canonized pending operations — <em>exactly</em> what {@code commit} will send — plus the header counts. Preview
 * equals payload, so what the user sees is what is committed.
 *
 * @param projectId  the project being committed
 * @param operations the canonized pending operations (roots of the tree)
 */
public record CommitPreview(String projectId, List<AbstractOperation> operations) {

    public CommitPreview {
        operations = List.copyOf(operations);
    }

    public int compositeCount() {
        return OperationCounts.composite(operations);
    }

    public int overallCount() {
        return OperationCounts.overall(operations);
    }

    /** Nothing to commit — OK should be disabled and a commit would be NOTHING_TO_COMMIT. */
    public boolean isEmpty() {
        return operations.isEmpty();
    }
}
