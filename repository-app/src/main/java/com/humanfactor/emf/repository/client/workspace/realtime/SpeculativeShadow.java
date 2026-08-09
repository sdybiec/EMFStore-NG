package com.humanfactor.emf.repository.client.workspace.realtime;

/**
 * L3 frontier: a discardable preview overlay of uncommitted incoming ops, reconciled to the
 * authoritative getChanges on the origin's commit and dropped on abandon (spec §10.6).
 */
public final class SpeculativeShadow {
    public void apply(Object op) {
        throw new UnsupportedOperationException("stub: SpeculativeShadow.apply — spec §10.6");
    }
    public void reconcileOnCommit() {
        throw new UnsupportedOperationException("stub: SpeculativeShadow.reconcileOnCommit — spec §10.6");
    }
    public void drop() {
        throw new UnsupportedOperationException("stub: SpeculativeShadow.drop — spec §10.6");
    }
}
