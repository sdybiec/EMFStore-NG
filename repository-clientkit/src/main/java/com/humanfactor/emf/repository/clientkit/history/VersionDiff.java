package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.clientkit.sync.OperationCounts;
import java.util.List;

/**
 * The result of comparing two versions (drill-down {@code vellum-rcp-history-browser.md}): the operations that
 * transform {@code from} into {@code to}, rendered like the commit/update trees (same {@code OperationRenderer}
 * and {@link OperationCounts}).
 *
 * @param from       the base version of the comparison
 * @param to         the target version
 * @param operations the operations spanning from → to (roots)
 */
public record VersionDiff(VersionId from, VersionId to, List<AbstractOperation> operations) {

    public VersionDiff {
        operations = List.copyOf(operations);
    }

    public int compositeCount() {
        return OperationCounts.composite(operations);
    }

    public int overallCount() {
        return OperationCounts.overall(operations);
    }

    public boolean isEmpty() {
        return operations.isEmpty();
    }
}
