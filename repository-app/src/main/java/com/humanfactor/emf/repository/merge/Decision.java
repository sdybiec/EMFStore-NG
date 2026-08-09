package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * One decision the user (or a headless policy) must make when merging (spec §9.1): a
 * cluster of mutually-conflicting local and incoming operations. Accepting one side
 * requires rejecting the other.
 */
public record Decision(List<AbstractOperation> localOperations,
                       List<AbstractOperation> incomingOperations) {

    public Decision {
        localOperations = List.copyOf(localOperations);
        incomingOperations = List.copyOf(incomingOperations);
    }
}
