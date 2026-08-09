package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * Update-time conflict check used by the {@link SynchronizationController} (spec §7.2).
 * Phase 3 ships the conservative {@link AlwaysConflictDetection}; Phase 4 provides the
 * fine-grained strategy (spec §8) implementing the same seam.
 */
public interface ConflictDetection {

    /**
     * Whether the incoming (already-committed) operations conflict with the local
     * pending operations, requiring a merge before update can proceed.
     */
    boolean hasConflict(List<AbstractOperation> incoming, List<AbstractOperation> localPending);
}
