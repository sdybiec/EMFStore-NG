package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.workspace.directory.FolderDeletePolicy;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Delete-Model action: removes the selected {@code Model} node from its project's reserved structure (spec §6)
 * through {@code DirectoryFacade.delete}. Recorded as an ordinary pending operation on the project space — the model
 * disappears from the Model Explorer immediately, and a Commit applies the deletion on the server (its domain content
 * becomes unreachable and is reclaimed). File nodes are handled by Remove Attachment instead.
 */
public final class DeleteModelHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        Object first = firstElement(event);
        if (!(first instanceof StructuredEntry entry) || entry.node().kind() != NodeKind.MODEL) {
            MessageDialog.openInformation(shell, "Delete Model", "Select a model to delete.");
            return null;
        }
        ProjectSpaceView project = entry.project();
        String modelName = entry.node().name();

        boolean confirmed = MessageDialog.openConfirm(shell, "Delete Model",
                "Delete the model '" + modelName + "' from " + project.projectId() + "?\n\n"
                        + "This is recorded as a pending change; commit " + project.projectId()
                        + " to apply it on the server.");
        if (!confirmed) {
            return null;
        }

        try {
            project.directory().delete(entry.node().id(), FolderDeletePolicy.REQUIRE_EMPTY);
            BlobActions.refreshNavigator(event); // structural edit fires no workspace event — refresh the tree
            MessageDialog.openInformation(shell, "Delete Model",
                    "Deleted '" + modelName + "'. Commit " + project.projectId() + " to apply it on the server.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Delete Model",
                    "Could not delete '" + modelName + "'.\n\n" + failed.getMessage());
        }
        return null;
    }

    private static Object firstElement(ExecutionEvent event) {
        if (HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection && !selection.isEmpty()) {
            return selection.getFirstElement();
        }
        return null;
    }
}
