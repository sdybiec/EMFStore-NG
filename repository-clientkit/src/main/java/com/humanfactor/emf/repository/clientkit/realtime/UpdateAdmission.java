package com.humanfactor.emf.repository.clientkit.realtime;

/**
 * Decides <em>whether</em> an auto-triggered update may be applied to the local model right now, or should be
 * deferred until the editing state is quieter (offline-client spec §10.4). This is the counterpart to {@link UpdateGuard}, which
 * decides <em>how</em> to apply (marshal to the UI thread, suspend the recorder): the {@link AutoUpdater} consults an
 * admission before it touches the model, and re-consults it (via {@link AutoUpdater#retryDeferred()}) when the local
 * state changes — so a peer's commit never yanks the model out from under an in-progress edit.
 *
 * <p>The shipped policies are {@link DeferWhileDirtyGuard} (wait until local pending is empty) and
 * {@link IdleOnlyGuard} (wait until the editor has been idle). {@link #applyImmediately()} is the historical
 * behaviour — apply the moment the commit arrives — and the default.
 */
@FunctionalInterface
public interface UpdateAdmission {

    /** True when an auto-update may be applied given the current editing {@link Signals}. */
    boolean admits(Signals signals);

    /**
     * The editing signals a policy weighs.
     *
     * @param localDirty            the local project has pending (uncommitted) operations
     * @param compositeOpen         a composite/transaction edit is currently open (a half-finished multi-step change)
     * @param millisSinceLastEdit   time since the user's last local edit ({@link Long#MAX_VALUE} when unknown/idle)
     */
    record Signals(boolean localDirty, boolean compositeOpen, long millisSinceLastEdit) {}

    /** Apply the update immediately, whatever the editing state — the historical behaviour, and the default. */
    static UpdateAdmission applyImmediately() {
        return signals -> true;
    }
}
