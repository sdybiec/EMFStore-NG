package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

/**
 * The headless binding of {@link AutoUpdateReactions}: there is no workbench to refresh, no editors to reload, and no
 * interactive Merge Wizard to host — so a hard conflict is left unresolved for the embedder to handle out of band.
 * For a non-UI embedder (or a test) driving {@link AutoUpdateService} without a running workbench.
 */
public final class NoUiAutoUpdateReactions implements AutoUpdateReactions {

    @Override
    public void refreshViews() {
        // no views to refresh
    }

    @Override
    public void reloadEditors(String projectId) {
        // no editors to reload
    }

    @Override
    public boolean openMergeWizard(String projectId, SyncGateway sync, ProjectSpace space) {
        return false; // no interactive wizard — the conflict stays flagged for the embedder to resolve
    }
}
