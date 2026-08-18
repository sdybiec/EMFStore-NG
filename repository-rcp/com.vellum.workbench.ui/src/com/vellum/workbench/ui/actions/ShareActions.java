package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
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
 * SDK sequence — {@code client.share} (mints v0, makes the sharer project ADMIN) then {@link WorkspaceView#share}.
 */
public final class ShareActions {

    private ShareActions() {
    }

    /**
     * Shares {@code node} to {@code session}'s server under {@code projectId} with {@code message} (a default is used
     * when it is blank), then records the SHARED transition in {@code workspace}. Returns the minted root version.
     * Runs on the caller's thread; wrap in a progress runnable for large projects.
     */
    public static VersionId shareLocal(RepositorySession session, WorkspaceView workspace, ProjectSpaceView node,
                                       String projectId, String message) {
        Project project = node.open().project();
        String author = session.connection().session().map(UserSession::username).orElse("");
        LogMessage log = new LogMessage(author, Instant.now(),
                message == null || message.isBlank() ? "share " + projectId : message);
        // ADR 0008: persist the project's metamodel id at share time, so Open Version / Open Model resolve it later
        // with no prompt. Derived from the models' recorded metamodel; null (no id recorded) when it can't be determined.
        String metamodelId = ProjectMetamodel.idOf(project);
        VersionId root = session.client().share(projectId, project, log, metamodelId);
        publishMetamodel(session, projectId, metamodelId);
        ServerRef origin = session.connection().server().ref();
        workspace.share(projectId, projectId, project, root, origin);
        // The server now holds a new project; re-list the Model Repositories view so it appears there too. Safe from
        // any thread (it hops to the UI thread itself) and a no-op when the view is closed or running headless.
        ModelRepositoriesView.refreshAllAsync();
        return root;
    }

    /**
     * Makes the project's metamodel available on the server so a client that lacks it can fetch and register it on
     * checkout. <b>Prefers the server-wide catalog</b> (Option B(ii)) — content-addressed, so identical metamodels are
     * stored once across projects — and falls back to a <b>per-project attachment</b> (Option B(i)) when the server has
     * no catalog. Best-effort throughout: the project is shared regardless (older server, no EMF layer, or refusal).
     */
    private static void publishMetamodel(RepositorySession session, String projectId, String metamodelId) {
        if (metamodelId == null || metamodelId.isBlank()) {
            return;
        }
        MetamodelDistribution.access().ifPresent(access -> {
            byte[] ecore = access.metamodelFor(metamodelId);
            if (ecore == null) {
                return;
            }
            try {
                session.client().putCatalogMetamodel(metamodelId, ecore); // B(ii): de-duplicated across projects
            } catch (RuntimeException noCatalog) {
                try {
                    session.client().uploadMetamodel(projectId, ecore); // B(i): per-project fallback
                } catch (RuntimeException attachFailed) {
                    // best-effort — the project is shared regardless
                }
            }
        });
    }
}
