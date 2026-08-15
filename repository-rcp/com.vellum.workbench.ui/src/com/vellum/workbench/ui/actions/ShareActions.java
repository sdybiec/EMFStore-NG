package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.handlers.ShareHandler;
import com.vellum.workbench.ui.session.RepositorySession;
import java.time.Instant;

/**
 * The shared Share primitive (M4; drill-down {@code vellum-rcp-share-checkout.md} §4): promotes a {@code LOCAL}
 * project to the connected server and transitions its workspace node to {@code SHARED} at the minted root version.
 * Factored out so both the interactive {@link ShareHandler} and the sample-onboarding action drive the exact same
 * SDK sequence — {@code client.share} (mints v0, makes the sharer project ADMIN) then {@link WorkspaceModel#share}.
 */
public final class ShareActions {

    private ShareActions() {
    }

    /**
     * Shares {@code node} to {@code session}'s server under {@code projectId} with {@code message} (a default is used
     * when it is blank), then records the SHARED transition in {@code workspace}. Returns the minted root version.
     * Runs on the caller's thread; wrap in a progress runnable for large projects.
     */
    public static VersionId shareLocal(RepositorySession session, WorkspaceModel workspace, ProjectNode node,
                                       String projectId, String message) {
        Project project = node.open().project();
        String author = session.connection().session().map(UserSession::username).orElse("");
        LogMessage log = new LogMessage(author, Instant.now(),
                message == null || message.isBlank() ? "share " + projectId : message);
        // ADR 0008: persist the project's metamodel id at share time, so Open Version / Open Model resolve it later
        // with no prompt. Derived from the models' recorded metamodel; null (no id recorded) when it can't be determined.
        VersionId root = session.client().share(projectId, project, log, ProjectMetamodel.idOf(project));
        ServerRef origin = session.connection().server().ref();
        workspace.share(projectId, projectId, project, root, origin);
        // The server now holds a new project; re-list the Model Repositories view so it appears there too. Safe from
        // any thread (it hops to the UI thread itself) and a no-op when the view is closed or running headless.
        ModelRepositoriesView.refreshAllAsync();
        return root;
    }
}
