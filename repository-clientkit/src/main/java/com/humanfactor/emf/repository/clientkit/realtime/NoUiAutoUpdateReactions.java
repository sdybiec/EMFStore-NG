package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;

/**
 * The headless binding of {@link AutoUpdateReactions}: there is no host to refresh, no editors to reload, and no
 * interactive merge UI to host — so a hard conflict is left unresolved for the embedder to handle out of band. For a
 * non-UI embedder (or a test) driving {@link AutoUpdateManager} without a GUI.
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
        return false; // no interactive UI — the conflict stays flagged for the embedder to resolve
    }
}
