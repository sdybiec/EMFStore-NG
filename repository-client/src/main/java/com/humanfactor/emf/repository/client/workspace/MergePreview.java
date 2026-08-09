package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * The outcome of a speculative merge (spec §8.5): the Decisions it would face and the pending list
 * it would produce — computed on a copy, so the workspace is never mutated.
 */
public record MergePreview(MergeResult.Status status, List<Decision> decisions,
                           List<AbstractOperation> mergedPending) {

    public boolean merged() { return status == MergeResult.Status.MERGED; }
}
