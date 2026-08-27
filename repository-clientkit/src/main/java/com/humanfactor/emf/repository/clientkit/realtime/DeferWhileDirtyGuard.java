package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * {@link UpdateAdmission} that applies an incoming update only when the local model is at a clean point — no pending
 * edits and no open composite (offline-client spec §10.4). A peer's commit therefore never lands in the middle of the user's
 * in-progress change; it waits, and the {@link AutoUpdater} re-attempts it once the user commits or reverts (which
 * clears the pending edits) or closes the composite. The safe default for a live-editing workbench.
 */
public final class DeferWhileDirtyGuard implements UpdateAdmission {

    @Override
    public boolean admits(Signals signals) {
        return !signals.localDirty() && !signals.compositeOpen();
    }
}
