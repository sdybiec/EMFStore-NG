package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.time.Instant;
import java.util.List;

/**
 * One decision the user (or a headless policy) must make when merging (spec §9.1): a
 * cluster of mutually-conflicting local and incoming operations. Accepting one side
 * requires rejecting the other.
 *
 * <p>Optionally carries the <b>commit metadata</b> of each side — when the local edits and the incoming version were
 * authored — so a time-based policy (ADR 0009 Tier B, {@link TimeBasedLwwPolicy}) can keep the later writer.
 * {@code null} when the merge caller supplies no timestamps; every existing policy ignores them.
 */
public record Decision(List<AbstractOperation> localOperations,
                       List<AbstractOperation> incomingOperations,
                       Instant localCommitTime,
                       Instant incomingCommitTime) {

    public Decision {
        localOperations = List.copyOf(localOperations);
        incomingOperations = List.copyOf(incomingOperations);
    }

    /** A decision with no commit metadata (the default; only a time-based policy needs it). */
    public Decision(List<AbstractOperation> localOperations, List<AbstractOperation> incomingOperations) {
        this(localOperations, incomingOperations, null, null);
    }
}
