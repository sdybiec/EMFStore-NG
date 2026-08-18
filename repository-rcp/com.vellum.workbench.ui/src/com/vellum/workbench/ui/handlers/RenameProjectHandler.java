package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Rename Project: changes a project's local (workspace) name through {@link WorkspaceView#rename}. This relabels the
 * local copy only — a shared/checked-out project keeps the same identity on its server. The Model Explorer relabels
 * on the fired {@code PROJECT_RENAMED} event.
 */
public final class RenameProjectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace == null || !workspace.isLoaded()) {
            MessageDialog.openError(shell, "Rename Project", "The workspace is not ready yet.");
            return null;
        }
        ProjectSpaceView node = selectedProjectSpaceView(event);
        if (node == null) {
            MessageDialog.openInformation(shell, "Rename Project", "Select a project in the Model Explorer.");
            return null;
        }

        String hint = node.state() == ProjectState.LOCAL ? "" : "  (renames the local copy only)";
        InputDialog dialog = new InputDialog(shell, "Rename Project", "New name:" + hint, node.localName(),
                name -> name == null || name.isBlank() ? "A project name is required" : null);
        if (dialog.open() != Window.OK) {
            return null;
        }
        String newName = dialog.getValue().trim();
        if (newName.equals(node.localName())) {
            return null;
        }
        try {
            workspace.rename(node, newName); // fires PROJECT_RENAMED → the Model Explorer relabels
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Rename Project",
                    "Could not rename to '" + newName + "'.\n\n" + failed.getMessage());
        }
        return null;
    }

    /** The selected node only when it is a project row (not a structure node — that is Rename). */
    private static ProjectSpaceView selectedProjectSpaceView(ExecutionEvent event) {
        if (HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection
                && selection.getFirstElement() instanceof ProjectSpaceView project) {
            return project;
        }
        return null;
    }
}
