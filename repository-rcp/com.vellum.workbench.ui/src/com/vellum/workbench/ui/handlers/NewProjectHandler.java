package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.vellum.workbench.ui.actions.LocalProjects;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * New-project-on-the-server action (drill-down {@code vellum-rcp-model-repositories.md}): the Model Repositories
 * counterpart of "New repository". There is no create-empty-project primitive on the wire, so this composes the two
 * that exist — {@link WorkspaceView#createLocal} then {@link ShareActions#shareLocal} — to create an empty project
 * locally and immediately promote it to the connected server (minting v0, making the caller its ADMIN). The
 * repositories view re-lists so the new project appears under the server.
 */
public final class NewProjectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (session == null) {
            MessageDialog.openInformation(shell, "New Project", "Connect to a server first.");
            return null;
        }
        if (workspace == null) {
            MessageDialog.openInformation(shell, "New Project", "The workspace is not ready yet.");
            return null;
        }
        InputDialog dialog = new InputDialog(shell, "New Project",
                "New project id (created locally, then shared to the server):", "",
                id -> LocalProjects.validateNewId(workspace, id));
        if (dialog.open() != Window.OK) {
            return null;
        }
        String projectId = dialog.getValue().trim();
        try {
            ProjectSpaceView node = workspace.createLocal(projectId, projectId, new InMemoryProject());
            // shareLocal already re-lists the repositories view (refreshAllAsync); no session re-fire needed — and a
            // re-fire via setRepositorySession would collapse the multi-server registry to just this one server.
            ShareActions.shareInteractively(shell, session, workspace, node, projectId, "create project " + projectId);
            MessageDialog.openInformation(shell, "New Project",
                    "Created '" + projectId + "' on the server. It is checked out locally and ready for New Model.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "New Project",
                    "Could not create '" + projectId + "' on the server.\n\n" + failed.getMessage()
                            + "\n\nIf a local project was created, use Share… to retry promoting it.");
        }
        return null;
    }
}
