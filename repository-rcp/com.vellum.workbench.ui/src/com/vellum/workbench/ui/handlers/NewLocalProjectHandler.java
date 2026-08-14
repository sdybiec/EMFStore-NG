package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.vellum.workbench.ui.actions.LocalProjects;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Create-new-local-project action (drill-down {@code vellum-rcp-model-repositories.md}): registers a fresh, empty
 * {@code LOCAL} project in the workspace through the kit's {@link WorkspaceModel#createLocal}. No server connection
 * is required — the project lives only on this machine until the user shares it (Share…, or New Project which
 * shares in one step). It appears immediately in the Model Explorer, ready for New Model.
 */
public final class NewLocalProjectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (workspace == null) {
            MessageDialog.openInformation(shell, "New Local Project", "The workspace is not ready yet.");
            return null;
        }
        InputDialog dialog = new InputDialog(shell, "New Local Project", "Project id:", "",
                id -> LocalProjects.validateNewId(workspace, id));
        if (dialog.open() != Window.OK) {
            return null;
        }
        String projectId = dialog.getValue().trim();
        try {
            workspace.createLocal(projectId, projectId, new InMemoryProject());
            MessageDialog.openInformation(shell, "New Local Project",
                    "Created the local project '" + projectId + "'. Add a model with New Model, then Share… it to a server.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "New Local Project",
                    "Could not create the local project '" + projectId + "'.\n\n" + failed.getMessage());
        }
        return null;
    }
}
