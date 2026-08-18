package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Remove-from-Workspace action: drops the selected project from the <b>local</b> workspace (its registry handle
 * and durable state) through {@link WorkspaceView#remove}. This is deliberately distinct from Delete-on-server — a
 * {@code SHARED}/{@code CHECKED_OUT} project's copy on its server is untouched and can be checked out again; only a
 * {@code LOCAL} project (never shared) is discarded for good. The Model Explorer drops the node on the fired
 * {@code PROJECT_REMOVED} event.
 */
public final class RemoveFromWorkspaceHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace == null || !workspace.isLoaded()) {
            MessageDialog.openError(shell, "Remove from Workspace", "The workspace is not ready yet.");
            return null;
        }
        ProjectSpaceView node = BlobActions.selectedProject(event);
        if (node == null) {
            MessageDialog.openInformation(shell, "Remove from Workspace", "Select a project in the Model Explorer.");
            return null;
        }

        String consequence = node.state() == ProjectState.LOCAL
                ? "This local project is not on any server, so removing it discards it permanently."
                : "This removes only your local copy — the project stays on its server and can be checked out again.";
        boolean confirmed = MessageDialog.openConfirm(shell, "Remove from Workspace",
                "Remove '" + node.localName() + "' from the workspace?\n\n" + consequence);
        if (!confirmed) {
            return null;
        }

        try {
            workspace.remove(node); // fires PROJECT_REMOVED → the Model Explorer drops the node
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Remove from Workspace",
                    "Could not remove " + node.localName() + ".\n\n" + failed.getMessage());
        }
        return null;
    }
}
