package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * Adapts the fine-grained {@link ConflictDetector} to the update-time
 * {@link ConflictDetection} seam (spec §7.2, §8): an update is blocked only by a
 * <b>hard</b> conflict. Soft conflicts (e.g. reference ordering) are auto-mergeable and
 * do not block the update.
 */
public final class FineGrainedConflictDetection implements ConflictDetection {

    private final ConflictDetector detector;

    public FineGrainedConflictDetection() {
        this(new ConflictDetector(new FineGrainedConflictStrategy()));
    }

    public FineGrainedConflictDetection(ConflictDetector detector) {
        this.detector = detector;
    }

    @Override
    public boolean hasConflict(List<AbstractOperation> incoming, List<AbstractOperation> localPending) {
        return detector.detect(incoming, localPending).hasHardConflict();
    }
}
