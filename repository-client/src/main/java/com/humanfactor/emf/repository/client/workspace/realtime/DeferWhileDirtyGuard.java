package com.humanfactor.emf.repository.client.workspace.realtime;

/**
 * UpdateGuard policy: apply incoming only when local pending is empty and no composite is open
 * (spec §10.4). TODO: implement RealtimeSynchronizer.UpdateGuard.
 */
public final class DeferWhileDirtyGuard {
    public boolean admits() {
        throw new UnsupportedOperationException("stub: DeferWhileDirtyGuard — spec §10.4");
    }
}
