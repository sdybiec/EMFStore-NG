package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * {@link UpdateAdmission} that applies an incoming update only once the editor has been idle at least
 * {@code idleMillis} and no composite is open (offline-client spec §10.4). Unlike {@link DeferWhileDirtyGuard}, it does not wait for
 * the pending edits to clear — it waits for a lull in typing — so a peer's commit lands during a natural pause
 * rather than on every keystroke. The {@link AutoUpdater} re-attempts a deferred update on its idle re-check.
 */
public final class IdleOnlyGuard implements UpdateAdmission {

    private final long idleMillis;

    public IdleOnlyGuard(long idleMillis) {
        if (idleMillis < 0) {
            throw new IllegalArgumentException("idleMillis must be >= 0");
        }
        this.idleMillis = idleMillis;
    }

    @Override
    public boolean admits(Signals signals) {
        return !signals.compositeOpen() && signals.millisSinceLastEdit() >= idleMillis;
    }

    public long idleMillis() {
        return idleMillis;
    }
}
