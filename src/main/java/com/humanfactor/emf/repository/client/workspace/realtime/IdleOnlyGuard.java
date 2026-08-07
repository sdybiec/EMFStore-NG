package com.humanfactor.emf.repository.client.workspace.realtime;

/**
 * UpdateGuard policy: apply incoming only after the editor is idle >= N ms (spec §10.4).
 * TODO: implement RealtimeSynchronizer.UpdateGuard.
 */
public final class IdleOnlyGuard {
    private final long idleMillis;
    public IdleOnlyGuard(long idleMillis) { this.idleMillis = idleMillis; }
    public boolean admits() {
        throw new UnsupportedOperationException("stub: IdleOnlyGuard — spec §10.4");
    }
}
