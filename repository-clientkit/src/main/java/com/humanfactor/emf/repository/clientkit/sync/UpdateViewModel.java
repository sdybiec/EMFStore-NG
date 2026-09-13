package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.client.PendingUpdate;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.progress.ProgressSink;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import java.util.Objects;

/**
 * Backs the Update dialog (drill-down {@code vellum-rcp-commit-update-dialogs.md} §4, §5): a read-only preview of
 * the incoming change package, then the authoritative {@code update()}. A {@code CONFLICT} outcome is the signal
 * to open the Merge Wizard (M6). SWT-free and headless-testable over the {@link SyncGateway} seam.
 */
public final class UpdateViewModel {

    private final SyncGateway gateway;

    public UpdateViewModel(SyncGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    /** The incoming span to preview (advisory; the apply re-fetches head). */
    public UpdatePreview preview() {
        return gateway.previewUpdate();
    }

    /** Resolves element ids to display names for a preview's change tree, overlaying the names captured in the
     * <em>incoming</em> operations so a remotely-created or -deleted element resolves. */
    public NameResolver nameResolver(UpdatePreview preview) {
        return NameResolver.withCapturedElements(gateway.names(), preview.incoming());
    }

    /** Apply incoming changes. Inspect the result; {@link #isConflict} routes to the Merge Wizard. */
    public UpdateResult update() {
        return gateway.update();
    }

    /** The network half — mutate nothing, and learn how much is coming. */
    public PendingUpdate fetchUpdate() {
        return gateway.fetchUpdate();
    }

    /** The local half — integrate what {@link #fetchUpdate} returned, reporting each operation applied. */
    public UpdateResult applyUpdate(PendingUpdate fetched, ProgressSink progress) {
        return gateway.applyUpdate(fetched, progress);
    }

    /** True when the update could not be applied because local pending conflicts — open the Merge Wizard. */
    public boolean isConflict(UpdateResult result) {
        return result.isConflict();
    }
}
