package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/** Outcome of a merge (spec §9). */
public final class MergeResult {

    public enum Status { MERGED, ABORTED }

    private final Status status;
    private final List<Decision> decisions;
    private final List<AbstractOperation> mergedPending;

    private MergeResult(Status status, List<Decision> decisions, List<AbstractOperation> mergedPending) {
        this.status = status;
        this.decisions = List.copyOf(decisions);
        this.mergedPending = List.copyOf(mergedPending);
    }

    static MergeResult merged(List<Decision> decisions, List<AbstractOperation> mergedPending) {
        return new MergeResult(Status.MERGED, decisions, mergedPending);
    }

    static MergeResult aborted(List<Decision> decisions) {
        return new MergeResult(Status.ABORTED, decisions, List.of());
    }

    public Status status() {
        return status;
    }

    public boolean isMerged() {
        return status == Status.MERGED;
    }

    public boolean isAborted() {
        return status == Status.ABORTED;
    }

    public List<Decision> decisions() {
        return decisions;
    }

    /** The local operations kept by the merge — the new pending list (spec §9.2). */
    public List<AbstractOperation> mergedPending() {
        return mergedPending;
    }
}
