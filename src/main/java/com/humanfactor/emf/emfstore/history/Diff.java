package com.humanfactor.emf.emfstore.history;

import com.humanfactor.emf.emfstore.operation.AbstractOperation;
import com.humanfactor.emf.emfstore.version.VersionId;

import java.util.List;

/**
 * The operation-level difference between two versions (spec §6.3): the operations that
 * transform {@code from} into {@code to}, plus their {@link ChangeSummary}.
 */
public record Diff(VersionId from, VersionId to, List<AbstractOperation> operations, ChangeSummary summary) {

    public Diff {
        operations = List.copyOf(operations);
    }
}
