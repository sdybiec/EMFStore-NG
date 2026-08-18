package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.handlers.ShareHandler;
import com.vellum.workbench.ui.session.RepositorySession;

/**
 * The workbench Share adapter (M4; drill-down {@code vellum-rcp-share-checkout.md} §4): a thin binding over the
 * headless {@link WorkspaceActions#shareLocal} primitive so both the interactive {@link ShareHandler} and the
 * sample-onboarding action drive the exact same SDK sequence. Unpacks the view {@link RepositorySession} into the
 * transport client + server connection the primitive needs, and — the one workbench-only step — re-lists the Model
 * Repositories view once the share lands.
 */
public final class ShareActions {

    private ShareActions() {
    }

    /**
     * Shares {@code node} to {@code session}'s server under {@code projectId} with {@code message} (a default is used
     * when it is blank), records the SHARED transition in {@code workspace}, then refreshes the Model Repositories
     * view so the new server project appears there. Returns the minted root version. Runs on the caller's thread; wrap
     * in a progress runnable for large projects.
     */
    public static VersionId shareLocal(RepositorySession session, WorkspaceView workspace, ProjectSpaceView node,
                                       String projectId, String message) {
        VersionId root = WorkspaceActions.shareLocal(
                session.client(), session.connection(), workspace, node, projectId, message);
        // The server now holds a new project; re-list the Model Repositories view so it appears there too. Safe from
        // any thread (it hops to the UI thread itself) and a no-op when the view is closed or running headless.
        ModelRepositoriesView.refreshAllAsync();
        return root;
    }
}
