package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * The safest possible conflict check (spec §8.3, {@code AlwaysTrueConflictStrategy}): any
 * incoming change against any local pending change is treated as a conflict. Correct
 * but maximally coarse — the Phase 3 default until the fine-grained strategy (Phase 4)
 * replaces it. With no local pending changes, an update never conflicts.
 */
public final class AlwaysConflictDetection implements ConflictDetection {

    @Override
    public boolean hasConflict(List<AbstractOperation> incoming, List<AbstractOperation> localPending) {
        return !incoming.isEmpty() && !localPending.isEmpty();
    }
}
